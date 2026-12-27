package com.example.medremind.job;

import com.example.medremind.service.ReminderService;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/**
 * 长期计划滚动补生成：每日一次，窗口不足 3 天时补下一个 7 天。
 * 同类任务禁止并发执行；补写按唯一键幂等，重复触发不会生成重复剂次。
 */
@DisallowConcurrentExecution
public class RollingScheduleJob extends QuartzJobBean {

    @Autowired
    private ReminderService reminders;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        try {
            reminders.rollingExtend();
        } catch (Exception e) {
            throw new JobExecutionException("长期计划滚动补生成失败", e, false);
        }
    }
}
