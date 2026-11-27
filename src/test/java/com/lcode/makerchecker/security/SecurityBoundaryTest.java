package com.lcode.makerchecker.security;

import com.lcode.makerchecker.repository.SessionSecurityRepository;
import com.lcode.makerchecker.service.SessionContextService;
import com.lcode.makerchecker.service.SessionActivityService;
import jakarta.servlet.http.Cookie;
import java.sql.SQLException;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SecurityBoundaryTest {
    @Test void missingAndMalformedSessionsNeverReachSessionValidation() throws Exception {
        var sessions = mock(SessionContextService.class);
        var filter = new SessionAuthFilter(sessions, new SessionRegistry());
        for (String path : new String[]{"/api/workspace", "/api/checker/queue"}) {
            for (String token : new String[]{"", "malformed"}) {
                var request = new MockHttpServletRequest("GET", path);
                request.addHeader("X-Session-Id", "1");
                if (!token.isEmpty()) request.setCookies(new Cookie("MC_SESSION", token));
                var response = new MockHttpServletResponse();
                filter.doFilter(request, response, (a, b) -> fail("Unauthenticated request reached the handler"));
                assertEquals(401, response.getStatus());
            }
        }
        verifyNoInteractions(sessions);
    }

    @Test void replacedSessionIsRejectedBeforeTheHandlerRuns() throws Exception {
        var sessions = mock(SessionContextService.class);
        String token = "a".repeat(43);
        var registry = new SessionRegistry();
        Instant now = Instant.now();
        registry.registerAfterCommit(1, "fixture", "WEB", token, now, now.plusSeconds(60), now.plusSeconds(120), null);
        registry.registerAfterCommit(2, "fixture", "WEB", "b".repeat(43), now, now.plusSeconds(60), now.plusSeconds(120), 1L);
        var request = new MockHttpServletRequest("GET", "/api/workspace");
        request.addHeader("X-Session-Id", "1");
        request.setCookies(new Cookie("MC_SESSION", token));
        var response = new MockHttpServletResponse();
        new SessionAuthFilter(sessions, registry).doFilter(request, response,
                (a, b) -> fail("Revoked session reached the handler"));
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("SESSION_REPLACED"));
        verifyNoInteractions(sessions);
    }

    @Test void productionGuardRejectsSchemaOwnerAndDevelopmentBypasses() {
        var environment = new MockEnvironment().withProperty("spring.datasource.username", "MAKER_CHECKER");
        assertThrows(IllegalStateException.class, () -> new ProductionSecurityGuard(environment));
        environment.setProperty("spring.datasource.username", "MC_APP");
        assertDoesNotThrow(() -> new ProductionSecurityGuard(environment));
        environment.setProperty("makerchecker.otp.dev-delivery-enabled", "true");
        assertThrows(IllegalStateException.class, () -> new ProductionSecurityGuard(environment));
    }
    @Test void secureCookiesCannotBeDisabledOutsideExplicitDevProfile() {
        assertTrue(new SessionCookiePolicy(new MockEnvironment(), true).secure());
        assertTrue(new SessionCookiePolicy(new MockEnvironment().withProperty("spring.profiles.active", "prod"), false).secure());
        MockEnvironment dev = new MockEnvironment(); dev.setActiveProfiles("dev");
        assertFalse(new SessionCookiePolicy(dev, true).secure());
        assertTrue(new SessionCookiePolicy(dev, false).secure());
        dev.setActiveProfiles("dev", "prod");
        assertTrue(new SessionCookiePolicy(dev, true).secure());
    }

    @Test void insecureProductionTransportIsRejectedEvenWithForwardedHeader() throws Exception {
        var filter = new ApiTransportSecurityFilter(new MockEnvironment(), true);
        var request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.addHeader("X-Forwarded-Proto", "https");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (a,b) -> fail("Insecure request reached application"));
        assertEquals(426, response.getStatus());
        assertTrue(response.getContentAsString().contains("correlationId"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test void developmentHttpIsRestrictedToLoopback() throws Exception {
        MockEnvironment dev = new MockEnvironment(); dev.setActiveProfiles("dev");
        var filter = new ApiTransportSecurityFilter(dev, true);
        for (String address : new String[]{"127.0.0.1", "192.0.2.10"}) {
            var request = new MockHttpServletRequest("POST", "/api/auth/login");
            request.setRemoteAddr(address);
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (a,b) -> b.getWriter().write("allowed"));
            assertEquals(address.equals("127.0.0.1") ? 200 : 426, response.getStatus());
        }
    }

    @Test void browserHeadersForbidInlineScriptsAndFraming() throws Exception {
        var request = new MockHttpServletRequest("GET", "/"); request.setSecure(true);
        var response = new MockHttpServletResponse();
        new BrowserSecurityHeadersFilter().doFilter(request, response, (a,b) -> { });
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
        assertTrue(response.getHeader("Content-Security-Policy").contains("frame-ancestors 'none'"));
        assertFalse(response.getHeader("Content-Security-Policy").contains("unsafe-inline"));
        assertNotNull(response.getHeader("Strict-Transport-Security"));
    }

    @Test void databaseFailuresAreSafeAndNotMisreportedAsLogout() {
        var failure = new DataAccessResourceFailureException("secret database details");
        var error = ApiErrors.classify(failure);
        assertEquals(503, error.status());
        var body = ApiErrors.body(error);
        assertFalse(body.toString().contains("secret"));
        assertNotNull(body.get("correlationId"));
        assertEquals(401, ApiErrors.classify(new DataAccessResourceFailureException("details",
                new SQLException("details", "72000", 20081))).status());
    }

    @Test void oraclePermissionDenialsAreForbiddenWithoutLeakingDatabaseDetails() {
        var failure = new org.springframework.jdbc.UncategorizedSQLException("private request details", "private SQL",
                new SQLException("private account and entity details", "72000", 20110));
        var error = ApiErrors.classify(failure);
        assertEquals(403, error.status());
        assertEquals("ACCESS_DENIED", error.code());
        var body = ApiErrors.body(error);
        assertFalse(body.toString().contains("private"));
        assertNotNull(body.get("correlationId"));
    }

    @Test void trustedContextIsClearedOnSuccessAndFailure() {
        var repository = mock(SessionSecurityRepository.class);
        var service = new SessionContextService(repository);
        service.validateSession(1L, "token");
        var order = inOrder(repository);
        order.verify(repository).establishContext(1L, "token");
        order.verify(repository).clearContext();
        reset(repository);
        doThrow(new IllegalStateException()).when(repository).establishContext(1L, "token");
        assertThrows(IllegalStateException.class, () -> service.validateSession(1L, "token"));
        verify(repository).clearContext();
    }

    @Test void pollingNeverExtendsIdleTimeoutButPostDoes() {
        var service = mock(SessionActivityService.class);
        var interceptor = new SessionActivityInterceptor(service);
        var request = new MockHttpServletRequest("GET", "/api/checker/queue");
        request.setAttribute("MC_SESSION_ID", 1L); request.setAttribute("MC_SESSION_TOKEN", "token");
        interceptor.preHandle(request, new MockHttpServletResponse(), new Object());
        verifyNoInteractions(service);
        request.setMethod("POST");
        interceptor.preHandle(request, new MockHttpServletResponse(), new Object());
        verify(service).recordUserAction(1L, "token");
    }
}
