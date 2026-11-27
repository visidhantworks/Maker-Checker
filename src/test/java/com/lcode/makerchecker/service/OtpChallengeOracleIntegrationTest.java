
package com.lcode.makerchecker.service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.mockito.Mockito.doReturn;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.OtpChallengeRepository.OtpChallenge;
import com.lcode.makerchecker.repository.SessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class OtpChallengeOracleIntegrationTest {

    private static final String TEST_USER_ID = "TEST_MAKER_001";
    private static final long ENTITY_ID = 1L;
    private static final long SERVICE_ID = 1L;
    private static final String CHANNEL = "WEB";
    private static final String ACTION_CODE = "SUBMIT";

    @Autowired
    private OtpChallengeService otpChallengeService;

 
    @MockitoSpyBean
    private ConfirmationRequestRepository confirmationRequestRepository;

    @Autowired
    private ConfirmationStageZeroTransactionService stageZeroService;

    @Autowired
    private ConfirmationStageOneTransactionService stageOneService;

private long confirmationId;

    @Autowired
    private SessionRepository sessionRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;  
    @Autowired
    private SessionTokenService sessionTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long sessionId;
    private String sessionToken;
    private String requestKey;

    @BeforeEach
    void createFreshTestSession() {
        sessionToken = sessionTokenService.generateToken();
        String sessionSalt = sessionTokenService.generateSalt();
        requestKey = "OTP-IT-" + UUID.randomUUID();

        Number createdSessionId = sessionRepository.createSession(
                TEST_USER_ID,
                ENTITY_ID,
                CHANNEL,
                sessionToken,
                sessionSalt
        );

        assertNotNull(createdSessionId, "Oracle should return a session ID");
        sessionId = createdSessionId.longValue();
        assertTrue(sessionId > 0, "Session ID must be positive");
    }

  
        @AfterEach
        void cleanUp() {
        try {
                if (confirmationId > 0) {
                jdbcTemplate.update(
                        "DELETE FROM CONFIRM_REQUEST WHERE CONFIRM_ID = ?",
                        confirmationId
                );
                }

                if (sessionId > 0) {
                jdbcTemplate.update(
                        """
                        DELETE FROM OTP_CHALLENGE
                        WHERE SESSION_ID = ?
                        AND USER_ID = ?
                        AND REQUEST_KEY = ?
                        """,
                        sessionId,
                        TEST_USER_ID,
                        requestKey
                );
                }
        } finally {
                if (sessionId > 0) {
                sessionRepository.endSession(sessionId, sessionToken);
                }
        }
        }


    @Test
    void shouldIssueOtpPersistChallengeAndVerifyAgainstOracle() {
        var issueResult = otpChallengeService.issue(
                sessionId,
                TEST_USER_ID,
                SERVICE_ID,
                requestKey,
                ACTION_CODE
        );

        assertTrue(issueResult.successful(), issueResult.message());
        assertNotNull(issueResult.otp());
        assertTrue(issueResult.otp().matches("\\d{6}"));

        List<OtpChallenge> challenges = jdbcTemplate.query(
                """
                SELECT OTP_CHALLENGE_ID,
                       SESSION_ID,
                       USER_ID,
                       SERVICE_ID,
                       REQUEST_KEY,
                       ACTION_CODE,
                       OTP_HASH,
                       EXPIRES_AT,
                       CASE WHEN EXPIRES_AT <= SYSTIMESTAMP THEN 1 ELSE 0 END AS IS_EXPIRED,
                       ATTEMPT_COUNT,
                       REGEN_COUNT,
                       USED_AT,
                       CREATED_AT,
                       LAST_ISSUED_AT
                FROM OTP_CHALLENGE
                WHERE SESSION_ID = ?
                  AND USER_ID = ?
                  AND SERVICE_ID = ?
                  AND REQUEST_KEY = ?
                  AND ACTION_CODE = ?
                """,
                (rs, rowNum) -> new OtpChallenge(
                        rs.getLong("OTP_CHALLENGE_ID"),
                        rs.getLong("SESSION_ID"),
                        rs.getString("USER_ID"),
                        rs.getLong("SERVICE_ID"),
                        rs.getString("REQUEST_KEY"),
                        rs.getString("ACTION_CODE"),
                        rs.getString("OTP_HASH"),
                        rs.getTimestamp("EXPIRES_AT"),
                        rs.getInt("ATTEMPT_COUNT"),
                        rs.getInt("REGEN_COUNT"),
                        rs.getTimestamp("USED_AT"),
                        rs.getTimestamp("CREATED_AT"),
                        rs.getTimestamp("LAST_ISSUED_AT"),
                        rs.getInt("IS_EXPIRED") == 1
                ),
                sessionId,
                TEST_USER_ID,
                SERVICE_ID,
                requestKey,
                ACTION_CODE
        );

        assertEquals(1, challenges.size());
        OtpChallenge challenge = challenges.get(0);

        assertEquals(sessionId, challenge.sessionId());
        assertEquals(TEST_USER_ID, challenge.userId());
        assertEquals(SERVICE_ID, challenge.serviceId());
        assertEquals(requestKey, challenge.requestKey());
        assertEquals(ACTION_CODE, challenge.actionCode());
        assertEquals(0, challenge.attemptCount());
        assertEquals(0, challenge.regenerationCount());
        assertNotNull(challenge.lastIssuedAt());
        assertNotNull(challenge.expiresAt());
        assertNull(challenge.usedAt());
        System.out.println("Java Instant.now(): " + java.time.Instant.now());
        System.out.println("Java ZonedDateTime.now(): " + java.time.ZonedDateTime.now());

        jdbcTemplate.queryForList(
                """
                SELECT CREATED_AT,
                    EXPIRES_AT,
                    LAST_ISSUED_AT,
                    SYSTIMESTAMP AS ORACLE_CURRENT_TIME,
                    LOCALTIMESTAMP AS ORACLE_LOCAL_TIME
                FROM OTP_CHALLENGE
                WHERE SESSION_ID = ?
                AND REQUEST_KEY = ?
                """,
                sessionId,
                requestKey
        ).forEach(System.out::println);

        var verificationResult = otpChallengeService.verify(
                sessionId,
                TEST_USER_ID,
                SERVICE_ID,
                requestKey,
                ACTION_CODE,
                issueResult.otp()
        );
        System.out.println("Challenge createdAt Instant: "
        + challenge.createdAt().toInstant());

        System.out.println("Challenge expiresAt Instant: "
                + challenge.expiresAt().toInstant());

        System.out.println("Java Instant.now(): "
                + java.time.Instant.now());

        assertEquals(
                OtpChallengeService.VerificationResult.VALID,
                verificationResult
        );

        Integer usedCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM OTP_CHALLENGE
                WHERE OTP_CHALLENGE_ID = ?
                  AND USED_AT IS NOT NULL
                """,
                Integer.class,
                challenge.challengeId()
        );

        assertEquals(1, usedCount);
    }
    @Test
    void concurrentIssuanceShouldReuseChallengeAfterSessionLockIsReleased()
            throws Exception {

        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            TransactionTemplate transactionTemplate =
                    new TransactionTemplate(transactionManager);

            CountDownLatch secondRequestStarted = new CountDownLatch(1);

            record Requests(OtpChallengeService.IssueResult first, Future<OtpChallengeService.IssueResult> second) {}

            Requests requests = transactionTemplate.execute(status -> {
 
                                Long lockedSessionId = jdbcTemplate.queryForObject(
                                        """
                                        SELECT SESSION_ID
                                        FROM USER_SESSION
                                        WHERE SESSION_ID = ?
                                        AND USER_ID = ?
                                        AND SESSION_STATUS = 'ACTIVE'
                                        FOR UPDATE
                                        """,
                                        Long.class,
                                        sessionId,
                                        TEST_USER_ID
                                );

                                assertNotNull(lockedSessionId);

                                OtpChallengeService.IssueResult result =
                                        otpChallengeService.issue(
                                                sessionId,
                                                TEST_USER_ID,
                                                SERVICE_ID,
                                                requestKey,
                                                ACTION_CODE
                                        );

                                assertTrue(result.successful(), result.message());

                                var secondRequest = executor.submit(() -> {
                                    secondRequestStarted.countDown();

                                    return otpChallengeService.issue(
                                            sessionId,
                                            TEST_USER_ID,
                                            SERVICE_ID,
                                            requestKey,
                                            ACTION_CODE
                                    );
                                });

                                try {
                                    assertTrue(
                                            secondRequestStarted.await(
                                                    5, TimeUnit.SECONDS
                                            ),
                                            "Second request did not start"
                                    );

                                    assertThrows(
                                            TimeoutException.class,
                                            () -> secondRequest.get(
                                                    500, TimeUnit.MILLISECONDS
                                            ),
                                            "Second request should wait for the session lock"
                                    );
                                } catch (Exception exception) {
                                    secondRequest.cancel(true);
                                    throw new RuntimeException(exception);
                                }

                                return new Requests(result, secondRequest);
                            }
                    );

            assertNotNull(requests);
            assertTrue(requests.first().successful());

            OtpChallengeService.IssueResult secondResult =
                    requests.second().get(10, TimeUnit.SECONDS);

            assertFalse(secondResult.successful());
            assertNull(secondResult.otp());

            Integer challengeCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM OTP_CHALLENGE
                    WHERE SESSION_ID = ?
                    AND USER_ID = ?
                    AND SERVICE_ID = ?
                    AND REQUEST_KEY = ?
                    AND ACTION_CODE = ?
                    AND USED_AT IS NULL
                    AND EXPIRES_AT >
                        CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS TIMESTAMP)
                    """,
                    Integer.class,
                    sessionId,
                    TEST_USER_ID,
                    SERVICE_ID,
                    requestKey,
                    ACTION_CODE
            );

            assertEquals(1, challengeCount);

        } finally {
            executor.shutdownNow();
        }
    }

