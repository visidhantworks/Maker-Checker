package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.CbsClient;
import com.lcode.makerchecker.controller.BackofficeRuleController.Definition;
import com.lcode.makerchecker.controller.BackofficeRuleController.Slab;
import com.lcode.makerchecker.controller.BackofficeRuleController.Stage;
import com.lcode.makerchecker.repository.PostingAttemptRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import jakarta.servlet.http.Cookie;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc
class CrossEntityWorkflowOracleTest extends WorkflowOracleTestSupport {
    @Autowired MockMvc mvc;
    @Autowired DemoDeviceService devices;
    @Autowired BackofficeRuleService rules;
    @Autowired PostingConsoleService postingConsole;
    @Autowired PostingService posting;
    @Autowired PostingAttemptRepository attempts;
    @MockitoBean CbsClient cbs;
    Scenario own, foreign;
    Actor maker, foreignMaker, checker, foreignChecker;
    long ownAuth, foreignAuth;

    @BeforeEach void tenants() {
        // These committed fixtures are removed with the disposable PDB, not by deleting audit.
        transactions.executeWithoutResult(status -> {
            own = scenario(); foreign = scenario();
            maker = actor(MAKER, own.entity()); foreignMaker = actor(MAKER, foreign.entity(), "MOBILE");
            checker = actor(FIRST, own.entity()); foreignChecker = actor(FIRST, foreign.entity(), "MOBILE");
            ownAuth = submit(own);
            foreignAuth = submit(foreign, foreignMaker, new BigDecimal("100.00"));
        });
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void entityScopeIsEnforcedAndDuplicateCustomerCodesAreRejected(boolean sharedCustomer) {
        if (sharedCustomer) assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> jdbc.update("UPDATE CORPORATE_ENTITY SET CUSTOMER_CODE=(SELECT CUSTOMER_CODE FROM CORPORATE_ENTITY WHERE ENTITY_ID=?) WHERE ENTITY_ID=?", own.entity(), foreign.entity()));
        var rows = workspace.requests(maker.session(), maker.token(), "", 0);
        assertEquals(List.of(ownAuth), rows.stream().map(row -> ((Number)row.get("AUTH_ID")).longValue()).toList());
        assertThrows(SecurityException.class, () -> workspace.detail(maker.session(), maker.token(), foreignAuth));
        assertNotNull(workspace.detail(foreignMaker.session(), foreignMaker.token(), foreignAuth));
        assertNotNull(workspace.detail(maker.session(), maker.token(), ownAuth));
    }

    @Test void queueAndApprovalRemainBoundToTheSessionEntityNotJustTheUser() {
        assertEquals(List.of(ownAuth), queue.getPendingQueue(checker.session(), checker.token()).stream().map(row -> ((Number)row.get("AUTH_ID")).longValue()).toList());
        var before = snapshot(foreignAuth);
        assertSqlDenied(() -> transactions.executeWithoutResult(status -> approve(checker, foreignAuth)), 20110);
        assertEquals(before, snapshot(foreignAuth));
        assertEquals(List.of(foreignAuth), queue.getPendingQueue(foreignChecker.session(), foreignChecker.token()).stream().map(row -> ((Number)row.get("AUTH_ID")).longValue()).toList());
    }

    @ParameterizedTest @ValueSource(strings = {"return", "reject", "withdraw", "resubmit"})
    void keyTamperingCannotChangeAForeignRequest(String action) {
        if (List.of("withdraw", "resubmit").contains(action)) transactions.executeWithoutResult(status -> returnToMaker(foreignChecker, foreignAuth));
        var before = snapshot(foreignAuth);
        switch (action) {
            case "return" -> assertSqlDenied(() -> transactions.executeWithoutResult(status -> returnToMaker(checker, foreignAuth)), 20110);
            case "reject" -> assertSqlDenied(() -> transactions.executeWithoutResult(status -> reject(checker, foreignAuth)), 20110);
            case "withdraw" -> assertSqlDenied(() -> withdrawal.withdraw(maker.session(), maker.token(), foreignAuth, UUID.randomUUID().toString()), 20145);
            case "resubmit" -> assertSqlDenied(() -> transactions.executeWithoutResult(status -> as(maker, () -> resubmits.resubmitRequest(maker.session(), foreignAuth, null, new BigDecimal("100.00"), UUID.randomUUID().toString()))), 20127);
            default -> fail("Unknown action");
        }
        assertEquals(before, snapshot(foreignAuth));
        assertNotNull(workspace.detail(maker.session(), maker.token(), ownAuth));
    }

