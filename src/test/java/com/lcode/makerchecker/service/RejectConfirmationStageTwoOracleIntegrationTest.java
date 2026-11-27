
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
class RejectConfirmationStageTwoOracleIntegrationTest {
    @Autowired private PinProofTestSupport pinProofs;


    private static final String TEST_CHECKER_ID = "TEST_CHECKER_001";
    private static final String VALID_TPIN = "4826";
    private static final long AUTH_ID = 25L;
    private static final long ITERATION_ID = 26L;
    private static final long ENTITY_ID = 1L;

    @Autowired
    private RejectConfirmationStageTwoTransactionService stageTwoService;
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
        assertNotNull(originalTpinHash);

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
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            trustedContextService.establish(sessionId, sessionToken);

            try {
                Map<String, Object> identity = jdbcTemplate.queryForMap("""
                        SELECT
                            SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID') AS ACTOR_ID,
                            SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID') AS SESSION_ID,
                            SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID') AS ENTITY_ID
                        FROM DUAL
                        """);

                System.out.println("REJECT TRUSTED CONTEXT DIAGNOSTIC: " + identity);
                System.out.println("EXPECTED SESSION ID: " + sessionId);
                System.out.println("EXPECTED USER ID: " + TEST_CHECKER_ID);
            } finally {
                trustedContextService.clear();
            }
        });
    }

    @Test
    void stageTwoExecutesRejectAndRollsBackAllWorkflowChanges() {
        String initialAuthStatus = jdbcTemplate.queryForObject(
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
                initialAuthStatus,
                "Authorization 25 must be pending before this test runs"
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

        Map<String, Object> authorization = jdbcTemplate.queryForMap(
                """
                SELECT SERVICE_ID, AMOUNT, CR_BY
                FROM CORPAUTH
                WHERE AUTH_ID = ?
                """,
                AUTH_ID
        );

        Number serviceId = (Number) authorization.get("SERVICE_ID");
        BigDecimal amount = (BigDecimal) authorization.get("AMOUNT");
        String makerId = (String) authorization.get("CR_BY");

        assertNotNull(serviceId);
        assertNotNull(amount);
        assertNotNull(makerId);

        String idempotencyKey = "REJECT-STAGE2-" + UUID.randomUUID();
        String remarks = "Reject due to incorrect beneficiary details.";

        TransactionTemplate transactionTemplate =
                new TransactionTemplate(transactionManager);

        assertThrows(
                RollbackAfterSuccessfulExecution.class,
                () -> transactionTemplate.executeWithoutResult(status -> {
                    Timestamp expiresAt = Timestamp.from(
                            Instant.now().plusSeconds(600)
                    );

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
                                'REJECT', 1, ?,
                                'IN_PROGRESS',
                                SYSTIMESTAMP, ?, ?, ?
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

                    Number confirmationId = jdbcTemplate.queryForObject(
                            """
                            SELECT CONFIRM_ID
                            FROM CONFIRM_REQUEST
                            WHERE IDEMPOTENCY_KEY = ?
                            """,
                            Number.class,
                            idempotencyKey
                    );

                    assertNotNull(confirmationId);

                    Map<String, Object> result = stageTwoService.execute(confirmationId.longValue(), sessionId, sessionToken, pinProofs.authorize(confirmationId.longValue(), sessionId, sessionToken, VALID_TPIN));

                    assertEquals(
                            Boolean.TRUE,
                            result.get("successful"),
                            "Reject Stage Two should succeed. Result: " + result
                    );

                    // Confirmation must be completed.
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

                    // The authorization must be rejected.
                    assertEquals(
                            "R",
                            jdbcTemplate.queryForObject(
                                    """
                                    SELECT AUTH_STATUS
                                    FROM CORPAUTH
                                    WHERE AUTH_ID = ?
                                    """,
                                    String.class,
                                    AUTH_ID
                            ),
                            "Rejected authorization must have status R"
                    );

                    // No pending checker assignments should remain.
                    Integer pendingQueueCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(*)
                            FROM CORPAUTHQ
                            WHERE ITERATION_ID = ?
                              AND QUEUE_STATUS = 'P'
                            """,
                            Integer.class,
                            ITERATION_ID
                    );

                    assertEquals(
                            0,
                            pendingQueueCount,
                            "Reject must cancel pending checker assignments"
                    );

                    // Verify that the reject action was recorded.
                    Integer actionCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(*)
                            FROM CORPAUTHACTIONS
                            WHERE ITERATION_ID = ?
                              AND ACTOR_ID = ?
                              AND ACTION_CODE = 'R'
                              AND REMARKS = ?
                            """,
                            Integer.class,
                            ITERATION_ID,
                            TEST_CHECKER_ID,
                            remarks
                    );

                    assertTrue(
                            actionCount != null && actionCount > 0,
                            "A Reject action record must be created"
                    );

                    // Verify that the audit record was written.
                    Integer auditCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(*)
                            FROM CORPAUTH_AUDIT
                            WHERE ITERATION_ID = ?
                              AND ACTOR_ID = ?
                              AND ACTION_CODE = 'R'
                              AND REMARKS = ?
                            """,
                            Integer.class,
                            ITERATION_ID,
                            TEST_CHECKER_ID,
                            remarks
                    );

                    assertTrue(
                            auditCount != null && auditCount > 0,
                            "A Reject audit record must be created"
                    );

                    // Both notification templates must be configured and used.
                    Integer templateCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(DISTINCT CHANNEL)
                            FROM NOTIFICATION_TEMPLATE
                            WHERE EVENT_TYPE = 'REQUEST_REJECTED'
                              AND ACTIVE_FLAG = 'Y'
                              AND CHANNEL IN ('IN_APP', 'PUSH')
                            """,
                            Integer.class
                    );

                    assertEquals(
                            2,
                            templateCount,
                            "Active REJECTED templates for IN_APP and PUSH are required"
                    );

                    Integer notificationCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(*)
                            FROM NOTIFICATION
                            WHERE AUTH_ID = ?
                              AND RECIPIENT_ID = ?
                              AND EVENT_TYPE = 'REQUEST_REJECTED'
                              AND CHANNEL IN ('IN_APP', 'PUSH')
                            """,
                            Integer.class,
                            AUTH_ID,
                            makerId
                    );

                    assertTrue(
                            notificationCount != null && notificationCount >= 2,
                            "Maker should receive Reject notifications on both channels"
                    );

                    Integer inAppCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(*)
                            FROM NOTIFICATION
                            WHERE AUTH_ID = ?
                              AND RECIPIENT_ID = ?
                              AND EVENT_TYPE = 'REQUEST_REJECTED'
                              AND CHANNEL = 'IN_APP'
                            """,
                            Integer.class,
                            AUTH_ID,
                            makerId
                    );

                    Integer pushCount = jdbcTemplate.queryForObject(
                            """
                            SELECT COUNT(*)
                            FROM NOTIFICATION
                            WHERE AUTH_ID = ?
                              AND RECIPIENT_ID = ?
                              AND EVENT_TYPE = 'REQUEST_REJECTED'
                              AND CHANNEL = 'PUSH'
                            """,
                            Integer.class,
                            AUTH_ID,
                            makerId
                    );

                    assertTrue(inAppCount != null && inAppCount > 0,
                            "An IN_APP notification must be created");
                    assertTrue(pushCount != null && pushCount > 0,
                            "A PUSH notification must be created");

                    // Throw only after all assertions have passed.
                    // This intentionally rolls back the test workflow.
                    throw new RollbackAfterSuccessfulExecution();
                })
        );

        // The outer transaction must have rolled back the workflow changes.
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

        Integer leftoverNotifications = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM NOTIFICATION
                WHERE AUTH_ID = ?
                  AND EVENT_TYPE = 'REQUEST_REJECTED'
                  AND RECIPIENT_ID = ?
                """,
                Integer.class,
                AUTH_ID,
                makerId
        );

        // This count may include older notifications for the same authorization.
        // Do not assert zero here unless the test isolates pre-existing records.
        assertNotNull(leftoverNotifications);
    }

    private static final class RollbackAfterSuccessfulExecution
            extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

    }
}
