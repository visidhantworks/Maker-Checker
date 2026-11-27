package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.repository.SessionRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Import(PinProofTestSupport.Configuration.class)
class PinProofOracleIntegrationTest {
    private static final String USER = "TEST_MAKER_001";
    private static final String PIN = "1234";
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SessionRepository sessions;
    @Autowired private SessionTokenService random;
    @Autowired private PinProofTransactionService proofs;
    @Autowired private PinProofTestSupport client;
    @Autowired private ConfirmationService confirmations;
    @Autowired private ConfirmationStageOneTransactionService stageOne;
    @Autowired private ConfirmationStageTwoTransactionService stageTwo;
    @Autowired private PinConfirmationFacade facade;
    @Autowired private PlatformTransactionManager transactions;
    private long sessionId;
    private String token;
    private Map<String, Object> original;

    @BeforeEach void prepare() {
        String container = jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL", String.class);
        assertTrue(container != null && container.startsWith("MC_LOAD_"), "Use a disposable Oracle clone only");
        original = jdbc.queryForMap("SELECT USER_STATUS,FAILED_TPIN_ATTEMPTS FROM APP_USER WHERE USER_ID=?", USER);
        jdbc.update("UPDATE APP_USER SET USER_STATUS='A',FAILED_TPIN_ATTEMPTS=0 WHERE USER_ID=?", USER);
        jdbc.update("DELETE FROM PIN_CONFIRM_FAILURE WHERE USER_ID=?", USER);
        token = random.generateToken();
        sessionId = sessions.createSession(USER, 1, "WEB", token, random.generateSalt()).longValue();
        client.enrollIfNeeded(sessionId, token, PIN);
    }

    @AfterEach void restore() {
        if (original == null) return;
        Integer active = jdbc.queryForObject("SELECT COUNT(*) FROM USER_SESSION WHERE SESSION_ID=? AND SESSION_STATUS='ACTIVE'", Integer.class, sessionId);
        if (active != null && active == 1) sessions.endSession(sessionId, token);
        jdbc.update("UPDATE APP_USER SET USER_STATUS=?,FAILED_TPIN_ATTEMPTS=? WHERE USER_ID=?",
                original.get("USER_STATUS"), original.get("FAILED_TPIN_ATTEMPTS"), USER);
        jdbc.update("DELETE FROM PIN_CONFIRM_FAILURE WHERE USER_ID=?", USER);
    }

    private ConfirmSubmissionRequest request() {
        var submission = new SubmitRequest(1L, 1L, "PINSEC-" + UUID.randomUUID(), new BigDecimal("100"), UUID.randomUUID().toString());
        long id = ((Number) confirmations.startSubmission(sessionId, token, submission).get("confirmId")).longValue();
        assertEquals(true, stageOne.verifyAndAdvance(id, sessionId, token, null).get("successful"));
        var request = new ConfirmSubmissionRequest();
        request.setConfirmId(id);
        request.setSubmission(submission);
        request.setTpin(client.proof(id, sessionId, token, PIN));
        return request;
    }