    @Test void foreignAccountSubmissionFailsEvenWhenTheMakerIsLinkedInBothEntities() {
        int before = count("SELECT COUNT(*) FROM CORPAUTH");
        assertThrows(IllegalArgumentException.class, () -> transactions.execute(status -> submit(foreign, maker, new BigDecimal("100.00"))));
        assertSqlDenied(() -> transactions.execute(status -> directSubmit(foreign, maker, "FOREIGN-" + UUID.randomUUID())), 20201);
        assertEquals(before, count("SELECT COUNT(*) FROM CORPAUTH"));
    }

    @Test void foreignChatReadAndWriteDoNotLeakTheSameMakersOtherEntity() {
        transactions.executeWithoutResult(status -> returnToMaker(foreignChecker, foreignAuth));
        chat.postMessage(foreignAuth, foreignMaker.session(), foreignMaker.token(), "Foreign entity correction details", "127.0.0.1", "ENTITY_TEST");
        var before = snapshot(foreignAuth);
        assertThrows(SecurityException.class, () -> chat.getMessages(foreignAuth, maker.session(), maker.token()));
        assertThrows(SecurityException.class, () -> chat.postMessage(foreignAuth, maker.session(), maker.token(), "Not permitted across entities", "127.0.0.1", "ENTITY_TEST"));
        assertEquals(before, snapshot(foreignAuth));
    }

    @Test void notificationListAndUnreadCountAreEntityScopedForTheSameUser() {
        notice(ownAuth); notice(foreignAuth);
        var rows = notifications.getNotifications(maker.session(), maker.token());
        assertEquals(1, rows.size());
        assertEquals(ownAuth, ((Number)rows.getFirst().get("AUTH_ID")).longValue());
        assertEquals(1, notifications.getUnreadCount(maker.session(), maker.token()));
    }

    @Test void foreignNotificationCannotBeMarkedReadByChangingItsKey() {
        long ownNotice = notice(ownAuth), foreignNotice = notice(foreignAuth);
        assertThrows(IllegalArgumentException.class, () -> notifications.markAsRead(maker.session(), maker.token(), foreignNotice));
        assertNull(jdbc.queryForObject("SELECT READ_AT FROM NOTIFICATION WHERE NOTIFICATION_ID=?", java.sql.Timestamp.class, foreignNotice));
        notifications.markAsRead(maker.session(), maker.token(), ownNotice);
        assertEquals(0, notifications.getUnreadCount(maker.session(), maker.token()));
    }

    @Test void accountUnlinkingRemovesExistingNotificationAccess() {
        long notification = notice(ownAuth);
        jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID=?", own.account(), MAKER);
        assertTrue(notifications.getNotifications(maker.session(), maker.token()).isEmpty());
        assertEquals(0, notifications.getUnreadCount(maker.session(), maker.token()));
        assertThrows(IllegalArgumentException.class, () -> notifications.markAsRead(maker.session(), maker.token(), notification));
    }

    @Test void httpSessionCannotReadOrMarkAnotherEntitysData() throws Exception {
        notice(ownAuth);
        long foreignNotice = notice(foreignAuth);
        Cookie cookie = new Cookie("MC_SESSION", maker.token());
        String session = Long.toString(maker.session());
        mvc.perform(get("/api/workspace/requests/{auth}", foreignAuth).cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/checker/notifications").cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].AUTH_ID").value(ownAuth));
        mvc.perform(patch("/api/checker/notifications/{id}/read", foreignNotice).cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.correlationId").exists());
        assertNull(jdbc.queryForObject("SELECT READ_AT FROM NOTIFICATION WHERE NOTIFICATION_ID=?", java.sql.Timestamp.class, foreignNotice));
        mvc.perform(get("/api/workspace/requests/{auth}", ownAuth).cookie(cookie).header("X-Session-Id", session))
                .andExpect(status().isOk());
    }

