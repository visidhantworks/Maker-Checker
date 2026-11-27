package com.lcode.makerchecker.service;

import jakarta.servlet.http.Cookie;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc
class SessionReplacementOracleTest extends WorkflowOracleTestSupport {
    private static final String STATUS = "/api/auth/session-status";
    @Autowired MockMvc mvc;
    private Scenario fixture;

    @BeforeEach void prepare() {
        fixture = transactions.execute(status -> scenario());
    }

    private Actor signIn(String user, String channel) {
        String token = tokens.generateToken();
        long session = sessions.createSession(user, fixture.entity(), channel, token, tokens.generateSalt()).longValue();
        return new Actor(user, session, token);
    }

    private ResultActions request(String path, long session, String token) throws Exception {
        return mvc.perform(get(path).header("X-Session-Id", session).cookie(new Cookie("MC_SESSION", token)));
    }

    private ResultActions check(Actor actor) throws Exception {
        return request(STATUS, actor.session(), actor.token());
    }

    private int replacementsOf(Actor session) {
        return count("""
                SELECT COUNT(*) FROM MC_SECURITY_AUDIT A JOIN USER_SESSION S ON S.SESSION_ID_HASH=A.SESSION_ID_HASH
                WHERE S.SESSION_ID=? AND A.EVENT_CODE='SESSION_REPLACED'
                """, session.session());
    }

    @Test void sameChannelReplacesTheOldSessionAndBothHttpPathsReportIt() throws Exception {
        Actor old = signIn(FIRST, "WEB");
        check(old).andExpect(status().isNoContent());
        Actor replacement = signIn(FIRST, "WEB");
        assertEquals(1, replacementsOf(old));
        assertEquals("ENDED", jdbc.queryForObject("SELECT SESSION_STATUS FROM USER_SESSION WHERE SESSION_ID=?", String.class, old.session()));
        assertNull(jdbc.queryForObject("SELECT SESSION_SALT FROM USER_SESSION WHERE SESSION_ID=?", String.class, old.session()));
        for (String path : new String[]{STATUS, "/api/checker/queue"}) {
            request(path, old.session(), old.token()).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));
        }
        check(replacement).andExpect(status().isNoContent());
    }

    @Test void sharedBrowserCookieStillShowsTheNoticeButDoesNotAuthenticateTheOldTab() throws Exception {
        Actor old = signIn(MAKER, "WEB");
        signIn(MAKER, "WEB");
        Actor latest = signIn(MAKER, "WEB");
        request(STATUS, old.session(), latest.token()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));
        check(latest).andExpect(status().isNoContent());
    }

    @Test void mobileAndWebAreIndependentAndMobileReplacementHasItsOwnNotice() throws Exception {
        Actor web = signIn(MAKER, "WEB");
        Actor mobile = signIn(MAKER, "MOBILE");
        Actor newMobile = signIn(MAKER, "MOBILE");
        check(web).andExpect(status().isNoContent());
        check(mobile).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_REPLACED"));
        check(newMobile).andExpect(status().isNoContent());
        assertEquals(0, replacementsOf(web));
    }

    @Test void unauthenticatedOrUnrelatedCredentialsDoNotRevealTheReason() throws Exception {
        Actor old = signIn(MAKER, "WEB");
        signIn(MAKER, "WEB");
        Actor otherUser = signIn(FIRST, "WEB");
        Actor otherChannel = signIn(MAKER, "MOBILE");
        for (String token : new String[]{tokens.generateToken(), otherUser.token(), otherChannel.token()}) {
            request(STATUS, old.session(), token).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        }
        mvc.perform(get(STATUS)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_REQUIRED"));
    }

    @Test void ordinaryLogoutIsNotReplacementEvenAfterSigningInAgain() throws Exception {
        Actor old = signIn(MAKER, "WEB");
        sessions.endSession(old.session(), old.token());
        signIn(MAKER, "WEB");
        check(old).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        assertEquals(0, replacementsOf(old));
    }

    @Test void expiredSessionIsNotMislabeledWhenTheNextLoginEndsIt() throws Exception {
        Actor old = signIn(MAKER, "WEB");
        jdbc.update("""
                UPDATE USER_SESSION SET CREATED_AT=LOCALTIMESTAMP-INTERVAL '12' MINUTE,
                    LAST_ACTIVITY_AT=LOCALTIMESTAMP-INTERVAL '11' MINUTE,
                    EXPIRES_AT=LOCALTIMESTAMP-INTERVAL '1' MINUTE,
                    ABSOLUTE_EXPIRES_AT=LOCALTIMESTAMP+INTERVAL '18' MINUTE WHERE SESSION_ID=?
                """, old.session());
        signIn(MAKER, "WEB");
        check(old).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_SESSION"));
        assertEquals(0, replacementsOf(old));
    }

    @Test void statusChecksAreNotCachedAndDoNotExtendIdleExpiry() throws Exception {
        Actor actor = signIn(MAKER, "WEB");
        var timestamps = "SELECT LAST_ACTIVITY_AT, EXPIRES_AT, ABSOLUTE_EXPIRES_AT FROM USER_SESSION WHERE SESSION_ID=?";
        var before = jdbc.queryForMap(timestamps, actor.session());
        check(actor).andExpect(status().isNoContent()).andExpect(header().string("Cache-Control", "no-store"));
        check(actor).andExpect(status().isNoContent());
        assertEquals(before, jdbc.queryForMap(timestamps, actor.session()));
    }

    @Test void replacementAuditRollsBackWithTheLogin() throws Exception {
        Actor old = signIn(MAKER, "WEB");
        transactions.executeWithoutResult(status -> {
            signIn(MAKER, "WEB");
            assertEquals(1, replacementsOf(old));
            status.setRollbackOnly();
        });
        assertEquals(0, replacementsOf(old));
        check(old).andExpect(status().isNoContent());
    }

    @Test void simultaneousLoginsLeaveExactlyOneActiveSessionPerChannel() throws Exception {
        Actor old = signIn(MAKER, "WEB");
        var workers = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var first = workers.submit(() -> { start.await(); return signIn(MAKER, "WEB"); });
            var second = workers.submit(() -> { start.await(); return signIn(MAKER, "WEB"); });
            start.countDown();
            Actor a = first.get(15, TimeUnit.SECONDS);
            Actor b = second.get(15, TimeUnit.SECONDS);
            assertEquals(1, replacementsOf(old));
            assertEquals(1, replacementsOf(a) + replacementsOf(b));
            assertEquals(1, count("SELECT COUNT(*) FROM USER_SESSION WHERE USER_ID=? AND CHANNEL='WEB' AND SESSION_STATUS='ACTIVE'", MAKER));
        } finally { workers.shutdownNow(); }
    }
}
