package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.junit.jupiter.api.Assertions.*;

@Import(PinProofTestSupport.Configuration.class)
class AutoAuthorisationOracleTest extends WorkflowOracleTestSupport {
    @Autowired ConfirmationService confirmations;
    @Autowired ConfirmationStageOneTransactionService stageOne;
    @Autowired ConfirmationStageTwoTransactionService stageTwo;
    @Autowired PinProofTestSupport client;
    @Autowired PinProofTransactionService proofs;
    @Autowired PinConfirmationFacade facade;
    @Autowired OtpChallengeService otp;
    @Autowired PostingService posting;
    @MockitoSpyBean SubmissionCreationService verifiedSubmissions;
    private Map<String,Object> original;

    @BeforeEach void saveUserFlags() {
        original = jdbc.queryForMap("SELECT AUTO_AUTH_FLAG,USER_STATUS,FAILED_TPIN_ATTEMPTS FROM APP_USER WHERE USER_ID=?", MAKER);
        jdbc.update("UPDATE APP_USER SET AUTO_AUTH_FLAG='N' WHERE USER_ID=?", MAKER);
        jdbc.update("DELETE FROM PIN_CONFIRM_FAILURE WHERE USER_ID=?", MAKER);
    }

    @AfterEach void restoreUserFlags() {
        if (original == null) return;
        jdbc.update("UPDATE APP_USER SET AUTO_AUTH_FLAG=?,USER_STATUS=?,FAILED_TPIN_ATTEMPTS=? WHERE USER_ID=?",
                original.get("AUTO_AUTH_FLAG"), original.get("USER_STATUS"), original.get("FAILED_TPIN_ATTEMPTS"), MAKER);
        jdbc.update("DELETE FROM PIN_CONFIRM_FAILURE WHERE USER_ID=?", MAKER);
    }

    private Scenario fixture(String userFlag, String ruleFlag) {
        return transactions.execute(status -> {
            Scenario scenario = scenario();
            flags(scenario, userFlag, ruleFlag);
            return scenario;
        });
    }

    private void flags(Scenario scenario, String userFlag, String ruleFlag) {
        jdbc.update("UPDATE APP_USER SET AUTO_AUTH_FLAG=? WHERE USER_ID=?", userFlag, MAKER);
        jdbc.update("UPDATE APPROVAL_RULE SET AUTO_AUTH_ALLOWED=? WHERE RULE_ID=?", ruleFlag, scenario.rule());
    }

    private Actor maker(Scenario scenario) {
        Actor maker = transactions.execute(status -> actor(MAKER, scenario.entity()));
        client.enrollIfNeeded(maker.session(), maker.token(), "1234");
        return maker;
    }

    private ConfirmSubmissionRequest start(Scenario scenario, Actor maker) {
        var submission = new SubmitRequest(scenario.service(), scenario.account(), "AUTO-IT-" + UUID.randomUUID(),
                new BigDecimal("100.00"), UUID.randomUUID().toString());
        var request = new ConfirmSubmissionRequest();
        request.setSubmission(submission);
        request.setConfirmId(((Number) confirmations.startSubmission(maker.session(), maker.token(), submission).get("confirmId")).longValue());
        return request;
    }

    private ConfirmSubmissionRequest ready(Scenario scenario, Actor maker) {
        var request = start(scenario, maker);
        assertEquals(true, stageOne.verifyAndAdvance(request.getConfirmId(), maker.session(), maker.token(), null).get("successful"));
        request.setTpin(client.proof(request.getConfirmId(), maker.session(), maker.token(), "1234"));
        return request;
    }

    private SubmitResponse execute(Actor maker, ConfirmSubmissionRequest request) {
        return facade.submit(maker.session(), maker.token(), request);
    }

