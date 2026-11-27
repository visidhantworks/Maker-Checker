
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class TpinVerificationOracleIntegrationTest {

    private static final String TEST_USER_ID = "TEST_MAKER_001";
    private static final String WRONG_TPIN = "9999";
    private static final String VALID_TEST_TPIN = "4826";
    private static final int MAX_FAILED_ATTEMPTS = 5;

    @Autowired
    private TpinVerificationService tpinVerificationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private SessionTokenService sessionTokenService;

    @Autowired
    private PasswordHashService passwordHashService;

    private Integer originalFailedAttempts;
    private String originalUserStatus;
    private String originalTpinHash;
    private boolean originalTpinHashCaptured;

    private long sessionId;
    private String sessionToken;

    @BeforeEach
    void prepareTestUser() {
        originalFailedAttempts = jdbcTemplate.queryForObject(
                """
                SELECT FAILED_TPIN_ATTEMPTS
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                Integer.class,
                TEST_USER_ID
        );

        originalUserStatus = jdbcTemplate.queryForObject(
                """
                SELECT USER_STATUS
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                String.class,
                TEST_USER_ID
        );

        originalTpinHash = jdbcTemplate.queryForObject(
                """
                SELECT TPIN_HASH
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                String.class,
                TEST_USER_ID
        );
        originalTpinHashCaptured = true;

        assertNotNull(originalFailedAttempts);
        assertNotNull(originalUserStatus);

        jdbcTemplate.update(
                """
                UPDATE APP_USER
                SET USER_STATUS = 'A',
                    FAILED_TPIN_ATTEMPTS = 0,
                    TPIN_HASH = ?
                WHERE USER_ID = ?
                """,
                passwordHashService.hashPassword(VALID_TEST_TPIN),
                TEST_USER_ID
        );

        sessionToken = sessionTokenService.generateToken();
        String sessionSalt = sessionTokenService.generateSalt();

        Number createdSessionId = sessionRepository.createSession(
                TEST_USER_ID,
                1L,
                "WEB",
                sessionToken,
                sessionSalt
        );

        assertNotNull(createdSessionId);
        sessionId = createdSessionId.longValue();

        assertTrue(sessionId > 0);
    }

    @AfterEach
    void restoreTestState() {
        try {
            if (sessionId > 0 && sessionToken != null) {
                try {
                    sessionRepository.endSession(sessionId, sessionToken);
                } catch (Exception ignored) {
                    // The lockout test may already have ended this session.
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
                        TEST_USER_ID
                );
            }

            if (originalTpinHashCaptured) {
                jdbcTemplate.update(
                        """
                        UPDATE APP_USER
                        SET TPIN_HASH = ?
                        WHERE USER_ID = ?
                        """,
                        originalTpinHash,
                        TEST_USER_ID
                );
            }
        }
    }

    @Test
    void incorrectTpinMustPersistFailedAttemptInOracle() {
        assertEquals(0, readFailedAttempts());

        assertThrows(
                IllegalArgumentException.class,
                () -> verify(WRONG_TPIN)
        );

        assertEquals(1, readFailedAttempts());
        assertEquals("A", readUserStatus());
    }

    @Test
    void fifthIncorrectTpinLocksUserAndEndsSession() {
        setFailedAttempts(4);

        assertThrows(
                IllegalStateException.class,
                () -> verify(WRONG_TPIN)
        );

        assertEquals(MAX_FAILED_ATTEMPTS, readFailedAttempts());
        assertEquals("L", readUserStatus());

        assertEquals(
                "ENDED",
                jdbcTemplate.queryForObject(
                        """
                        SELECT SESSION_STATUS
                        FROM USER_SESSION
                        WHERE SESSION_ID = ?
                        """,
                        String.class,
                        sessionId
                )
        );

        assertNull(
                jdbcTemplate.queryForObject(
                        """
                        SELECT SESSION_SALT
                        FROM USER_SESSION
                        WHERE SESSION_ID = ?
                        """,
                        String.class,
                        sessionId
                )
        );

        assertThrows(
                IllegalStateException.class,
                () -> verify(WRONG_TPIN)
        );

        assertEquals(MAX_FAILED_ATTEMPTS, readFailedAttempts());
    }

    @Test
    void validTpinResetsFailedAttempts() {
        setFailedAttempts(3);

        assertDoesNotThrow(() -> verify(VALID_TEST_TPIN));

        assertEquals(
                0,
                readFailedAttempts(),
                "A valid TPIN must reset the failed-attempt counter"
        );

        assertEquals("A", readUserStatus());
    }

    @Test
    void concurrentIncorrectTpinsMustNotExceedAttemptLimit()
            throws Exception {

        int workerCount = 8;

        ExecutorService executor =
                Executors.newFixedThreadPool(workerCount);

        CountDownLatch ready = new CountDownLatch(workerCount);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<Void>> futures = new ArrayList<>();

            for (int i = 0; i < workerCount; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();

                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Timed out waiting to start concurrent test"
                        );
                    }

                    try {
                        verify(WRONG_TPIN);
                        fail("Incorrect TPIN unexpectedly succeeded");
                    } catch (IllegalArgumentException exception) {
                        // Failed TPIN recorded below the threshold.
                    } catch (IllegalStateException exception) {
                        // Lockout or unavailable verification.
                    }

                    return null;
                }));
            }

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "All workers should be ready"
            );

            start.countDown();

            for (Future<Void> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }

            assertEquals(
                    MAX_FAILED_ATTEMPTS,
                    readFailedAttempts(),
                    "The counter must never exceed the configured limit"
            );

            assertEquals(
                    "L",
                    readUserStatus(),
                    "Concurrent failures should lock the user"
            );
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private void verify(String tpin) {
        tpinVerificationService.verify(
                TEST_USER_ID,
                tpin,
                sessionId,
                sessionToken
        );
    }

    private int readFailedAttempts() {
        Integer attempts = jdbcTemplate.queryForObject(
                """
                SELECT FAILED_TPIN_ATTEMPTS
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                Integer.class,
                TEST_USER_ID
        );

        assertNotNull(attempts);
        return attempts;
    }

    private String readUserStatus() {
        return jdbcTemplate.queryForObject(
                """
                SELECT USER_STATUS
                FROM APP_USER
                WHERE USER_ID = ?
                """,
                String.class,
                TEST_USER_ID
        );
    }

    private void setFailedAttempts(int attempts) {
        int updated = jdbcTemplate.update(
                """
                UPDATE APP_USER
                SET FAILED_TPIN_ATTEMPTS = ?
                WHERE USER_ID = ?
                """,
                attempts,
                TEST_USER_ID
        );

        assertEquals(1, updated);
    }
}
