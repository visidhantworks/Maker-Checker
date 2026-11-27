
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.config.OtpProperties;
import com.lcode.makerchecker.repository.OtpChallengeRepository;
import com.lcode.makerchecker.repository.OtpChallengeRepository.OtpChallenge;
import com.lcode.makerchecker.repository.SessionSecurityRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OtpChallengeServiceTest {

    @Mock
    private OtpChallengeRepository repository;

    @Mock
    private OtpGeneratorService otpGeneratorService;

    @Mock
    private OtpHashService otpHashService;

    @Mock
    private OtpDeliveryService otpDeliveryService;

    @Mock
    private SessionSecurityRepository sessionSecurityRepository;

    private OtpChallengeService otpChallengeService;
    private OtpProperties otpProperties;
    @Mock private com.lcode.makerchecker.repository.OtpPolicyRepository policies;
    @Mock private com.lcode.makerchecker.repository.PinProofRepository failures;
    @Mock private com.lcode.makerchecker.repository.TpinVerificationRepository users;

    private static final long SESSION_ID = 10L;
    private static final String USER_ID = "user1";
    private static final long SERVICE_ID = 20L;
    private static final String REQUEST_KEY = "request-key-123";
    private static final String ACTION_CODE = "SUBMIT";
    private static final String OTP = "004281";
    private static final String OTP_HASH = "test-otp-hash";

    @BeforeEach
    void setUp() {
        otpProperties = new OtpProperties();
        otpProperties.setTtlSeconds(300);
        otpProperties.setMaxAttempts(5);
        otpProperties.setMaxRegenerations(3);
        otpProperties.setRegenerationIntervalSeconds(30);
        org.mockito.Mockito.lenient().when(policies.forSession(SESSION_ID, USER_ID)).thenReturn(otpProperties);

        otpChallengeService = new OtpChallengeService(
                otpDeliveryService,
                repository,
                otpGeneratorService,
                otpHashService,
                policies,
                sessionSecurityRepository, failures, users
        );
    }

    @Test
    void issueShouldCreateChallengeWithHashedOtp() {
        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.empty());

        when(otpGeneratorService.generateOtp()).thenReturn(OTP);
        when(otpHashService.hash(OTP)).thenReturn(OTP_HASH);

        when(repository.insert(
                SESSION_ID, USER_ID, SERVICE_ID,
                REQUEST_KEY, ACTION_CODE, OTP_HASH, 300
        )).thenReturn(1);

        OtpChallengeService.IssueResult result =
                otpChallengeService.issue(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE
                );

        assertTrue(result.successful());
        assertEquals(OTP, result.otp());

        verify(repository).insert(
                SESSION_ID, USER_ID, SERVICE_ID,
                REQUEST_KEY, ACTION_CODE, OTP_HASH, 300
        );

        verify(otpDeliveryService).deliver(
                SESSION_ID, USER_ID, SERVICE_ID,
                REQUEST_KEY, ACTION_CODE, OTP
        );
    }

    @Test
    void issueShouldNotCreateDuplicateActiveChallenge() {
        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(activeChallenge()));

        OtpChallengeService.IssueResult result =
                otpChallengeService.issue(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE
                );

        assertFalse(result.successful());
        assertNull(result.otp());

        verify(repository, never()).insert(
                anyLong(), anyString(), anyLong(),
                anyString(), anyString(), anyString(), anyInt()
        );

        verifyNoInteractions(otpGeneratorService, otpHashService);
        verifyNoInteractions(otpDeliveryService);
    }

    @Test
    void verifyShouldAcceptCorrectOtpAndMarkItUsed() {
        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(activeChallenge()));

        when(otpHashService.matches(OTP, OTP_HASH)).thenReturn(true);
        when(repository.markUsed(1L)).thenReturn(1);

        OtpChallengeService.VerificationResult result =
                otpChallengeService.verify(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE, OTP
                );

        assertEquals(
                OtpChallengeService.VerificationResult.VALID,
                result
        );

        verify(repository).markUsed(1L);
        verifyNoInteractions(otpDeliveryService);
    }

    @Test
    void verifyShouldIncrementAttemptForIncorrectOtp() {
        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(activeChallenge()));

        when(otpHashService.matches("123456", OTP_HASH))
                .thenReturn(false);

        when(repository.incrementAttempt(1L, 5)).thenReturn(1);

        OtpChallengeService.VerificationResult result =
                otpChallengeService.verify(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE, "123456"
                );

        assertEquals(
                OtpChallengeService.VerificationResult.INVALID,
                result
        );

        verify(repository).incrementAttempt(1L, 5);
        verify(repository, never()).markUsed(anyLong());
    }

    @Test
    void verifyShouldRejectExpiredOtp() {
        OtpChallenge expired = challenge(
                Timestamp.from(Instant.now().minusSeconds(60)),
                Timestamp.from(Instant.now().minusSeconds(360)),
                0,
                0,
                null,
                true
        );

        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(expired));

        OtpChallengeService.VerificationResult result =
                otpChallengeService.verify(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE, OTP
                );

        assertEquals(
                OtpChallengeService.VerificationResult.EXPIRED,
                result
        );

        verify(otpHashService, never()).matches(anyString(), anyString());
        verify(repository, never()).markUsed(anyLong());
    }

    @Test
    void verifyShouldRejectWhenAttemptsAreExhausted() {
        OtpChallenge exhausted = challenge(
                Timestamp.from(Instant.now().plusSeconds(300)),
                Timestamp.from(Instant.now().minusSeconds(30)),
                5,
                0,
                null,
                false
        );

        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(exhausted));

        OtpChallengeService.VerificationResult result =
                otpChallengeService.verify(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE, "123456"
                );

        assertEquals(
                OtpChallengeService.VerificationResult.ATTEMPTS_EXHAUSTED,
                result
        );

        verify(otpHashService, never()).matches(anyString(), anyString());
    }

    @Test
    void regenerateShouldReplaceHashAfterCooldown() {
        OtpChallenge existing = challenge(
                Timestamp.from(Instant.now().plusSeconds(240)),
                Timestamp.from(Instant.now().minusSeconds(60)),
                2,
                0,
                null,
                false
        );

        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(existing));

        when(otpGeneratorService.generateOtp()).thenReturn("654321");
        when(otpHashService.hash("654321")).thenReturn("new-hash");

        when(repository.regenerate(1L, "new-hash", 300, 3))
                .thenReturn(1);

        OtpChallengeService.IssueResult result =
                otpChallengeService.regenerate(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE
                );

        assertTrue(result.successful());
        assertEquals("654321", result.otp());

        verify(repository).regenerate(1L, "new-hash", 300, 3);

        verify(otpDeliveryService).deliver(
                SESSION_ID, USER_ID, SERVICE_ID,
                REQUEST_KEY, ACTION_CODE, "654321"
        );
    }

    @Test
    void regenerateShouldRejectBeforeCooldown() {
        OtpChallenge existing = challenge(
                Timestamp.from(Instant.now().plusSeconds(240)),
                Timestamp.from(Instant.now().minusSeconds(10)),
                0,
                0,
                null,
                false
        );

        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(existing));

        OtpChallengeService.IssueResult result =
                otpChallengeService.regenerate(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE
                );

        assertFalse(result.successful());
        assertNull(result.otp());

        verify(repository, never()).regenerate(
                anyLong(), anyString(), anyInt(), anyInt()
        );

        verifyNoInteractions(otpDeliveryService);
    }

    @Test
    void issueShouldLockSessionBeforeCheckingOrCreatingChallenge() {
        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.empty());

        when(otpGeneratorService.generateOtp()).thenReturn(OTP);
        when(otpHashService.hash(OTP)).thenReturn(OTP_HASH);

        when(repository.insert(
                SESSION_ID, USER_ID, SERVICE_ID,
                REQUEST_KEY, ACTION_CODE, OTP_HASH, 300
        )).thenReturn(1);

        otpChallengeService.issue(
                SESSION_ID, USER_ID, SERVICE_ID,
                REQUEST_KEY, ACTION_CODE
        );

        var order = inOrder(sessionSecurityRepository, repository);

        order.verify(sessionSecurityRepository)
                .lockActiveSessionForOtp(SESSION_ID, USER_ID);

        order.verify(repository)
                .findActiveForUpdate(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE
                );

        order.verify(repository)
                .insert(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE, OTP_HASH, 300
                );
    }

    @Test
    void regenerateShouldRejectWhenLimitReached() {
        OtpChallenge existing = challenge(
                Timestamp.from(Instant.now().plusSeconds(240)),
                Timestamp.from(Instant.now().minusSeconds(60)),
                0,
                3,
                null,
                false
        );

        when(repository.findActiveForUpdate(
                SESSION_ID, USER_ID, SERVICE_ID, REQUEST_KEY, ACTION_CODE
        )).thenReturn(Optional.of(existing));

        OtpChallengeService.IssueResult result =
                otpChallengeService.regenerate(
                        SESSION_ID, USER_ID, SERVICE_ID,
                        REQUEST_KEY, ACTION_CODE
                );

        assertFalse(result.successful());
        assertNull(result.otp());

        verify(repository, never()).regenerate(
                anyLong(), anyString(), anyInt(), anyInt()
        );

        verifyNoInteractions(otpDeliveryService);
    }

    private OtpChallenge activeChallenge() {
        return challenge(
                Timestamp.from(Instant.now().plusSeconds(300)),
                Timestamp.from(Instant.now().minusSeconds(60)),
                0,
                0,
                null,
                false
        );
    }

    private OtpChallenge challenge(
            Timestamp expiresAt,
            Timestamp createdAt,
            int attempts,
            int regenerations,
            Timestamp usedAt,
            boolean expired
    ) {
        return new OtpChallenge(
                1L,
                SESSION_ID,
                USER_ID,
                SERVICE_ID,
                REQUEST_KEY,
                ACTION_CODE,
                OTP_HASH,
                expiresAt,
                attempts,
                regenerations,
                usedAt,
                createdAt,
                createdAt,
                expired
        );
    }
}
