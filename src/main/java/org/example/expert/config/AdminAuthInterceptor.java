package org.example.expert.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.example.expert.domain.auth.exception.AuthException;
import org.example.expert.domain.user.enums.UserRole;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDateTime;

@Slf4j
public class AdminAuthInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Object userRole = request.getAttribute("userRole");

        if (userRole == null || !UserRole.ADMIN.name().equals(userRole.toString())) {
            log.warn("어드민 권한 부족: userRole={}, URI={}", userRole, request.getRequestURI());
            throw new AuthException("관리자 권한이 없습니다.");
        }

        log.info("어드민 API 인증 성공 - 요청 시각: {}, 요청 URL: {}", LocalDateTime.now(), request.getRequestURI());
        return true;
    }
}
