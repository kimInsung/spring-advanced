package org.example.expert.aop;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.example.expert.config.AdminAuthInterceptor;
import org.example.expert.config.FilterConfig;
import org.example.expert.config.PersistenceConfig;
import org.example.expert.domain.comment.controller.CommentAdminController;
import org.example.expert.domain.comment.service.CommentAdminService;
import org.example.expert.domain.user.controller.UserAdminController;
import org.example.expert.domain.user.dto.request.UserRoleChangeRequest;
import org.example.expert.domain.user.service.UserAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = {CommentAdminController.class, UserAdminController.class},
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {FilterConfig.class, PersistenceConfig.class}
        )
)
@Import({AopAutoConfiguration.class, AdminAccessLoggingAspect.class})
class AdminAccessLoggingAspectTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private CommentAdminService commentAdminService;

    @MockBean
    private UserAdminService userAdminService;

    private Logger aspectLogger;
    private Logger interceptorLogger;
    private ListAppender<ILoggingEvent> aspectLogAppender;
    private ListAppender<ILoggingEvent> interceptorLogAppender;

    @BeforeEach
    void setUp() {
        aspectLogger = (Logger) LoggerFactory.getLogger(AdminAccessLoggingAspect.class);
        aspectLogAppender = new ListAppender<>();
        aspectLogAppender.start();
        aspectLogger.addAppender(aspectLogAppender);

        interceptorLogger = (Logger) LoggerFactory.getLogger(AdminAuthInterceptor.class);
        interceptorLogAppender = new ListAppender<>();
        interceptorLogAppender.start();
        interceptorLogger.addAppender(interceptorLogAppender);
    }

    @AfterEach
    void tearDown() {
        aspectLogger.detachAppender(aspectLogAppender);
        interceptorLogger.detachAppender(interceptorLogAppender);
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void changeUserRole_호출_시_Interceptor와_AOP가_요청과_응답_정보를_로깅한다() throws Exception {
        // given
        String requestJson = objectMapper.writeValueAsString(new UserRoleChangeRequest("ADMIN"));

        // when
        mockMvc.perform(patch("/admin/users/{userId}", 2L)
                        .requestAttr("userId", 1L)
                        .requestAttr("userRole", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isOk());

        // then
        verify(userAdminService).changeUserRole(eq(2L), any(UserRoleChangeRequest.class));

        assertThat(interceptorLogAppender.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(msg -> {
                    assertThat(msg).contains("요청 시각:");
                    assertThat(msg).contains("/admin/users/2");
                });

        List<String> aspectLogs = aspectLogAppender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();

        assertThat(aspectLogs).hasSize(2);
        assertThat(aspectLogs.get(0))
                .contains("[Admin API Request]")
                .contains("userId=1")
                .contains("requestTime=")
                .contains("requestUrl=/admin/users/2")
                .contains("requestBody={\"role\":\"ADMIN\"}");
        assertThat(aspectLogs.get(1))
                .contains("[Admin API Response]")
                .contains("userId=1")
                .contains("requestTime=")
                .contains("requestUrl=/admin/users/2")
                .contains("responseBody=null");
    }

    @Test
    void deleteComment_호출_시_Interceptor와_AOP가_요청과_응답_정보를_로깅한다() throws Exception {
        // when
        mockMvc.perform(delete("/admin/comments/{commentId}", 10L)
                        .requestAttr("userId", 99L)
                        .requestAttr("userRole", "ADMIN"))
                .andExpect(status().isOk());

        // then
        verify(commentAdminService).deleteComment(10L);

        List<String> aspectLogs = aspectLogAppender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();

        assertThat(aspectLogs).hasSize(2);
        assertThat(aspectLogs.get(0))
                .contains("[Admin API Request]")
                .contains("userId=99")
                .contains("requestTime=")
                .contains("requestUrl=/admin/comments/10")
                .contains("requestBody=null");
        assertThat(aspectLogs.get(1))
                .contains("[Admin API Response]")
                .contains("userId=99")
                .contains("requestTime=")
                .contains("requestUrl=/admin/comments/10")
                .contains("responseBody=null");
    }

    @Test
    void 어드민_권한이_없으면_Interceptor에서_차단되어_401을_반환하고_AOP는_실행되지_않는다() throws Exception {
        // when
        mockMvc.perform(delete("/admin/comments/{commentId}", 10L)
                        .requestAttr("userId", 2L)
                        .requestAttr("userRole", "USER"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("관리자 권한이 없습니다."));

        // then
        verify(commentAdminService, never()).deleteComment(10L);
        assertThat(aspectLogAppender.list).isEmpty();
    }

    @Test
    void 응답_본문이_존재하는_경우_JSON으로_직렬화하여_로깅한다() throws Throwable {
        // given
        AdminAccessLoggingAspect aspect = new AdminAccessLoggingAspect(new ObjectMapper());
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/admin/users/2");
        request.setAttribute("userId", 7L);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method targetMethod = UserAdminController.class.getMethod(
                "changeUserRole", long.class, UserRoleChangeRequest.class);

        given(joinPoint.getSignature()).willReturn(signature);
        given(signature.getMethod()).willReturn(targetMethod);
        given(joinPoint.getTarget()).willReturn(null);
        given(joinPoint.getArgs()).willReturn(new Object[]{2L, new UserRoleChangeRequest("USER")});
        given(joinPoint.proceed()).willReturn(Map.of("result", "updated"));

        // when
        Object result = aspect.logAdminApiAccess(joinPoint);

        // then
        assertThat(result).isEqualTo(Map.of("result", "updated"));
        List<String> aspectLogs = aspectLogAppender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();

        assertThat(aspectLogs).hasSize(2);
        assertThat(aspectLogs.get(0)).contains("requestBody={\"role\":\"USER\"}");
        assertThat(aspectLogs.get(1)).contains("responseBody={\"result\":\"updated\"}");
    }
}
