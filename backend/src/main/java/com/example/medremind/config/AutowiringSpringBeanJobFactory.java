package com.example.medremind.config;

import org.quartz.spi.TriggerFiredBundle;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.quartz.SpringBeanJobFactory;

/**
 * 让 Quartz 创建出来的 Job 也能享受 Spring 依赖注入。
 *
 * Spring 自带的 SpringBeanJobFactory 只把 JobDataMap 里的属性填进 Job，
 * 不会处理 @Autowired；这里补一步 autowireBean，Job 才能注入业务 Service。
 * 用 SchedulerFactoryBeanCustomizer 挂到 Spring Boot 自动配置的 Scheduler 上，
 * 不需要自己声明 SchedulerFactoryBean，也不会覆盖 Quartz 的其它默认配置。
 */
public class AutowiringSpringBeanJobFactory extends SpringBeanJobFactory {

    private final AutowireCapableBeanFactory beanFactory;

    public AutowiringSpringBeanJobFactory(ApplicationContext context) {
        this.beanFactory = context.getAutowireCapableBeanFactory();
    }

    @Override
    protected Object createJobInstance(TriggerFiredBundle bundle) throws Exception {
        Object job = super.createJobInstance(bundle);
        beanFactory.autowireBean(job);
        return job;
    }
}
