package com.example.medremind;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.cache.annotation.EnableCaching;

/**
 * 家庭用药提醒系统后端入口。
 *
 * 排除 UserDetailsServiceAutoConfiguration：本系统使用无状态 JWT 认证，
 * 不需要 Spring Security 自动生成的内存用户（否则启动日志会输出随机密码与内存用户告警，干扰排障）。
 *
 * @EnableCaching：药品目录是只读公共资料，缓存后每个请求少一次多表 JOIN；
 * 缓存实现由 spring.cache.type 决定，默认 simple，配置 Redis 后无需改代码。
 */
@EnableCaching
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class MedremindApplication {
    public static void main(String[] args) {
        SpringApplication.run(MedremindApplication.class, args);
    }
}
