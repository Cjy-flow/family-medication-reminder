package com.example.medremind.job;

import com.example.medremind.service.ReminderAlertService;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** 尚未记录服用预警。同类任务禁止并发，收件人与剂次通过数据库唯一键去重。 */
@DisallowConcurrentExecution
public class MissedDoseAlertJob extends QuartzJobBean {

    @Autowired
    private ReminderAlertService alerts;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        try {
            alerts.scanMissedDoses();
        } catch (Exception e) {
            throw new JobExecutionException("漏服预警扫描失败", e, false);
        }
    }
}
