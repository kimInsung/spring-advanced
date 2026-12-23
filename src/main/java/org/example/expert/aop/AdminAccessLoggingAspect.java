package org.example.expert.aop;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.aop.support.AopUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.time.LocalDateTime;

@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class AdminAccessLoggingAspect {

    private final ObjectMapper objectMapper;

    @Pointcut("execution(* org.example.expert.domain.comment.controller.CommentAdminController.deleteComment(..))")
    private void deleteComment() {
    }

    @Pointcut("execution(* org.example.expert.domain.user.controller.UserAdminController.changeUserRole(..))")
    private void changeUserRole() {
    }

    @Around("deleteComment() || changeUserRole()")
    public Object logAdminApiAccess(ProceedingJoinPoint joinPoint) throws Throwable {
        HttpServletRequest request = getCurrentHttpRequest();
        Object userId = (request != null) ? request.getAttribute("userId") : null;
        String requestUrl = (request != null) ? request.getRequestURI() : "UNKNOWN";
        LocalDateTime requestTime = LocalDateTime.now();
        String requestBody = extractRequestBody(joinPoint);

        log.info(
                "[Admin API Request] userId={}, requestTime={}, requestUrl={}, requestBody={}",
                userId, requestTime, requestUrl, requestBody
        );

        Object result = joinPoint.proceed();

        Object responsePayload = (result instanceof ResponseEntity<?> responseEntity)
                ? responseEntity.getBody()
                : result;
        String responseBody = serializeToJson(responsePayload);

        log.info(
                "[Admin API Response] userId={}, requestTime={}, requestUrl={}, responseBody={}",
                userId, requestTime, requestUrl, responseBody
        );

        return result;
    }

    private HttpServletRequest getCurrentHttpRequest() {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return (attributes != null) ? attributes.getRequest() : null;
    }

    private String extractRequestBody(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        if (joinPoint.getTarget() != null) {
            method = AopUtils.getMostSpecificMethod(method, joinPoint.getTarget().getClass());
        }

        Annotation[][] parameterAnnotations = method.getParameterAnnotations();
        Object[] args = joinPoint.getArgs();

        for (int i = 0; i < parameterAnnotations.length && i < args.length; i++) {
            for (Annotation annotation : parameterAnnotations[i]) {
                if (annotation instanceof RequestBody) {
                    return serializeToJson(args[i]);
                }
            }
        }

        return "null";
    }

    private String serializeToJson(Object target) {
        if (target == null) {
            return "null";
        }
        try {
            return objectMapper.writeValueAsString(target);
        } catch (JsonProcessingException e) {
            log.warn("JSON 직렬화 실패: type={}", target.getClass().getSimpleName(), e);
            return "\"[JSON serialization failed]\"";
        }
    }
}
