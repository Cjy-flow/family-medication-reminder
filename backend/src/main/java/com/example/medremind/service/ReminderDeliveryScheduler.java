package com.example.medremind.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.LocalDateTime;
import java.sql.Timestamp;
import java.util.*;

/**
 * 到点提醒投递。
 *
 * 调度本身交给 Quartz（见 config/QuartzConfig），这里只保留"投递一次"的业务逻辑：
 * 拆开之后，单元测试可以直接调用 deliverDue()，不必启动调度器。
 */
@Component
public class ReminderDeliveryScheduler {
    private static final Logger log=LoggerFactory.getLogger(ReminderDeliveryScheduler.class);
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final SmsGateway sms;
    private final CryptoService crypto;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final ReminderDispatch dispatch;
    private final ReminderPreferenceService prefs;
    public ReminderDeliveryScheduler(JdbcTemplate jdbc,NotificationService notifications,SmsGateway sms,CryptoService crypto,PlatformTransactionManager manager,ReminderDispatch dispatch,ReminderPreferenceService prefs,@Value("${app.reminder.delivery-enabled:false}") boolean enabled) {
        this.dispatch=dispatch;
        this.prefs=prefs;
        this.jdbc=jdbc;this.notifications=notifications;this.sms=sms;this.crypto=crypto;this.tx=new TransactionTemplate(manager);this.enabled=enabled;
    }
    public void deliverDue() {
        if(!enabled)return;
        try {
            boolean realSms = !dispatch.simulatedSms() && sms.configured();
            var rows=jdbc.queryForList("""
                SELECT DISTINCT t.id AS task_id,u.id AS user_id,t.scheduled_at,p.profile_id,pr.display_name AS profile_name,
                    c.phone,c.phone_verified,c.sms_enabled,COALESCE(root.scheduled_at,parent_task.scheduled_at,t.scheduled_at) AS original_at,
                    c.missed_warning_minutes,c.dose_warning_enabled
                FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
                JOIN medication_profiles pr ON pr.id=p.profile_id AND pr.status='ACTIVE'
                JOIN users u ON u.id=%s AND u.status='ACTIVE' AND u.closed_at IS NULL
                LEFT JOIN user_reminder_channels c ON c.user_id=u.id
                LEFT JOIN reminder_tasks parent_task ON parent_task.id=t.source_task_id
                LEFT JOIN reminder_tasks root ON root.id=parent_task.source_task_id
                WHERE t.status='PENDING' AND p.care_pending=0 AND p.status='ACTIVE' AND p.deleted_at IS NULL
                  AND p.reminder_enabled=1 AND p.paused_at IS NULL
                  AND t.scheduled_at<=? AND t.scheduled_at>?
                  AND (NOT EXISTS (SELECT 1 FROM reminder_deliveries d WHERE d.user_id=u.id AND d.task_id=t.id AND d.channel='IN_APP')
                    OR (? AND c.phone_verified=1 AND c.sms_enabled=1 AND NOT EXISTS (
                      SELECT 1 FROM reminder_deliveries d WHERE d.user_id=u.id AND d.task_id=t.id AND d.channel='SMS'
                        AND (d.status IN ('ACCEPTED','DELIVERED') OR d.attempts>=3))))
                  ORDER BY t.scheduled_at LIMIT 100
                """.formatted(ReminderPreferenceService.EXECUTOR),Timestamp.valueOf(LocalDateTime.now()),
                    Timestamp.valueOf(LocalDateTime.now().minusMinutes(15)),realSms);
            for(var row:rows) {
                String userId=row.get("user_id").toString(),taskId=row.get("task_id").toString();
                // 手动延后与预警同一时刻只发预警。自动稍后提醒由规则任务排除重复。
                var original=asTime(row.get("original_at"));
                long offset=java.time.Duration.between(original,asTime(row.get("scheduled_at"))).toSeconds();
                int warning=prefs.effectiveWarning(row.get("missed_warning_minutes"))*60;
                if (offset>warning || offset==warning && flag(row,"dose_warning_enabled",true)) continue;
                boolean active = Boolean.TRUE.equals(tx.execute(ignored->{
                    if(jdbc.queryForList("""
                        SELECT t.id FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
                          JOIN medication_profiles pr ON pr.id=p.profile_id
                         WHERE t.id=? AND t.status='PENDING' AND p.status='ACTIVE' AND p.paused_at IS NULL
                           AND p.deleted_at IS NULL AND p.care_pending=0 AND p.reminder_enabled=1
                           AND pr.status='ACTIVE' AND t.scheduled_at=? AND %s=? FOR UPDATE
                        """.formatted(ReminderPreferenceService.EXECUTOR),String.class,taskId,row.get("scheduled_at"),userId).isEmpty()) return false;
                    int inserted=jdbc.update("INSERT IGNORE INTO reminder_deliveries(id,user_id,task_id,channel,status,attempts,note) VALUES(?,?,?,'IN_APP','CREATED',1,'已写入站内消息')",UUID.randomUUID().toString(),userId,taskId);
                    if(inserted==1) {
                        String profileName = String.valueOf(row.get("profile_name") == null ? "用药档案" : row.get("profile_name"));
                        String title = "用药提醒：" + profileName;
                        if (title.length() > 120) title = title.substring(0, 120);
                        String body = "「" + profileName + "」有待处理的用药提醒，请核对药品、用量和来源。";
                        if (body.length() > 400) body = body.substring(0, 400);
                        notifications.notify(userId,"SYSTEM",title,body,"/reminders/"+taskId);
                    }
                    if(inserted==1) dispatch.enqueue(userId,row.get("profile_id").toString(),taskId,null,"DUE");
                    return true;
                }));
                if(active && realSms && flag(row,"phone_verified",false) && flag(row,"sms_enabled",false)) sendSms(row);
            }
            dispatch.flushWeChat();
        } catch(Exception e) {log.warn("提醒投递暂未完成，错误类型={}，下轮重试",e.getClass().getSimpleName());}
    }
    private static LocalDateTime asTime(Object value) {
        return value instanceof Timestamp t?t.toLocalDateTime():(LocalDateTime)value;
    }
    private static int number(Map<String,Object> row,String key,int fallback) {
        return row.get(key) instanceof Number n?n.intValue():fallback;
    }
    private static boolean flag(Map<String,Object> row,String key,boolean fallback) {
        return row.get(key) instanceof Boolean b?b:number(row,key,fallback?1:0)!=0;
    }
    private void sendSms(Map<String,Object> row) {
        // 手机号在库里是 AES-256-GCM 密文（见 CryptoService），发送前必须解密；
        // 解不开或格式不合法时直接放弃这一条，不要把密文当号码发给网关。
        String phone=crypto.decrypt(row.get("phone")==null?"":row.get("phone").toString());
        if(phone==null || phone.isBlank() || !phone.matches("\\+?[0-9]{8,15}"))return;
        String taskId=row.get("task_id").toString(),userId=row.get("user_id").toString();
        jdbc.update("INSERT IGNORE INTO reminder_deliveries(id,user_id,task_id,channel,status,attempts) VALUES(?,?,?,'SMS','PENDING',0)",UUID.randomUUID().toString(),userId,taskId);
        int claimed=jdbc.update("""
            UPDATE reminder_deliveries SET status='SENDING',attempts=attempts+1,updated_at=CURRENT_TIMESTAMP
            WHERE user_id=? AND task_id=? AND channel='SMS' AND attempts<3
              AND (status='PENDING' OR (status IN ('FAILED','SENDING') AND updated_at<?))
            """,userId,taskId,Timestamp.valueOf(LocalDateTime.now().minusMinutes(2)));
        if(claimed==0)return;
        String requestId=jdbc.queryForObject("SELECT id FROM reminder_deliveries WHERE user_id=? AND task_id=? AND channel='SMS'",String.class,userId,taskId);
        try {
            sms.send(phone,"MEDICATION_REMINDER",Map.of("scheduledAt",row.get("scheduled_at").toString(),"message","你有待处理的用药提醒，请登录系统核对。"),requestId);
            jdbc.update("UPDATE reminder_deliveries SET status='ACCEPTED',note='短信网关已受理，未确认手机送达',updated_at=CURRENT_TIMESTAMP WHERE id=?",requestId);
        } catch(Exception e) {
            jdbc.update("UPDATE reminder_deliveries SET status='FAILED',note='短信网关请求失败，将按限制重试',updated_at=CURRENT_TIMESTAMP WHERE id=?",requestId);
        }
    }
}
