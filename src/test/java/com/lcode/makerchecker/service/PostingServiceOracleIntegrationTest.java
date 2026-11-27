
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.cbs.CbsClient;
import com.lcode.makerchecker.cbs.CbsOutcomeUnknownException;
import com.lcode.makerchecker.cbs.CbsPostingRequest;
import com.lcode.makerchecker.cbs.CbsPostingResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
class PostingServiceOracleIntegrationTest {

    private static final BigDecimal TEST_AMOUNT =
            new BigDecimal("100.00");

    @Autowired
    private PostingService postingService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private CbsClient cbsClient;

    private long approvedAuthId;
    private long secondApprovedAuthId;
    private long nonApprovedAuthId;

    private String businessRefPrefix;

    @BeforeEach
    void setUp() {
        businessRefPrefix = "POST-IT-" + UUID.randomUUID() + "-";

        Map<String, Object> config = jdbcTemplate.queryForMap("""
                SELECT
                    maker.USER_ID AS MAKER_ID,
                    acct.ACCOUNT_ID,
                    r.SERVICE_ID,
                    r.RULE_ID,
                    slab.SLAB_ID
                FROM CORPORATE_ACCOUNT acct
                JOIN CORPORATE_ENTITY ent
                  ON ent.ENTITY_ID = acct.ENTITY_ID
                 AND ent.ACTIVE_FLAG = 'Y'
                JOIN APPROVAL_RULE_SLAB slab
                  ON slab.ACCOUNT_ID = acct.ACCOUNT_ID
                 AND slab.ACTIVE_FLAG = 'Y'
                JOIN APPROVAL_RULE r
                  ON r.RULE_ID = slab.RULE_ID
                 AND r.ACTIVE_FLAG = 'Y'
                JOIN APP_USER maker
                  ON maker.USER_STATUS = 'A'
                JOIN USER_ENTITY makerEntity
                  ON makerEntity.USER_ID = maker.USER_ID
                 AND makerEntity.ENTITY_ID = acct.ENTITY_ID
                 AND makerEntity.ACTIVE_FLAG = 'Y'
                WHERE acct.ACTIVE_FLAG = 'Y'
                  AND ? >= slab.MIN_AMOUNT
                  AND (slab.MAX_AMOUNT IS NULL
                       OR ? <= slab.MAX_AMOUNT)
                  AND EXISTS (
                      SELECT 1
                      FROM APPROVAL_RULE_STAGE st
                      WHERE st.RULE_ID = r.RULE_ID
                  )
                  AND ROWNUM = 1
                """, TEST_AMOUNT, TEST_AMOUNT);

        String makerId = (String) config.get("MAKER_ID");
        long accountId =
                ((Number) config.get("ACCOUNT_ID")).longValue();
        long serviceId =
                ((Number) config.get("SERVICE_ID")).longValue();
        long ruleId =
                ((Number) config.get("RULE_ID")).longValue();
        long slabId =
                ((Number) config.get("SLAB_ID")).longValue();

        approvedAuthId = createAuthorization(
                makerId, serviceId, ruleId, slabId, accountId, "A");

        secondApprovedAuthId = createAuthorization(
                makerId, serviceId, ruleId, slabId, accountId, "A");

        nonApprovedAuthId = createAuthorization(
                makerId, serviceId, ruleId, slabId, accountId, "Q");

        reset(cbsClient);
    }

    @AfterEach
    void cleanUp() {
        deleteAuthorization(approvedAuthId);
        deleteAuthorization(secondApprovedAuthId);
        deleteAuthorization(nonApprovedAuthId);
    }

    @Test
    void cbsSuccessShouldPersistSuccessfulAttemptAndReference() {
        String key = uniqueKey("SUCCESS");
        String cbsReference = "CBS-REF-" + UUID.randomUUID();

        when(cbsClient.post(any(CbsPostingRequest.class)))
                .thenReturn(new CbsPostingResponse(
                        CbsPostingResponse.Status.SUCCESS,
                        cbsReference,
                        null,
                        null));

        PostingService.PostingResult result =
                postingService.postApproved(approvedAuthId, key);

        assertEquals("SUCCESS", result.status());

        Map<String, Object> row =
                findAttempt(result.postingAttemptId());

        assertEquals("SUCCESS", row.get("POSTING_STATUS"));
        assertEquals(cbsReference, row.get("CBS_REFERENCE"));
        assertNotNull(row.get("COMPLETED_AT"));
        assertNull(row.get("ERROR_CODE"));

        verify(cbsClient, times(1))
                .post(any(CbsPostingRequest.class));
    }

