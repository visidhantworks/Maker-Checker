package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.*;
import com.lcode.makerchecker.validation.DecisionRemarks;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
@Import(PinProofTestSupport.Configuration.class)
class ConfirmationRetryOracleTest extends WorkflowOracleTestSupport {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PinProofTestSupport client;
    @Autowired PinConfirmationFacade facade;
    @Autowired ConfirmationStageOneTransactionService submissionOne;
    @Autowired ApprovalConfirmationStageOneTransactionService approvalOne;
    @Autowired ReturnConfirmationStageOneTransactionService returnOne;
    @Autowired RejectConfirmationStageOneTransactionService rejectOne;
    @Autowired ResubmitConfirmationStageOneService resubmitOne;
    @MockitoSpyBean SubmissionCreationService verifiedSubmissions;
    Scenario fixture;
    Actor maker;
    Actor checker;

    record Operation(String action, String route, Object payload, Actor actor, long confirmation) { }

    @BeforeEach void fixture() {
        fixture = transactions.execute(status -> scenario());
        maker = transactions.execute(status -> actor(MAKER, fixture.entity()));
        checker = transactions.execute(status -> actor(FIRST, fixture.entity()));
        client.enrollIfNeeded(maker.session(), maker.token(), "1234");
        client.enrollIfNeeded(checker.session(), checker.token(), "1234");
    }

    private ResultActions postAs(String route, Object payload, Actor actor) throws Exception {
        return mvc.perform(post(route).cookie(new Cookie("MC_SESSION", actor.token()))
                .header("X-Session-Id", actor.session()).contentType("application/json").content(json.writeValueAsString(payload)));
    }

    private Map<String,Object> body(ResultActions response) throws Exception {
        return json.readValue(response.andReturn().getResponse().getContentAsString(),
                new TypeReference<Map<String, Object>>() {});
    }

    private Operation start(String action, long auth) throws Exception {
        String key = UUID.randomUUID().toString();
        String route;
        Object payload;
        Actor actor;
        switch (action) {
            case "SUBMIT" -> {
                route = "/api/confirmations"; actor = maker;
                payload = new SubmitRequest(fixture.service(), fixture.account(), "RETRY-IT-" + UUID.randomUUID(), new BigDecimal("100.00"), key);
            }
            case "APPROVE" -> { route = "/api/confirmations/approvals"; actor = checker; payload = new ApproveRequest(auth, key); }
            case "RETURN" -> { route = "/api/confirmations/returns"; actor = checker; payload = new ReturnRequest(auth, key, "Please correct this demo request"); }
            case "REJECT" -> { route = "/api/confirmations/rejections"; actor = checker; payload = new RejectRequest(auth, key, "This demo request must be rejected"); }
            case "RESUBMIT" -> { route = "/api/confirmations/resubmissions"; actor = maker; payload = new StartResubmitRequest(auth, new BigDecimal("125.00"), null, key, "Corrected the demo request"); }
            default -> throw new IllegalArgumentException("Invalid test action");
        }
        var started = body(postAs(route, payload, actor).andExpect(status().isCreated()));
        return new Operation(action, route, payload, actor, ((Number) started.get("confirmId")).longValue());
    }

    private Operation operation(String action) throws Exception {
        if ("SUBMIT".equals(action)) return start(action, 0);
        long auth = transactions.execute(status -> submit(fixture, maker, new BigDecimal("100.00")));
        if ("RESUBMIT".equals(action)) execute(start("RETURN", auth));
        return start(action, auth);
    }

    private void stageOne(Operation operation) {
        Actor actor = operation.actor();
        var result = switch (operation.action()) {
            case "SUBMIT" -> submissionOne.verifyAndAdvance(operation.confirmation(), actor.session(), actor.token(), null);
            case "APPROVE" -> approvalOne.verifyAndAdvance(operation.confirmation(), actor.session(), actor.token(), null);
            case "RETURN" -> returnOne.verifyAndAdvance(operation.confirmation(), actor.session(), actor.token(), null);
            case "REJECT" -> rejectOne.verifyAndAdvance(operation.confirmation(), actor.session(), actor.token(), null);
            case "RESUBMIT" -> resubmitOne.verifyAndAdvance(operation.confirmation(), actor.session(), actor.token(), null);
            default -> throw new IllegalArgumentException("Invalid test action");
        };
        assertEquals(true, result.get("successful"));
    }

