package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ApproveRequest;
import com.lcode.makerchecker.dto.request.RejectRequest;
import com.lcode.makerchecker.dto.request.ReturnRequest;
import com.lcode.makerchecker.dto.request.StartResubmitRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(PinProofTestSupport.Configuration.class)
class ServiceCoverageOracleTest extends WorkflowOracleTestSupport {
    private static final String CONFIRM = "/api/confirmations";
    private static final BigDecimal LOW = new BigDecimal("100.00");
    private static final BigDecimal HIGH = new BigDecimal("250.00");
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PinProofTestSupport pins;
    @Autowired PostingService posting;

    record ServiceFixture(long entity, long account, long service, long lowRule, long lowSlab,
                          long highRule, long highSlab, Actor maker, Actor checker, Actor higherChecker) { }

    private long insertId(String statement, long... arguments) {
        return jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall(statement)) {
                for (int i = 0; i < arguments.length; i++) call.setLong(i + 1, arguments[i]);
                int output = arguments.length + 1;
                call.registerOutParameter(output, java.sql.Types.NUMERIC);
                call.execute();
                return call.getLong(output);
            }
        });
    }

    private ServiceFixture fixture(String category, String financial, String allowAmount) {
        return transactions.execute(status -> {
            var base = scenario();
            long service = jdbc.queryForObject("SELECT NVL(MAX(SERVICE_ID),0)+1 FROM SERVICES", Long.class);
            jdbc.update("INSERT INTO SERVICES (SERVICE_ID,SERVICE_CODE,SERVICE_NAME,SERVICE_CATEGORY,FINANCIAL_FLAG,AUTH_REQUIRED) VALUES (?,?,?,?,?,'Y')",
                    service, "COVER-" + UUID.randomUUID(), "Service coverage " + category, category, financial);
            if (allowAmount != null) setPolicy(service, allowAmount);
            jdbc.update("UPDATE APPROVAL_RULE SET SERVICE_ID=? WHERE RULE_ID=?", service, base.rule());
            jdbc.update("UPDATE APPROVAL_RULE_SLAB SET MAX_AMOUNT=199.99 WHERE SLAB_ID=?", base.slab());
            long highRule = insertId("BEGIN INSERT INTO APPROVAL_RULE (SERVICE_ID,RULE_NAME,RULE_TYPE,MIN_APPROVERS,ORDERED_FLAG) VALUES (?,'Higher service approval','O',1,'N') RETURNING RULE_ID INTO ?; END;", service);
            jdbc.update("INSERT INTO APPROVAL_RULE_STAGE (RULE_ID,STAGE_ORDER,REQUIRED_ROLE,REQUIRED_COUNT) VALUES (?,1,'MC',1)", highRule);
            long highSlab = insertId("BEGIN INSERT INTO APPROVAL_RULE_SLAB (RULE_ID,ACCOUNT_ID,MIN_AMOUNT) VALUES (?,?,200) RETURNING SLAB_ID INTO ?; END;", highRule, base.account());
            return new ServiceFixture(base.entity(), base.account(), service, base.rule(), base.slab(), highRule, highSlab,
                    actor(MAKER, base.entity()), actor(FIRST, base.entity()), actor(COMBINED, base.entity()));
        });
    }

    private void setPolicy(long service, String allowAmount) {
        jdbc.update("INSERT INTO MC_SERVICE_RESUBMIT_POLICY (SERVICE_ID,AMOUNT_EDITABLE) VALUES (?,?)", service, allowAmount);
    }

    private String key() { return UUID.randomUUID().toString(); }

    private ResultActions postAs(Actor actor, String path, Object payload) throws Exception {
        var request = post(path).cookie(new Cookie("MC_SESSION", actor.token())).header("X-Session-Id", actor.session());
        if (payload != null) request.contentType("application/json").content(json.writeValueAsString(payload));
        return mvc.perform(request);
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }

    private long start(Actor actor, String path, Object payload) throws Exception {
        return body(postAs(actor, path, payload).andExpect(status().isCreated())).get("confirmId").asLong();
    }

    private String verify(Actor actor, long id, String path, String otpSuffix, String oneSuffix) throws Exception {
        JsonNode issued = body(postAs(actor, path + "/" + id + otpSuffix, null).andExpect(status().isOk()));
        Map<String,Object> stageOne = issued.has("demoOtp")
                ? Map.of("confirmId", id, "otp", issued.get("demoOtp").asString()) : Map.of("confirmId", id);
        postAs(actor, path + "/" + id + oneSuffix, stageOne).andExpect(status().isOk()).andExpect(jsonPath("$.currentStage").value(1));
        pins.enrollIfNeeded(actor.session(), actor.token(), "1234");
        return pins.proof(id, actor.session(), actor.token(), "1234");
    }

    private long submit(ServiceFixture fixture, String ref, BigDecimal amount) throws Exception {
        var payload = new SubmitRequest(fixture.service(), fixture.account(), ref, amount, key());
        long id = start(fixture.maker(), CONFIRM, payload);
        String proof = verify(fixture.maker(), id, CONFIRM, "/otp", "/stage-one");
        return body(postAs(fixture.maker(), CONFIRM + "/" + id + "/stage-two",
                Map.of("confirmId", id, "submission", payload, "tpin", proof))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("P"))).get("authId").asLong();
    }

    private void completeAction(Actor actor, String route, Object payload) throws Exception {
        String path = CONFIRM + "/" + route;
        long id = start(actor, path, payload);
        String proof = verify(actor, id, path, "/otp", "/stage-one");
        postAs(actor, path + "/" + id + "/stage-two", Map.of("tpin", proof))
                .andExpect(status().isOk()).andExpect(jsonPath("$.successful").value(true));
    }

    private long returned(ServiceFixture fixture, String ref, BigDecimal amount) throws Exception {
        long auth = submit(fixture, ref, amount);
        completeAction(fixture.checker(), "returns", new ReturnRequest(auth, key(), "Please correct this service request"));
        assertEquals("Q", state(auth));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
        return auth;
    }

    private StartResubmitRequest correction(long auth, BigDecimal amount) {
        return new StartResubmitRequest(auth, amount, null, key(), "Corrected the original request");
    }

    @ParameterizedTest @ValueSource(strings = {"BULK", "FILE", "SALARY", "BENEFICIARY", "NON_FINANCIAL"})
    void serviceReferenceCompletesTheSharedWorkflow(String category) throws Exception {
        boolean financial = !"NON_FINANCIAL".equals(category);
        var fixture = fixture(category, financial ? "Y" : "N", financial ? "Y" : "N");
        BigDecimal originalAmount = financial ? LOW : BigDecimal.ZERO;
        String ref = category + "-WHOLE-" + key();
        long auth = returned(fixture, ref, originalAmount);
        assertEquals(ref, snapshot(auth).get("BUSINESS_REF"));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH WHERE SERVICE_ID=? AND BUSINESS_REF=?", fixture.service(), ref));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_CHAT WHERE ITERATION_ID=? AND MESSAGE_TYPE='RETURN'", iteration(auth)));
        long firstIteration = iteration(auth);
        assertTrue(assignments(auth).stream().noneMatch(row -> "P".equals(row.get("QUEUE_STATUS"))));
        chat.postMessage(auth, fixture.maker().session(), fixture.maker().token(), "I will correct the original request", "127.0.0.1", "SERVICE_COVERAGE_TEST");
        assertEquals(2, chat.getMessages(auth, fixture.checker().session(), fixture.checker().token()).size());
        assertEquals(ref, ((Map<?,?>) workspace.detail(fixture.maker().session(), fixture.maker().token(), auth).get("request")).get("BUSINESS_REF"));
        if (!financial) {
            postAs(fixture.maker(), CONFIRM + "/resubmissions", correction(auth, HIGH)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("RESUBMIT_AMOUNT_NOT_EDITABLE"));
        }
        completeAction(fixture.maker(), "resubmissions", correction(auth, financial ? HIGH : BigDecimal.ZERO));
        assertEquals("P", state(auth));
        assertEquals(2, count("SELECT COUNT(*) FROM CORPAUTH_ITERATION WHERE AUTH_ID=?", auth));
        assertEquals(2, count("SELECT ITER_SL FROM CORPAUTH WHERE AUTH_ID=?", auth));
        assertEquals(0, count("SELECT COMP_STEPS FROM CORPAUTH WHERE AUTH_ID=?", auth));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH WHERE AUTH_ID=? AND SERVICE_ID=? AND ACCOUNT_ID=? AND BUSINESS_REF=? AND RULE_SL=? AND DTL_SL=? AND AMOUNT=?",
                auth, fixture.service(), fixture.account(), ref, financial ? fixture.highRule() : fixture.lowRule(),
                financial ? fixture.highSlab() : fixture.lowSlab(), financial ? HIGH : BigDecimal.ZERO));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_CHAT WHERE ITERATION_ID=? AND MESSAGE_TYPE='RETURN'", firstIteration));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_CHAT WHERE ITERATION_ID=? AND MESSAGE_TYPE='RESUBMIT'", iteration(auth)));
        if (financial) {
            assertEquals(1, assignments(auth).size());
            assertEquals(COMBINED, assignments(auth).getFirst().get("CHECKER_ID"));
        }
        Actor approver = financial ? fixture.higherChecker() : fixture.checker();
        long approve = start(approver, CONFIRM + "/approvals", new ApproveRequest(auth, key()));
        String proof = verify(approver, approve, CONFIRM, "/approval-otp", "/approval-stage-one");
        postAs(approver, CONFIRM + "/" + approve + "/approval-stage-two", Map.of("tpin", proof))
                .andExpect(status().isOk()).andExpect(jsonPath("$.successful").value(true));
        assertEquals("A", state(auth));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
        assertEquals("SUCCESS", posting.postApproved(auth, key()).status());
        assertEquals("SUCCESS", posting.postApproved(auth, key()).status());
        assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", auth));
    }

    @ParameterizedTest @ValueSource(strings = {"BULK", "FILE", "SALARY", "BENEFICIARY", "NON_FINANCIAL"})
    void serviceReferenceCanAlsoBeRejectedWithoutPosting(String category) throws Exception {
        boolean financial = !"NON_FINANCIAL".equals(category);
        var fixture = fixture(category, financial ? "Y" : "N", null);
        String ref = category + "-REJECT-" + key();
        long auth = submit(fixture, ref, financial ? LOW : BigDecimal.ZERO);
        completeAction(fixture.checker(), "rejections", new RejectRequest(auth, key(), "Reject this service request"));
        assertEquals("R", state(auth));
        assertEquals(ref, snapshot(auth).get("BUSINESS_REF"));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
    }

    @Test void immutableFieldsAndForbiddenAmountAreRejectedAtHttpAndDatabaseBoundaries() throws Exception {
        var fixture = fixture("FILE", "Y", "N");
        long auth = returned(fixture, "FILE-" + key(), LOW);
        var before = snapshot(auth);
        postAs(fixture.maker(), CONFIRM + "/resubmissions", correction(auth, HIGH)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RESUBMIT_AMOUNT_NOT_EDITABLE"));
        postAs(fixture.maker(), CONFIRM + "/resubmissions", new StartResubmitRequest(auth, LOW, "DIFFERENT-FILE", key(), "Do not replace this reference"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RESUBMIT_REFERENCE_NOT_EDITABLE"));
        for (String field : new String[]{"accountId", "serviceId", "fileItemId"}) {
            postAs(fixture.maker(), CONFIRM + "/resubmissions", Map.of("authId", auth, "amount", LOW,
                    "idempotencyKey", key(), "remarks", "Do not change an unsupported field", field, 123))
                    .andExpect(status().isBadRequest());
        }
        transactions.executeWithoutResult(status -> {
            assertSqlDenied(() -> as(fixture.maker(), () -> resubmits.resubmitRequest(fixture.maker().session(), auth, "DIFFERENT-FILE", LOW, key())), 20306);
            assertSqlDenied(() -> as(fixture.maker(), () -> resubmits.resubmitRequest(fixture.maker().session(), auth, null, HIGH, key())), 20305);
        });
        assertEquals(before, snapshot(auth));
        completeAction(fixture.maker(), "resubmissions", correction(auth, LOW));
        assertEquals("P", state(auth));
    }

    @Test void policyChangedAfterPinChallengeStillStopsResubmission() throws Exception {
        var fixture = fixture("SALARY", "Y", "Y");
        long auth = returned(fixture, "SALARY-" + key(), LOW);
        String path = CONFIRM + "/resubmissions";
        long id = start(fixture.maker(), path, correction(auth, HIGH));
        String proof = verify(fixture.maker(), id, path, "/otp", "/stage-one");
        jdbc.update("UPDATE MC_SERVICE_RESUBMIT_POLICY SET AMOUNT_EDITABLE='N' WHERE SERVICE_ID=?", fixture.service());
        var before = snapshot(auth);
        postAs(fixture.maker(), path + "/" + id + "/stage-two", Map.of("tpin", proof)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RESUBMIT_AMOUNT_NOT_EDITABLE"));
        assertEquals(before, snapshot(auth));
        assertEquals(1, count("SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID=?", id));
    }

    @Test void disablingApprovalForAServiceStopsResubmission() throws Exception {
        var fixture = fixture("BULK", "Y", null);
        long auth = returned(fixture, "BULK-" + key(), LOW);
        jdbc.update("UPDATE SERVICES SET AUTH_REQUIRED='N' WHERE SERVICE_ID=?", fixture.service());
        var before = snapshot(auth);
        postAs(fixture.maker(), CONFIRM + "/resubmissions", correction(auth, LOW)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESUBMIT_SERVICE_UNAVAILABLE"));
        transactions.executeWithoutResult(status -> assertSqlDenied(
                () -> as(fixture.maker(), () -> resubmits.resubmitRequest(fixture.maker().session(), auth, null, LOW, key())), 20307));
        assertEquals(before, snapshot(auth));
    }

    @Test void aServiceNotMarkedForApprovalDoesNotEnterTheWorkflow() throws Exception {
        var fixture = fixture("NON_FINANCIAL", "N", null);
        jdbc.update("UPDATE SERVICES SET AUTH_REQUIRED='N' WHERE SERVICE_ID=?", fixture.service());
        String ref = "NOT-AUTH-REQUIRED-" + key();
        var payload = new SubmitRequest(fixture.service(), fixture.account(), ref, BigDecimal.ZERO, key());
        long id = start(fixture.maker(), CONFIRM, payload);
        String proof = verify(fixture.maker(), id, CONFIRM, "/otp", "/stage-one");
        postAs(fixture.maker(), CONFIRM + "/" + id + "/stage-two", Map.of("confirmId", id, "submission", payload, "tpin", proof))
                .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTH WHERE SERVICE_ID=? AND BUSINESS_REF=?", fixture.service(), ref));
    }
}
