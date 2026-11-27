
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
class ReturnConfirmationStageTwoOracleIntegrationTest {
    @Autowired private PinProofTestSupport pinProofs;


    private static final String TEST_CHECKER_ID = "TEST_CHECKER_001";
    private static final String VALID_TPIN = "4826";
    private static final long AUTH_ID = 25L;
    private static final long ITERATION_ID = 26L;
    private static final long ENTITY_ID = 1L;

    @Autowired
    private ReturnConfirmationStageTwoTransactionService stageTwoService;

    @Autowired
    private TrustedContextTransactionService trustedContextService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private SessionTokenService sessionTokenService;

    @Autowired
    private PasswordHashService passwordHashService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Integer originalFailedAttempts;
    private String originalUserStatus;
    private String originalTpinHash;

    private long sessionId;
    private String sessionToken;

    @BeforeEach
    void prepareCheckerSession() {
        originalFailedAttempts = jdbcTemplate.queryForObject(
                """
                SELECT FAILED_TPIN_ATTEMPTS
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                Integer.class,
                TEST_CHECKER_ID
        );

        originalUserStatus = jdbcTemplate.queryForObject(
                """
                SELECT USER_STATUS
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                String.class,
                TEST_CHECKER_ID
        );

        originalTpinHash = jdbcTemplate.queryForObject(
                """
                SELECT TPIN_HASH
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                String.class,
                TEST_CHECKER_ID
        );

        assertNotNull(originalFailedAttempts,
                "Checker must exist in APP_USER");
        assertNotNull(originalUserStatus);

        jdbcTemplate.update(
                """
                UPDATE APP_USER
                SET USER_STATUS = 'A',
                    FAILED_TPIN_ATTEMPTS = 0,
                    TPIN_HASH = ?
                WHERE USER_ID = ?
                """,
                passwordHashService.hashPassword(VALID_TPIN),
                TEST_CHECKER_ID
        );

        sessionToken = sessionTokenService.generateToken();
        String sessionSalt = sessionTokenService.generateSalt();

        Number createdSessionId = sessionRepository.createSession(
                TEST_CHECKER_ID,
                ENTITY_ID,
                "WEB",
                sessionToken,
                sessionSalt
        );

        assertNotNull(createdSessionId);
        sessionId = createdSessionId.longValue();
        assertTrue(sessionId > 0);
    }

    @AfterEach
    void restoreCheckerState() {
        try {
            if (sessionId > 0 && sessionToken != null) {
                try {
                    sessionRepository.endSession(sessionId, sessionToken);
                } catch (Exception ignored) {
                    // The verification flow may already have ended the session.
                }
            }
        } finally {
            if (originalUserStatus != null && originalFailedAttempts != null) {
                jdbcTemplate.update(
                        """
                        UPDATE APP_USER
                        SET USER_STATUS = ?,
                            FAILED_TPIN_ATTEMPTS = ?
                        WHERE USER_ID = ?
                        """,
                        originalUserStatus,
                        originalFailedAttempts,
                        TEST_CHECKER_ID
                );
            }

            if (originalTpinHash != null) {
                jdbcTemplate.update(
                        """
                        UPDATE APP_USER
                        SET TPIN_HASH = ?
                        WHERE USER_ID = ?
                        """,
                        originalTpinHash,
                        TEST_CHECKER_ID
                );
            }
        }
    }

    @Test
    void diagnosticPrintsTrustedIdentityForFreshCheckerSession() {
        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            trustedContextService.establish(sessionId, sessionToken);

            try {
                Map<String, Object> identity = jdbcTemplate.queryForMap(
                        """
                        SELECT
                            SYS_CONTEXT(
                                'MC_TRUSTED_CTX', 'ACTOR_ID'
                            ) AS ACTOR_ID,
                            SYS_CONTEXT(
                                'MC_TRUSTED_CTX', 'SESSION_ID'
                            ) AS SESSION_ID,
                            SYS_CONTEXT(
                                'MC_TRUSTED_CTX', 'ENTITY_ID'
                            ) AS ENTITY_ID
                        FROM DUAL
                        """
                );

                System.out.println(
                        "TRUSTED CONTEXT DIAGNOSTIC: " + identity);
                System.out.println("EXPECTED SESSION ID: " + sessionId);
                System.out.println("EXPECTED USER ID: " + TEST_CHECKER_ID);
            } finally {
                trustedContextService.clear();
            }
        });
    }

    @Test
    void stageTwoExecutesReturnAndRollsBackAllWorkflowChanges() {
        String authStatus = jdbcTemplate.queryForObject(
                """
                SELECT AUTH_STATUS
                FROM CORPAUTH
                WHERE AUTH_ID = ?
                """,
                String.class,
                AUTH_ID
        );

        assertEquals(
                "P",
                authStatus,
                "Authorization 25 must still be pending before this test runs"
        );

        Integer matchingIteration = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM CORPAUTH_ITERATION
                WHERE AUTH_ID = ?
                  AND ITERATION_ID = ?
                  AND ITERATION_NO = 1
                  AND ITERATION_STATUS = 'P'
                """,
                Integer.class,
                AUTH_ID,
                ITERATION_ID
        );

        assertEquals(
                1,
                matchingIteration,
                "Expected pending iteration 26 for authorization 25"
        );

        Integer assignedChecker = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM CORPAUTHQ
                WHERE ITERATION_ID = ?
                  AND CHECKER_ID = ?
                  AND QUEUE_STATUS = 'P'
                """,
                Integer.class,
                ITERATION_ID,
                TEST_CHECKER_ID
        );

        assertTrue(
                assignedChecker != null && assignedChecker > 0,
                "The test checker must have a pending assignment"
        );

        String idempotencyKey = "STAGE2-TEST-" + UUID.randomUUID();
        String remarks = "Please correct the beneficiary details.";

        TransactionTemplate transactionTemplate =
                new TransactionTemplate(transactionManager);

        assertThrows(
                RollbackAfterSuccessfulExecution.class,
                () -> transactionTemplate.executeWithoutResult(status -> {
                    Map<String, Object> authorization =
                            jdbcTemplate.queryForMap(
                                    """
                                    SELECT SERVICE_ID, AMOUNT
                                    FROM CORPAUTH
                                    WHERE AUTH_ID = ?
                                    """,
                                    AUTH_ID
                            );

                    Number serviceId =
                            (Number) authorization.get("SERVICE_ID");
                    BigDecimal amount =
                            (BigDecimal) authorization.get("AMOUNT");

                    assertNotNull(serviceId);
                    assertNotNull(amount);

                    // Use a Java-generated expiry so it shares the JVM clock.
                    Timestamp expiresAt =
                            Timestamp.from(Instant.now().plusSeconds(600));

                    jdbcTemplate.update(
                            """
                            INSERT INTO CONFIRM_REQUEST (
                                SESSION_ID,
                                USER_ID,
                                SERVICE_ID,
                                REQUEST_KEY,
                                REQUEST_AMOUNT,
                                RETURN_REMARKS,
                                ACTION_CODE,
                                CURRENT_STAGE,
                                IDEMPOTENCY_KEY,
                                REQUEST_STATUS,
                                CREATED_AT,
                                EXPIRES_AT,
                                RELATED_AUTH_ID,
                                RELATED_ITERATION_ID
                            )
                            VALUES (
                                ?, ?, ?, ?, ?, ?,
                                'RETURN', 1, ?,
                                'IN_PROGRESS',
                                SYSTIMESTAMP,
                                ?,
                                ?, ?
                            )
                            """,
                            sessionId,
                            TEST_CHECKER_ID,
                            serviceId.longValue(),
                            idempotencyKey,
                            amount,
                            remarks,
                            idempotencyKey,
                            expiresAt,
                            AUTH_ID,
                            ITERATION_ID
                    );

                    Number confirmationId =
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT CONFIRM_ID
                                    FROM CONFIRM_REQUEST
                                    WHERE IDEMPOTENCY_KEY = ?
                                    """,
                                    Number.class,
                                    idempotencyKey
                            );