    @Test
    void newKeyAfterSuccessMustNotPostAgain() {
        when(cbsClient.post(any())).thenReturn(new CbsPostingResponse(
                CbsPostingResponse.Status.SUCCESS, "DEMO-REFERENCE", null, null));
        var first = postingService.postApproved(approvedAuthId, uniqueKey("FIRST"));
        var second = postingService.postApproved(approvedAuthId, uniqueKey("SECOND"));
        assertEquals(first.postingAttemptId(), second.postingAttemptId());
        assertEquals("SUCCESS", second.status());
        verify(cbsClient, times(1)).post(any());
    }

    @Test
    void unknownOutcomeRemainsBlockedUntilCbsConfirms() {
        when(cbsClient.post(any())).thenThrow(new CbsOutcomeUnknownException("timeout"));
        var first = postingService.postApproved(approvedAuthId, uniqueKey("UNCERTAIN"));
        when(cbsClient.lookup(anyString())).thenReturn(java.util.Optional.empty());
        assertEquals("PENDING", postingService.reconcile(approvedAuthId).status());
        assertThrows(IllegalStateException.class,
                () -> postingService.postApproved(approvedAuthId, uniqueKey("BLOCKED")));
        when(cbsClient.lookup(anyString())).thenReturn(java.util.Optional.of(new CbsPostingResponse(
                CbsPostingResponse.Status.SUCCESS, "DEMO-CONFIRMED", null, null)));
        assertEquals("SUCCESS", postingService.reconcile(approvedAuthId).status());
        assertEquals("SUCCESS", findAttempt(first.postingAttemptId()).get("POSTING_STATUS"));
        verify(cbsClient, times(1)).post(any());
    }

    @Test
    void cbsRejectionShouldPersistFailureDetails() {
        String key = uniqueKey("REJECT");

        when(cbsClient.post(any(CbsPostingRequest.class)))
                .thenReturn(new CbsPostingResponse(
                        CbsPostingResponse.Status.REJECTED,
                        null,
                        "CBS_REJECTED",
                        "Account posting rejected"));

        PostingService.PostingResult result =
                postingService.postApproved(approvedAuthId, key);

        assertEquals("FAILED", result.status());

        Map<String, Object> row =
                findAttempt(result.postingAttemptId());

        assertEquals("FAILED", row.get("POSTING_STATUS"));
        assertEquals("CBS_REJECTED", row.get("ERROR_CODE"));
        assertEquals(
                "Account posting rejected",
                row.get("ERROR_MESSAGE"));
        assertNotNull(row.get("COMPLETED_AT"));

        verify(cbsClient, times(1))
                .post(any(CbsPostingRequest.class));
    }

    @Test
    void unknownCbsOutcomeShouldRemainPendingAndNotCallCbsAgain() {
        String key = uniqueKey("TIMEOUT");

        when(cbsClient.post(any(CbsPostingRequest.class)))
                .thenThrow(new CbsOutcomeUnknownException(
                        "CBS response timed out"));

        PostingService.PostingResult first =
                postingService.postApproved(approvedAuthId, key);

        assertEquals("PENDING", first.status());

        Map<String, Object> row =
                findAttempt(first.postingAttemptId());

        assertEquals("PENDING", row.get("POSTING_STATUS"));
        assertNull(row.get("COMPLETED_AT"));

        PostingService.PostingResult replay =
                postingService.postApproved(approvedAuthId, key);

        assertEquals("PENDING", replay.status());
        assertEquals(
                first.postingAttemptId(),
                replay.postingAttemptId());

        verify(cbsClient, times(1))
                .post(any(CbsPostingRequest.class));
    }

    @Test
    void differentKeyShouldBeBlockedWhileAttemptIsPending() {
        String firstKey = uniqueKey("PENDING");
        String secondKey = uniqueKey("RETRY");

        when(cbsClient.post(any(CbsPostingRequest.class)))
                .thenThrow(new CbsOutcomeUnknownException(
                        "CBS outcome is unknown"));

        PostingService.PostingResult first =
                postingService.postApproved(approvedAuthId, firstKey);

        assertEquals("PENDING", first.status());

        assertThrows(
                IllegalStateException.class,
                () -> postingService.postApproved(
                        approvedAuthId, secondKey));

        assertEquals(1, countAttempts(approvedAuthId));

        verify(cbsClient, times(1))
                .post(any(CbsPostingRequest.class));
    }

