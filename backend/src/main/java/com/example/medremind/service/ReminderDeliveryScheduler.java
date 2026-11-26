package com.example.medremind.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.LocalDateTime;
import java.sql.Timestamp;
import java.util.*;

@Component
public class ReminderDeliveryScheduler {
    private static final Logger log=LoggerFactory.getLogger(ReminderDeliveryScheduler.class);
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final SmsGateway sms;
    private final TransactionTemplate tx;
    private final boolean enabled;
    public ReminderDeliveryScheduler(JdbcTemplate jdbc,NotificationService notifications,SmsGateway sms,PlatformTransactionManager manager,@Value("${app.reminder.delivery-enabled:false}") boolean enabled) {
        this.jdbc=jdbc;this.notifications=notifications;this.sms=sms;this.tx=new TransactionTemplate(manager);this.enabled=enabled;
    }
    @Scheduled(initialDelay=30000,fixedDelay=30000)
    public void deliverDue() {
        if(!enabled)return;
        try {
            var rows=jdbc.queryForList("""
                SELECT DISTINCT t.id AS task_id,u.id AS user_id,t.scheduled_at,
                    c.phone,c.phone_verified,c.sms_enabled
                FROM reminder_tasks t JOIN medication_plans p ON p.id=t.plan_id
                JOIN medication_profiles pr ON pr.id=p.profile_id AND pr.status='ACTIVE'
                JOIN users u ON (u.id=pr.owner_user_id OR u.id=pr.primary_contact_user_id) AND u.status='ACTIVE' AND u.closed_at IS NULL
                LEFT JOIN user_reminder_channels c ON c.user_id=u.id
                WHERE t.status='PENDING' AND p.status='ACTIVE' AND p.deleted_at IS NULL
                  AND t.scheduled_at<=? AND t.scheduled_at>? ORDER BY t.scheduled_at LIMIT 100
                """,Timestamp.valueOf(LocalDateTime.now()),Timestamp.valueOf(LocalDateTime.now().minusMinutes(15)));
            for(var row:rows) {
                String userId=row.get("user_id").toString(),taskId=row.get("task_id").toString();
                tx.executeWithoutResult(ignored->{
                    int inserted=jdbc.update("INSERT IGNORE INTO reminder_deliveries(id,user_id,task_id,channel,status,attempts,note) VALUES(?,?,?,'IN_APP','CREATED',1,'已写入站内消息')",UUID.randomUUID().toString(),userId,taskId);
                    if(inserted==1) notifications.notify(userId,"SYSTEM","用药提醒已到时间","你有待处理的用药提醒，请进入系统核对药品、用量和来源。","/reminders/"+taskId);
                });
                if(sms.configured() && Boolean.TRUE.equals(row.get("phone_verified")) && Boolean.TRUE.equals(row.get("sms_enabled"))) sendSms(row);
            }
        } catch(Exception e) {log.warn("提醒投递暂未完成，错误类型={}，下轮重试",e.getClass().getSimpleName());}
    }
    private void sendSms(Map<String,Object> row) {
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
            sms.send(row.get("phone").toString(),"MEDICATION_REMINDER",Map.of("scheduledAt",row.get("scheduled_at").toString(),"message","你有待处理的用药提醒，请登录系统核对。"),requestId);
            jdbc.update("UPDATE reminder_deliveries SET status='ACCEPTED',note='短信网关已受理，未确认手机送达',updated_at=CURRENT_TIMESTAMP WHERE id=?",requestId);
        } catch(Exception e) {
            jdbc.update("UPDATE reminder_deliveries SET status='FAILED',note='短信网关请求失败，将按限制重试',updated_at=CURRENT_TIMESTAMP WHERE id=?",requestId);
        }
    }
}