    private long execute(Operation operation) {
        stageOne(operation);
        Actor actor = operation.actor();
        String proof = client.proof(operation.confirmation(), actor.session(), actor.token(), "1234");
        executeProof(operation, proof);
        return jdbc.queryForObject("SELECT RESULT_AUTH_ID FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", Long.class, operation.confirmation());
    }

    private void executeProof(Operation operation, String proof) {
        Actor actor = operation.actor();
        switch (operation.action()) {
            case "SUBMIT" -> {
                var request = new ConfirmSubmissionRequest(); request.setConfirmId(operation.confirmation());
                request.setSubmission((SubmitRequest) operation.payload()); request.setTpin(proof);
                facade.submit(actor.session(), actor.token(), request);
            }
            case "APPROVE" -> facade.approve(operation.confirmation(), actor.session(), actor.token(), proof);
            case "RETURN" -> facade.returned(operation.confirmation(), actor.session(), actor.token(), proof);
            case "REJECT" -> facade.reject(operation.confirmation(), actor.session(), actor.token(), proof);
            case "RESUBMIT" -> facade.resubmit(operation.confirmation(), actor.session(), actor.token(), proof);
            default -> throw new IllegalArgumentException("Invalid test action");
        }
    }

    private ResultActions executeDecisionOverHttp(Operation operation, String proof) throws Exception {
        return postAs(operation.route() + "/" + operation.confirmation() + "/stage-two",
                Map.of("tpin", proof), operation.actor());
    }

