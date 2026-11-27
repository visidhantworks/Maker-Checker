
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@org.springframework.context.annotation.Import(PinProofTestSupport.Configuration.class)
@SpringBootTest
class ResubmitConfirmationStageTwoOracleIntegrationTest {
    @Autowired private PinProofTestSupport pinProofs;


    private static final String VALID_TPIN = "4826";
    private static final BigDecimal TEST_AMOUNT =
            new BigDecimal("100.00");

    @Autowired
    private ResubmitConfirmationStageTwoTransactionService stageTwoService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private SessionTokenService sessionTokenService;

    @Autowired
    private PasswordHashService passwordHashService;

    @Autowired
    private TrustedContextTransactionService trustedContextService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private String makerId;
    private String sessionToken;
    private long sessionId;
    private long entityId;

    private long authId;
    private long oldIterationId;
    private long serviceId;
    private long accountId;
    private long ruleId;
    private long slabId;
    private long oldIterationNo;

    private String businessRef;

    private String originalUserStatus;
    private Integer originalFailedAttempts;
    private String originalTpinHash;

    @BeforeEach
    void prepareMakerSession() {
        /*
         * Find an existing configuration that supports the test amount.
         * The maker must have an active entity assignment.
         * Every approval stage must have enough eligible checkers.
         */
        Map<String, Object> config = jdbcTemplate.queryForMap("""
            SELECT
                maker.USER_ID AS MAKER_ID,
                acct.ENTITY_ID,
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
              AND EXISTS (
                  SELECT 1 FROM USER_ACCOUNT_ROLE makerRole
                  JOIN WORKFLOW_ROLE makerWorkflowRole ON makerWorkflowRole.ROLE_ID=makerRole.ROLE_ID
                  WHERE makerRole.USER_ID=maker.USER_ID AND makerRole.ACCOUNT_ID=acct.ACCOUNT_ID
                    AND makerRole.ACTIVE_FLAG='Y' AND makerWorkflowRole.ROLE_CODE IN ('M','MC')
              )
              AND ? >= slab.MIN_AMOUNT
              AND (slab.MAX_AMOUNT IS NULL
                   OR ? <= slab.MAX_AMOUNT)
              AND EXISTS (
                  SELECT 1
                  FROM APPROVAL_RULE_STAGE st
                  WHERE st.RULE_ID = r.RULE_ID
              )
              AND NOT EXISTS (
                  SELECT 1
                  FROM APPROVAL_RULE_STAGE st
                  JOIN WORKFLOW_ROLE wr
                    ON wr.ROLE_CODE = st.REQUIRED_ROLE
                  WHERE st.RULE_ID = r.RULE_ID
                    AND (
                        SELECT COUNT(DISTINCT uar.USER_ID)
                        FROM USER_ACCOUNT_ROLE uar
                        JOIN APP_USER checker
                          ON checker.USER_ID = uar.USER_ID
                         AND checker.USER_STATUS = 'A'
                        JOIN USER_ENTITY checkerEntity
                          ON checkerEntity.USER_ID = checker.USER_ID
                         AND checkerEntity.ENTITY_ID = acct.ENTITY_ID
                         AND checkerEntity.ACTIVE_FLAG = 'Y'
                        WHERE uar.ACCOUNT_ID = acct.ACCOUNT_ID
                          AND uar.ROLE_ID = wr.ROLE_ID
                          AND uar.ACTIVE_FLAG = 'Y'
                          AND uar.USER_ID <> maker.USER_ID
                    ) < st.REQUIRED_COUNT
              )
              AND ROWNUM = 1
            """, TEST_AMOUNT, TEST_AMOUNT);

        makerId = (String) config.get("MAKER_ID");
        entityId = ((Number) config.get("ENTITY_ID")).longValue();
        accountId = ((Number) config.get("ACCOUNT_ID")).longValue();
        serviceId = ((Number) config.get("SERVICE_ID")).longValue();
        ruleId = ((Number) config.get("RULE_ID")).longValue();
        slabId = ((Number) config.get("SLAB_ID")).longValue();

        assertNotNull(makerId, "A configured maker must be available");

        Map<String, Object> user = jdbcTemplate.queryForMap("""
            SELECT USER_STATUS, FAILED_TPIN_ATTEMPTS, TPIN_HASH
            FROM APP_USER
            WHERE USER_ID = ?
            """, makerId);

        originalUserStatus = (String) user.get("USER_STATUS");

        Object failedAttempts = user.get("FAILED_TPIN_ATTEMPTS");
        originalFailedAttempts = failedAttempts == null
                ? 0
                : ((Number) failedAttempts).intValue();

        originalTpinHash = (String) user.get("TPIN_HASH");

        jdbcTemplate.update("""
            UPDATE APP_USER
            SET USER_STATUS = 'A',
                FAILED_TPIN_ATTEMPTS = 0,
                TPIN_HASH = ?
            WHERE USER_ID = ?
            """,
            passwordHashService.hashPassword(VALID_TPIN),
            makerId);

        businessRef = "RESUBMIT-IT-" + UUID.randomUUID();

        /*
         * Create a dedicated returned authorization.
         * AUTH_ID and ITERATION_ID are Oracle identity columns.
         */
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
                AMOUNT,
                RETURNED_AT
            )
            VALUES (?, ?, ?, 'Q', ?, ?, 1, 0, 1, ?, ?, LOCALTIMESTAMP)
            """,
            makerId,
            serviceId,
            businessRef,
            ruleId,
            slabId,
            accountId,
            TEST_AMOUNT);

        authId = jdbcTemplate.queryForObject("""
            SELECT AUTH_ID
            FROM CORPAUTH
            WHERE BUSINESS_REF = ?
            """, Long.class, businessRef);

        jdbcTemplate.update("""
            INSERT INTO CORPAUTH_ITERATION (
                AUTH_ID,
                ITERATION_NO,
                ITERATION_STATUS
            )
            VALUES (?, 1, 'Q')
            """, authId);

        oldIterationNo = 1L;

        oldIterationId = jdbcTemplate.queryForObject("""
            SELECT ITERATION_ID
            FROM CORPAUTH_ITERATION
            WHERE AUTH_ID = ?
              AND ITERATION_NO = ?
            """, Long.class, authId, oldIterationNo);

        sessionToken = sessionTokenService.generateToken();
        String sessionSalt = sessionTokenService.generateSalt();

        Number createdSessionId = sessionRepository.createSession(
                makerId,
                entityId,
                "WEB",
                sessionToken,
                sessionSalt);

        assertNotNull(createdSessionId);
        sessionId = createdSessionId.longValue();
        assertTrue(sessionId > 0);
    }

    @AfterEach
    void restoreMakerState() {
        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            try {
                if (sessionId > 0 && sessionToken != null) {
                    try {
                        sessionRepository.endSession(
                                sessionId, sessionToken);
                    } catch (Exception ignored) {
                        // The session may already have been ended.
                    }
                }

                if (makerId != null && originalUserStatus != null) {
                    jdbcTemplate.update("""
                        UPDATE APP_USER
                        SET USER_STATUS = ?,
                            FAILED_TPIN_ATTEMPTS = ?,
                            TPIN_HASH = ?
                        WHERE USER_ID = ?
                        """,
                        originalUserStatus,
                        originalFailedAttempts,
                        originalTpinHash,
                        makerId);
                }

                if (authId > 0) {
                    jdbcTemplate.update("""
                        DELETE FROM NOTIFICATION
                        WHERE AUTH_ID = ?
                        """, authId);

                     

                    jdbcTemplate.update("""
                        DELETE FROM CORPAUTHQ
                        WHERE ITERATION_ID IN (
                            SELECT ITERATION_ID
                            FROM CORPAUTH_ITERATION
                            WHERE AUTH_ID = ?
                        )
                        """, authId);

                    jdbcTemplate.update("""
                        DELETE FROM CORPAUTHACTIONS
                        WHERE ITERATION_ID IN (
                            SELECT ITERATION_ID
                            FROM CORPAUTH_ITERATION
                            WHERE AUTH_ID = ?
                        )
                        """, authId);

                  
                    jdbcTemplate.update("""
                        DELETE FROM CORPAUTH_ITERATION
                        WHERE AUTH_ID = ?
                        """, authId);

                    jdbcTemplate.update("""
                        DELETE FROM CORPAUTH
                        WHERE AUTH_ID = ?
                        """, authId);
                }
            } finally {
                trustedContextService.clear();
            }
        });
    }

    @Test
    void stageTwoResubmitsRequestAndRollsBackAllWorkflowChanges() {
        Map<String, Object> original = jdbcTemplate.queryForMap("""
            SELECT AUTH_STATUS, ITER_SL, COMP_STEPS, NXT_STEP
            FROM CORPAUTH
            WHERE AUTH_ID = ?
            """, authId);

        assertEquals("Q", original.get("AUTH_STATUS"));

        String idempotencyKey = "RESUBMIT-IT-" + UUID.randomUUID();
        String requestKey = "RESUBMIT-REQ-" + UUID.randomUUID();

        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        assertThrows(
                RollbackAfterSuccessfulExecution.class,
                () -> tx.executeWithoutResult(status -> {
                    Timestamp expiresAt = Timestamp.from(
                            Instant.now().plusSeconds(600));

                    jdbcTemplate.update("""
                        INSERT INTO CONFIRM_REQUEST (
                            SESSION_ID,
                            USER_ID,
                            SERVICE_ID,
                            REQUEST_KEY,
                            REQUEST_AMOUNT,
                            ACTION_CODE,
                            CURRENT_STAGE,
                            IDEMPOTENCY_KEY,
                            REQUEST_STATUS,
                            CREATED_AT,
                            EXPIRES_AT,
                            RELATED_AUTH_ID,
                            RELATED_ITERATION_ID,
                            RETURN_REMARKS
                        )
                        VALUES (
                            ?, ?, ?, ?, ?,
                            'RESUBMIT', 1, ?,
                            'IN_PROGRESS',
                            SYSTIMESTAMP, ?, ?, ?, ?
                        )
                        """,
                        sessionId,
                        makerId,
                        serviceId,
                        requestKey,
                        TEST_AMOUNT,
                        idempotencyKey,
                        expiresAt,
                        authId,
                        oldIterationId,
                        "Reviewed the request");

                    Number confirmId = jdbcTemplate.queryForObject("""
                        SELECT CONFIRM_ID
                        FROM CONFIRM_REQUEST
                        WHERE IDEMPOTENCY_KEY = ?
                        """, Number.class, idempotencyKey);

                    assertNotNull(confirmId);

                    Map<String, Object> result =
                            stageTwoService.execute(confirmId.longValue(), sessionId, sessionToken, pinProofs.authorize(confirmId.longValue(), sessionId, sessionToken, VALID_TPIN));

                    assertEquals(
                            Boolean.TRUE,
                            result.get("successful"),
                            "Resubmit failed: " + result);

                    assertEquals(
                            "RESUBMIT_COMPLETED",
                            result.get("code"));

                    assertEquals(
                            "COMPLETED",
                            jdbcTemplate.queryForObject("""
                                SELECT REQUEST_STATUS
                                FROM CONFIRM_REQUEST
                                WHERE CONFIRM_ID = ?
                                """,
                                String.class,
                                confirmId.longValue()));

                    Map<String, Object> updated =
                            jdbcTemplate.queryForMap("""
                                SELECT AUTH_STATUS, ITER_SL,
                                       COMP_STEPS, NXT_STEP
                                FROM CORPAUTH
                                WHERE AUTH_ID = ?
                                """, authId);

                    assertEquals("P", updated.get("AUTH_STATUS"));
                    assertEquals(
                            oldIterationNo + 1,
                            ((Number) updated.get("ITER_SL")).longValue());
                    assertEquals(
                            0,
                            ((Number) updated.get("COMP_STEPS")).intValue());
                    assertEquals(
                            1,
                            ((Number) updated.get("NXT_STEP")).intValue());

                    Number newIterationId =
                            jdbcTemplate.queryForObject("""
                                SELECT ITERATION_ID
                                FROM CORPAUTH_ITERATION
                                WHERE AUTH_ID = ?
                                  AND ITERATION_NO = ?
                                  AND ITERATION_STATUS = 'P'
                                """,
                                Number.class,
                                authId,
                                oldIterationNo + 1);

                    assertNotNull(newIterationId);
                    assertNotEquals(
                            oldIterationId,
                            newIterationId.longValue());

                    Integer pendingCheckers =
                            jdbcTemplate.queryForObject("""
                                SELECT COUNT(*)
                                FROM CORPAUTHQ
                                WHERE ITERATION_ID = ?
                                  AND QUEUE_STATUS = 'P'
                                """,
                                Integer.class,
                                newIterationId.longValue());

                    assertNotNull(pendingCheckers);
                    assertTrue(
                            pendingCheckers > 0,
                            "Resubmission must rebuild the checker queue");

                    Integer chatCount =
                            jdbcTemplate.queryForObject("""
                                SELECT COUNT(*)
                                FROM CORPAUTH_CHAT
                                WHERE ITERATION_ID = ?
                                  AND SENDER_ID = ?
                                  AND MESSAGE_TYPE = 'RESUBMIT'
                                """,
                                Integer.class,
                                newIterationId.longValue(),
                                makerId);

                    assertNotNull(chatCount);
                    assertTrue(
                            chatCount > 0,
                            "Expected a resubmit chat entry");

                    Integer notificationCount =
                            jdbcTemplate.queryForObject("""
                                SELECT COUNT(*)
                                FROM NOTIFICATION n
                                WHERE n.AUTH_ID = ?
                                  AND n.EVENT_TYPE = 'RESUBMITTED'
                                  AND n.DELIVERY_STATUS = 'PENDING'
                                  AND EXISTS (
                                      SELECT 1
                                      FROM CORPAUTHQ q
                                      WHERE q.ITERATION_ID = ?
                                        AND q.CHECKER_ID = n.RECIPIENT_ID
                                        AND q.QUEUE_STATUS = 'P'
                                  )
                                """,
                                Integer.class,
                                authId,
                                newIterationId.longValue());

                    assertNotNull(notificationCount);
                    assertTrue(
                            notificationCount > 0,
                            "Expected notifications for pending checkers");

                    /*
                     * Throw only after all success assertions.
                     * This forces the outer transaction to roll back
                     * the confirmation and workflow mutations.
                     */
                    throw new RollbackAfterSuccessfulExecution();
                }));

        // The original fixture remains returned after rollback.
        assertEquals(
                "Q",
                jdbcTemplate.queryForObject("""
                    SELECT AUTH_STATUS
                    FROM CORPAUTH
                    WHERE AUTH_ID = ?
                    """, String.class, authId));

        assertEquals(
                oldIterationNo,
                jdbcTemplate.queryForObject("""
                    SELECT ITER_SL
                    FROM CORPAUTH
                    WHERE AUTH_ID = ?
                    """, Long.class, authId));

        assertEquals(
                0,
                jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM CONFIRM_REQUEST
                    WHERE IDEMPOTENCY_KEY = ?
                    """, Integer.class, idempotencyKey));

        assertEquals(
                0,
                jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM CORPAUTH_ITERATION
                    WHERE AUTH_ID = ?
                      AND ITERATION_NO = ?
                    """,
                    Integer.class,
                    authId,
                    oldIterationNo + 1));
    }

    private static final class RollbackAfterSuccessfulExecution
            extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
