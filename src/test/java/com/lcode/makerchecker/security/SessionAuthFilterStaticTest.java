package com.lcode.makerchecker.security;

import com.lcode.makerchecker.service.SessionContextService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class SessionAuthFilterStaticTest {
    private final SessionAuthFilter filter = new SessionAuthFilter(mock(SessionContextService.class), new SessionRegistry());

    @Test
    void publicPageAssetsAreAccessibleButApisRemainProtected() {
        for (String path : new String[] {"/", "/index.html", "/app.css", "/app.js", "/audit-timeline.mjs"}) {
            assertTrue(filter.shouldNotFilter(new MockHttpServletRequest("GET", path)), path);
        }
        assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/checker/queue")));
        assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/authorizations/1/chat")));
        assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/backoffice/audit/requests")));
        assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/backoffice/audit/requests/1")));
    }

    @Test
    void prometheusUsesTheStandardManagementPortProperty() {
        for (int port : new int[] {8084, 8094}) {
            new ApplicationContextRunner()
                    .withPropertyValues("management.server.port=" + port)
                    .withBean(SessionContextService.class, () -> mock(SessionContextService.class))
                    .withBean(SessionRegistry.class)
                    .withBean(SessionAuthFilter.class)
                    .run(context -> {
                        SessionAuthFilter configuredFilter = context.getBean(SessionAuthFilter.class);
                        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
                        request.setLocalPort(port);
                        assertTrue(configuredFilter.shouldNotFilter(request));
                        request.setLocalPort(8083);
                        assertFalse(configuredFilter.shouldNotFilter(request));
                        request.setLocalPort(port);
                        request.setRequestURI("/api/checker/queue");
                        assertFalse(configuredFilter.shouldNotFilter(request));
                    });
        }
    }

    @Test
    void prometheusRemainsProtectedWithoutASeparateManagementPort() {
        new ApplicationContextRunner()
                .withBean(SessionContextService.class, () -> mock(SessionContextService.class))
                .withBean(SessionRegistry.class)
                .withBean(SessionAuthFilter.class)
                .run(context -> {
                    SessionAuthFilter configuredFilter = context.getBean(SessionAuthFilter.class);
                    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
                    request.setLocalPort(8083);
                    assertFalse(configuredFilter.shouldNotFilter(request));
                });
    }
}
