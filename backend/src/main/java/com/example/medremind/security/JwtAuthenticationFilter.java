package com.example.medremind.security;

import com.example.medremind.repository.UserRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    public record SessionDetails(boolean recentPhoneVerification) { }

    private final JwtService jwtService; private final UserRepository users;
    public JwtAuthenticationFilter(JwtService jwtService, UserRepository users) { this.jwtService = jwtService; this.users = users; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) try {
            Claims claims = jwtService.parse(header.substring(7));
            users.findById(claims.getSubject()).filter(u -> "ACTIVE".equals(u.getStatus()) && u.getClosedAt() == null)
                .filter(u -> claims.get("sessionVersion") instanceof Number version
                    && version.longValue() == u.getSessionVersion()).ifPresent(user -> {
                var authorities = user.getRoles().stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role.getCode())).toList();
                var authentication = new UsernamePasswordAuthenticationToken(user, null, authorities);
                authentication.setDetails(new SessionDetails(JwtService.hasRecentPhoneVerification(claims)));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            });
        } catch (Exception ignored) { SecurityContextHolder.clearContext(); }
        chain.doFilter(request, response);
    }
}
