package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ReturnRequest;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(PinProofTestSupport.Configuration.class)
class ScheduledReturnOracleTest extends WorkflowOracleTestSupport {
    private static final String PATH = "/api/confirmations/returns";
    private static final String REMARKS = "Please correct the scheduled request";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PinProofTestSupport pins;
    private Actor checker;
    private long auth;

    @BeforeEach void preparePendingRequest() {
        transactions.executeWithoutResult(status -> {
            var fixture = scenario();
            checker = actor(FIRST, fixture.entity());
            auth = submit(fixture, actor(MAKER, fixture.entity()), new BigDecimal("100.00"));
        });
    }

    private void schedule(String timing) {
        String expression = switch (timing) {
            case "past" -> "LOCALTIMESTAMP - INTERVAL '1' MINUTE";
            case "due" -> "LOCALTIMESTAMP";
            case "future" -> "LOCALTIMESTAMP + INTERVAL '5' MINUTE";
            case "none" -> "NULL";
            default -> throw new IllegalArgumentException("Unknown fixture schedule");
        };
        jdbc.update("UPDATE CORPAUTH SET SCHEDULED_AT=" + expression + " WHERE AUTH_ID=?", auth);
    }

    private void useLastIteration(boolean last) {
        if (!last) return;
        transactions.executeWithoutResult(status -> {
            int max = count("SELECT TO_NUMBER(CONFIG_VALUE) FROM WORKFLOW_CONFIG WHERE CONFIG_KEY='MAX_ITERATIONS'");
            jdbc.update("UPDATE CORPAUTH_ITERATION SET ITERATION_NO=? WHERE ITERATION_ID=?", max, iteration(auth));
            jdbc.update("UPDATE CORPAUTH SET ITER_SL=? WHERE AUTH_ID=?", max, auth);
        });
    }

    private ReturnRequest request() {
        return new ReturnRequest(auth, UUID.randomUUID().toString(), REMARKS);
    }

    private ResultActions postAsChecker(String path, Object body) throws Exception {
        var request = post(path).cookie(new Cookie("MC_SESSION", checker.token())).header("X-Session-Id", checker.session());
        if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
        return mvc.perform(request);
    }

    private long begin(ReturnRequest request) throws Exception {
        var response = postAsChecker(PATH, request).andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsString()).get("confirmId").asLong();
    }

    private void stageOne(long confirm) throws Exception {
        postAsChecker(PATH + "/" + confirm + "/stage-one", Map.of("confirmId", confirm))
                .andExpect(status().isOk()).andExpect(jsonPath("$.currentStage").value(1));
    }

    private String pinProof(long confirm) {
        pins.enrollIfNeeded(checker.session(), checker.token(), "1234");
        return pins.proof(confirm, checker.session(), checker.token(), "1234");
    }

    private void assertCutoff(ResultActions result) throws Exception {
        result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(ScheduledReturnException.CODE));
    }

    @ParameterizedTest @ValueSource(strings = {"past", "due"})
    void cannotStartReturnAfterTheCutoff(String timing) throws Exception {
        schedule(timing);
        var before = snapshot(auth);
        assertCutoff(postAsChecker(PATH, request()));
        assertEquals(before, snapshot(auth));
    }

    @Test void cannotResumeOrVerifyAConfirmationAfterTheCutoff() throws Exception {
        schedule("future");
        var request = request();
        long confirm = begin(request);
        schedule("past");
        var before = snapshot(auth);
        assertCutoff(postAsChecker(PATH, request));
        assertCutoff(postAsChecker(PATH + "/" + confirm + "/otp", null));
        assertCutoff(postAsChecker(PATH + "/" + confirm + "/stage-one", Map.of("confirmId", confirm)));
        assertEquals(0, count("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", confirm));
        assertEquals(before, snapshot(auth));
    }

    @Test void cannotIssueAPinChallengeForAnOverdueReturn() throws Exception {
        schedule("future");
        long confirm = begin(request());
        stageOne(confirm);
        schedule("past");
        assertCutoff(postAsChecker("/api/confirmations/" + confirm + "/pin-challenge", Map.of("clientNonce", tokens.generateToken())));
        assertEquals(0, count("SELECT COUNT(*) FROM PIN_CHALLENGE WHERE CONFIRM_ID=?", confirm));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void stageTwoRechecksAfterPinChallengeIncludingTheLastIteration(boolean last) throws Exception {
        useLastIteration(last);
        schedule("future");
        long confirm = begin(request());
        stageOne(confirm);
        String proof = pinProof(confirm);
        schedule("past");
        var before = snapshot(auth);
        assertCutoff(postAsChecker(PATH + "/" + confirm + "/stage-two", Map.of("tpin", proof)));
        assertEquals(1, count("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", confirm));
        assertEquals(before, snapshot(auth));
        assertNull(jdbc.queryForObject("SELECT RETURNED_AT FROM CORPAUTH WHERE AUTH_ID=?", java.sql.Timestamp.class, auth));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void directOracleReturnRefusesBothOverdueOutcomes(boolean last) {
        useLastIteration(last);
        schedule("past");
        var before = snapshot(auth);
        var queueBefore = assignments(auth);
        transactions.executeWithoutResult(status -> assertSqlDenied(() -> returnToMaker(checker, auth), 20301));
        assertEquals(before, snapshot(auth));
        assertEquals(queueBefore, assignments(auth));
    }

    @ParameterizedTest @CsvSource({"none, false, Q", "future, false, Q", "future, true, R"})
    void validReturnsStillWorkAndTheCompletedResultCanBeRetrieved(String timing, boolean last, String expected) throws Exception {
        useLastIteration(last);
        schedule(timing);
        var request = request();
        long confirm = begin(request);
        stageOne(confirm);
        postAsChecker(PATH + "/" + confirm + "/stage-two", Map.of("tpin", pinProof(confirm)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.successful").value(true));
        assertEquals(expected, state(auth));
        schedule("past");
        var before = snapshot(auth);
        postAsChecker(PATH, request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
        assertEquals(before, snapshot(auth));
    }

    @Test void ordinaryRejectIsNotAffectedByTheReturnRestriction() {
        schedule("past");
        transactions.executeWithoutResult(status -> reject(checker, auth));
        assertEquals("R", state(auth));
    }
}
