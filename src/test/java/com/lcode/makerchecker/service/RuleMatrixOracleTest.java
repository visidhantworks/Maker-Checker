package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.SubmitRequest;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@Transactional
class RuleMatrixOracleTest extends WorkflowOracleTestSupport {
    private Scenario configured(String type, String order) {
        return scenario(type, order, "M".equals(type) ? 2 : 1, "C".equals(type)
                ? List.of(new StageSpec("MC", 1), new StageSpec("C", 1))
                : List.of(new StageSpec("S".equals(type) ? "MC" : "C", 1)));
    }

    @ParameterizedTest
    @CsvSource({"O,N,3,1", "S,N,1,1", "M,N,3,2", "A,N,3,3", "C,Y,4,2", "C,N,4,2"})
    void eachRuleBuildsTheCorrectQueueAndApprovesOnlyAtItsThreshold(String type, String ordered, int queueSize, int required) {
        Scenario scenario = configured(type, ordered);
        long auth = submit(scenario);
        assertEquals(queueSize, assignments(auth).size());
        assertTrue(assignments(auth).stream().noneMatch(row -> MAKER.equals(row.get("CHECKER_ID"))));
        assertEquals(required, count("SELECT SUM(REQUIRED_COUNT) FROM MC_ITERATION_STAGE WHERE ITERATION_ID=?", iteration(auth)));
        assertEquals("C".equals(type) ? 3 : queueSize, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='SUBMISSION_PENDING'", auth));
        List<String> order = switch (type) {
            case "S" -> List.of(COMBINED);
            case "M" -> List.of(FIRST, COMBINED);
            case "A" -> List.of(FIRST, COMBINED, THIRD);
            case "C" -> "Y".equals(ordered) ? List.of(COMBINED, FIRST) : List.of(FIRST, COMBINED);
            default -> List.of(FIRST);
        };
        for (int index = 0; index < order.size(); index++) {
            approve(actor(order.get(index), scenario.entity()), auth);
            assertEquals(index == order.size() - 1 ? "A" : "P", state(auth));
            assertEquals(index == order.size() - 1 ? 1 : 0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
        }
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTHQ WHERE ITERATION_ID=? AND QUEUE_STATUS='P'", iteration(auth)));
        assertEquals(order.size(), count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='A'", iteration(auth)));
        assertEquals(order.size(), count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='A'", iteration(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='FINAL_APPROVAL'", auth));
    }

    @ParameterizedTest @ValueSource(strings = {"blocked", "entity-unlinked", "account-unlinked", "viewer", "maker-only"})
    void ineligibleUsersAndTheMakerAreExcludedFromRouting(String condition) {
        Scenario scenario = configured("O", "N");
        switch (condition) {
            case "blocked" -> jdbc.update("UPDATE APP_USER SET USER_STATUS='L' WHERE USER_ID=?", THIRD);
            case "entity-unlinked" -> jdbc.update("UPDATE USER_ENTITY SET ACTIVE_FLAG='N' WHERE ENTITY_ID=? AND USER_ID=?", scenario.entity(), THIRD);
            case "account-unlinked" -> jdbc.update("UPDATE USER_ACCOUNT_ROLE SET ACTIVE_FLAG='N' WHERE ACCOUNT_ID=? AND USER_ID=?", scenario.account(), THIRD);
            case "viewer" -> onlyRole(scenario.account(), THIRD, "V");
            case "maker-only" -> onlyRole(scenario.account(), THIRD, "M");
            default -> fail("Unknown fixture condition");
        }
        long auth = submit(scenario);
        assertEquals(2, assignments(auth).size());
        assertTrue(assignments(auth).stream().noneMatch(row -> List.of(MAKER, THIRD).contains(row.get("CHECKER_ID"))));
        assertEquals(2, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='SUBMISSION_PENDING'", auth));
    }

    @ParameterizedTest @CsvSource({"0.00,1", "99.99,1", "100.00,2", "1000000.00,2"})
    void inclusiveSlabBoundariesSelectExactlyOneRule(String amount, int required) {
        Scenario scenario = configured("O", "N");
        jdbc.update("UPDATE APPROVAL_RULE_SLAB SET MAX_AMOUNT=99.99 WHERE SLAB_ID=?", scenario.slab());
        long higher = jdbc.queryForObject("SELECT MAX(RULE_ID)+1 FROM APPROVAL_RULE", Long.class);
        jdbc.update("INSERT INTO APPROVAL_RULE (RULE_ID,SERVICE_ID,RULE_NAME,RULE_TYPE,MIN_APPROVERS,ORDERED_FLAG) VALUES (?,?,'Higher test slab','M',2,'N')", higher, scenario.service());
        jdbc.update("INSERT INTO APPROVAL_RULE_STAGE (STAGE_ID,RULE_ID,STAGE_ORDER,REQUIRED_ROLE,REQUIRED_COUNT) SELECT MAX(STAGE_ID)+1,?,1,'C',1 FROM APPROVAL_RULE_STAGE", higher);
        jdbc.update("INSERT INTO APPROVAL_RULE_SLAB (SLAB_ID,RULE_ID,ACCOUNT_ID,MIN_AMOUNT) SELECT MAX(SLAB_ID)+1,?,?,100 FROM APPROVAL_RULE_SLAB", higher, scenario.account());
        long auth = submit(scenario, actor(MAKER, scenario.entity()), new BigDecimal(amount));
        assertEquals(required == 1 ? scenario.rule() : higher, jdbc.queryForObject("SELECT RULE_SL FROM CORPAUTH WHERE AUTH_ID=?", Long.class, auth));
        assertEquals(required, count("SELECT REQUIRED_COUNT FROM MC_ITERATION_STAGE WHERE ITERATION_ID=?", iteration(auth)));
    }

    @ParameterizedTest @ValueSource(strings = {"insufficient-M", "insufficient-custom", "empty-all", "missing-stage", "multiple-single-stages"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void invalidRoutingRollsBackTheWholeSubmission(String mode) {
        Scenario scenario = transactions.execute(status -> {
            Scenario fixture = switch (mode) {
                case "insufficient-M" -> scenario("M", "N", 4, List.of(new StageSpec("C", 1)));
                case "insufficient-custom" -> scenario("C", "Y", 1, List.of(new StageSpec("C", 4)));
                case "empty-all" -> configured("A", "N");
                case "missing-stage" -> scenario("O", "N", 1, List.of());
                default -> scenario("S", "N", 1, List.of(new StageSpec("MC", 1), new StageSpec("C", 1)));
            };
            if ("empty-all".equals(mode)) for (String user : List.of(FIRST, COMBINED, THIRD)) onlyRole(fixture.account(), user, "V");
            actor(MAKER, fixture.entity());
            return fixture;
        });
        String reference = "MATRIX-FAIL-" + UUID.randomUUID();
        var before = totals();
        assertSqlDenied(() -> transactions.execute(status -> as(actor(MAKER, scenario.entity()), () ->
                submissions.createPendingSubmission(new SubmitRequest(scenario.service(), scenario.account(), reference, new BigDecimal("100.00"), UUID.randomUUID().toString())))), 20302, 20303);
        assertEquals(before, totals());
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF=?", reference));
    }

    @Test void orderedStageCannotActEarlyButUnorderedStageCan() {
        Scenario ordered = configured("C", "Y");
        long auth = submit(ordered);
        Actor secondStage = actor(FIRST, ordered.entity());
        assertTrue(queue.getPendingQueue(secondStage.session(), secondStage.token()).isEmpty());
        var before = snapshot(auth);
        assertSqlDenied(() -> approve(secondStage, auth), 1403);
        assertEquals(before, snapshot(auth));
        approve(actor(COMBINED, ordered.entity()), auth);
        assertEquals(1, queue.getPendingQueue(secondStage.session(), secondStage.token()).size());
        approve(secondStage, auth);
        assertEquals("A", state(auth));
    }

    @Test void roleRevocationAfterRoutingPreventsAnApprovalImmediately() {
        Scenario scenario = configured("O", "N");
        long auth = submit(scenario);
        Actor checker = actor(FIRST, scenario.entity());
        onlyRole(scenario.account(), FIRST, "V");
        var before = snapshot(auth);
        assertSqlDenied(() -> approve(checker, auth), 20110);
        assertThrows(SecurityException.class, () -> queue.getPendingQueue(checker.session(), checker.token()));
        assertEquals(before, snapshot(auth));
    }

    @Test void inFlightRequirementsAreNotRewrittenByLaterRuleChanges() {
        Scenario scenario = configured("M", "N");
        long auth = submit(scenario);
        var original = jdbc.queryForList("SELECT * FROM MC_ITERATION_STAGE WHERE ITERATION_ID=?", iteration(auth));
        jdbc.update("UPDATE APPROVAL_RULE SET MIN_APPROVERS=3 WHERE RULE_ID=?", scenario.rule());
        jdbc.update("UPDATE APPROVAL_RULE_STAGE SET REQUIRED_COUNT=3 WHERE RULE_ID=?", scenario.rule());
        approve(actor(FIRST, scenario.entity()), auth);
        assertEquals("P", state(auth));
        approve(actor(COMBINED, scenario.entity()), auth);
        assertEquals("A", state(auth));
        assertEquals(original, jdbc.queryForList("SELECT * FROM MC_ITERATION_STAGE WHERE ITERATION_ID=?", iteration(auth)));
    }

    @ParameterizedTest @CsvSource({"O,N", "S,N", "M,N", "A,N", "C,Y", "C,N"})
    void resubmissionRebuildsEachRuleFromZeroAndPreservesTheOldIteration(String type, String ordered) {
        Scenario scenario = configured(type, ordered);
        long auth = submit(scenario);
        long oldIteration = iteration(auth);
        var original = jdbc.queryForList("SELECT * FROM MC_ITERATION_STAGE WHERE ITERATION_ID=? ORDER BY STAGE_ORDER", oldIteration);
        if (List.of("M", "A").contains(type)) approve(actor(FIRST, scenario.entity()), auth);
        returnToMaker(actor(COMBINED, scenario.entity()), auth);
        Actor maker = actor(MAKER, scenario.entity());
        as(maker, () -> resubmits.resubmitRequest(maker.session(), auth, null, new BigDecimal("100.00"), UUID.randomUUID().toString()));
        assertEquals("P", state(auth));
        assertEquals(2, count("SELECT ITER_SL FROM CORPAUTH WHERE AUTH_ID=?", auth));
        assertEquals(0, count("SELECT COMP_STEPS FROM CORPAUTH WHERE AUTH_ID=?", auth));
        assertEquals(0, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='A'", iteration(auth)));
        assertTrue(assignments(auth).stream().allMatch(row -> "P".equals(row.get("QUEUE_STATUS"))));
        assertEquals(original, jdbc.queryForList("SELECT * FROM MC_ITERATION_STAGE WHERE ITERATION_ID=? ORDER BY STAGE_ORDER", oldIteration));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='Q'", oldIteration));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
    }

    private Map<String,Object> totals() {
        return jdbc.queryForMap("SELECT (SELECT COUNT(*) FROM CORPAUTH) REQUESTS,(SELECT COUNT(*) FROM CORPAUTH_ITERATION) ITERATIONS,(SELECT COUNT(*) FROM CORPAUTH_AUDIT) AUDITS,(SELECT COUNT(*) FROM CORPAUTHQ) QUEUES,(SELECT COUNT(*) FROM MC_ITERATION_STAGE) STAGES,(SELECT COUNT(*) FROM NOTIFICATION) NOTICES FROM DUAL");
    }
}
