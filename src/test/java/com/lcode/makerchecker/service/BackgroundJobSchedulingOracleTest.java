package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.CbsClient;
import com.lcode.makerchecker.cbs.CbsPostingRequest;
import com.lcode.makerchecker.cbs.CbsPostingResponse;
import com.lcode.makerchecker.cbs.MockCbsClient;
import com.lcode.makerchecker.repository.ApprovalWorkflowRepository;
import com.lcode.makerchecker.repository.SessionRepository;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "makerchecker.workflow.posting-delay-ms=100",
        "makerchecker.workflow.push-delay-ms=100",
        "makerchecker.workflow.expiry-delay-ms=100",
        "makerchecker.workflow.posting-initial-delay-ms=100",
        "makerchecker.workflow.push-initial-delay-ms=100",
        "makerchecker.workflow.expiry-initial-delay-ms=100"
})
@ActiveProfiles({"dev", "workflow-jobs"})
@ContextConfiguration(initializers = BackgroundJobSchedulingOracleTest.IsolatedDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BackgroundJobSchedulingOracleTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired PostingService posting;
    @Autowired PostingDispatcher dispatcher;
    @Autowired DemoPushDispatcher push;
    @Autowired WorkflowMaintenance maintenance;
    @Autowired ThreadPoolTaskScheduler scheduler;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    @Autowired TrustedContextTransactionService context;
    @Autowired ApprovalWorkflowRepository approvals;
    @MockitoBean CbsClient cbs;

    private final List<String> devices = new ArrayList<>();
    private final List<Long> testSessions = new ArrayList<>();
    private List<Long> unqueuedApprovals;
    private TransactionTemplate transactions;
    private MockCbsClient adapter;

    // Check before Spring starts any scheduled task, not merely before a test method.
    static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            var environment = context.getEnvironment();
            String url = environment.getRequiredProperty("spring.datasource.url");
            if (!url.contains("/MC_LOAD_")) throw new IllegalStateException("Jobs tests require a disposable MC_LOAD_ database");
            try (var connection = DriverManager.getConnection(url,
                    environment.getRequiredProperty("spring.datasource.username"),
                    environment.getRequiredProperty("spring.datasource.password"));
                    var statement = connection.createStatement();
                    var row = statement.executeQuery("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL")) {
                if (!row.next() || !row.getString(1).startsWith("MC_LOAD_"))
                    throw new IllegalStateException("Jobs tests cannot run on the main database");
            } catch (java.sql.SQLException exception) {
                throw new IllegalStateException("Cannot verify disposable jobs database", exception);
            }
        }
    }

    @BeforeEach void prepare() {
        transactions = new TransactionTemplate(manager);
        adapter = new MockCbsClient("SUCCESS", jdbc);
        unqueuedApprovals = jdbc.queryForList("""
                SELECT A.AUTH_ID FROM CORPAUTH A WHERE A.AUTH_STATUS='A'
                AND NOT EXISTS (SELECT 1 FROM MC_POSTING_OUTBOX O WHERE O.AUTH_ID=A.AUTH_ID)
                AND NOT EXISTS (SELECT 1 FROM POSTING_ATTEMPT P WHERE P.AUTH_ID=A.AUTH_ID)
                """, Long.class);
        when(cbs.post(any())).thenAnswer(call -> adapter.post(call.getArgument(0)));
        when(cbs.lookup(any())).thenAnswer(call -> adapter.lookup(call.getArgument(0)));
    }

    @AfterEach void cleanup() {
        // Scheduled work commits real append-only audit rows. Retain its fixtures until
        // the entire disposable PDB is dropped; never disable the audit protection.
        transactions.executeWithoutResult(status -> {
            for (String device : devices) jdbc.update("DELETE FROM MC_DEVICE WHERE DEVICE_ID=?", device);
            for (long session : testSessions) jdbc.update("DELETE FROM USER_SESSION WHERE SESSION_ID=?", session);
        });
    }

    @Test void activationProfileRegistersAllJobsWithIndependentWorkers() {
        assertNotNull(dispatcher);
        assertNotNull(push);
        assertNotNull(maintenance);
        assertEquals(4, scheduler.getScheduledThreadPoolExecutor().getCorePoolSize());
        assertTrue(scheduler.getThreadNamePrefix().startsWith("workflow-job-"));
    }

    @Test void scheduledPostingConsumesDurableApprovalAndRepeatedDeliveryPostsOnlyOnce() {
        long auth = request();
        approve(auth);
        eventually(() -> {
            assertEquals("SUCCESS", postingStatus(auth));
            assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
        });
        jdbc.update("INSERT INTO MC_POSTING_OUTBOX (AUTH_ID) VALUES (?)", auth);
        eventually(() -> assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", auth));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?", auth));
        verify(cbs, times(1)).post(any());
        assertEquals("AUTO-" + auth, jdbc.queryForObject("SELECT IDEMPOTENCY_KEY FROM POSTING_ATTEMPT WHERE AUTH_ID=?", String.class, auth));
        for (long historical : unqueuedApprovals) {
            assertEquals(0, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", historical));
        }
    }

    @Test void realCheckerApprovalsTriggerAutomaticPostingAndFinalApprovalDemoPush() {
        long auth = request();
        String makerDevice = device("TEST_MAKER_001");
        String makerToken = tokens.generateToken();
        long makerSession = sessions.createSession("TEST_MAKER_001", 1, "WEB", makerToken, tokens.generateSalt()).longValue();
        testSessions.add(makerSession);
        transactions.executeWithoutResult(status -> {
            try {
                context.establish(makerSession, makerToken);
                jdbc.execute((java.sql.Connection connection) -> {
                    try (var call = connection.prepareCall("{call MC_RULE_ENGINE.BUILD_QUEUE(?,?)}")) {
                        call.setLong(1, auth);
                        call.setLong(2, jdbc.queryForObject("SELECT ITERATION_ID FROM CORPAUTH_ITERATION WHERE AUTH_ID=?", Long.class, auth));
                        call.execute();
                    }
                    return null;
                });
            } finally {
                context.clear();
            }
        });
        int actions = 0;
        while ("P".equals(state(auth)) && actions < 20) {
            String checker = jdbc.queryForObject("SELECT Q.CHECKER_ID FROM CORPAUTHQ Q JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=Q.ITERATION_ID WHERE I.AUTH_ID=? AND Q.QUEUE_STATUS='P' ORDER BY Q.STAGE_ORDER,Q.QUEUE_ID FETCH FIRST 1 ROW ONLY", String.class, auth);
            String token = tokens.generateToken();
            long session = sessions.createSession(checker, 1, "WEB", token, tokens.generateSalt()).longValue();
            testSessions.add(session);
            transactions.executeWithoutResult(status -> {
                try {
                    context.establish(session, token);
                    approvals.approveRequest(session, auth, UUID.randomUUID().toString());
                } finally {
                    context.clear();
                }
            });
            actions++;
        }
        assertEquals("A", state(auth));
        assertTrue(actions > 0);
        assertEquals(actions, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID WHERE I.AUTH_ID=? AND X.ACTION_CODE='A'", auth));
        eventually(() -> {
            assertEquals("SUCCESS", postingStatus(auth));
            assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT R JOIN NOTIFICATION N ON N.NOTIFICATION_ID=R.NOTIFICATION_ID WHERE N.AUTH_ID=? AND N.EVENT_TYPE='FINAL_APPROVAL' AND R.DEVICE_ID=?", auth, makerDevice));
        });
        assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", auth));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?", auth));
    }

    @Test void lostReplyStaysPendingWithoutAutomaticResendAndReconcilesFromDurableLedger() {
        long auth = request();
        MockCbsClient lostReply = new MockCbsClient("TIMEOUT_AFTER_SUCCESS", jdbc);
        doAnswer(call -> lostReply.post(call.getArgument(0))).when(cbs).post(any());
        approve(auth);
        eventually(() -> {
            assertEquals("PENDING", postingStatus(auth));
            assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
        });
        consistently(() -> assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", auth)));
        assertEquals("A", state(auth));
        assertEquals("SUCCESS", posting.reconcile(auth).status());
        assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?", auth));
        verify(cbs, times(1)).post(any());
    }

    @Test void confirmedFailureDoesNotHotRetryOrBlockTheNextApprovedItem() {
        long rejected = request(), accepted = request();
        doAnswer(call -> {
            CbsPostingRequest request = call.getArgument(0);
            return request.authorizationId() == rejected
                    ? new CbsPostingResponse(CbsPostingResponse.Status.REJECTED, null, "DEMO_REJECTED", "Confirmed demo rejection")
                    : adapter.post(request);
        }).when(cbs).post(any());
        approve(rejected);
        approve(accepted);
        eventually(() -> {
            assertEquals("FAILED", postingStatus(rejected));
            assertEquals("SUCCESS", postingStatus(accepted));
            assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID IN (?,?)", rejected, accepted));
        });
        consistently(() -> assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", rejected)));
        assertEquals("A", state(rejected));
        verify(cbs, times(2)).post(any());
    }

    @Test void slowPostingAndACompetingDispatcherCannotBlockExpiryOrPushOrDoublePost() throws Exception {
        long auth = request();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            entered.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            return adapter.post(call.getArgument(0));
        }).when(cbs).post(any());
        try {
            approve(auth);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            long due = returned(8);
            String device = device("TEST_MAKER_001");
            long notice = notification(due, "TEST_MAKER_001");
            new PostingDispatcher(jdbc, posting).dispatch();
            eventually(() -> {
                assertEquals("E", state(due));
                assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=? AND DEVICE_ID=?", notice, device));
            });
        } finally {
            release.countDown();
        }
        eventually(() -> assertEquals("SUCCESS", postingStatus(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=?", auth));
        verify(cbs, times(1)).post(any());
    }

    @Test void scheduledWarningsAndExpiryAreOncePerIterationAndLegacyExceptionsStayUntouched() {
        long warning = returned(6), due = returned(8), recent = returned(1);
        eventually(() -> {
            assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_WARNING'", warning));
            assertEquals("E", state(due));
        });
        consistently(() -> {
            assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_WARNING'", warning));
            assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_EXPIRED'", due));
            assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID WHERE I.AUTH_ID=? AND X.ACTION_CODE='E' AND X.ACTOR_ID='SYSTEM' AND X.REQ_FROM='SYSTEM'", due));
        });
        assertEquals("Q", state(warning));
        assertEquals("Q", state(recent));
        assertEquals(0, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=?", recent));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_ITERATION WHERE AUTH_ID=? AND ITERATION_STATUS='E' AND ENDED_AT IS NOT NULL", due));
        assertEquals(2, count("SELECT COUNT(*) FROM CORPAUTH WHERE AUTH_ID IN (45,46) AND AUTH_STATUS='Q' AND RETURNED_AT IS NULL"));
        assertEquals(0, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID IN (45,46) AND EVENT_TYPE IN ('RETURN_WARNING','RETURN_EXPIRED')"));
    }

    @Test void demoPushUsesOnlyTheRecipientsActiveDeviceAndConsumesReplayedItemsOnce() {
        long auth = request();
        String device = device("TEST_MAKER_001");
        device("TEST_CHECKER_001");
        long notice = notification(auth, "TEST_MAKER_001");
        long unregistered = notification(auth, "TEST_CHECKER_002");
        eventually(() -> assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=? AND DEVICE_ID=? AND ADAPTER='DEMO_ONLY'", notice, device)));
        eventually(() -> assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", notice)));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", unregistered));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", unregistered));
        jdbc.update("INSERT INTO MC_PUSH_OUTBOX (NOTIFICATION_ID) VALUES (?)", notice);
        push.dispatch();
        eventually(() -> assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", notice)));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", notice));
        long disabled = transactions.execute(status -> {
            long id = notification(auth, "TEST_MAKER_001");
            jdbc.update("UPDATE MC_DEVICE SET ACTIVE_FLAG='N' WHERE DEVICE_ID=?", device);
            return id;
        });
        eventually(() -> assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", disabled)));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", disabled));
    }

    @Test void lockedPushItemIsSkippedUntilCommitAndCompetingWorkersDoNotDuplicateReceipts() {
        long auth = request();
        device("TEST_MAKER_001");
        scheduler.stop();
        long notice;
        try {
            notice = notification(auth, "TEST_MAKER_001");
            transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT NOTIFICATION_ID FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=? FOR UPDATE", Long.class, notice);
                scheduler.start();
                competingPushWorkers();
                consistently(() -> assertEquals(0, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", notice)));
            });
        } finally {
            scheduler.start();
        }
        competingPushWorkers();
        eventually(() -> {
            assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", notice));
            assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", notice));
        });
    }

    private void competingPushWorkers() {
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> push.dispatch());
            var second = workers.submit(() -> push.dispatch());
            assertDoesNotThrow(() -> { first.get(10, TimeUnit.SECONDS); second.get(10, TimeUnit.SECONDS); });
        }
    }

    private long request() {
        long id = transactions.execute(status -> {
            var config = jdbc.queryForMap("SELECT RULE_ID,SERVICE_ID,SLAB_ID FROM APPROVAL_RULE_SLAB JOIN APPROVAL_RULE USING(RULE_ID) WHERE APPROVAL_RULE.ACTIVE_FLAG='Y' AND ACCOUNT_ID=1 ORDER BY RULE_ID FETCH FIRST 1 ROW ONLY");
            long auth = jdbc.execute((java.sql.Connection connection) -> {
                try (var call = connection.prepareCall("BEGIN INSERT INTO CORPAUTH (CR_BY,SERVICE_ID,BUSINESS_REF,AUTH_STATUS,RULE_SL,DTL_SL,ACCOUNT_ID,AMOUNT,ITER_SL,COMP_STEPS,NXT_STEP) VALUES ('TEST_MAKER_001',?,?,'P',?,?,1,100,1,0,1) RETURNING AUTH_ID INTO ?; END;")) {
                    call.setObject(1, config.get("SERVICE_ID"));
                    call.setString(2, "JOBS-IT-" + UUID.randomUUID());
                    call.setObject(3, config.get("RULE_ID"));
                    call.setObject(4, config.get("SLAB_ID"));
                    call.registerOutParameter(5, java.sql.Types.NUMERIC);
                    call.execute();
                    return call.getLong(5);
                }
            });
            jdbc.update("INSERT INTO CORPAUTH_ITERATION (AUTH_ID,ITERATION_NO,ITERATION_STATUS) VALUES (?,1,'P')", auth);
            return auth;
        });
        return id;
    }

    private long returned(int daysAgo) {
        long auth = request();
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE CORPAUTH SET AUTH_STATUS='Q' WHERE AUTH_ID=?", auth);
            jdbc.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP-NUMTODSINTERVAL(?,'DAY') WHERE AUTH_ID=?", daysAgo, auth);
            jdbc.update("UPDATE CORPAUTH_ITERATION SET ITERATION_STATUS='Q' WHERE AUTH_ID=?", auth);
        });
        return auth;
    }

    private void approve(long auth) {
        jdbc.update("UPDATE CORPAUTH SET AUTH_STATUS='A' WHERE AUTH_ID=?", auth);
    }

    private String device(String user) {
        String device = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO MC_DEVICE (USER_ID,ENTITY_ID,DEVICE_ID) VALUES (?,1,?)", user, device);
        devices.add(device);
        return device;
    }

    private long notification(long auth, String recipient) {
        return jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("BEGIN INSERT INTO NOTIFICATION (AUTH_ID,RECIPIENT_ID,EVENT_TYPE,MESSAGE_TEXT,CHANNEL) VALUES (?,?,'SUBMISSION_PENDING','Demo notification','IN_APP') RETURNING NOTIFICATION_ID INTO ?; END;")) {
                call.setLong(1, auth);
                call.setString(2, recipient);
                call.registerOutParameter(3, java.sql.Types.NUMERIC);
                call.execute();
                return call.getLong(3);
            }
        });
    }

    private String state(long auth) {
        return jdbc.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?", String.class, auth);
    }

    private String postingStatus(long auth) {
        var states = jdbc.queryForList("SELECT POSTING_STATUS FROM POSTING_ATTEMPT WHERE AUTH_ID=?", String.class, auth);
        return states.isEmpty() ? null : states.getFirst();
    }

    private int count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
    }

    private static void eventually(org.awaitility.core.ThrowingRunnable assertion) {
        await().pollInterval(Duration.ofMillis(50)).atMost(Duration.ofSeconds(10)).untilAsserted(assertion);
    }

    private static void consistently(org.awaitility.core.ThrowingRunnable assertion) {
        await().pollInterval(Duration.ofMillis(50)).during(Duration.ofMillis(400))
                .atMost(Duration.ofSeconds(2)).untilAsserted(assertion);
    }
}