@Test
void shouldRollbackOtpConsumptionWhenStageOneAdvancementFails() {
    BigDecimal amount = new BigDecimal("100001.00");

    // Create a real Stage 0 confirmation in Oracle.
    confirmationId = stageZeroService.insert(
            sessionId,
            sessionToken,
            TEST_USER_ID,
            SERVICE_ID,
            requestKey,
            amount,
            ACTION_CODE,
            "STAGE1-ROLLBACK-" + UUID.randomUUID(),
            Timestamp.from(Instant.now().plusSeconds(600))
    );

    // Issue a real OTP and persist its challenge in Oracle.
    var issueResult = otpChallengeService.issue(
            sessionId,
            TEST_USER_ID,
            SERVICE_ID,
            requestKey,
            ACTION_CODE
    );

    assertTrue(issueResult.successful(), issueResult.message());
    assertNotNull(issueResult.otp());

    // Simulate a failed stage transition after OTP verification.
    // The real database update is deliberately prevented.
    doReturn(0)
            .when(confirmationRequestRepository)
            .advanceStage(confirmationId, 0, 1);

    assertThrows(
            IllegalStateException.class,
            () -> stageOneService.verifyAndAdvance(
                    confirmationId,
                    sessionId,
                    sessionToken,
                    issueResult.otp()
            )
    );

    // Check the persisted OTP state after the transaction fails.
    Integer usedOtpCount = jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM OTP_CHALLENGE
            WHERE SESSION_ID = ?
              AND USER_ID = ?
              AND SERVICE_ID = ?
              AND REQUEST_KEY = ?
              AND ACTION_CODE = ?
              AND USED_AT IS NOT NULL
            """,
            Integer.class,
            sessionId,
            TEST_USER_ID,
            SERVICE_ID,
            requestKey,
            ACTION_CODE
    );

    Integer currentStage = jdbcTemplate.queryForObject(
            """
            SELECT CURRENT_STAGE
            FROM CONFIRM_REQUEST
            WHERE CONFIRM_ID = ?
            """,
            Integer.class,
            confirmationId
    );

    assertEquals(
            0,
            usedOtpCount,
            "OTP consumption must roll back when Stage 1 fails"
    );

    assertEquals(
            0,
            currentStage,
            "Confirmation must remain at Stage 0"
    );
}

}
