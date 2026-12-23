package org.example.expert.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.example.expert.domain.user.enums.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class JwtFilterTest {

    @Mock
    private FilterChain filterChain;

    private JwtUtil jwtUtil;
    private JwtFilter jwtFilter;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        String encodedSecret = Base64.getEncoder()
                .encodeToString("test-secret-key-for-jwt-filter-unit-test-32bytes".getBytes(StandardCharsets.UTF_8));
        ReflectionTestUtils.setField(jwtUtil, "secretKey", encodedSecret);
        jwtUtil.init();

        jwtFilter = new JwtFilter(jwtUtil, new ObjectMapper());
    }

    @Test
    void 어드민_경로라도_유효한_JWT면_권한_검증은_Interceptor에_위임하고_필터를_통과시킨다() throws Exception {
        // given
        String token = jwtUtil.createToken(1L, "user@example.com", UserRole.USER);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/admin/users/2");
        request.addHeader("Authorization", token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when
        jwtFilter.doFilter(request, response, filterChain);

        // then
        assertThat(request.getAttribute("userId")).isEqualTo(1L);
        assertThat(request.getAttribute("email")).isEqualTo("user@example.com");
        assertThat(request.getAttribute("userRole")).isEqualTo("USER");
        verify(filterChain).doFilter(request, response);
    }
}
