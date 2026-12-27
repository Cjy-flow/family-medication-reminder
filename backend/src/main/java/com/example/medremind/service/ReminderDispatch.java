package com.example.medremind.service;

import com.example.medremind.domain.User;
import com.example.medremind.exception.BusinessException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 与站内消息同事务登记投递。仅在提交后由现有 Quartz 任务发起微信请求。 */
@Service
public class ReminderDispatch {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ReminderPreferenceService prefs;
    private final WeChatService wechat;
    private final WeChatReminderClient client;
    private final boolean simulatedSms;

    public ReminderDispatch(JdbcTemplate jdbc,PlatformTransactionManager manager,ReminderPreferenceService prefs,
                            WeChatService wechat,WeChatReminderClient client,DemoModeGuard guard,
                            @Value("${app.sms.provider:mock}") String provider) {
        this.jdbc=jdbc;
        tx=new TransactionTemplate(manager);
        this.prefs=prefs;
        this.wechat=wechat;
        this.client=client;
        simulatedSms=!guard.isProduction() && "mock".equalsIgnoreCase(provider);
    }

    public boolean simulatedSms(){ return simulatedSms; }

    public void describe(User user,Map<String,Object> result) {
        String template=client.templateId();
        result.put("simulatedSms",simulatedSms);
        result.put("wechatTemplate",template);
        result.put("hasSubscription",jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_reminder_channels WHERE user_id=? AND subscription_id IS NOT NULL",
            Integer.class,user.getId())>0);
        result.put("wechatCredits",jdbc.queryForObject("""
            SELECT COALESCE(MAX(subscribe_credits),0) FROM user_reminder_channels
             WHERE user_id=? AND subscribe_template=?
            """,Integer.class,user.getId(),template));
    }

    public void subscribe(User user,String code,String template) {
        if (client.templateId().isBlank() || !client.templateId().equals(template) || !wechat.realConfigured())
            throw new BusinessException("SUBSCRIPTION_CONFIG","微信模板未配置或已变更，请刷新",HttpStatus.CONFLICT);
        var session=wechat.code2session(code,null);
        // 仅用于通知，绝不写入登录绑定。不可使用模拟 OpenID，也不替其他账号抢占通知。
        if (session.mock() || session.openid()==null || session.openid().isBlank()
            || user.getWechatOpenid()!=null && !session.openid().equals(user.getWechatOpenid())
            || jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE wechat_openid=? AND id<>?",
                Integer.class,session.openid(),user.getId())>0) throw conflict();
        try {
            tx.executeWithoutResult(status -> {
                prefs.ensure(user.getId());
                var c=jdbc.queryForMap("""
                    SELECT subscription_id,subscribe_openid,subscribe_template FROM user_reminder_channels
                     WHERE user_id=? FOR UPDATE
                    """,user.getId());
                if (c.get("subscribe_openid")!=null && !session.openid().equals(c.get("subscribe_openid"))) throw conflict();
                boolean same=template.equals(c.get("subscribe_template"));
                jdbc.update("""
                    UPDATE user_reminder_channels SET subscription_id=?,subscribe_openid=?,subscribe_template=?,
                       subscribe_credits=CASE WHEN ? THEN subscribe_credits+1 ELSE 1 END WHERE user_id=?
                    """,same?c.get("subscription_id"):UUID.randomUUID().toString(),session.openid(),template,same,user.getId());
            });
        } catch (DuplicateKeyException e) { throw conflict(); }
    }

    private BusinessException conflict() {
        return new BusinessException("SUBSCRIPTION_CONFLICT","当前微信与账号不匹配，请核对绑定或先取消原订阅",HttpStatus.CONFLICT);
    }

    public void cancel(User user) {
        jdbc.update("""
            UPDATE user_reminder_channels SET subscription_id=NULL,subscribe_openid=NULL,subscribe_template=NULL,
             subscribe_credits=0 WHERE user_id=?
            """,user.getId());
    }

    private static String label(String kind) {
        return switch(kind) {
            case "LOW_STOCK" -> "低库存预警";
            case "STOCK_GAP" -> "计划库存不足";
            case "EXPIRY" -> "即将过期预警";
            case "EXPIRED" -> "已过期预警";
            case "MISSED_DOSE_WARNING" -> "尚未记录服用";
            case "MISSED_DOSE_MARKED" -> "系统标记漏服";
            case "FAMILY_MISSED_STREAK_2" -> "连续两次漏服预警";
            case "SNOOZE" -> "稍后提醒";
            default -> "用药提醒已到时间";
        };
    }

    public void enqueue(String user,String profile,String task,String alert,String kind) {
        if (simulatedSms) {
            jdbc.update("""
                INSERT IGNORE INTO reminder_deliveries(id,user_id,profile_id,task_id,alert_id,channel,status,attempts,note)
                VALUES(?,?,?,?,?,'SMS_DEMO','SIMULATED',0,?)
                """,UUID.randomUUID().toString(),user,profile,task,alert,label(kind)+"，请在消息中心查看。仅模拟，未发至手机。");
        }
        if (client.templateId().isEmpty()) return;
        jdbc.update("""
            INSERT IGNORE INTO reminder_deliveries(id,user_id,profile_id,task_id,alert_id,channel,status,subscription_id,note)
             SELECT ?,user_id,?,?,?,'WECHAT','PENDING',subscription_id,? FROM user_reminder_channels
             WHERE user_id=? AND subscribe_credits>0 AND subscribe_template=? AND subscription_id IS NOT NULL
            """,UUID.randomUUID().toString(),profile,task,alert,label(kind),user,client.templateId());
    }

    private record Event(String id, String user, String profile, String task, String grant, String title,
                         LocalDateTime created, String kind, String key) {}

    // 从入队到实际发送之间可能已补记、暂停或撤回。预警和自动延后都按原剂次复核。
    private boolean stillRelevant(Event event) {
        if (event.kind()==null) return event.task()!=null;
        if ("LOW_STOCK".equals(event.kind()) || "STOCK_GAP".equals(event.kind())) {
            String[] ids=event.key().split("[|]",2);
            return ids.length==2 && jdbc.queryForObject("""
                SELECT COUNT(*) FROM plan_stock_issues i JOIN medication_plans p ON p.id=i.plan_id
                 WHERE i.plan_id=? AND i.episode=? AND i.kind=? AND p.profile_id=? AND p.care_pending=0
                   AND p.status='ACTIVE' AND p.deleted_at IS NULL
                """,Integer.class,ids[0],ids[1],event.kind(),event.profile())>0;
        }
        boolean marked="MISSED_DOSE_MARKED".equals(event.kind());
        boolean snooze="SNOOZE".equals(event.kind());
        if (!snooze && !marked && !"MISSED_DOSE_WARNING".equals(event.kind())) return true;
        if (!snooze && !prefs.alertsFor(event.user()).doseWarning()) return false;
        String root=event.key().split("[|]",2)[0];
        return jdbc.queryForObject("""
            SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
              LEFT JOIN reminder_tasks r ON r.id=t.source_task_id
             WHERE COALESCE(r.source_task_id,t.source_task_id,t.id)=? AND t.status=? AND p.profile_id=?
               AND p.care_pending=0 AND p.reminder_enabled=1 AND p.status='ACTIVE'
               AND p.paused_at IS NULL AND p.deleted_at IS NULL
            """,Integer.class,root,marked?"MISSED":"PENDING",event.profile())>0;
    }

    // 发送前复核授权、任务状态和订阅，取消、换人或过期时跳过。发送结果不明时不重复投递。
    private String claim(Event event) {
        if (jdbc.update("""
            UPDATE reminder_deliveries SET status='SENDING',updated_at=CURRENT_TIMESTAMP
             WHERE id=? AND status='PENDING'
            """,event.id())!=1) return null;
        String executor=prefs.executor(event.profile());
        boolean canSend=executor!=null && (executor.equals(event.user()) || event.task()==null &&
            jdbc.queryForObject("""
                SELECT COUNT(*) FROM family_relations f JOIN care_authorizations a ON a.family_relation_id=f.id
                  JOIN user_reminder_channels c ON c.user_id=f.related_user_id
                 WHERE f.status='ACTIVE' AND f.profile_id=? AND f.related_user_id=? AND c.care_alerts_enabled=1
                   AND a.permission_code='VIEW_REMINDERS' AND a.revoked_at IS NULL
                   AND (a.expires_at IS NULL OR a.expires_at>CURRENT_TIMESTAMP)
                """, Integer.class,event.profile(),event.user())>0);
        if (event.task()!=null) canSend &= jdbc.queryForObject("""
            SELECT COUNT(*) FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
             WHERE t.id=? AND t.status='PENDING' AND p.profile_id=? AND p.care_pending=0
               AND p.reminder_enabled=1 AND p.status='ACTIVE' AND p.paused_at IS NULL AND p.deleted_at IS NULL
            """,Integer.class,event.task(),event.profile())>0;
        if (!canSend || !stillRelevant(event) || event.created().isBefore(LocalDateTime.now().minusMinutes(15))) {
            finish(event.id(),"SKIPPED","已过期或授权、任务已变更");
            return null;
        }
        var targets=jdbc.queryForList("""
            SELECT c.subscribe_openid FROM user_reminder_channels c JOIN users u ON u.id=c.user_id
             WHERE c.user_id=? AND c.subscription_id=? AND c.subscribe_credits>0 AND c.subscribe_template=?
               AND u.closed_at IS NULL AND u.status='ACTIVE' AND (u.wechat_openid IS NULL OR u.wechat_openid=c.subscribe_openid)
               AND NOT EXISTS (SELECT 1 FROM users v WHERE v.wechat_openid=c.subscribe_openid AND v.id<>u.id)
             FOR UPDATE
            """,String.class,event.user(),event.grant(),client.templateId());
        if (targets.isEmpty()) {
            finish(event.id(),"SKIPPED","订阅已用完、取消或账号已变更");
            return null;
        }
        jdbc.update("UPDATE user_reminder_channels SET subscribe_credits=subscribe_credits-1 WHERE user_id=?",event.user());
        jdbc.update("UPDATE reminder_deliveries SET attempts=1 WHERE id=?",event.id());
        return targets.get(0);
    }

    private void finish(String id,String status,String note) {
        jdbc.update("UPDATE reminder_deliveries SET status=?,note=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",status,note,id);
    }

    public void flushWeChat() {
        if (client.templateId().isBlank()) return;
        jdbc.update("""
            UPDATE reminder_deliveries SET status='FAILED',note='微信请求结果未知，请核对订阅'
              WHERE channel='WECHAT' AND status='SENDING' AND updated_at<?
            """,Timestamp.valueOf(LocalDateTime.now().minusMinutes(5)));
        var events=jdbc.query("""
            SELECT d.id,d.user_id,d.profile_id,d.task_id,d.subscription_id,d.note,d.created_at,a.alert_type,a.dedupe_key
              FROM reminder_deliveries d LEFT JOIN reminder_alerts a ON a.id=d.alert_id AND a.user_id=d.user_id
             WHERE d.channel='WECHAT' AND d.status='PENDING' ORDER BY d.created_at,d.id LIMIT 30
            """,(rs,n)->new Event(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getString(6),rs.getTimestamp(7).toLocalDateTime(),rs.getString(8),rs.getString(9)));
        for(var event:events) {
            String openid=tx.execute(status->claim(event));
            if (openid==null) continue;
            try {
                int code=client.send(openid,event.title(),event.created());
                if (code==0) finish(event.id(),"ACCEPTED",event.title()+"，微信已受理，未确认送达");
                else finish(event.id(),"FAILED","微信未受理（"+code+"），请检查授权和模板后重新订阅");
            } catch (RuntimeException e) {
                finish(event.id(),"FAILED","微信请求未确认，请检查配置或重新订阅");
            }
        }
    }
}
