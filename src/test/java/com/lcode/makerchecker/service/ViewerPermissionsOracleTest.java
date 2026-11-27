package com.lcode.makerchecker.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import jakarta.servlet.http.Cookie;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
@AutoConfigureMockMvc
class ViewerPermissionsOracleTest extends WorkflowOracleTestSupport {
    @Autowired MockMvc mvc;
    Scenario fixture;
    Actor viewer;
    long auth;

    @BeforeEach void viewerFixture() {
        transactions.executeWithoutResult(status -> {
            fixture = scenario();
            onlyRole(fixture.account(), THIRD, "V");
            viewer = actor(THIRD, fixture.entity());
            auth = submit(fixture);
        });
    }

    @Test void viewerCanReadPendingAndClosedHistoryWithoutActionCapabilities() {
        var capabilities = workspace.capabilities(viewer.session(), viewer.token());
        assertEquals(false, capabilities.get("canMake"));
        assertEquals(false, capabilities.get("canCheck"));
        assertTrue(((List<?>) capabilities.get("backofficeRoles")).isEmpty());
        assertEquals(1, workspace.requests(viewer.session(), viewer.token(), "P", 0).size());
        assertEquals(auth, ((Number) ((Map<?,?>)workspace.detail(viewer.session(), viewer.token(), auth).get("request")).get("AUTH_ID")).longValue());
        reject(actor(FIRST, fixture.entity()), auth);
        assertEquals(1, workspace.requests(viewer.session(), viewer.token(), "R", 0).size());
        assertFalse(((List<?>)workspace.detail(viewer.session(), viewer.token(), auth).get("history")).isEmpty());
    }

    @Test void viewerCannotUseTheCheckerQueue() {
        assertFalse(queue.hasCheckerRole(viewer.session(), viewer.token()));
        assertThrows(SecurityException.class, () -> queue.getPendingQueue(viewer.session(), viewer.token()));
    }

    @ParameterizedTest @ValueSource(strings = {"submit", "approve", "return", "reject", "withdraw", "resubmit"})
    void viewerCannotChangeWorkflowStateThroughDatabaseOrServiceCalls(String action) {
        if (List.of("withdraw", "resubmit").contains(action)) returnToMaker(actor(FIRST, fixture.entity()), auth);
        var before = snapshot(auth);
        switch (action) {
            case "submit" -> assertSqlDenied(() -> directSubmit(fixture, viewer, "VIEWER-" + UUID.randomUUID()), 20203);
            case "approve" -> assertSqlDenied(() -> approve(viewer, auth), 20110);
            case "return" -> assertSqlDenied(() -> returnToMaker(viewer, auth), 20110, 20123);
            case "reject" -> assertSqlDenied(() -> reject(viewer, auth), 20110, 20121);
            case "withdraw" -> assertSqlDenied(() -> withdrawal.withdraw(viewer.session(), viewer.token(), auth, UUID.randomUUID().toString()), 20143);
            case "resubmit" -> assertSqlDenied(() -> as(viewer, () -> resubmits.resubmitRequest(viewer.session(), auth, null, new BigDecimal("100.00"), UUID.randomUUID().toString())), 20125);
            default -> fail("Unknown action");
        }
        assertEquals(before, snapshot(auth));
    }

    @Test void viewerHistoryDoesNotExposeAPrivateConversation() {
        returnToMaker(actor(FIRST, fixture.entity()), auth);
        Actor maker = actor(MAKER, fixture.entity());
        chat.postMessage(auth, maker.session(), maker.token(), "Private correction discussion", "127.0.0.1", "VIEWER_TEST");
        assertThrows(SecurityException.class, () -> chat.getMessages(auth, viewer.session(), viewer.token()));
        assertThrows(SecurityException.class, () -> chat.postMessage(auth, viewer.session(), viewer.token(), "Not permitted to write", "127.0.0.1", "VIEWER_TEST"));
        assertTrue(((List<?>)workspace.detail(viewer.session(), viewer.token(), auth).get("conversation")).isEmpty());
        assertFalse(((List<?>)workspace.detail(maker.session(), maker.token(), auth).get("conversation")).isEmpty());
    }

    @Test void aReturningCheckerDowngradedToViewerCannotKeepPostingChat() {
        onlyRole(fixture.account(), THIRD, "C");
        long returned = submit(fixture);
        returnToMaker(viewer, returned);
        onlyRole(fixture.account(), THIRD, "V");
        var before = snapshot(returned);
        assertThrows(SecurityException.class, () -> chat.postMessage(returned, viewer.session(), viewer.token(), "Old checker permission must not survive", "127.0.0.1", "VIEWER_TEST"));
        assertEquals(before, snapshot(returned));
    }

    @Test void revokedViewerAccountLinkRemovesHistoryAccessImmediately() {
        jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID=?", fixture.account(), THIRD);
        assertTrue(workspace.requests(viewer.session(), viewer.token(), "", 0).isEmpty());
        assertThrows(SecurityException.class, () -> workspace.detail(viewer.session(), viewer.token(), auth));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void authenticatedHttpViewerIsReadOnlyAndDoesNotReceivePrivateChat() throws Exception {
        transactions.executeWithoutResult(status -> returnToMaker(actor(FIRST, fixture.entity()), auth));
        var before = snapshot(auth);
        Cookie cookie = new Cookie("MC_SESSION", viewer.token());
        String session = Long.toString(viewer.session());
        mvc.perform(get("/api/workspace").cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.canMake").value(false)).andExpect(jsonPath("$.canCheck").value(false));
        mvc.perform(get("/api/workspace/requests/{auth}", auth).cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.conversation").isEmpty());
        mvc.perform(get("/api/checker/queue").cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/authorizations/{auth}/chat", auth).cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.correlationId").exists());
        mvc.perform(post("/api/authorizations/{auth}/chat", auth).cookie(cookie).header("X-Session-Id", session)
                .contentType("application/json").content("{\"messageText\":\"A viewer must not post\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        assertEquals(before, snapshot(auth));
    }

    @ParameterizedTest @ValueSource(strings = {"withdraw", "resubmit"})
    void makerDowngradedToViewerCannotChangeTheirOwnReturnedRequest(String action) {
        returnToMaker(actor(FIRST, fixture.entity()), auth);
        Actor maker = actor(MAKER, fixture.entity());
        onlyRole(fixture.account(), MAKER, "V");
        var before = snapshot(auth);
        if ("withdraw".equals(action)) {
            assertSqlDenied(() -> withdrawal.withdraw(maker.session(), maker.token(), auth, UUID.randomUUID().toString()), 20110);
        } else {
            assertSqlDenied(() -> as(maker, () -> resubmits.resubmitRequest(maker.session(), auth, null, new BigDecimal("100.00"), UUID.randomUUID().toString())), 20110);
        }
        assertEquals(before, snapshot(auth));
    }

    @Test void unlinkingAParticipantAccountAlsoRemovesDedicatedChatAccess() {
        returnToMaker(actor(FIRST, fixture.entity()), auth);
        Actor maker = actor(MAKER, fixture.entity());
        jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID=?", fixture.account(), MAKER);
        assertThrows(SecurityException.class, () -> chat.getMessages(auth, maker.session(), maker.token()));
        assertThrows(SecurityException.class, () -> chat.postMessage(auth, maker.session(), maker.token(), "An unlinked participant cannot write", "127.0.0.1", "VIEWER_TEST"));
    }
}
