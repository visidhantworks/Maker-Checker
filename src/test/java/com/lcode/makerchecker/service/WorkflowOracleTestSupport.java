package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.repository.*;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "makerchecker.workflow.jobs-enabled=false")
@ActiveProfiles("dev")
@ContextConfiguration(initializers = BackgroundJobSchedulingOracleTest.IsolatedDatabase.class)
abstract class WorkflowOracleTestSupport {
    static final String MAKER = "TEST_MAKER_001";
    static final String FIRST = "TEST_CHECKER_001";
    static final String COMBINED = "TEST_CHECKER_002";
    static final String THIRD = "TEST_ADMIN_001";
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    @Autowired TrustedContextTransactionService context;
    @Autowired SubmissionCreationService submissions;
    @Autowired ApprovalWorkflowRepository approvals;
    @Autowired ReturnWorkflowRepository returns;
    @Autowired RejectWorkflowRepository rejects;
    @Autowired ResubmitWorkflowRepository resubmits;
    @Autowired WorkspaceService workspace;
    @Autowired CheckerQueueService queue;
    @Autowired ChatService chat;
    @Autowired WithdrawalService withdrawal;
    @Autowired CheckerNotificationService notifications;
    TransactionTemplate transactions;
    private final Map<String, Actor> actors = new HashMap<>();
    private final List<Long> fixtureEntities = new ArrayList<>();

    record Actor(String user, long session, String token) { }
    record StageSpec(String role, int count) { }
    record Scenario(long entity, long account, long rule, long slab, long service) { }

