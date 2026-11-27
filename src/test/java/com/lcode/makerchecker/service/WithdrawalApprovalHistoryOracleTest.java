package com.lcode.makerchecker.service;

import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class WithdrawalApprovalHistoryOracleTest extends WorkflowOracleTestSupport {
    @Autowired MockMvc mvc;
    private Scenario fixture;
    private Actor maker;
    private Actor approver;
    private Actor returningChecker;

    @BeforeEach void prepare() {
        transactions.executeWithoutResult(status -> {
            fixture = scenario("M", "N", 2, List.of(new StageSpec("C", 2)));
            maker = actor(MAKER, fixture.entity());
            approver = actor(FIRST, fixture.entity());
            returningChecker = actor(THIRD, fixture.entity());
        });
    }

    @Test void aPartialApprovalInTheReturnedIterationBlocksWithdrawal() {
        long auth = returnedRequest(true);
        var before = snapshot(auth);

        assertSqlDenied(() -> withdrawal.withdraw(maker.session(), maker.token(), auth, key()), 20148);
        assertEquals(before, snapshot(auth));
        assertEquals("Q", state(auth));
    }

    @Test void resubmittingDoesNotEraseApprovalHistoryForWithdrawal() throws Exception {
        long auth = returnedRequest(true);
        long previousIteration = iteration(auth);
        resubmitAndReturn(auth);
        long currentIteration = iteration(auth);
        assertNotEquals(previousIteration, currentIteration);
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='A'", previousIteration));
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='A'", currentIteration));
        var before = snapshot(auth);

        postWithdrawal(auth).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WITHDRAW_REFUSED_AFTER_APPROVAL"))
                .andExpect(jsonPath("$.message").value("You cannot withdraw a request after its first approval."));
        assertEquals(before, snapshot(auth));
    }

    @Test void aLegacyApprovalRecordedOnlyInAuditAlsoBlocksWithdrawal() {
        long auth = transactions.execute(status -> {
            long id = submit(fixture);
            jdbc.update("""
                    INSERT INTO CORPAUTH_AUDIT (ITERATION_ID, ACTOR_ID, ACTION_CODE, REMARKS)
                    VALUES (?, ?, 'A', 'Imported approval history')
                    """, iteration(id), approver.user());
            returnToMaker(returningChecker, id);
            return id;
        });
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='A'", iteration(auth)));
        var before = snapshot(auth);

        assertSqlDenied(() -> withdrawal.withdraw(maker.session(), maker.token(), auth, key()), 20148);
        assertEquals(before, snapshot(auth));
    }

    @Test void theMakerCanStillWithdrawAfterReturnsWithNoApproval() throws Exception {
        long auth = returnedRequest(false);
        resubmitAndReturn(auth);

        postWithdrawal(auth).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("X"));
        assertEquals("X", state(auth));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='W'", iteration(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='W'", iteration(auth)));
    }

    private long returnedRequest(boolean approveFirst) {
        return transactions.execute(status -> {
            long auth = submit(fixture);
            if (approveFirst) {
                approve(approver, auth);
                assertEquals("P", state(auth));
            }
            returnToMaker(returningChecker, auth);
            assertEquals("Q", state(auth));
            return auth;
        });
    }

    private void resubmitAndReturn(long auth) {
        transactions.executeWithoutResult(status -> {
            as(maker, () -> resubmits.resubmitRequest(maker.session(), auth, null, new BigDecimal("100.00"), key()));
            returnToMaker(returningChecker, auth);
        });
    }

    private ResultActions postWithdrawal(long auth) throws Exception {
        return mvc.perform(post("/api/authorizations/{authId}/withdraw", auth)
                .cookie(new Cookie("MC_SESSION", maker.token())).header("X-Session-Id", maker.session())
                .param("idempotencyKey", key()));
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