    @Test void deviceRegistrationAndReceiptReadsAreEntityScoped() {
        String id = UUID.randomUUID().toString();
        devices.register(foreignMaker.session(), foreignMaker.token(), id, true);
        long notification = notice(foreignAuth);
        jdbc.update("INSERT INTO MC_DEMO_PUSH_RECEIPT (NOTIFICATION_ID,DEVICE_ID) VALUES (?,?)", notification, id);
        assertTrue(devices.list(maker.session(), maker.token()).isEmpty());
        assertTrue(devices.receipts(maker.session(), maker.token()).isEmpty());
        assertEquals(1, devices.receipts(foreignMaker.session(), foreignMaker.token()).size());
        devices.register(maker.session(), maker.token(), id, false);
        assertEquals("Y", devices.list(foreignMaker.session(), foreignMaker.token()).getFirst().get("ACTIVE_FLAG"));
        jdbc.update("DELETE FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", notification);
    }

    @Test void backofficeRuleAndDraftKeysCannotCrossTheEntityBoundary() {
        office(MAKER, own.entity(), "MAKER"); office(MAKER, foreign.entity(), "MAKER");
        office(FIRST, own.entity(), "CHECKER");
        long draft = rules.propose(foreignMaker.session(), foreignMaker.token(), new Definition(foreign.rule(), foreign.service(), "Foreign proposal", "O", 1, "N", List.of(new Stage("C", 1)), List.of(new Slab(foreign.account(), BigDecimal.ZERO, null))));
        assertThrows(SecurityException.class, () -> rules.rule(maker.session(), maker.token(), foreign.rule()));
        assertThrows(SecurityException.class, () -> rules.draft(maker.session(), maker.token(), draft));
        assertTrue(rules.drafts(maker.session(), maker.token()).isEmpty());
        assertThrows(org.springframework.dao.DataAccessException.class, () -> rules.decide(checker.session(), checker.token(), draft, true));
        assertEquals("PENDING", jdbc.queryForObject("SELECT STATUS FROM MC_RULE_DRAFT WHERE DRAFT_ID=?", String.class, draft));
    }

    @ParameterizedTest @ValueSource(strings = {"FAILED", "PENDING"})
    void postingReadRetryAndReconcileNeverCallCbsForAForeignEntity(String status) {
        office(MAKER, own.entity(), "CHECKER");
        long approved = transactions.execute(transaction -> rawRequest(foreign, "A", 0));
        long attempt = attempts.createPendingAttempt(approved, 1, UUID.randomUUID().toString());
        if ("FAILED".equals(status)) attempts.markFailed(attempt, "DEMO_REJECTED", "Confirmed demo rejection");
        var before = snapshot(approved);
        assertThrows(SecurityException.class, () -> postingConsole.detail(maker.session(), maker.token(), approved));
        assertThrows(SecurityException.class, () -> posting.retryApproved(approved, UUID.randomUUID().toString(), attempt, maker.session(), maker.token()));
        assertThrows(SecurityException.class, () -> posting.reconcileForUser(approved, attempt, maker.session(), maker.token()));
        assertEquals(before, snapshot(approved));
        verifyNoInteractions(cbs);
    }

    private long notice(long auth) {
        return jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("BEGIN INSERT INTO NOTIFICATION (AUTH_ID,RECIPIENT_ID,EVENT_TYPE,MESSAGE_TEXT,CHANNEL) VALUES (?,?,'RETURN_WARNING','Scoped test notice','IN_APP') RETURNING NOTIFICATION_ID INTO ?; END;")) {
                call.setLong(1, auth); call.setString(2, MAKER); call.registerOutParameter(3, java.sql.Types.NUMERIC);
                call.execute(); return call.getLong(3);
            }
        });
    }

    private void office(String user, long entity, String role) {
        jdbc.update("INSERT INTO MC_BACKOFFICE_ROLE (USER_ID,ENTITY_ID,ROLE_CODE) VALUES (?,?,?)", user, entity, role);
    }
}