    private int count(ConfirmSubmissionRequest request) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF=?", Integer.class, request.getSubmission().getBusinessRef());
    }

    private String currentSalt() {
        return assertDoesNotThrow(() -> jdbc.queryForObject(
                "SELECT SESSION_SALT FROM USER_SESSION WHERE SESSION_ID=?", String.class, sessionId));
    }

    @Test void validProofExecutesOnceAndReplayFails() {
        var request = request();
        String before = currentSalt();
        String savedHash = jdbc.queryForObject("SELECT EXPECTED_CLIENT_HASH FROM PIN_CHALLENGE WHERE CONFIRM_ID=?",
                String.class, request.getConfirmId());
        assertTrue(request.getTpin().split(":", 3)[2].equals(savedHash), "The client hash must match the stored expectation");
        assertNotNull(facade.submit(sessionId, token, request).getServerProof());
        assertNull(jdbc.queryForObject("SELECT EXPECTED_CLIENT_HASH FROM PIN_CHALLENGE WHERE CONFIRM_ID=?",
                String.class, request.getConfirmId()));
        String after = currentSalt();
        assertNotNull(after);
        assertFalse(after.equals(before), "A used proof must rotate the session salt");
        assertThrows(PinProtocolException.class, () -> facade.submit(sessionId, token, request));
        assertTrue(after.equals(currentSalt()), "Replays must not rotate again");
        assertEquals(1, count(request));
    }

    @Test void plaintextPinIsNeverAcceptedAsAWorkflowProof() {
        var request = request();
        request.setTpin(PIN);
        assertEquals("PIN_PROOF_REQUIRED", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, request)).getCode());
        assertEquals(0, count(request));
    }

    @Test void fiveBadProofsCommitLockoutAndEndSession() {
        var request = request();
        for (int i = 1; i <= 5; i++) {
            request.setTpin(client.proof(request.getConfirmId(), sessionId, token, "9999"));
            String code = assertThrows(PinProtocolException.class, () -> facade.submit(sessionId, token, request)).getCode();
            assertEquals(i == 5 ? "LOCKED_OUT" : "INVALID_TPIN", code);
            assertEquals(i, jdbc.queryForObject("SELECT FAILED_TPIN_ATTEMPTS FROM APP_USER WHERE USER_ID=?", Integer.class, USER));
            assertEquals(0, count(request));
        }
        assertEquals("L", jdbc.queryForObject("SELECT USER_STATUS FROM APP_USER WHERE USER_ID=?", String.class, USER));
        assertNull(jdbc.queryForObject("SELECT SESSION_SALT FROM USER_SESSION WHERE SESSION_ID=?", String.class, sessionId));
    }

    @Test void badProofCannotBeReusedAndFreshChallengeIsDifferent() {
        var request = request();
        request.setTpin(client.proof(request.getConfirmId(), sessionId, token, "9999"));
        String before = currentSalt();
        assertThrows(PinProtocolException.class, () -> facade.submit(sessionId, token, request));
        assertNotNull(currentSalt());
        assertFalse(currentSalt().equals(before), "A failed PIN attempt must rotate the session salt");
        assertEquals("PIN_PROOF_REPLAY", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, request)).getCode());
        String previous = request.getTpin();
        request.setTpin(client.proof(request.getConfirmId(), sessionId, token, PIN));
        assertNotEquals(previous.split(":")[1], request.getTpin().split(":")[1]);
        facade.submit(sessionId, token, request);
        assertEquals(0, jdbc.queryForObject("SELECT FAILED_TPIN_ATTEMPTS FROM APP_USER WHERE USER_ID=?", Integer.class, USER));
    }

    @Test void stalePendingChallengeNeedsFreshProofAfterAnotherConfirmationRotatesSalt() {
        var first = request();
        var second = request();
        facade.submit(sessionId, token, first);
        String rotated = currentSalt();

        assertEquals("PIN_PROOF_EXPIRED", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, second)).getCode());
        assertTrue(rotated.equals(currentSalt()), "A stale challenge must not disturb the current salt");
        assertEquals(0, count(second));
        second.setTpin(client.proof(second.getConfirmId(), sessionId, token, PIN));
        facade.submit(sessionId, token, second);
        assertEquals(1, count(second));
    }

    @Test void saltRotationSurvivesRejectedBusinessExecution() {
        var request = request();
        var original = request.getSubmission().getAmount();
        String before = currentSalt();
        request.getSubmission().setAmount(original.add(BigDecimal.ONE));

        assertThrows(SecurityException.class, () -> facade.submit(sessionId, token, request));
        assertNotNull(currentSalt());
        assertFalse(currentSalt().equals(before), "A downstream rejection cannot undo the salt rotation");
        assertEquals(0, count(request));
        assertEquals(1, jdbc.queryForObject("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?",
                Integer.class, request.getConfirmId()));
        request.getSubmission().setAmount(original);
        assertEquals("PIN_PROOF_REPLAY", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, request)).getCode());
    }

    @Test void proofCannotCrossConfirmationOrAction() {
        var first = request();
        var second = request();
        second.setTpin(first.getTpin());
        assertEquals("PIN_PROOF_REPLAY", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, second)).getCode());
        assertThrows(PinProtocolException.class, () -> facade.approve(first.getConfirmId(), sessionId, token, first.getTpin()));
        assertEquals(0, count(first));
        assertEquals(0, count(second));
    }

    @Test void replacementLoginInvalidatesExistingProof() {
        var request = request();
        String replacement = random.generateToken();
        long newSession = sessions.createSession(USER, 1, "WEB", replacement, random.generateSalt()).longValue();
        try {
            assertThrows(RuntimeException.class, () -> facade.submit(sessionId, token, request));
            assertThrows(RuntimeException.class, () -> facade.submit(newSession, replacement, request));
            assertEquals(0, count(request));
        } finally { sessions.endSession(newSession, replacement); }
    }

    @Test void expiredChallengeIsConsumedWithoutExecuting() {
        var request = request();
        jdbc.update("UPDATE PIN_CHALLENGE SET EXPIRES_AT=SYSTIMESTAMP-INTERVAL '1' MINUTE WHERE CONFIRM_ID=?", request.getConfirmId());
        assertEquals("PIN_PROOF_EXPIRED", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, request)).getCode());
        assertEquals("Y", jdbc.queryForObject("SELECT USED_FLAG FROM PIN_CHALLENGE WHERE CONFIRM_ID=?", String.class, request.getConfirmId()));
        assertEquals(0, count(request));
    }

    @Test void committedClaimSurvivesSubsequentVerificationFailure() {
        var request = request();
        var claim = proofs.claim(request.getConfirmId(), sessionId, token, "SUBMIT", request.getTpin());
        assertNotNull(claim.claim());
        sessions.endSession(sessionId, token);
        assertThrows(RuntimeException.class, () -> proofs.verifyClaim(claim.claim(), token));
        assertEquals("Y", jdbc.queryForObject("SELECT USED_FLAG FROM PIN_CHALLENGE WHERE CONFIRM_ID=?", String.class, request.getConfirmId()));
        assertEquals(0, count(request));
    }

    @Test void changedCredentialVersionRevokesVerifiedAuthorization() {
        var request = request();
        PinAuthorization authorization = client.authorize(request.getConfirmId(), sessionId, token, PIN);
        proofs.enroll(sessionId, token, PIN);
        assertThrows(SecurityException.class, () -> stageTwo.execute(sessionId, token, request, authorization));
        assertEquals(0, count(request));
    }

    @Test void fiveFailuresInWindowAreLimitedEvenWithSuccessfulPinsBetween() {
        for (int i = 0; i < 5; i++) {
            var request = request();
            request.setTpin(client.proof(request.getConfirmId(), sessionId, token, "9999"));
            assertThrows(PinProtocolException.class, () -> facade.submit(sessionId, token, request));
            if (i < 4) {
                request.setTpin(client.proof(request.getConfirmId(), sessionId, token, PIN));
                facade.submit(sessionId, token, request);
            }
        }
        var next = request();
        assertEquals("PIN_RATE_LIMITED", assertThrows(PinProtocolException.class,
                () -> facade.submit(sessionId, token, next)).getCode());
        assertEquals(0, count(next));
    }

    @Test void simultaneousReplayHasExactlyOneWinner() throws Exception {
        var request = request();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Boolean> task = () -> {
            start.await();
            try { facade.submit(sessionId, token, request); return true; }
            catch (PinProtocolException exception) { return false; }
        };
        try {
            Future<Boolean> first = workers.submit(task), second = workers.submit(task);
            start.countDown();
            assertNotEquals(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            assertEquals(1, count(request));
        } finally { workers.shutdownNow(); assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS)); }
    }

    @Test void outerTransactionCannotRollBackProofConsumption() {
        var request = request();
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> new TransactionTemplate(transactions).execute(status -> facade.submit(sessionId, token, request)));
        assertEquals(0, count(request));
    }
}
