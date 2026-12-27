package com.example.medremind.config;

import org.quartz.CronScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.springframework.boot.autoconfigure.quartz.SchedulerFactoryBeanCustomizer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Quartz 调度配置。
 *
 * 开题要求「使用 Quartz 调度站内提醒」，因此到点投递、漏服补提醒、有效期预警
 * 三个周期任务统一由 Quartz 驱动，而不是散落在各 Service 上的 @Scheduled。
 *
 * 采用 Spring Boot 自动配置的 RAMJobStore（不建 QRTZ_* 系统表）：
 * - 演示/单机部署不需要持久化调度状态，重启后按固定间隔重新触发即可；
 * - 每条任务本身都做了幂等（reminder_deliveries / reminder_alerts 去重），
 *   即使错过一次触发也不会重复发消息，因此不需要数据库级 JobStore。
 *
 * Job 只负责"按时调用业务方法"，业务逻辑留在 Service 里，便于单独测试。
 */
@Configuration
public class QuartzConfig {

    public static final String DELIVERY_JOB = "reminderDeliveryJob";
    public static final String MISSED_JOB = "missedDoseAlertJob";
    public static final String EXPIRY_JOB = "expiryAlertJob";
    public static final String LOW_STOCK_JOB = "lowStockAlertJob";
    public static final String DRAFT_CLEANUP_JOB = "planImportCleanupJob";
    public static final String ROLLING_JOB = "rollingScheduleJob";

    /** Job 由 Quartz 实例化，需要这个 Factory 才能把 Service 注入进去 */
    @Bean
    public SchedulerFactoryBeanCustomizer autowiringJobFactory(ApplicationContext context) {
        return schedulerFactory -> schedulerFactory.setJobFactory(new AutowiringSpringBeanJobFactory(context));
    }

    /** 到点投递：每 30 秒扫一次待发提醒，与原先 @Scheduled(fixedDelay=30000) 口径一致 */
    @Bean
    public JobDetail reminderDeliveryJobDetail() {
        return JobBuilder.newJob(com.example.medremind.job.ReminderDeliveryJob.class)
            .withIdentity(DELIVERY_JOB)
            .storeDurably()
            .build();
    }

    @Bean
    public Trigger reminderDeliveryTrigger() {
        return TriggerBuilder.newTrigger()
            .forJob(reminderDeliveryJobDetail())
            .withIdentity("reminderDeliveryTrigger")
            .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                .withIntervalInSeconds(30)
                .repeatForever())
            .build();
    }

    /** 漏服补提醒与授权家属预警：每 5 分钟扫一次逾期未确认的剂次 */
    @Bean
    public JobDetail missedDoseAlertJobDetail() {
        return JobBuilder.newJob(com.example.medremind.job.MissedDoseAlertJob.class)
            .withIdentity(MISSED_JOB)
            .storeDurably()
            .build();
    }

    @Bean
    public Trigger missedDoseAlertTrigger() {
        return TriggerBuilder.newTrigger()
            .forJob(missedDoseAlertJobDetail())
            .withIdentity("missedDoseAlertTrigger")
            .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                .withIntervalInSeconds(30)
                .repeatForever())
            .build();
    }

    /** 有效期预警：每 6 小时检查临期和过期库存 */
    @Bean
    public JobDetail expiryAlertJobDetail() {
        return JobBuilder.newJob(com.example.medremind.job.ExpiryAlertJob.class)
            .withIdentity(EXPIRY_JOB)
            .storeDurably()
            .build();
    }

    @Bean
    public Trigger expiryAlertTrigger() {
        return TriggerBuilder.newTrigger()
            .forJob(expiryAlertJobDetail())
            .withIdentity("expiryAlertTrigger")
            .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                .withIntervalInSeconds(21600)
                .repeatForever())
            .build();
    }

    /** 余量不足预警：每 6 小时检查余量；服用和补货时也会检查 */
    @Bean
    public JobDetail lowStockAlertJobDetail() {
        return JobBuilder.newJob(com.example.medremind.job.LowStockAlertJob.class)
            .withIdentity(LOW_STOCK_JOB)
            .storeDurably()
            .build();
    }

    @Bean
    public Trigger lowStockAlertTrigger() {
        return TriggerBuilder.newTrigger()
            .forJob(lowStockAlertJobDetail())
            .withIdentity("lowStockAlertTrigger")
            .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                .withIntervalInSeconds(21600)
                .repeatForever())
            .build();
    }

    /** 计划草稿清理：每 6 小时作废超过 7 天未确认的草稿（含原始图片脱敏） */
    @Bean
    public JobDetail planImportCleanupJobDetail() {
        return JobBuilder.newJob(com.example.medremind.job.PlanImportCleanupJob.class)
            .withIdentity(DRAFT_CLEANUP_JOB)
            .storeDurably()
            .build();
    }

    @Bean
    public Trigger planImportCleanupTrigger() {
        return TriggerBuilder.newTrigger()
            .forJob(planImportCleanupJobDetail())
            .withIdentity("planImportCleanupTrigger")
            .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                .withIntervalInSeconds(21600)
                .repeatForever())
            .build();
    }

    /** 长期计划滚动补生成：每天 00:30 一次，仅补窗口不足 3 天的计划 */
    @Bean
    public JobDetail rollingScheduleJobDetail() {
        return JobBuilder.newJob(com.example.medremind.job.RollingScheduleJob.class)
            .withIdentity(ROLLING_JOB)
            .storeDurably()
            .build();
    }

    @Bean
    public Trigger rollingScheduleTrigger() {
        return TriggerBuilder.newTrigger()
            .forJob(rollingScheduleJobDetail())
            .withIdentity("rollingScheduleTrigger")
            .withSchedule(CronScheduleBuilder.dailyAtHourAndMinute(0, 30))
            .build();
    }
}