    @Test
    void successfulReplayShouldNotCallCbsAgain() {
        String key = uniqueKey("REPLAY");

        when(cbsClient.post(any(CbsPostingRequest.class)))
                .thenReturn(new CbsPostingResponse(
                        CbsPostingResponse.Status.SUCCESS,
                        "CBS-REPLAY-" + UUID.randomUUID(),
                        null,
                        null));

        PostingService.PostingResult first =
                postingService.postApproved(approvedAuthId, key);

        PostingService.PostingResult replay =
                postingService.postApproved(approvedAuthId, key);

        assertEquals("SUCCESS", first.status());
        assertEquals("SUCCESS", replay.status());
        assertEquals(
                first.postingAttemptId(),
                replay.postingAttemptId());
        assertEquals(1, countAttempts(approvedAuthId));

        verify(cbsClient, times(1))
                .post(any(CbsPostingRequest.class));
    }

    @Test
    void idempotencyKeyBelongingToAnotherAuthorizationShouldBeRejected() {
        String key = uniqueKey("CROSS-AUTH");

        when(cbsClient.post(any(CbsPostingRequest.class)))
                .thenThrow(new CbsOutcomeUnknownException(
                        "Keep first attempt pending"));

        PostingService.PostingResult first =
                postingService.postApproved(approvedAuthId, key);

        assertEquals("PENDING", first.status());

        assertThrows(
                IllegalStateException.class,
                () -> postingService.postApproved(
                        secondApprovedAuthId, key));

        assertEquals(1, countAttempts(approvedAuthId));
        assertEquals(0, countAttempts(secondApprovedAuthId));

        verify(cbsClient, times(1))
                .post(any(CbsPostingRequest.class));
    }

    @Test
    void nonApprovedAuthorizationShouldNotCreateAttemptOrCallCbs() {
        assertThrows(
                IllegalStateException.class,
                () -> postingService.postApproved(
                        nonApprovedAuthId,
                        uniqueKey("NOT-APPROVED")));

        assertEquals(0, countAttempts(nonApprovedAuthId));

        verifyNoInteractions(cbsClient);
    }

    private long createAuthorization(
            String makerId,
            long serviceId,
            long ruleId,
            long slabId,
            long accountId,
            String status) {

        String businessRef =
                businessRefPrefix + UUID.randomUUID();

        jdbcTemplate.update("""
                INSERT INTO CORPAUTH (
                    CR_BY,
                    SERVICE_ID,
                    BUSINESS_REF,
                    AUTH_STATUS,
                    RULE_SL,
                    DTL_SL,
                    ITER_SL,
                    COMP_STEPS,
                    NXT_STEP,
                    ACCOUNT_ID,
                    AMOUNT
                )
                VALUES (?, ?, ?, ?, ?, ?, 1, 0, 1, ?, ?)
                """,
                makerId,
                serviceId,
                businessRef,
                status,
                ruleId,
                slabId,
                accountId,
                TEST_AMOUNT);

        Long id = jdbcTemplate.queryForObject("""
                SELECT AUTH_ID
                FROM CORPAUTH
                WHERE BUSINESS_REF = ?
                """, Long.class, businessRef);

        assertNotNull(id, "Test authorization should be created");

        return id;
    }

    private Map<String, Object> findAttempt(long attemptId) {
        return jdbcTemplate.queryForMap("""
                SELECT
                    POSTING_ATTEMPT_ID,
                    AUTH_ID,
                    ATTEMPT_NO,
                    IDEMPOTENCY_KEY,
                    POSTING_STATUS,
                    CBS_REFERENCE,
                    ERROR_CODE,
                    ERROR_MESSAGE,
                    STARTED_AT,
                    COMPLETED_AT
                FROM POSTING_ATTEMPT
                WHERE POSTING_ATTEMPT_ID = ?
                """, attemptId);
    }

    private int countAttempts(long authId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM POSTING_ATTEMPT
                WHERE AUTH_ID = ?
                """, Integer.class, authId);

        return count == null ? 0 : count;
    }

    private String uniqueKey(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private void deleteAuthorization(long authId) {
        if (authId <= 0) {
            return;
        }

        // These fixtures create no iterations or queue entries.
        jdbcTemplate.update(
                "DELETE FROM POSTING_ATTEMPT WHERE AUTH_ID = ?",
                authId);

        jdbcTemplate.update(
                "DELETE FROM CORPAUTH WHERE AUTH_ID = ?",
                authId);
    }
}
