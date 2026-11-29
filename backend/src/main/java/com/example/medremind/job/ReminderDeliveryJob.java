package com.example.medremind.job;

import com.example.medremind.service.ReminderDeliveryScheduler;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** 到点提醒投递。业务逻辑在 Service，便于脱离调度器单测。 */
public class ReminderDeliveryJob extends QuartzJobBean {

    @Autowired
    private ReminderDeliveryScheduler delivery;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        try {
            delivery.deliverDue();
        } catch (Exception e) {
            // 交给 Quartz 记录失败，不吞异常；下一轮仍会按 fixedDelay 触发
            throw new JobExecutionException("提醒投递失败", e, false);
        }
    }
}