    @ParameterizedTest @ValueSource(strings = {"RETURN", "REJECT"})
    void competingDecisionReturnsRetryBeforeTheRequestLockIsReleased(String action) throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        var operation = start(action, auth);
        stageOne(operation);
        String proof = client.proof(operation.confirmation(), checker.session(), checker.token(), "1234");
        var before = snapshot(auth);
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1);

        try (var workers = Executors.newFixedThreadPool(2)) {
            var owner = workers.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT AUTH_ID FROM CORPAUTH WHERE AUTH_ID=? FOR UPDATE", Long.class, auth);
                locked.countDown();
                try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
            }));
            try {
                assertTrue(locked.await(5, TimeUnit.SECONDS));
                var competitor = workers.submit(() -> executeDecisionOverHttp(operation, proof));
                competitor.get(5, TimeUnit.SECONDS).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("RETRY_REQUIRED"));
            } finally { release.countDown(); }
            owner.get(5, TimeUnit.SECONDS);
        }
        assertEquals(before, snapshot(auth));
    }

    @ParameterizedTest
    @CsvSource({"RETURN,false", "REJECT,false", "RETURN,true", "REJECT,true"})
    void staleDecisionReturnsRetryAfterAnotherCheckerActs(String action, boolean resubmitted) throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        var operation = start(action, auth);
        stageOne(operation);
        transactions.executeWithoutResult(status -> {
            returnToMaker(actor(THIRD, fixture.entity()), auth);
            if (resubmitted) {
                as(maker, () -> resubmits.resubmitRequest(maker.session(), auth, null,
                        new BigDecimal("100.00"), UUID.randomUUID().toString()));
            }
        });
        var before = snapshot(auth);
        String proof = client.proof(operation.confirmation(), checker.session(), checker.token(), "1234");

        executeDecisionOverHttp(operation, proof).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RETRY_REQUIRED"));
        assertEquals(before, snapshot(auth));
    }

    @Test void missingTemplateDoesNotAllowAProducerToSupplyFallbackText() {
        long auth = transactions.execute(status -> submit(fixture));
        var before = snapshot(auth);
        assertSqlDenied(() -> jdbc.update("""
                INSERT INTO NOTIFICATION(AUTH_ID,RECIPIENT_ID,EVENT_TYPE,CHANNEL,MESSAGE_TEXT)
                VALUES (?,?,'UNCONFIGURED_TEST','IN_APP','Fallback must not be written')
                """, auth, maker.user()), 20311);
        assertEquals(before, snapshot(auth));
    }

    @Test void notificationUsesTheConfiguredText() {
        transactions.executeWithoutResult(status -> {
            String text = "Configured submission text for the Oracle regression";
            assertEquals(1, jdbc.update("""
                    UPDATE NOTIFICATION_TEMPLATE SET TEMPLATE_TEXT=?
                    WHERE EVENT_TYPE='SUBMISSION_PENDING' AND CHANNEL='IN_APP' AND ACTIVE_FLAG='Y'
                    """, text));
            long auth = submit(fixture);
            var notices = jdbc.queryForList("SELECT MESSAGE_TEXT FROM NOTIFICATION WHERE AUTH_ID=?", String.class, auth);
            assertFalse(notices.isEmpty());
            assertTrue(notices.stream().allMatch(text::equals));
            status.setRollbackOnly();
        });
    }

    @Test void disabledPushTemplateRollsBackTheRejectionAndItsInAppNotification() throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        var operation = start("REJECT", auth);
        stageOne(operation);
        String proof = client.proof(operation.confirmation(), checker.session(), checker.token(), "1234");
        var before = snapshot(auth);
        String template = "WHERE EVENT_TYPE='REQUEST_REJECTED' AND CHANNEL='PUSH'";
        assertEquals(1, jdbc.update("UPDATE NOTIFICATION_TEMPLATE SET ACTIVE_FLAG='N' " + template + " AND ACTIVE_FLAG='Y'"));
        try {
            executeDecisionOverHttp(operation, proof).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("NOTIFICATION_TEMPLATE_UNAVAILABLE"));
            assertEquals(before, snapshot(auth));
            assertEquals("P", state(auth));
            assertEquals(1, jdbc.queryForObject("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?",
                    Integer.class, operation.confirmation()));
        } finally { jdbc.update("UPDATE NOTIFICATION_TEMPLATE SET ACTIVE_FLAG='Y' " + template); }
    }

    private Map<String,Object> businessState() {
        return jdbc.queryForMap("""
                SELECT (SELECT COUNT(*) FROM CORPAUTH) REQUESTS,
                    (SELECT COUNT(*) FROM CONFIRM_REQUEST) CONFIRMATIONS,
                    (SELECT COUNT(*) FROM CORPAUTH_ITERATION) ITERATIONS,
                    (SELECT COUNT(*) FROM CORPAUTHQ) QUEUES,
                    (SELECT COUNT(*) FROM CORPAUTHACTIONS) ACTIONS,
                    (SELECT COUNT(*) FROM CORPAUTH_AUDIT) AUDITS,
                    (SELECT COUNT(*) FROM CORPAUTH_CHAT) CHATS,
                    (SELECT COUNT(*) FROM NOTIFICATION) NOTICES,
                    (SELECT COUNT(*) FROM MC_POSTING_OUTBOX) POSTING_INTENTS,
                    (SELECT COUNT(*) FROM POSTING_ATTEMPT) POSTING_ATTEMPTS FROM DUAL
                """);
    }

    private void assertOriginalResult(Operation operation, long auth) throws Exception {
        var before = businessState();
        var original = snapshot(auth);
        postAs(operation.route(), operation.payload(), operation.actor()).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmId").value(operation.confirmation()))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.currentStage").value(2))
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.resultAuthId").value(Long.toString(auth)))
                .andExpect(jsonPath("$.result.authId").value(auth))
                .andExpect(jsonPath("$.result.action").value(operation.action()))
                .andExpect(jsonPath("$.serverProof").doesNotExist());
        assertEquals(before, businessState());
        assertEquals(original, snapshot(auth));
    }

    @ParameterizedTest @ValueSource(strings={"RETURN","REJECT"})
    void invalidDecisionRemarksNeverCreateAConfirmation(String action) throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        String route = decisionRoute(action);
        var before = snapshot(auth);

        for (String remarks : List.of("Please check <b>the account</b>.", "Please\000\t", "x".repeat(501))) {
            postAs(route, decisionPayload(auth, UUID.randomUUID().toString(), remarks), checker)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REMARKS"));
            assertEquals(before, snapshot(auth));
        }
    }

    @ParameterizedTest @ValueSource(strings={"RETURN","REJECT"})
    void decisionStoresCleanedRemarksAndReusesTheSameConfirmation(String action) throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        String route = decisionRoute(action);
        String key = UUID.randomUUID().toString();
        String plain = "Check this request. " + "x".repeat(480);
        String raw = "  " + plain.substring(0, 5) + "\000\t\205" + plain.substring(5) + "  ";
        var originalPayload = decisionPayload(auth, key, raw);
        var started = body(postAs(route, originalPayload, checker).andExpect(status().isCreated()));
        long id = ((Number) started.get("confirmId")).longValue();

        assertEquals(500, plain.length());
        assertEquals(plain, jdbc.queryForObject("SELECT RETURN_REMARKS FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?",
                String.class, id));
        postAs(route, decisionPayload(auth, key, plain), checker).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmId").value(id));
        postAs(route, decisionPayload(auth, key, "Different remarks for the same token"), checker)
                .andExpect(status().isBadRequest());

        var operation = new Operation(action, route, originalPayload, checker, id);
        assertEquals(auth, execute(operation));
        String expectedStatus = "RETURN".equals(action) ? "Q" : "R";
        assertEquals(expectedStatus, state(auth));
        assertEquals(plain, jdbc.queryForObject("""
                SELECT REMARKS FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE=?
                """, String.class, iteration(auth), expectedStatus));
        if ("RETURN".equals(action)) {
            assertEquals(plain, jdbc.queryForObject("""
                    SELECT MESSAGE_TEXT FROM CORPAUTH_CHAT WHERE ITERATION_ID=? AND MESSAGE_TYPE='RETURN'
                    """, String.class, iteration(auth)));
        }
        assertOriginalResult(operation, auth);
    }

    @ParameterizedTest @ValueSource(strings={"RETURN","REJECT"})
    void stageTwoRefusesUnsafeRemarksAlreadyStoredByAnOlderBuild(String action) throws Exception {
        long auth = transactions.execute(status -> submit(fixture));
        var operation = start(action, auth);
        stageOne(operation);
        jdbc.update("UPDATE CONFIRM_REQUEST SET RETURN_REMARKS=? WHERE CONFIRM_ID=?",
                "Previously stored <b>account markup</b>", operation.confirmation());
        var before = snapshot(auth);
        String proof = client.proof(operation.confirmation(), checker.session(), checker.token(), "1234");

        assertThrows(DecisionRemarks.InvalidException.class, () -> executeProof(operation, proof));
        assertEquals(before, snapshot(auth));
        assertEquals("P", state(auth));
        assertEquals(1, jdbc.queryForObject("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?",
                Integer.class, operation.confirmation()));
    }

    private static String decisionRoute(String action) {
        return "RETURN".equals(action) ? "/api/confirmations/returns" : "/api/confirmations/rejections";
    }

    private static Map<String,Object> decisionPayload(long auth, String key, String remarks) {
        return Map.of("authId", auth, "idempotencyKey", key, "remarks", remarks);
    }

    @ParameterizedTest @ValueSource(strings={"SUBMIT","APPROVE","RETURN","REJECT","RESUBMIT"})
    void completedRetryReturnsItsOriginalResultReferenceWithoutSideEffects(String action) throws Exception {
        var operation = operation(action);
        assertOriginalResult(operation, execute(operation));
    }

    @ParameterizedTest @ValueSource(strings={"SUBMIT","APPROVE","RETURN","REJECT","RESUBMIT"})
    void stageZeroRetryReusesTheConfirmationWithoutExecuting(String action) throws Exception {
        var operation = operation(action);
        var before = businessState();
        postAs(operation.route(), operation.payload(), operation.actor()).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmId").value(operation.confirmation()))
                .andExpect(jsonPath("$.currentStage").value(0)).andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.resultAuthId").value(""));
        assertEquals(before, businessState());
    }

    @ParameterizedTest @ValueSource(strings={"SUBMIT","APPROVE","RETURN","REJECT","RESUBMIT"})
    void stageOneRetryDoesNotSkipPinOrRestartOtp(String action) throws Exception {
        var operation = operation(action);
        stageOne(operation);
        var before = businessState();
        postAs(operation.route(), operation.payload(), operation.actor()).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmId").value(operation.confirmation()))
                .andExpect(jsonPath("$.currentStage").value(1)).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        assertEquals(before, businessState());
        assertEquals(0, count("SELECT COUNT(*) FROM PIN_CHALLENGE WHERE CONFIRM_ID=? AND VERIFIED_AT IS NOT NULL", operation.confirmation()));
    }

    @ParameterizedTest @ValueSource(strings={"SUBMIT","APPROVE","RETURN","REJECT","RESUBMIT"})
    void completedResultSurvivesConfirmationExpiryWithinTheOriginalValidSession(String action) throws Exception {
        var operation = operation(action);
        long auth = execute(operation);
        jdbc.update("UPDATE CONFIRM_REQUEST SET CREATED_AT=SYSTIMESTAMP-INTERVAL '3' MINUTE,COMPLETED_AT=SYSTIMESTAMP-INTERVAL '2' MINUTE,EXPIRES_AT=SYSTIMESTAMP-INTERVAL '1' MINUTE WHERE CONFIRM_ID=?", operation.confirmation());
        assertOriginalResult(operation, auth);
    }

    @ParameterizedTest @ValueSource(strings={"SUBMIT","APPROVE","RETURN","REJECT","RESUBMIT"})
    void capturedStageTwoProofIsStillRefusedAfterSuccessfulExecution(String action) throws Exception {
        var operation = operation(action);
        stageOne(operation);
        String proof = client.proof(operation.confirmation(), operation.actor().session(), operation.actor().token(), "1234");
        executeProof(operation, proof);
        var before = businessState();
        assertThrows(PinProtocolException.class, () -> executeProof(operation, proof));
        assertEquals(before, businessState());
    }

    @ParameterizedTest @ValueSource(strings={"SUBMIT","APPROVE","RETURN","REJECT","RESUBMIT"})
    void changingThePayloadCannotReuseACompletedToken(String action) throws Exception {
        var operation = operation(action);
        long auth = execute(operation);
        Object changed = switch (action) {
            case "SUBMIT" -> {
                var original = (SubmitRequest) operation.payload();
                yield new SubmitRequest(original.getServiceId(), original.getAccountId(), original.getBusinessRef(), new BigDecimal("101.00"), original.getIdempotencyKey());
            }
            case "APPROVE" -> new ApproveRequest(auth+1, ((ApproveRequest) operation.payload()).getIdempotencyKey());
            case "RETURN" -> new ReturnRequest(auth, ((ReturnRequest) operation.payload()).getIdempotencyKey(), "Changed return remarks must not be accepted");
            case "REJECT" -> new RejectRequest(auth, ((RejectRequest) operation.payload()).getIdempotencyKey(), "Changed reject remarks must not be accepted");
            case "RESUBMIT" -> new StartResubmitRequest(auth, new BigDecimal("200.00"), null, ((StartResubmitRequest) operation.payload()).getIdempotencyKey(), "Corrected the demo request");
            default -> throw new IllegalArgumentException("Invalid test action");
        };
        var before = businessState();
        postAs(operation.route(), changed, operation.actor()).andExpect(status().isBadRequest());
        assertEquals(before, businessState());
    }

    @Test void originalSubmissionResultDoesNotBecomeALaterBusinessStatus() throws Exception {
        var operation = operation("SUBMIT");
        long auth = execute(operation);
        execute(start("APPROVE", auth));
        assertEquals("A", state(auth));
        assertOriginalResult(operation, auth);
    }

    @Test void returnRetryDoesNotReturnTheNewIterationAgain() throws Exception {
        var operation = operation("RETURN");
        long auth = execute(operation);
        execute(start("RESUBMIT", auth));
        assertEquals("P", state(auth));
        assertOriginalResult(operation, auth);
    }

    @Test void resubmitRetryDoesNotIncrementTheIterationAfterALaterReturn() throws Exception {
        var operation = operation("RESUBMIT");
        long auth = execute(operation);
        execute(start("RETURN", auth));
        assertEquals("Q", state(auth));
        assertOriginalResult(operation, auth);
    }

    @Test void forcedRejectionFromFifthReturnIsNotRepeated() throws Exception {
        long auth = transactions.execute(status -> submit(fixture, maker, new BigDecimal("100.00")));
        for (int iteration=1; iteration<5; iteration++) {
            execute(start("RETURN", auth)); execute(start("RESUBMIT", auth));
        }
        var last = start("RETURN", auth);
        execute(last);
        assertEquals("R", state(auth));
        assertOriginalResult(last, auth);
    }

    @Test void otherUsersAndSessionsCannotRetrieveTheResult() throws Exception {
        var operation = operation("SUBMIT");
        execute(operation);
        var before = businessState();
        postAs(operation.route(), operation.payload(), checker).andExpect(status().isForbidden());
        Actor mobile = transactions.execute(status -> actor(MAKER, fixture.entity(), "MOBILE"));
        postAs(operation.route(), operation.payload(), mobile).andExpect(status().isForbidden());
        assertEquals(before, businessState());
    }

    @Test void anotherEntityCannotRetrieveTheResultEvenForTheSameUser() throws Exception {
        var operation = operation("SUBMIT"); execute(operation);
        var other = transactions.execute(status -> scenario());
        Actor foreign = transactions.execute(status -> actor(MAKER, other.entity(), "MOBILE"));
        var before = businessState();
        postAs(operation.route(), operation.payload(), foreign).andExpect(status().isForbidden());
        assertEquals(before, businessState());
    }

    @Test void endedSessionCannotRetrieveTheResult() throws Exception {
        var operation = operation("SUBMIT"); execute(operation);
        sessions.endSession(maker.session(), maker.token());
        var before = businessState();
        postAs(operation.route(), operation.payload(), maker).andExpect(status().isUnauthorized());
        assertEquals(before, businessState());
    }

    @Test void unlinkedAccountCannotReadAResult() throws Exception {
        var operation = operation("SUBMIT"); execute(operation);
        jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID=?", fixture.account(), MAKER);
        var before = businessState();
        postAs(operation.route(), operation.payload(), maker).andExpect(status().isForbidden());
        assertEquals(before, businessState());
    }

    @Test void expiredUnfinishedConfirmationDoesNotReturnSuccess() throws Exception {
        var operation = operation("SUBMIT");
        jdbc.update("UPDATE CONFIRM_REQUEST SET CREATED_AT=SYSTIMESTAMP-INTERVAL '2' MINUTE,EXPIRES_AT=SYSTIMESTAMP-INTERVAL '1' MINUTE WHERE CONFIRM_ID=?", operation.confirmation());
        var before = businessState();
        postAs(operation.route(), operation.payload(), maker).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFIRMATION_EXPIRED"));
        assertEquals(before, businessState());
    }

    @Test void concurrentDuplicateStartsCreateOnlyOneConfirmation() throws Exception {
        var request = new SubmitRequest(fixture.service(), fixture.account(), "RETRY-RACE-"+UUID.randomUUID(), new BigDecimal("100.00"), UUID.randomUUID().toString());
        var workers = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<Integer> task = () -> { start.await(); return postAs("/api/confirmations", request, maker).andReturn().getResponse().getStatus(); };
        try {
            var first=workers.submit(task); var second=workers.submit(task); start.countDown();
            var statuses=List.of(first.get(30,TimeUnit.SECONDS),second.get(30,TimeUnit.SECONDS));
            assertTrue(statuses.contains(201));
            assertTrue(statuses.stream().allMatch(value -> value==200 || value==201 || value==409));
            postAs("/api/confirmations",request,maker).andExpect(status().isOk());
            assertEquals(1,count("SELECT COUNT(*) FROM CONFIRM_REQUEST WHERE IDEMPOTENCY_KEY=?",request.getIdempotencyKey()));
        } finally { workers.shutdownNow(); assertTrue(workers.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void anInFlightConfirmationReturnsRetryRequiredWithoutExecuting() throws Exception {
        var operation=operation("SUBMIT");
        var before=businessState();
        var workers=Executors.newSingleThreadExecutor();
        try {
            transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT CONFIRM_ID FROM CONFIRM_REQUEST WHERE CONFIRM_ID=? FOR UPDATE",Long.class,operation.confirmation());
                try {
                    var blocked=workers.submit(() -> postAs(operation.route(),operation.payload(),maker).andExpect(status().isConflict())
                            .andExpect(jsonPath("$.code").value("RETRY_REQUIRED")));
                    blocked.get(15,TimeUnit.SECONDS);
                } catch (Exception failure) { throw new AssertionError(failure); }
            });
            postAs(operation.route(),operation.payload(),maker).andExpect(status().isOk());
            assertEquals(before,businessState());
        } finally { workers.shutdownNow(); assertTrue(workers.awaitTermination(10,TimeUnit.SECONDS)); }
    }

    @Test void aFailedBusinessTransactionIsNotReportedAsCompleted() throws Exception {
        var operation=operation("SUBMIT"); stageOne(operation);
        SubmissionCreationService target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(verifiedSubmissions);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod(); throw new IllegalStateException("Simulated business rollback");
        }).when(target).createConfirmedSubmission((SubmitRequest)operation.payload(),operation.confirmation());
        String proof=client.proof(operation.confirmation(),maker.session(),maker.token(),"1234");
        var before=businessState();
        assertThrows(IllegalStateException.class,() -> executeProof(operation,proof));
        postAs(operation.route(),operation.payload(),maker).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS")).andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.resultAuthId").value("")).andExpect(jsonPath("$.result").doesNotExist());
        assertEquals(before,businessState());
        assertThrows(PinProtocolException.class,() -> executeProof(operation,proof));
    }

    @Test void aCompletedRecordWithoutAResultFailsClosedInsteadOfExecutingAgain() throws Exception {
        var operation=operation("SUBMIT"); execute(operation);
        jdbc.update("UPDATE CONFIRM_REQUEST SET RESULT_AUTH_ID=NULL WHERE CONFIRM_ID=?",operation.confirmation());
        var before=businessState();
        postAs(operation.route(),operation.payload(),maker).andExpect(status().isConflict());
        assertEquals(before,businessState());
    }

    @ParameterizedTest @ValueSource(strings={"account","service","reference"})
    void changedSubmissionIdentityCannotReuseTheToken(String field) throws Exception {
        var operation=operation("SUBMIT"); execute(operation);
        var original=(SubmitRequest)operation.payload();
        var changed=new SubmitRequest("service".equals(field)?original.getServiceId()+1:original.getServiceId(),
                "account".equals(field)?original.getAccountId()+1:original.getAccountId(),
                "reference".equals(field)?original.getBusinessRef()+"-changed":original.getBusinessRef(),
                original.getAmount(),original.getIdempotencyKey());
        var before=businessState();
        postAs(operation.route(),changed,maker).andExpect(status().isBadRequest());
        assertEquals(before,businessState());
    }

    @Test void resubmitRemarksAndUnsupportedReferenceChangesCannotReuseTheToken() throws Exception {
        var operation=operation("RESUBMIT"); long auth=execute(operation);
        var original=(StartResubmitRequest)operation.payload();
        var before=businessState();
        postAs(operation.route(),new StartResubmitRequest(auth,original.getAmount(),null,original.getIdempotencyKey(),"Different corrections"),maker)
                .andExpect(status().isBadRequest());
        postAs(operation.route(),new StartResubmitRequest(auth,original.getAmount(),"FORBIDDEN-REFERENCE",original.getIdempotencyKey(),original.getRemarks()),maker)
                .andExpect(status().isBadRequest());
        assertEquals(before,businessState());
    }

    @Test void aTokenCannotBeReusedForAnotherAction() throws Exception {
        var operation=operation("RETURN"); long auth=execute(operation);
        var original=(ReturnRequest)operation.payload();
        var before=businessState();
        postAs("/api/confirmations/rejections",new RejectRequest(auth,original.getIdempotencyKey(),original.getRemarks()),checker)
                .andExpect(status().isBadRequest());
        assertEquals(before,businessState());
    }

    @Test void equivalentDecimalFormattingReturnsTheOriginalReference() throws Exception {
        var operation=operation("SUBMIT"); long auth=execute(operation);
        var original=(SubmitRequest)operation.payload();
        var equivalent=new SubmitRequest(original.getServiceId(),original.getAccountId(),original.getBusinessRef(),new BigDecimal("100.0"),original.getIdempotencyKey());
        var before=businessState();
        postAs(operation.route(),equivalent,maker).andExpect(status().isOk()).andExpect(jsonPath("$.result.authId").value(auth));
        assertEquals(before,businessState());
    }

    @Test void automaticallyAuthorisedSubmissionAlsoReturnsItsOriginalReference() throws Exception {
        String originalFlag=jdbc.queryForObject("SELECT AUTO_AUTH_FLAG FROM APP_USER WHERE USER_ID=?",String.class,MAKER);
        try {
            jdbc.update("UPDATE APP_USER SET AUTO_AUTH_FLAG='Y' WHERE USER_ID=?",MAKER);
            jdbc.update("UPDATE APPROVAL_RULE SET AUTO_AUTH_ALLOWED='Y' WHERE RULE_ID=?",fixture.rule());
            var operation=operation("SUBMIT"); long auth=execute(operation);
            assertEquals("A",state(auth));
            assertTrue(assignments(auth).isEmpty());
            assertOriginalResult(operation,auth);
            assertEquals(1,count("SELECT COUNT(*) FROM MC_AUTO_AUTHORIZATION WHERE AUTH_ID=?",auth));
            assertEquals(1,count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?",auth));
        } finally { jdbc.update("UPDATE APP_USER SET AUTO_AUTH_FLAG=? WHERE USER_ID=?",originalFlag,MAKER); }
    }
}
