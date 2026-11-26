package com.example.medremind.security;

import com.example.medremind.domain.User;
import com.example.medremind.exception.ApiExceptionHandler.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 临时密码未修改前，只放行"改密所必需"的那几个接口。
 *
 * 为什么要在后端拦，而不只是前端跳页：
 * 管理员重置密码后，原密码已经作废，但**旧的登录令牌还没过期**。
 * 如果只有前端把用户导向改密页，任何人拿着旧令牌直接调接口，照样能读写全部数据——
 * "必须先改密"就成了一个只能拦住好人的规则。
 *
 * 放行清单尽量短，只包含改密绕不开的：
 * - GET /me         前端要先知道"我是谁、要不要改密"；
 * - POST /me/password 唯一能解开封禁的调用；
 * - POST /auth/logout 改不了也应该能退出（登出本身是 permitAll，这里列出只为显式）；
 * - 头像图片（GET）：<img> 不带令牌，与账号状态无关。
 *
 * 返回 403 而不是 401：令牌是有效的，只是当前状态下不允许做这件事。
 * 用 401 会让前端把它当成"登录过期"直接踢回登录页，用户永远走不到改密页。
 */
@Component
public class PasswordChangeRequiredFilter extends OncePerRequestFilter {

    private static final Set<String> ALLOWED_PATHS = Set.of(
        "/api/v1/me",
        "/api/v1/me/password",
        "/api/v1/auth/logout",
        "/api/v1/health"
    );

    private final ObjectMapper mapper;

    public PasswordChangeRequiredFilter(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        // 预检请求不带 Authorization，拦下它等于让跨域直接失败
        if (!HttpMethod.OPTIONS.matches(request.getMethod()) && mustChangePassword() && !isAllowed(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            mapper.writeValue(response.getOutputStream(), new ErrorResponse(
                "PASSWORD_CHANGE_REQUIRED",
                "当前密码是管理员重置的初始密码，请先修改密码",
                UUID.randomUUID().toString(),
                Map.of()));
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean mustChangePassword() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null
            && authentication.getPrincipal() instanceof User user
            && user.isMustChangePassword();
    }

    private boolean isAllowed(HttpServletRequest request) {
        String path = request.getRequestURI();
        return ALLOWED_PATHS.contains(path) || path.startsWith("/api/v1/avatars/");
    }
}
