package com.example.medremind.job;

import com.example.medremind.service.PlanImportService;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/**
 * 计划录入草稿的过期清理。
 *
 * 用户在录入助手里生成了草稿却没确认（关页面、换方式、放弃录入），
 * 草稿连同原始图片会一直留在库里。开题的个人信息保护要求明确说过
 * "放弃的资料不该无限期留存"，所以超过 7 天仍未确认的 PENDING 草稿
 * 在这里统一脱敏作废，与用户手动丢弃走同一条路径。
 */
public class PlanImportCleanupJob extends QuartzJobBean {

    private static final Logger log = LoggerFactory.getLogger(PlanImportCleanupJob.class);

    @Autowired
    private PlanImportService imports;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        try {
            int cleaned = imports.discardStaleDrafts();
            // 只在有清理动作时打日志：每 6 小时一条"没什么可清理"的 INFO 只是噪音
            if (cleaned > 0) log.info("已清理超过 7 天未确认的计划草稿 {} 条", cleaned);
        } catch (Exception e) {
            throw new JobExecutionException("计划草稿清理失败", e, false);
        }
    }
}
