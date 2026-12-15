package vn.anpay.backend.common.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import vn.anpay.backend.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthenticationFilterTest {
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void pollingChecksTheCurrentSessionWithoutExtendingIt() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID currentSession = UUID.randomUUID();
        UUID oldSession = UUID.randomUUID();
        JwtService jwt = new JwtService("test-signing-key", 15);
        var users = mock(UserRepository.class);
        when(users.isSessionActive(userId, currentSession)).thenReturn(true);
        var filter = new AuthenticationFilter(jwt, users);

        var expiredSession = new MockHttpServletRequest("GET", "/api/v1/me");
        expiredSession.addHeader("Authorization", "Bearer " + jwt.issueAccess(userId, oldSession));
        filter.doFilter(expiredSession, new MockHttpServletResponse(),
                (request, response) -> assertNull(SecurityContextHolder.getContext().getAuthentication()));

        var activeSession = new MockHttpServletRequest("GET", "/api/v1/me");
        activeSession.addHeader("Authorization", "Bearer " + jwt.issueAccess(userId, currentSession));
        filter.doFilter(activeSession, new MockHttpServletResponse(),
                (request, response) -> assertNotNull(SecurityContextHolder.getContext().getAuthentication()));
        verify(users, never()).extendSessionDeadline(any(), any(), anyInt());
    }

    @Test
    void apiActivityCannotAuthenticateAfterTheIdleDeadline() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        JwtService jwt = new JwtService("test-signing-key", 15);
        var users = mock(UserRepository.class);
        when(users.extendSessionDeadline(userId, sessionId, 5)).thenReturn(0, 1);
        var filter = new AuthenticationFilter(jwt, users);

        var expired = new MockHttpServletRequest("GET", "/api/v1/wallets/me");
        expired.addHeader("Authorization", "Bearer " + jwt.issueAccess(userId, sessionId));
        filter.doFilter(expired, new MockHttpServletResponse(),
                (request, response) -> assertNull(SecurityContextHolder.getContext().getAuthentication()));

        var active = new MockHttpServletRequest("GET", "/api/v1/wallets/me");
        active.addHeader("Authorization", "Bearer " + jwt.issueAccess(userId, sessionId));
        filter.doFilter(active, new MockHttpServletResponse(),
                (request, response) -> assertNotNull(SecurityContextHolder.getContext().getAuthentication()));
    }
}