    private void assertNoSubmission(ConfirmSubmissionRequest request) {
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF=?", request.getSubmission().getBusinessRef()));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE CONFIRM_ID=?", request.getConfirmId()));
    }

    @ParameterizedTest @CsvSource({"N,N,P", "Y,N,P", "N,Y,P", "Y,Y,A"})
    void bothUserAndApplicableRuleMustPermitAutoAuthorisation(String userFlag, String ruleFlag, String expected) {
        Scenario scenario = fixture(userFlag, ruleFlag);
        Actor maker = maker(scenario);
        var request = ready(scenario, maker);
        var response = execute(maker, request);
        assertEquals(expected, response.getStatus());
        assertEquals(expected, state(response.getAuthId()));
        assertNotNull(response.getServerProof());
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT REQUEST_STATUS FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", String.class, request.getConfirmId()));
        assertEquals("A".equals(expected) ? 1 : 0, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=?", response.getAuthId()));
        assertEquals("A".equals(expected), assignments(response.getAuthId()).isEmpty());
    }

    @ParameterizedTest @CsvSource({"O,N,1", "S,N,1", "M,N,2", "A,N,1", "C,N,1", "C,Y,1"})
    void automaticDecisionSkipsCheckerStagesForEveryRuleMode(String type, String ordered, int minimum) {
        Scenario scenario = transactions.execute(status -> {
            var result = scenario(type, ordered, minimum, List.of(new StageSpec("C", 1)));
            flags(result, "Y", "Y");
            return result;
        });
        Actor maker = maker(scenario);
        long auth = execute(maker, ready(scenario, maker)).getAuthId();
        assertEquals("A", state(auth));
        assertTrue(assignments(auth).isEmpty());
    }

    @Test void stagesZeroAndOneDoNotCreateBusinessRecords() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = start(scenario, maker);
        assertNoSubmission(request);
        assertEquals(true, stageOne.verifyAndAdvance(request.getConfirmId(), maker.session(), maker.token(), null).get("successful"));
        assertNoSubmission(request);
        assertEquals(0, count("SELECT COUNT(*) FROM PIN_CHALLENGE WHERE CONFIRM_ID=? AND VERIFIED_AT IS NOT NULL", request.getConfirmId()));
    }

    @ParameterizedTest @ValueSource(strings={"1234", "", "wrong"})
    void missingPlaintextOrMalformedPinCannotAutoAuthorise(String invalidProof) {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        request.setTpin(invalidProof);
        assertThrows(PinProtocolException.class, () -> execute(maker, request));
        assertNoSubmission(request);
        assertEquals(0, count("SELECT COUNT(*) FROM PIN_CHALLENGE WHERE CONFIRM_ID=? AND VERIFIED_AT IS NOT NULL", request.getConfirmId()));
    }

    @Test void cryptographicallyWrongPinCannotAutoAuthorise() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        request.setTpin(client.proof(request.getConfirmId(), maker.session(), maker.token(), "9999"));
        assertEquals("INVALID_TPIN", assertThrows(PinProtocolException.class, () -> execute(maker, request)).getCode());
        assertNoSubmission(request);
    }

    @Test void expiredPinCannotAutoAuthorise() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        jdbc.update("UPDATE PIN_CHALLENGE SET EXPIRES_AT=SYSTIMESTAMP-INTERVAL '1' MINUTE WHERE CONFIRM_ID=?", request.getConfirmId());
        assertThrows(PinProtocolException.class, () -> execute(maker, request));
        assertNoSubmission(request);
    }

    @Test void requiredOtpMustBeVerifiedBeforePinAndAutomaticApproval() {
        var scenario = fixture("Y", "Y");
        jdbc.update("UPDATE ENTITY_WORKFLOW_CONFIG SET CONFIG_VALUE=0 WHERE ENTITY_ID=? AND CONFIG_KEY='OTP_AMOUNT_THRESHOLD'", scenario.entity());
        var maker = maker(scenario);
        var request = start(scenario, maker);
        assertEquals("OTP_REQUIRED", stageOne.verifyAndAdvance(request.getConfirmId(), maker.session(), maker.token(), null).get("code"));
        assertThrows(PinProtocolException.class, () -> client.proof(request.getConfirmId(), maker.session(), maker.token(), "1234"));
        String key = jdbc.queryForObject("SELECT REQUEST_KEY FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", String.class, request.getConfirmId());
        var issue = otp.issue(maker.session(), MAKER, scenario.service(), key, "SUBMIT");
        assertTrue(issue.successful());
        String wrong = issue.otp().equals("000000") ? "111111" : "000000";
        assertEquals(false, stageOne.verifyAndAdvance(request.getConfirmId(), maker.session(), maker.token(), wrong).get("successful"));
        assertNoSubmission(request);
        assertEquals(true, stageOne.verifyAndAdvance(request.getConfirmId(), maker.session(), maker.token(), issue.otp()).get("successful"));
        assertNoSubmission(request);
        request.setTpin(client.proof(request.getConfirmId(), maker.session(), maker.token(), "1234"));
        assertEquals("A", execute(maker, request).getStatus());
    }

    @Test void auditNotificationAndPostingIntentAreCreatedExactlyOnce() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        long auth = execute(maker, request).getAuthId();
        long iteration = iteration(auth);
        assertEquals(1, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=? AND CONFIRM_ID=? AND RULE_ID=? AND AUTHORIZED_USER=?", auth, request.getConfirmId(), scenario.rule(), MAKER));
        assertEquals(2, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=?", iteration));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='S' AND ACTOR_ID=?", iteration, MAKER));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='A' AND ACTOR_ID='SYSTEM' AND REQ_FROM='SYSTEM' AND SESSION_ID_HASH IS NOT NULL", iteration));
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=?", iteration));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_ITERATION WHERE ITERATION_ID=? AND ITERATION_STATUS='A' AND ENDED_AT IS NOT NULL", iteration));
        assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND RECIPIENT_ID=? AND EVENT_TYPE='FINAL_APPROVAL'", auth, MAKER));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
        assertThrows(PinProtocolException.class, () -> execute(maker, request));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF=?", request.getSubmission().getBusinessRef()));
    }

    @Test void approvedRequestUsesExistingIdempotentPostingFlow() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        long auth = execute(maker, ready(scenario, maker)).getAuthId();
        assertEquals("SUCCESS", posting.postApproved(auth, "AUTO-IT-" + auth).status());
        assertEquals("SUCCESS", posting.postApproved(auth, "AUTO-IT-" + auth).status());
        assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", auth));
    }

    @Test void noCheckerIsRequiredWhenAutomaticApprovalIsPermitted() {
        var scenario = fixture("Y", "Y");
        jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID<>?", scenario.account(), MAKER);
        var maker = maker(scenario);
        assertEquals("A", execute(maker, ready(scenario, maker)).getStatus());
    }

    @ParameterizedTest @CsvSource({"N,Y", "Y,N"})
    void revokedAutoPermissionBeforeExecutionFallsBackToCheckers(String userFlag, String ruleFlag) {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        flags(scenario, userFlag, ruleFlag);
        long auth = execute(maker, request).getAuthId();
        assertEquals("P", state(auth));
        assertFalse(assignments(auth).isEmpty());
        assertEquals(0, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=?", auth));
    }

    @ParameterizedTest @ValueSource(strings={"role", "account", "entity", "session"})
    void revokedAccessCannotSubmitOrAutomaticallyApprove(String revoked) {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        switch (revoked) {
            case "role" -> jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID=?", scenario.account(), MAKER);
            case "account" -> jdbc.update("UPDATE CORPORATE_ACCOUNT SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=?", scenario.account());
            case "entity" -> jdbc.update("UPDATE USER_ENTITY SET ACTIVE_FLAG='N' WHERE ENTITY_ID=? AND USER_ID=?", scenario.entity(), MAKER);
            case "session" -> sessions.endSession(maker.session(), maker.token());
            default -> fail("Unknown revocation");
        }
        assertThrows(RuntimeException.class, () -> execute(maker, request));
        assertNoSubmission(request);
    }

    @Test void changedPayloadCannotUseTheConfirmedAutomaticDecision() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        request.setSubmission(new SubmitRequest(scenario.service(), scenario.account(), "TAMPERED-" + UUID.randomUUID(), new BigDecimal("100.00"), UUID.randomUUID().toString()));
        assertThrows(SecurityException.class, () -> execute(maker, request));
        assertNoSubmission(request);
    }

    @Test void internalUnconfirmedSubmissionsNeverAutomaticallyApprove() {
        var scenario = fixture("Y", "Y");
        long auth = transactions.execute(status -> submit(scenario));
        assertEquals("P", state(auth));
        assertFalse(assignments(auth).isEmpty());
        assertEquals(0, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=?", auth));
    }

    @Test void cannotRetroactivelyAutomaticallyApproveAnExistingQueueOrSelfApproveIt() {
        var scenario = fixture("N", "N");
        var maker = maker(scenario);
        long auth = execute(maker, ready(scenario, maker)).getAuthId();
        flags(scenario, "Y", "Y");
        transactions.executeWithoutResult(status -> {
            assertSqlDenied(() -> as(maker, () -> jdbc.update("BEGIN MC_AUTO_AUTH_PKG.AUTHORISE(?,?); END;", auth, -1)), 20110);
            assertSqlDenied(() -> approve(maker, auth), 20111);
        });
        assertEquals("P", state(auth));
    }

    @Test void automaticAuditCannotBeForgedAndEvidenceIsAppendOnly() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        long auth = execute(maker, ready(scenario, maker)).getAuthId();
        transactions.executeWithoutResult(status -> as(maker, () -> {
            assertNull(jdbc.queryForObject("SELECT SYS_CONTEXT('MC_AUTO_AUTH_CTX','AUTH_ID') FROM DUAL", String.class));
            assertSqlDenied(() -> jdbc.update("INSERT INTO CORPAUTH_AUDIT (ITERATION_ID,ACTOR_ID,ACTION_CODE,CHANNEL) VALUES (?,'SYSTEM','A','WEB')", iteration(auth)), 20110);
            assertSqlDenied(() -> jdbc.update("DELETE FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=?", auth), 20081);
            assertSqlDenied(() -> jdbc.update("UPDATE MC_AUTO_AUTHORIZATION SET CREATED_AT=SYSTIMESTAMP WHERE AUTH_ID=?", auth), 20081);
        }));
    }

    @Test void consumedButUnverifiedPinCannotEnterTheDatabaseAutomaticPath() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        var claim = proofs.claim(request.getConfirmId(), maker.session(), maker.token(), "SUBMIT", request.getTpin());
        assertNotNull(claim.claim());
        assertEquals(0, count("SELECT COUNT(*) FROM PIN_CHALLENGE WHERE CONFIRM_ID=? AND VERIFIED_AT IS NOT NULL", request.getConfirmId()));
        transactions.executeWithoutResult(status -> as(maker, () -> {
            long auth = rawRequest(scenario, "P", 0);
            jdbc.update("UPDATE CONFIRM_REQUEST SET CURRENT_STAGE=2,RESULT_AUTH_ID=? WHERE CONFIRM_ID=?", auth, request.getConfirmId());
            assertSqlDenied(() -> jdbc.update("BEGIN MC_AUTO_AUTH_PKG.AUTHORISE(?,?); END;", auth, request.getConfirmId()), 20110);
            assertEquals("P", state(auth));
            assertNull(jdbc.queryForObject("SELECT SYS_CONTEXT('MC_AUTO_AUTH_CTX','AUTH_ID') FROM DUAL", String.class));
            assertEquals(0, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=?", auth));
            status.setRollbackOnly();
        }));
    }

    @Test void changedCredentialInvalidatesAnAlreadyVerifiedAutomaticSubmission() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        var authorization = client.authorize(request.getConfirmId(), maker.session(), maker.token(), "1234");
        assertEquals(true, proofs.enroll(maker.session(), maker.token(), "1234").get("successful"));
        assertThrows(SecurityException.class, () -> stageTwo.execute(maker.session(), maker.token(), request, authorization));
        assertNoSubmission(request);
    }

    @Test void subsequentBusinessFailureRollsBackAutomaticApprovalAndAllItsSideEffects() {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        int noticesBefore = count("SELECT COUNT(*) FROM NOTIFICATION");
        int outboxBefore = count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX");
        int auditsBefore = count("SELECT COUNT(*) FROM CORPAUTH_AUDIT");
        SubmissionCreationService target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(verifiedSubmissions);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("Simulated failure after automatic approval writes");
        }).when(target).createConfirmedSubmission(request.getSubmission(), request.getConfirmId());
        assertThrows(IllegalStateException.class, () -> execute(maker, request));
        assertNoSubmission(request);
        assertEquals(noticesBefore, count("SELECT COUNT(*) FROM NOTIFICATION"));
        assertEquals(outboxBefore, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX"));
        assertEquals(auditsBefore, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT"));
        assertEquals(1, jdbc.queryForObject("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", Integer.class, request.getConfirmId()));
        assertEquals("Y", jdbc.queryForObject("SELECT USED_FLAG FROM PIN_CHALLENGE WHERE CONFIRM_ID=?", String.class, request.getConfirmId()));
        assertThrows(PinProtocolException.class, () -> execute(maker, request));
    }

    @Test void simultaneousReplayCreatesOnlyOneAutomaticApproval() throws Exception {
        var scenario = fixture("Y", "Y");
        var maker = maker(scenario);
        var request = ready(scenario, maker);
        var workers = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<Boolean> task = () -> {
            start.await();
            try { execute(maker, request); return true; }
            catch (PinProtocolException expected) { return false; }
        };
        try {
            var first = workers.submit(task);
            var second = workers.submit(task);
            start.countDown();
            assertNotEquals(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF=? AND AUTH_STATUS='A'", request.getSubmission().getBusinessRef()));
            assertEquals(1, count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE CONFIRM_ID=?", request.getConfirmId()));
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