    @BeforeEach void requireDisposableDatabase() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL", String.class).startsWith("MC_LOAD_"));
        transactions = new TransactionTemplate(manager);
    }

    @AfterEach void retireOnlyTheFixtureEntityAssignments() {
        // Keep committed audit/history, but do not make existing users shared tenants
        // for unrelated tests such as entity-scoped account unlock.
        if (transactions == null || fixtureEntities.isEmpty()) return;
        transactions.executeWithoutResult(status -> {
            for (long entity : fixtureEntities) {
                jdbc.update("UPDATE USER_ENTITY SET ACTIVE_FLAG='N' WHERE ENTITY_ID=?", entity);
            }
        });
    }

    Scenario scenario(String type, String ordered, int minimum, List<StageSpec> stages) {
        long entity = jdbc.queryForObject("SELECT NVL(MAX(ENTITY_ID),0)+1 FROM CORPORATE_ENTITY", Long.class);
        jdbc.update("INSERT INTO CORPORATE_ENTITY (ENTITY_ID,ENTITY_CODE,ENTITY_NAME,CUSTOMER_CODE) VALUES (?,?,'Isolated workflow tests',?)", entity, "E" + UUID.randomUUID(), "C" + UUID.randomUUID());
        fixtureEntities.add(entity);
        jdbc.update("INSERT INTO ENTITY_WORKFLOW_CONFIG (ENTITY_ID,CONFIG_KEY,CONFIG_VALUE) SELECT ?,CONFIG_KEY,CONFIG_VALUE FROM ENTITY_WORKFLOW_CONFIG WHERE ENTITY_ID=1", entity);
        for (String user : List.of(MAKER, FIRST, COMBINED, THIRD)) {
            jdbc.update("INSERT INTO USER_ENTITY (USER_ENTITY_ID,USER_ID,ENTITY_ID) SELECT NVL(MAX(USER_ENTITY_ID),0)+1,?,? FROM USER_ENTITY", user, entity);
        }
        long account = jdbc.queryForObject("SELECT NVL(MAX(ACCOUNT_ID),0)+1 FROM CORPORATE_ACCOUNT", Long.class);
        jdbc.update("INSERT INTO CORPORATE_ACCOUNT (ACCOUNT_ID,ENTITY_ID,ACCOUNT_REF,ACCOUNT_TYPE) VALUES (?,?,?,'CURRENT')", account, entity, "W" + UUID.randomUUID());
        long service = jdbc.queryForObject("SELECT MIN(SERVICE_ID) FROM SERVICES WHERE ACTIVE_FLAG='Y' AND AUTH_REQUIRED='Y'", Long.class);
        long rule = jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("BEGIN INSERT INTO APPROVAL_RULE (SERVICE_ID,RULE_NAME,RULE_TYPE,MIN_APPROVERS,ORDERED_FLAG) VALUES (?,'Isolated test rule',?,?,?) RETURNING RULE_ID INTO ?; END;")) {
                call.setLong(1, service); call.setString(2, type); call.setInt(3, minimum); call.setString(4, ordered);
                call.registerOutParameter(5, java.sql.Types.NUMERIC); call.execute(); return call.getLong(5);
            }
        });
        long slab = jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("BEGIN INSERT INTO APPROVAL_RULE_SLAB (RULE_ID,ACCOUNT_ID,MIN_AMOUNT) VALUES (?,?,0) RETURNING SLAB_ID INTO ?; END;")) {
                call.setLong(1, rule); call.setLong(2, account); call.registerOutParameter(3, java.sql.Types.NUMERIC);
                call.execute(); return call.getLong(3);
            }
        });
        int order = 1;
        for (StageSpec stage : stages) {
            jdbc.update("INSERT INTO APPROVAL_RULE_STAGE (RULE_ID,STAGE_ORDER,REQUIRED_ROLE,REQUIRED_COUNT) VALUES (?,?,?,?)", rule, order++, stage.role(), stage.count());
        }
        role(account, MAKER, "MC");
        role(account, FIRST, "C");
        role(account, COMBINED, "MC");
        role(account, THIRD, "C");
        return new Scenario(entity, account, rule, slab, service);
    }

    Scenario scenario() { return scenario("O", "N", 1, List.of(new StageSpec("C", 1))); }

    void role(long account, String user, String role) {
        jdbc.update("INSERT INTO USER_ACCOUNT_ROLE (USER_ACCOUNT_ROLE_ID,USER_ID,ACCOUNT_ID,ROLE_ID) SELECT (SELECT NVL(MAX(USER_ACCOUNT_ROLE_ID),0)+1 FROM USER_ACCOUNT_ROLE),?,?,ROLE_ID FROM WORKFLOW_ROLE WHERE ROLE_CODE=?", user, account, role);
    }

    void onlyRole(long account, String user, String role) {
        jdbc.update("DELETE FROM USER_ACCOUNT_ROLE WHERE ACCOUNT_ID=? AND USER_ID=?", account, user);
        role(account, user, role);
    }

    Actor actor(String user, long entity) { return actor(user, entity, "WEB"); }

    Actor actor(String user, long entity, String channel) {
        return actors.computeIfAbsent(user + ":" + entity + ":" + channel, ignored -> {
            String token = tokens.generateToken();
            return new Actor(user, sessions.createSession(user, entity, channel, token, tokens.generateSalt()).longValue(), token);
        });
    }

    <T> T as(Actor actor, Supplier<T> action) {
        try {
            context.establish(actor.session(), actor.token());
            return action.get();
        } finally { context.clear(); }
    }

    void as(Actor actor, Runnable action) { as(actor, () -> { action.run(); return null; }); }

    long submit(Scenario scenario, Actor maker, BigDecimal amount) {
        return as(maker, () -> submissions.createPendingSubmission(new SubmitRequest(scenario.service(), scenario.account(),
                "MATRIX-IT-" + UUID.randomUUID(), amount, UUID.randomUUID().toString())).getAuthId());
    }

    long submit(Scenario scenario) { return submit(scenario, actor(MAKER, scenario.entity()), new BigDecimal("100.00")); }

    long directSubmit(Scenario scenario, Actor maker, String reference) {
        return as(maker, () -> jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("{call MC_WORKFLOW_PKG.SUBMIT_REQUEST(?,?,?,?,?,?,?)}")) {
                call.setLong(1, maker.session()); call.setLong(2, scenario.service()); call.setLong(3, scenario.account());
                call.setString(4, reference); call.setBigDecimal(5, new BigDecimal("100.00"));
                call.setString(6, UUID.randomUUID().toString()); call.registerOutParameter(7, java.sql.Types.NUMERIC);
                call.execute(); return call.getLong(7);
            }
        }));
    }

    void approve(Actor actor, long auth) { as(actor, () -> approvals.approveRequest(actor.session(), auth, UUID.randomUUID().toString())); }
    void returnToMaker(Actor actor, long auth) { as(actor, () -> returns.returnRequest(actor.session(), auth, "Please correct this demo request", UUID.randomUUID().toString())); }
    void reject(Actor actor, long auth) { as(actor, () -> rejects.rejectRequest(actor.session(), auth, "This demo request must be rejected", UUID.randomUUID().toString())); }

    long rawRequest(Scenario scenario, String status, int daysAgo) {
        long auth = jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("BEGIN INSERT INTO CORPAUTH (CR_BY,SERVICE_ID,BUSINESS_REF,AUTH_STATUS,RULE_SL,DTL_SL,ACCOUNT_ID,AMOUNT,ITER_SL,COMP_STEPS,NXT_STEP,RETURNED_AT) VALUES (?,?,?,?,?,?,?,100,1,0,1,CASE WHEN ?='Q' THEN LOCALTIMESTAMP-NUMTODSINTERVAL(?,'DAY') END) RETURNING AUTH_ID INTO ?; END;")) {
                call.setString(1, MAKER); call.setLong(2, scenario.service()); call.setString(3, "MATRIX-IT-" + UUID.randomUUID());
                call.setString(4, status); call.setLong(5, scenario.rule()); call.setLong(6, scenario.slab()); call.setLong(7, scenario.account());
                call.setString(8, status); call.setInt(9, daysAgo); call.registerOutParameter(10, java.sql.Types.NUMERIC);
                call.execute(); return call.getLong(10);
            }
        });
        jdbc.update("INSERT INTO CORPAUTH_ITERATION (AUTH_ID,ITERATION_NO,ITERATION_STATUS) VALUES (?,1,?)", auth, status);
        return auth;
    }

    long iteration(long auth) { return jdbc.queryForObject("SELECT I.ITERATION_ID FROM CORPAUTH_ITERATION I JOIN CORPAUTH A ON A.AUTH_ID=I.AUTH_ID WHERE A.AUTH_ID=? AND I.ITERATION_NO=A.ITER_SL", Long.class, auth); }
    String state(long auth) { return jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?", String.class, auth); }
    int count(String sql, Object... arguments) { return jdbc.queryForObject(sql, Integer.class, arguments); }
    List<Map<String,Object>> assignments(long auth) { return jdbc.queryForList("SELECT CHECKER_ID,STAGE_ORDER,QUEUE_STATUS FROM CORPAUTHQ WHERE ITERATION_ID=? ORDER BY STAGE_ORDER,CHECKER_ID", iteration(auth)); }

    Map<String,Object> snapshot(long auth) {
        return jdbc.queryForMap("""
                SELECT A.AUTH_STATUS,A.ITER_SL,A.COMP_STEPS,A.NXT_STEP,A.BUSINESS_REF,A.AMOUNT,
                (SELECT COUNT(*) FROM CORPAUTHQ Q JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=Q.ITERATION_ID WHERE I.AUTH_ID=A.AUTH_ID) QUEUES,
                (SELECT COUNT(*) FROM CORPAUTHACTIONS X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID WHERE I.AUTH_ID=A.AUTH_ID) ACTIONS,
                (SELECT COUNT(*) FROM CORPAUTH_AUDIT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID WHERE I.AUTH_ID=A.AUTH_ID) AUDITS,
                (SELECT COUNT(*) FROM CORPAUTH_CHAT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID WHERE I.AUTH_ID=A.AUTH_ID) CHATS,
                (SELECT COUNT(*) FROM NOTIFICATION N WHERE N.AUTH_ID=A.AUTH_ID) NOTICES,
                (SELECT COUNT(*) FROM POSTING_ATTEMPT P WHERE P.AUTH_ID=A.AUTH_ID) POSTINGS,
                (SELECT COUNT(*) FROM CONFIRM_REQUEST C WHERE C.RELATED_AUTH_ID=A.AUTH_ID) CONFIRMATIONS
                FROM CORPAUTH A WHERE A.AUTH_ID=?
                """, auth);
    }

    void assertSqlDenied(Runnable action, int... codes) {
        RuntimeException failure = assertThrows(org.springframework.dao.DataAccessException.class, action::run);
        SQLException sql = null;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) if (cause instanceof SQLException found) sql = found;
        assertNotNull(sql, "Expected an Oracle authorization/concurrency error, not a test setup error");
        int actual = sql.getErrorCode();
        assertTrue(java.util.Arrays.stream(codes).anyMatch(code -> code == actual), "Unexpected Oracle code: " + actual);
    }
}
