package com.example.medremind.job;

import com.example.medremind.service.ReminderAlertService;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** 剩余药量不足的补货预警：按每日消耗估算剩余天数。 */
public class LowStockAlertJob extends QuartzJobBean {

    @Autowired
    private ReminderAlertService alerts;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        try {
            alerts.scanLowStock();
        } catch (Exception e) {
            throw new JobExecutionException("余量预警扫描失败", e, false);
        }
    }
}