                    assertNotNull(confirmationId);

                    // Diagnostic: inspect the stored expiry before Stage Two.
                    Map<String, Object> expiryDebug =
                            jdbcTemplate.queryForMap(
                                    """
                                    SELECT
                                        CONFIRM_ID,
                                        EXPIRES_AT,
                                        SYSTIMESTAMP AS DB_NOW,
                                        (
                                            CAST(EXPIRES_AT AS TIMESTAMP)
                                            - CAST(SYSTIMESTAMP AS TIMESTAMP)
                                        ) * 86400 AS SECONDS_REMAINING
                                    FROM CONFIRM_REQUEST
                                    WHERE IDEMPOTENCY_KEY = ?
                                    """,
                                    idempotencyKey
                            );

                    System.out.println("EXPIRY DEBUG: " + expiryDebug);
                    System.out.println("JAVA NOW: " + Instant.now());

                    Map<String, Object> result = stageTwoService.execute(confirmationId.longValue(), sessionId, sessionToken, pinProofs.authorize(confirmationId.longValue(), sessionId, sessionToken, VALID_TPIN));

                    // The service's result map uses "successful", not "success".
                    assertEquals(
                            Boolean.TRUE,
                            result.get("successful"),
                            "Stage Two should complete successfully. Result: "
                                    + result
                    );

