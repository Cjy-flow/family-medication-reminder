package com.example.medremind.job;

import com.example.medremind.service.ReminderAlertService;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** 有效期不足 30 天的药品预警。 */
public class ExpiryAlertJob extends QuartzJobBean {

    @Autowired
    private ReminderAlertService alerts;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        try {
            alerts.scanExpiring();
        } catch (Exception e) {
            throw new JobExecutionException("有效期预警扫描失败", e, false);
        }
    }
}
