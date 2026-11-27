package com.lcode.makerchecker.security;

import com.lcode.makerchecker.controller.CheckerQueueController;
import com.lcode.makerchecker.repository.CheckerQueueRepository;
import com.lcode.makerchecker.service.CheckerQueueService;
import com.lcode.makerchecker.service.SessionContextService;
import com.lcode.makerchecker.service.TrustedContextTransactionService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckerQueueSessionTest {
    private static final String PATH = "/api/checker/queue";
    private static final String TOKEN = "a".repeat(43);
    private static final Instant START = Instant.parse("2026-11-27T00:00:00Z");
    private final SessionContextService filterContext = mock(SessionContextService.class);
    private final Clock clock = mock(Clock.class);
    private final SessionRegistry registry = new SessionRegistry(clock);
    private final SessionAuthFilter filter = new SessionAuthFilter(filterContext, registry);
    private final TrustedContextTransactionService queueContext = mock(TrustedContextTransactionService.class);
    private final CheckerQueueRepository repository = mock(CheckerQueueRepository.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new CheckerQueueController(new CheckerQueueService(repository, queueContext)))
            .addFilters(filter)
            .build();

    @BeforeEach void knownSession() {
        when(clock.instant()).thenReturn(START);
        registry.registerAfterCommit(42, "fixture", "WEB", TOKEN, START, START.plusSeconds(120), START.plusSeconds(1800), null);
    }

    @Test
    void missingAndMalformedCredentialsNeverReachOracle() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REQUIRED"));
        mvc.perform(get(PATH).header("X-Session-Id", "bad").cookie(new Cookie("MC_SESSION", TOKEN)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        mvc.perform(get(PATH).header("X-Session-Id", 42).cookie(new Cookie("MC_SESSION", "bad-token")))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        verifyNoInteractions(filterContext, queueContext, repository);
    }

    @Test void validLookingUnknownRevokedAndExpiredSessionsNeverReachOracle() throws Exception {
        registry.registerAfterCommit(43, "other", "MOBILE", TOKEN, START, START.plusSeconds(180),
                START.plusSeconds(1600), null);
        registry.endUserAfterCommit("other");
        when(clock.instant()).thenReturn(START.plusSeconds(120));
        for (long id : new long[]{42, 43, 44}) {
            mvc.perform(get(PATH).header("X-Session-Id", id).cookie(new Cookie("MC_SESSION", TOKEN)))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        }
        verifyNoInteractions(filterContext, queueContext, repository);
    }

    @Test
    void queueValidatesExactlyOnceAndClearsAfterReading() throws Exception {
        when(repository.hasCheckerRole()).thenReturn(true);
        when(repository.findPendingQueue()).thenReturn(List.of(Map.of("QUEUE_ID", 1)));

        mvc.perform(get(PATH).header("X-Session-Id", 42).cookie(new Cookie("MC_SESSION", TOKEN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].QUEUE_ID").value(1));

        verifyNoInteractions(filterContext);
        var order = inOrder(queueContext, repository);
        order.verify(queueContext).establish(42L, TOKEN);
        order.verify(repository).hasCheckerRole();
        order.verify(repository).findPendingQueue();
        order.verify(queueContext).clear();
        order.verifyNoMoreInteractions();
    }

    @Test
    void expiredSessionReturns401WithoutAQueueLookup() throws Exception {
        doThrow(new UncategorizedSQLException("session check", null,
                new SQLException("expired", "72000", 20082, new RuntimeException("driver details"))))
                .when(queueContext).establish(42L, TOKEN);

        mvc.perform(get(PATH).header("X-Session-Id", 42).cookie(new Cookie("MC_SESSION", TOKEN)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        mvc.perform(get(PATH).header("X-Session-Id", 42).cookie(new Cookie("MC_SESSION", TOKEN)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));

        verifyNoInteractions(filterContext, repository);
        var order = inOrder(queueContext);
        order.verify(queueContext).establish(42L, TOKEN);
        order.verify(queueContext).clear();
        order.verifyNoMoreInteractions();
    }

    @Test
    void nonCheckerReturns403AndClearsContext() throws Exception {
        mvc.perform(get(PATH).header("X-Session-Id", 42).cookie(new Cookie("MC_SESSION", TOKEN)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CHECKER_ROLE_REQUIRED"));

        verifyNoInteractions(filterContext);
        var order = inOrder(queueContext, repository);
        order.verify(queueContext).establish(42L, TOKEN);
        order.verify(repository).hasCheckerRole();
        order.verify(queueContext).clear();
        order.verifyNoMoreInteractions();
    }

    @Test
    void otherRoutesAndMethodsStillValidateInTheFilter() throws Exception {
        for (var request : List.of(new MockHttpServletRequest("POST", PATH),
                new MockHttpServletRequest("GET", "/api/auth/me"))) {
            request.addHeader("X-Session-Id", "42");
            request.setCookies(new Cookie("MC_SESSION", TOKEN));
            filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        }

        org.mockito.Mockito.verify(filterContext, org.mockito.Mockito.times(2)).validateSession(42L, TOKEN);
        verifyNoInteractions(queueContext, repository);
    }
}