                    assertEquals(
                            "COMPLETED",
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT REQUEST_STATUS
                                    FROM CONFIRM_REQUEST
                                    WHERE CONFIRM_ID = ?
                                    """,
                                    String.class,
                                    confirmationId.longValue()
                            )
                    );

                    String resultingAuthStatus =
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT AUTH_STATUS
                                    FROM CORPAUTH
                                    WHERE AUTH_ID = ?
                                    """,
                                    String.class,
                                    AUTH_ID
                            );

                    assertTrue(
                            "Q".equals(resultingAuthStatus)
                                    || "R".equals(resultingAuthStatus),
                            "Return should queue the request for the maker (Q), "
                                    + "or reject it at the iteration limit (R)"
                    );

                    Integer returnChatCount =
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT COUNT(*)
                                    FROM CORPAUTH_CHAT
                                    WHERE ITERATION_ID = ?
                                      AND SENDER_ID = ?
                                      AND MESSAGE_TYPE = 'RETURN'
                                      AND MESSAGE_TEXT = ?
                                    """,
                                    Integer.class,
                                    ITERATION_ID,
                                    TEST_CHECKER_ID,
                                    remarks
                            );

                    assertTrue(
                            returnChatCount != null && returnChatCount > 0,
                            "A RETURN chat entry should be recorded"
                    );

                    // Roll back only after the workflow and its effects pass.
                    throw new RollbackAfterSuccessfulExecution();
                })
        );

        // The outer transaction rolled back: authorization must be unchanged.
        assertEquals(
                "P",
                jdbcTemplate.queryForObject(
                        """
                        SELECT AUTH_STATUS
                        FROM CORPAUTH
                        WHERE AUTH_ID = ?
                        """,
                        String.class,
                        AUTH_ID
                ),
                "The test must not leave the authorization changed"
        );

        Integer leftoverConfirmation = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM CONFIRM_REQUEST
                WHERE IDEMPOTENCY_KEY = ?
                """,
                Integer.class,
                idempotencyKey
        );

        assertEquals(
                0,
                leftoverConfirmation,
                "The temporary confirmation must be rolled back"
        );
    }

    private static final class RollbackAfterSuccessfulExecution
            extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

    }
}
