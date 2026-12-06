package com.example.medremind.job;

import com.example.medremind.service.ReminderAlertService;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** 漏服预警 + 自动标记 + 授权家属预警；同类任务禁止并发执行，状态落库由条件 UPDATE 兜底幂等。 */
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
