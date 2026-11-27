package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.CbsClient;
import com.lcode.makerchecker.cbs.CbsPostingRequest;
import com.lcode.makerchecker.cbs.MockCbsClient;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ConcurrentWorkersOracleTest extends WorkflowOracleTestSupport {
    @Autowired PostingService posting;
    @Autowired ReturnedRequestExpiryService expiry;
    @MockitoBean CbsClient cbs;
    private final List<Long> fixtures = new ArrayList<>();
    private final ConcurrentHashMap<Long, AtomicInteger> calls = new ConcurrentHashMap<>();
    private Scenario fixture;
    private Actor maker, first, second;

    @BeforeEach void committedFixtures() {
        transactions.executeWithoutResult(status -> {
            fixture = scenario();
            maker = actor(MAKER, fixture.entity());
            first = actor(FIRST, fixture.entity()); second = actor(COMBINED, fixture.entity());
        });
        MockCbsClient adapter = new MockCbsClient("SUCCESS", jdbc);
        when(cbs.post(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            CbsPostingRequest request = call.getArgument(0);
            calls.computeIfAbsent(request.authorizationId(), ignored -> new AtomicInteger()).incrementAndGet();
            return adapter.post(request);
        });
    }

    @AfterEach void retainAuditAndRemoveOnlyUnusedTestWorkItems() {
        // Audit-bearing fixtures stay in the disposable PDB until database cleanup.
        for (long auth : fixtures) jdbc.update("DELETE FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth);
    }

    @RepeatedTest(3) void twoOneOfApprovalsHaveOneWinnerAndOneAudit() throws Exception {
        long auth = pending();
        List<Boolean> results = compete(List.of(() -> action(first, auth, false), () -> action(second, auth, false)));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals("A", state(auth));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE='A'", iteration(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='A'", iteration(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
    }

    @RepeatedTest(3) void approvalCompetingWithReturnMakesOneDecisionOnly() throws Exception {
        long auth = pending();
        List<Boolean> results = compete(List.of(() -> action(first, auth, false), () -> action(second, auth, true)));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertTrue(List.of("A", "Q").contains(state(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTHACTIONS WHERE ITERATION_ID=? AND ACTION_CODE IN ('A','Q')", iteration(auth)));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE IN ('A','Q')", iteration(auth)));
        assertEquals("A".equals(state(auth)) ? 1 : 0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
    }

    @Test void parallelPostingDispatchersDrainTheQueueWithoutDuplicateCallsOrAttempts() throws Exception {
        for (int index = 0; index < 12; index++) {
            long auth = pending();
            transactions.executeWithoutResult(status -> approve(first, auth));
        }
        PostingDispatcher one = new PostingDispatcher(jdbc, posting), two = new PostingDispatcher(jdbc, posting);
        for (int run = 0; run < 3; run++) compete(List.of(() -> { one.dispatch(); return true; }, () -> { two.dispatch(); return true; }));
        for (long auth : fixtures) {
            assertEquals("A", state(auth));
            assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=? AND POSTING_STATUS='SUCCESS'", auth));
            assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?", auth));
            assertEquals(0, count("SELECT COUNT(*) FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth));
            assertEquals(1, calls.get(auth).get());
        }
    }

    @Test void confirmedCbsResultSurvivesABriefCompetingAuthorizationLock() throws Exception {
        long auth = pending();
        transactions.executeWithoutResult(status -> approve(first, auth));
        CountDownLatch posted = new CountDownLatch(1), deliverReply = new CountDownLatch(1);
        CountDownLatch locked = new CountDownLatch(1), releaseLock = new CountDownLatch(1);
        MockCbsClient adapter = new MockCbsClient("SUCCESS", jdbc);
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var result = adapter.post(call.getArgument(0));
            posted.countDown();
            assertTrue(deliverReply.await(10, TimeUnit.SECONDS));
            return result;
        }).when(cbs).post(any());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var delivery = workers.submit(() -> posting.postApproved(auth, "AUTO-" + auth));
            try {
                assertTrue(posted.await(5, TimeUnit.SECONDS));
                var competitor = workers.submit(() -> transactions.executeWithoutResult(status -> {
                    jdbc.queryForObject("SELECT AUTH_ID FROM CORPAUTH WHERE AUTH_ID=? FOR UPDATE", Long.class, auth);
                    locked.countDown();
                    try { assertTrue(releaseLock.await(10, TimeUnit.SECONDS)); }
                    catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new IllegalStateException(exception); }
                }));
                assertTrue(locked.await(5, TimeUnit.SECONDS));
                deliverReply.countDown();
                org.awaitility.Awaitility.await().during(java.time.Duration.ofMillis(200))
                        .atMost(java.time.Duration.ofSeconds(1)).untilAsserted(() -> assertFalse(delivery.isDone()));
                releaseLock.countDown();
                competitor.get(5, TimeUnit.SECONDS);
                assertEquals("SUCCESS", delivery.get(5, TimeUnit.SECONDS).status());
                assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?", auth));
                assertEquals(1, count("SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID=? AND POSTING_STATUS='SUCCESS'", auth));
                verify(cbs, times(1)).post(any());
            } finally {
                deliverReply.countDown(); releaseLock.countDown();
            }
        }
    }

    @Test void parallelExpiryWorkersExpireEachIterationOnce() throws Exception {
        for (int index = 0; index < 12; index++) returned(8);
        compete(List.of(() -> expiry.expireDueRequests(7), () -> expiry.expireDueRequests(7)));
        for (long auth : fixtures) {
            assertEquals("E", state(auth));
            assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='E'", iteration(auth)));
            assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_EXPIRED'", auth));
        }
    }

    @Test void parallelWarningWorkersCreateOneMarkerAndNoticePerIteration() throws Exception {
        for (int index = 0; index < 12; index++) returned(6);
        compete(List.of(() -> expiry.warnDueRequests(7), () -> expiry.warnDueRequests(7)));
        for (long auth : fixtures) {
            assertEquals("Q", state(auth));
            assertEquals(1, count("SELECT COUNT(*) FROM MC_RETURN_WARNING WHERE ITERATION_ID=?", iteration(auth)));
            assertEquals(1, count("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_WARNING' AND CHANNEL='IN_APP'", auth));
        }
    }

    @Test void lockedExpiryItemDoesNotBlockOtherItemsAndIsRecoveredOnTheNextRun() throws Exception {
        long locked = returned(8), available = returned(8);
        CountDownLatch acquired = new CountDownLatch(1), release = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var holder = workers.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT AUTH_ID FROM CORPAUTH WHERE AUTH_ID=? FOR UPDATE", Long.class, locked);
                acquired.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new IllegalStateException(exception); }
            }));
            try {
                assertTrue(acquired.await(5, TimeUnit.SECONDS));
                workers.submit(() -> expiry.expireDueRequests(7)).get(5, TimeUnit.SECONDS);
                assertEquals("Q", state(locked)); assertEquals("E", state(available));
            } finally { release.countDown(); }
            holder.get(5, TimeUnit.SECONDS);
        }
        expiry.expireDueRequests(7);
        assertEquals("E", state(locked));
        assertEquals(1, count("SELECT COUNT(*) FROM CORPAUTH_AUDIT WHERE ITERATION_ID=? AND ACTION_CODE='E'", iteration(locked)));
    }

    @Test void parallelPushWorkersAndReplayedItemsProduceOneReceiptEach() throws Exception {
        long auth = pending();
        String device = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO MC_DEVICE (USER_ID,ENTITY_ID,DEVICE_ID) VALUES (?,?,?)", MAKER, fixture.entity(), device);
        List<Long> notifications = new ArrayList<>();
        for (int index = 0; index < 20; index++) notifications.add(pushNotice(auth));
        compete(List.of(this::dispatchPush, this::dispatchPush));
        for (long id : notifications) {
            assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=? AND DEVICE_ID=? AND ADAPTER='DEMO_ONLY'", id, device));
            assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", id));
            jdbc.update("INSERT INTO MC_PUSH_OUTBOX (NOTIFICATION_ID) VALUES (?)", id);
        }
        compete(List.of(this::dispatchPush, this::dispatchPush));
        for (long id : notifications) assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", id));
    }

    @Test void rolledBackPushDeliveryRetainsTheItemForSafeRecovery() {
        long auth = pending();
        String device = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO MC_DEVICE (USER_ID,ENTITY_ID,DEVICE_ID) VALUES (?,?,?)", MAKER, fixture.entity(), device);
        long notification = pushNotice(auth);
        assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(status -> {
            new DemoPushDispatcher(jdbc).dispatch();
            throw new IllegalStateException("Simulated worker transaction failure");
        }));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", notification));
        assertEquals(0, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", notification));
        dispatchPush();
        assertEquals(0, count("SELECT COUNT(*) FROM MC_PUSH_OUTBOX WHERE NOTIFICATION_ID=?", notification));
        assertEquals(1, count("SELECT COUNT(*) FROM MC_DEMO_PUSH_RECEIPT WHERE NOTIFICATION_ID=?", notification));
    }

    private long pending() {
        long auth = transactions.execute(status -> submit(fixture, maker, new java.math.BigDecimal("100.00")));
        fixtures.add(auth); return auth;
    }

    private long returned(int days) {
        long auth = transactions.execute(status -> rawRequest(fixture, "Q", days));
        fixtures.add(auth); return auth;
    }

    private boolean action(Actor actor, long auth, boolean sendBack) {
        try {
            transactions.executeWithoutResult(status -> { if (sendBack) returnToMaker(actor, auth); else approve(actor, auth); });
            return true;
        } catch (DataAccessException failure) {
            java.sql.SQLException sql = null;
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) if (cause instanceof java.sql.SQLException found) sql = found;
            assertNotNull(sql);
            assertTrue(List.of(54, 20111, 20112, 20116, 20117).contains(sql.getErrorCode()), "Unexpected losing-worker error: " + sql.getErrorCode());
            return false;
        }
    }

    private boolean dispatchPush() {
        transactions.executeWithoutResult(status -> new DemoPushDispatcher(jdbc).dispatch());
        return true;
    }

    private long pushNotice(long auth) {
        return jdbc.execute((java.sql.Connection connection) -> {
            try (var call = connection.prepareCall("BEGIN INSERT INTO NOTIFICATION (AUTH_ID,RECIPIENT_ID,EVENT_TYPE,MESSAGE_TEXT,CHANNEL) VALUES (?,?,'SUBMISSION_PENDING','Worker test','IN_APP') RETURNING NOTIFICATION_ID INTO ?; END;")) {
                call.setLong(1, auth); call.setString(2, MAKER); call.registerOutParameter(3, java.sql.Types.NUMERIC);
                call.execute(); return call.getLong(3);
            }
        });
    }

    private static <T> List<T> compete(List<Callable<T>> actions) throws Exception {
        CountDownLatch ready = new CountDownLatch(actions.size()), start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(actions.size())) {
            var futures = actions.stream().map(action -> workers.submit(() -> {
                ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS)); return action.call();
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            List<T> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(10, TimeUnit.SECONDS));
            return results;
        } finally { start.countDown(); }
    }
}
