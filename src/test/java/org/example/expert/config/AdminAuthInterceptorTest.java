package org.example.expert.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.example.expert.domain.auth.exception.AuthException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminAuthInterceptorTest {

    private AdminAuthInterceptor interceptor;
    private Logger interceptorLogger;
    private ListAppender<ILoggingEvent> listAppender;

    @BeforeEach
    void setUp() {
        interceptor = new AdminAuthInterceptor();
        interceptorLogger = (Logger) LoggerFactory.getLogger(AdminAuthInterceptor.class);
        listAppender = new ListAppender<>();
        listAppender.start();
        interceptorLogger.addAppender(listAppender);
    }

    @AfterEach
    void tearDown() {
        interceptorLogger.detachAppender(listAppender);
    }

    @Test
    void 어드민_권한이_있으면_요청을_통과시키고_요청_시각과_URL을_로깅한다() {
        // given
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/admin/comments/1");
        request.setAttribute("userRole", "ADMIN");
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when
        boolean allowed = interceptor.preHandle(request, response, new Object());

        // then
        assertTrue(allowed);
        assertThat(listAppender.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> {
                    assertThat(message).contains("요청 시각:");
                    assertThat(message).contains("/admin/comments/1");
                });
    }

    @Test
    void 일반_사용자_권한이면_AuthException이_발생한다() {
        // given
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/admin/users/2");
        request.setAttribute("userRole", "USER");
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when & then
        AuthException exception = assertThrows(AuthException.class,
                () -> interceptor.preHandle(request, response, new Object()));
        assertThat(exception.getMessage()).isEqualTo("관리자 권한이 없습니다.");
    }

    @Test
    void userRole_속성이_없으면_AuthException이_발생한다() {
        // given
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/admin/comments/1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when & then
        AuthException exception = assertThrows(AuthException.class,
                () -> interceptor.preHandle(request, response, new Object()));
        assertThat(exception.getMessage()).isEqualTo("관리자 권한이 없습니다.");
    }
}
