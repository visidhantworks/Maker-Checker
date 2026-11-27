package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.*;
import com.lcode.makerchecker.repository.PostingAttemptRepository;
import com.lcode.makerchecker.repository.SessionRepository;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class PostingOperationsOracleTest {
    @Autowired PostingService posting;
    @Autowired PostingConsoleService console;
    @Autowired PostingAttemptRepository attempts;
    @Autowired JdbcTemplate jdbc;
    @Autowired SessionRepository sessions;
    @Autowired SessionTokenService tokens;
    @Autowired org.springframework.core.env.Environment environment;
    @MockitoBean CbsClient cbs;
    long session,outsider,maker,auth,other,pending,failed;
    String token,otherToken,makerToken;
    String originalRole;
    @BeforeEach void prepare() {
        assertTrue(jdbc.queryForObject("SELECT SYS_CONTEXT('USERENV','CON_NAME') FROM DUAL",String.class).startsWith("MC_LOAD_"));
        originalRole=jdbc.queryForObject("SELECT ACTIVE_FLAG FROM MC_BACKOFFICE_ROLE WHERE USER_ID='TEST_MAKER_001' AND ENTITY_ID=1 AND ROLE_CODE='CHECKER'",String.class);
        token=tokens.generateToken(); otherToken=tokens.generateToken(); makerToken=tokens.generateToken();
        session=sessions.createSession("TEST_MAKER_001",1,"WEB",token,tokens.generateSalt()).longValue();
        outsider=sessions.createSession("TEST_CHECKER_001",1,"WEB",otherToken,tokens.generateSalt()).longValue();
        maker=sessions.createSession("TEST_CHECKER_002",1,"WEB",makerToken,tokens.generateSalt()).longValue();
        auth=create("A"); other=create("A"); pending=create("P");
        failed=attempts.createPendingAttempt(auth,1,UUID.randomUUID().toString());
        attempts.markFailed(failed,"DEMO_FAILED","Confirmed rejection");
        reset(cbs);
    }
    @AfterEach void cleanup() {
        jdbc.update("UPDATE MC_BACKOFFICE_ROLE SET ACTIVE_FLAG=? WHERE USER_ID='TEST_MAKER_001' AND ENTITY_ID=1 AND ROLE_CODE='CHECKER'",originalRole);
        for(long id:new long[]{auth,other,pending}) {
            jdbc.update("DELETE FROM POSTING_ATTEMPT WHERE AUTH_ID=?",id);
            jdbc.update("DELETE FROM CORPAUTH WHERE AUTH_ID=?",id);
        }
        jdbc.update("DELETE FROM USER_SESSION WHERE SESSION_ID IN (?,?,?)",session,outsider,maker);
    }
    private long create(String status) {
        var row=jdbc.queryForMap("SELECT RULE_ID,SERVICE_ID,SLAB_ID,ACCOUNT_ID FROM APPROVAL_RULE_SLAB JOIN APPROVAL_RULE USING(RULE_ID) WHERE APPROVAL_RULE.ACTIVE_FLAG='Y' AND ACCOUNT_ID=1 ORDER BY RULE_ID FETCH FIRST 1 ROW ONLY");
        return jdbc.execute((java.sql.Connection c)-> {
            try(var call=c.prepareCall("BEGIN INSERT INTO CORPAUTH (CR_BY,SERVICE_ID,BUSINESS_REF,AUTH_STATUS,RULE_SL,DTL_SL,ACCOUNT_ID,AMOUNT) VALUES ('TEST_MAKER_001',?,?,?,?,?,?,100) RETURNING AUTH_ID INTO ?; END;")) {
                call.setObject(1,row.get("SERVICE_ID")); call.setString(2,"POST-OPS-"+UUID.randomUUID()); call.setString(3,status);
                call.setObject(4,row.get("RULE_ID")); call.setObject(5,row.get("SLAB_ID")); call.setObject(6,row.get("ACCOUNT_ID"));
                call.registerOutParameter(7,java.sql.Types.NUMERIC); call.execute(); return call.getLong(7);
            }
        });
    }
    private static CbsPostingResponse success() { return new CbsPostingResponse(CbsPostingResponse.Status.SUCCESS,"CBS-CONFIRMED",null,null); }
    private long retry(String key) { return posting.retryApproved(auth,key,failed,session,token).postingAttemptId(); }
    @Test void retryCommitsIntentWithoutHoldingTransactionDuringCbsAndAuditsOnce() {
        when(cbs.post(any())).thenAnswer(call->{ assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return success(); });
        String key=UUID.randomUUID().toString(); long id=retry(key); assertEquals(id,retry(key));
        assertEquals(failed,((Number)attempts.findAttempt(id).get("RETRY_OF_ATTEMPT_ID")).longValue());
        assertEquals("SUCCESS",attempts.findAttempt(id).get("POSTING_STATUS"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM MC_SECURITY_AUDIT WHERE TARGET_REF=? AND EVENT_CODE='POSTING_RETRY_REQUESTED'",Integer.class,"POSTING:"+auth+":"+id));
        verify(cbs,times(1)).post(any());
    }
    @Test void staleAttemptAndWrongRetryKeyBindingAreRejected() {
        when(cbs.post(any())).thenReturn(new CbsPostingResponse(CbsPostingResponse.Status.REJECTED,null,"REJECTED","Rejected"));
        String key=UUID.randomUUID().toString(); long id=retry(key);
        assertThrows(PostingStateException.class,()->retry(UUID.randomUUID().toString()));
        assertThrows(PostingStateException.class,()->posting.retryApproved(auth,key,id,session,token));
        verify(cbs,times(1)).post(any());
    }
    @Test void unknownOutcomeBlocksNewRetriesUntilAuthoritativeLookup() {
        when(cbs.post(any())).thenThrow(new CbsOutcomeUnknownException("timeout"));
        long id=retry(UUID.randomUUID().toString());
        assertThrows(PostingStateException.class,()->posting.retryApproved(auth,UUID.randomUUID().toString(),id,session,token));
        when(cbs.lookup(anyString())).thenReturn(Optional.empty());
        assertEquals("PENDING",posting.reconcileForUser(auth,id,session,token).status());
        when(cbs.lookup(anyString())).thenAnswer(call->{ assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return Optional.of(success()); });
        assertEquals("SUCCESS",posting.reconcileForUser(auth,id,session,token).status());
        assertNull(attempts.findAttempt(id).get("OPERATION_TOKEN"));
        verify(cbs,times(1)).post(any());
    }
    @Test void confirmedRejectionAfterLookupAllowsNewRetry() {
        when(cbs.post(any())).thenThrow(new CbsOutcomeUnknownException("timeout")); long id=retry(UUID.randomUUID().toString());
        when(cbs.lookup(anyString())).thenReturn(Optional.of(new CbsPostingResponse(CbsPostingResponse.Status.REJECTED,null,"REJECTED","Confirmed rejection")));
        assertEquals("FAILED",posting.reconcileForUser(auth,id,session,token).status());
        doReturn(success()).when(cbs).post(any());
        assertEquals("SUCCESS",posting.retryApproved(auth,UUID.randomUUID().toString(),id,session,token).status());
    }
    @Test void ordinaryCheckerAndBackofficeMakerCannotReadOrOperate() {
        assertThrows(SecurityException.class,()->console.list(outsider,otherToken,"ALL",0));
        assertThrows(SecurityException.class,()->console.detail(maker,makerToken,auth));
        assertThrows(SecurityException.class,()->posting.retryApproved(auth,UUID.randomUUID().toString(),failed,outsider,otherToken));
        assertThrows(SecurityException.class,()->posting.reconcileForUser(auth,failed,maker,makerToken));
        verifyNoInteractions(cbs);
    }
    @Test void invalidSessionAndRevokedRolePreventRetry() {
        assertThrows(RuntimeException.class,()->posting.retryApproved(auth,UUID.randomUUID().toString(),failed,session,"invalid"));
        jdbc.update("UPDATE MC_BACKOFFICE_ROLE SET ACTIVE_FLAG='N' WHERE USER_ID='TEST_MAKER_001'");
        assertThrows(SecurityException.class,()->posting.retryApproved(auth,UUID.randomUUID().toString(),failed,session,token));
        verifyNoInteractions(cbs);
    }
    @Test void nonApprovedAndNotStartedRequestsCannotBeRetried() {
        assertThrows(IllegalStateException.class,()->posting.retryApproved(pending,UUID.randomUUID().toString(),failed,session,token));
        assertThrows(PostingStateException.class,()->posting.retryApproved(other,UUID.randomUUID().toString(),failed,session,token));
        verifyNoInteractions(cbs);
    }
    @Test void failedConsoleStateFiltersAndPermissionsMatchAttempt() {
        var detail=console.detail(session,token,auth); assertEquals(true,detail.get("canRetry")); assertEquals(false,detail.get("canReconcile"));
        var rows=(List<?>)console.list(session,token,"FAILED",0).get("items");
        assertTrue(rows.stream().map(row -> (Map<?, ?>) row)
                .anyMatch(row -> ((Number) row.get("AUTH_ID")).longValue() == auth));
        assertThrows(IllegalArgumentException.class,()->console.list(session,token,"invalid",0));
        assertThrows(IllegalArgumentException.class,()->console.list(session,token,"ALL",-1));
    }
    @Test void liveOperationLeaseBlocksLookupUntilItExpires() {
        long id=attempts.createPendingAttempt(other,1,UUID.randomUUID().toString());
        assertTrue(attempts.claimOperation(id,UUID.randomUUID().toString(),120));
        assertEquals(true,console.detail(session,token,other).get("busy"));
        assertThrows(PostingStateException.class,()->posting.reconcileForUser(other,id,session,token));
        verify(cbs,never()).post(any()); verify(cbs,never()).lookup(anyString());
        jdbc.update("UPDATE POSTING_ATTEMPT SET OPERATION_EXPIRES_AT=SYS_EXTRACT_UTC(SYSTIMESTAMP)-INTERVAL '1' SECOND WHERE POSTING_ATTEMPT_ID=?",id);
        when(cbs.lookup(anyString())).thenReturn(Optional.of(success()));
        assertEquals("SUCCESS",posting.reconcileForUser(other,id,session,token).status());
    }
    @Test void competingReconciliationsPerformOnlyOneLookup() throws Exception {
        long id=attempts.createPendingAttempt(other,1,UUID.randomUUID().toString());
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(cbs.lookup(anyString())).thenAnswer(call->{ entered.countDown(); assertTrue(release.await(10,TimeUnit.SECONDS)); return Optional.of(success()); });
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try {
            Future<PostingService.PostingResult> first=worker.submit(()->posting.reconcileForUser(other,id,session,token));
            assertTrue(entered.await(10,TimeUnit.SECONDS));
            assertThrows(RuntimeException.class,()->posting.reconcileForUser(other,id,session,token));
            release.countDown(); assertEquals("SUCCESS",first.get(10,TimeUnit.SECONDS).status());
            verify(cbs,times(1)).lookup(anyString());
        } finally { release.countDown(); worker.shutdownNow(); assertTrue(worker.awaitTermination(10,TimeUnit.SECONDS)); }
    }
    @Test void competingRetriesCreateOnlyOneNewAttempt() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(cbs.post(any())).thenAnswer(call->{ entered.countDown(); assertTrue(release.await(10,TimeUnit.SECONDS)); return success(); });
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try {
            Future<Long> first=worker.submit(()->retry(UUID.randomUUID().toString())); assertTrue(entered.await(10,TimeUnit.SECONDS));
            assertThrows(RuntimeException.class,()->retry(UUID.randomUUID().toString()));
            release.countDown(); assertEquals("SUCCESS",attempts.findAttempt(first.get(10,TimeUnit.SECONDS)).get("POSTING_STATUS"));
            assertEquals(2,attempts.findByAuthorizationId(auth).size()); verify(cbs,times(1)).post(any());
        } finally { release.countDown(); worker.shutdownNow(); assertTrue(worker.awaitTermination(10,TimeUnit.SECONDS)); }
    }
    @Test void lookupFailureDoesNotTurnUnknownIntoFailure() {
        long id=attempts.createPendingAttempt(other,1,UUID.randomUUID().toString());
        when(cbs.lookup(anyString())).thenThrow(new IllegalStateException("unavailable"));
        assertEquals("PENDING",posting.reconcileForUser(other,id,session,token).status());
        assertNull(attempts.findAttempt(id).get("OPERATION_TOKEN"));
        assertEquals("PENDING",attempts.findAttempt(id).get("POSTING_STATUS"));
    }
    @Test void anotherEntityCannotBeReadOrRetriedByChangingRequestKey() {
        long entity=jdbc.queryForObject("SELECT MAX(ENTITY_ID)+1 FROM CORPORATE_ENTITY",Long.class);
        long account=jdbc.queryForObject("SELECT MAX(ACCOUNT_ID)+1 FROM CORPORATE_ACCOUNT",Long.class);
        jdbc.update("INSERT INTO CORPORATE_ENTITY (ENTITY_ID,ENTITY_CODE,ENTITY_NAME,CUSTOMER_CODE) VALUES (?,?,'Posting test entity',?)",entity,"E"+UUID.randomUUID(),"C"+UUID.randomUUID());
        jdbc.update("INSERT INTO CORPORATE_ACCOUNT (ACCOUNT_ID,ENTITY_ID,ACCOUNT_REF,ACCOUNT_TYPE) VALUES (?,?,?,'CURRENT')",account,entity,"P"+UUID.randomUUID());
        try {
            jdbc.update("UPDATE CORPAUTH SET ACCOUNT_ID=? WHERE AUTH_ID=?",account,auth);
            assertThrows(SecurityException.class,()->console.detail(session,token,auth));
            assertThrows(SecurityException.class,()->retry(UUID.randomUUID().toString()));
            verifyNoInteractions(cbs);
        } finally {
            jdbc.update("UPDATE CORPAUTH SET ACCOUNT_ID=1 WHERE AUTH_ID=?",auth);
            jdbc.update("DELETE FROM CORPORATE_ACCOUNT WHERE ACCOUNT_ID=?",account);
            jdbc.update("DELETE FROM CORPORATE_ENTITY WHERE ENTITY_ID=?",entity);
        }
    }
    @Test void demoLostReplyCanBeReconciledAfterAdapterRestartWithoutPostingAgain() {
        var request=new CbsPostingRequest(other,"MC-AUTH-"+other);
        var lost=new MockCbsClient("TIMEOUT_AFTER_SUCCESS",jdbc);
        assertThrows(CbsOutcomeUnknownException.class,()->lost.post(request));
        var restarted=new MockCbsClient("SUCCESS",jdbc);
        assertEquals(CbsPostingResponse.Status.SUCCESS,restarted.lookup(request.idempotencyKey()).orElseThrow().status());
        assertEquals(CbsPostingResponse.Status.SUCCESS,restarted.post(request).status());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?",Integer.class,other));
    }
    @Test void demoDoesNotPermanentlyCacheDefiniteRejection() {
        var request=new CbsPostingRequest(other,"MC-AUTH-"+other);
        assertEquals(CbsPostingResponse.Status.REJECTED,new MockCbsClient("REJECTED",jdbc).post(request).status());
        assertEquals(CbsPostingResponse.Status.SUCCESS,new MockCbsClient("SUCCESS",jdbc).post(request).status());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM MC_DEMO_CBS_LEDGER WHERE AUTH_ID=?",Integer.class,other));
    }
    @Test void lateResponseCannotOverwriteAlreadyReconciledSuccess() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(cbs.post(any())).thenAnswer(call->{ entered.countDown(); assertTrue(release.await(10,TimeUnit.SECONDS));
            return new CbsPostingResponse(CbsPostingResponse.Status.REJECTED,null,"LATE","Late response"); });
        when(cbs.lookup(anyString())).thenReturn(Optional.of(success()));
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try {
            Future<Long> first=worker.submit(()->retry(UUID.randomUUID().toString())); assertTrue(entered.await(10,TimeUnit.SECONDS));
            long current=((Number)attempts.latest(auth).orElseThrow().get("POSTING_ATTEMPT_ID")).longValue();
            jdbc.update("UPDATE POSTING_ATTEMPT SET OPERATION_EXPIRES_AT=SYS_EXTRACT_UTC(SYSTIMESTAMP)-INTERVAL '1' SECOND WHERE POSTING_ATTEMPT_ID=?",current);
            assertEquals("SUCCESS",posting.reconcileForUser(auth,current,session,token).status());
            release.countDown(); assertEquals(current,first.get(10,TimeUnit.SECONDS));
            assertEquals("SUCCESS",attempts.findAttempt(current).get("POSTING_STATUS"));
            assertEquals("CBS-CONFIRMED",attempts.findAttempt(current).get("CBS_REFERENCE"));
        } finally { release.countDown(); worker.shutdownNow(); assertTrue(worker.awaitTermination(10,TimeUnit.SECONDS)); }
    }
    @Test void leaseRemainsActiveAcrossDifferentDatabaseSessionTimeZones() throws Exception {
        long id=attempts.createPendingAttempt(other,1,UUID.randomUUID().toString());
        assertTrue(attempts.claimOperation(id,UUID.randomUUID().toString(),120));
        try (var connection=java.sql.DriverManager.getConnection(environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.datasource.username"),environment.getRequiredProperty("spring.datasource.password"))) {
            for(String zone:List.of("+14:00","-10:00")) {
                try(var statement=connection.createStatement()) {
                    statement.execute("ALTER SESSION SET TIME_ZONE='"+zone+"'");
                }
                try(var query=connection.prepareStatement("SELECT CASE WHEN OPERATION_EXPIRES_AT>SYS_EXTRACT_UTC(SYSTIMESTAMP) THEN 1 ELSE 0 END FROM POSTING_ATTEMPT WHERE POSTING_ATTEMPT_ID=?")) {
                    query.setLong(1,id); try(var row=query.executeQuery()) { assertTrue(row.next()); assertEquals(1,row.getInt(1)); }
                }
            }
        }
        assertEquals(true,console.detail(session,token,other).get("busy"));
    }
}
