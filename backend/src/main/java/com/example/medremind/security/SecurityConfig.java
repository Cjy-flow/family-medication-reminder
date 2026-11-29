package com.example.medremind.security;

import com.example.medremind.exception.ApiExceptionHandler.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import java.util.Map;
import java.util.UUID;

/**
 * 安全配置：后端是唯一的权限边界，前端路由守卫只负责交互体验。
 *
 * 权限按 docs/step1-design.md 第 2 节的矩阵分层落地：
 * 1. 公开端点：注册、登录、健康检查、接口文档；
 * 2. 管理员专属：/api/v1/admin/**（用户管理、告警处置、审计查询）；
 * 3. 其余端点：登录后即可访问，再由方法级 @PreAuthorize 与数据归属校验收窄。
 *
 * 系统内只有三种角色：USER（普通用户）、GUARDIAN（家属，带细粒度照护授权）、ADMIN。
 * 医生角色与医生工作台已按开题报告要求下线，客户端只保留微信小程序，
 * Web 端只保留管理员后台。
 *
 * 角色名会被 JwtAuthenticationFilter 映射为 ROLE_<code>，与 hasRole("ADMIN") 对应。
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    /** 管理员专属路径前缀，与前端 /admin/* 页面一一对应 */
    private static final String ADMIN_PATHS = "/api/v1/admin/**";

    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }
    @Bean SecurityFilterChain filterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter,
                                          PasswordChangeRequiredFilter passwordChangeFilter,
                                          ObjectMapper mapper) throws Exception {
        return http.csrf(csrf -> csrf.disable()).cors(cors -> {}).sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a.requestMatchers("/api/v1/auth/**", "/api/v1/health", "/actuator/health", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                // 头像与其他私人接口一样需要登录，控制器进一步检查归属。
                // 管理员专属路径：已登录但不是 ADMIN 的用户会被 accessDeniedHandler 以 403 拦下
                .requestMatchers(ADMIN_PATHS).hasRole("ADMIN")
                .anyRequest().authenticated())
            .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> write(res, mapper, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "请先登录"))
                .accessDeniedHandler((req, res, ex) -> write(res, mapper, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "无权执行此操作")))
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
            /*
             * 必须排在 JWT 过滤器之后：这一步要读 SecurityContext 里刚放进去的 User。
             * 放在鉴权规则之后、业务之前，才能既拦住业务接口，又不影响 /me 与改密本身。
             */
            .addFilterAfter(passwordChangeFilter, JwtAuthenticationFilter.class).build();
    }
    private void write(HttpServletResponse res, ObjectMapper mapper, int status, String code, String message) throws java.io.IOException {
        res.setStatus(status); res.setContentType(MediaType.APPLICATION_JSON_VALUE); mapper.writeValue(res.getOutputStream(), new ErrorResponse(code, message, UUID.randomUUID().toString(), Map.of()));
    }
}
