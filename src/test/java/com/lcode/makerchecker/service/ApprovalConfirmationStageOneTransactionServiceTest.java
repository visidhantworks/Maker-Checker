
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApprovalConfirmationStageOneTransactionServiceTest {

    @Mock
    private EntityWorkflowConfigRepository entityWorkflowConfigRepository;

    @Mock
    private OtpChallengeService otpChallengeService;

    @Mock
    private ConfirmationRequestRepository confirmationRepository;

    @Mock
    private TrustedContextTransactionService trustedContextService;

    @InjectMocks
    private ApprovalConfirmationStageOneTransactionService service;

    @BeforeEach
    void setUp() {
        when(confirmationRepository.readTrustedIdentity())
                .thenReturn(Map.of(
                        "ACTOR_ID", "TEST_CHECKER_001",
                        "SESSION_ID", 101L,
                        "ENTITY_ID", 1L
                ));
    }

    @Test
    void shouldReturnOtpRequiredWhenAmountExceedsThresholdAndOtpIsMissing() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("100000.00"));

        Map<String, Object> result = service.verifyAndAdvance(
                501L, 101L, "test-session-token", null);

        assertEquals("OTP_REQUIRED", result.get("code"));

        verify(otpChallengeService, never()).verify(
                anyLong(), anyString(), anyLong(),
                anyString(), anyString(), anyString());

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldAdvanceWithoutOtpWhenAmountEqualsThreshold() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("150000.00"));

        when(confirmationRepository.advanceStage(501L, 0, 1))
                .thenReturn(1);

        Map<String, Object> result = service.verifyAndAdvance(
                501L, 101L, "test-session-token", null);

        assertEquals(1,
                ((Number) result.get("currentStage")).intValue());

        verify(otpChallengeService, never()).verify(
                anyLong(), anyString(), anyLong(),
                anyString(), anyString(), anyString());

        verify(confirmationRepository).advanceStage(501L, 0, 1);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldAdvanceWhenApprovalOtpIsValid() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("100000.00"));

        when(otpChallengeService.verify(
                101L,
                "TEST_CHECKER_001",
                1L,
                "test-request-key",
                "APPROVE",
                "123456"))
                .thenReturn(OtpChallengeService.VerificationResult.VALID);

        when(confirmationRepository.advanceStage(501L, 0, 1))
                .thenReturn(1);

        Map<String, Object> result = service.verifyAndAdvance(
                501L, 101L, "test-session-token", "123456");

        assertTrue((Boolean) result.get("successful"));
        assertEquals(1,
                ((Number) result.get("currentStage")).intValue());

        verify(otpChallengeService).verify(
                101L,
                "TEST_CHECKER_001",
                1L,
                "test-request-key",
                "APPROVE",
                "123456");

        verify(confirmationRepository).advanceStage(501L, 0, 1);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldNotAdvanceWhenApprovalOtpIsInvalid() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("100000.00"));

        when(otpChallengeService.verify(
                101L,
                "TEST_CHECKER_001",
                1L,
                "test-request-key",
                "APPROVE",
                "123456"))
                .thenReturn(OtpChallengeService.VerificationResult.INVALID);

        Map<String, Object> result = service.verifyAndAdvance(
                501L, 101L, "test-session-token", "123456");

        assertFalse((Boolean) result.get("successful"));
        assertEquals("INVALID", result.get("code"));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectSubmitConfirmation() {
        Map<String, Object> confirmation = validConfirmation(
                501L, 101L, "TEST_CHECKER_001", 0,
                "IN_PROGRESS",
                Timestamp.from(Instant.now().plusSeconds(120)));

        confirmation.put("ACTION_CODE", "SUBMIT");

        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(confirmation);

        assertThrows(IllegalStateException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectConfirmationFromAnotherSession() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 202L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        assertThrows(SecurityException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectConfirmationOwnedByAnotherUser() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "OTHER_USER", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        assertThrows(SecurityException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectConfirmationAtWrongStage() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 1,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        assertThrows(IllegalStateException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectCompletedConfirmation() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "COMPLETED",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        assertThrows(IllegalStateException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectExpiredConfirmation() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().minusSeconds(60))));

        assertThrows(IllegalStateException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository, never())
                .advanceStage(501L, 0, 1);

        verify(trustedContextService).clear();
    }

    @Test
    void shouldFailWhenStageAdvanceUpdatesNoRows() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenReturn(validConfirmation(
                        501L, 101L, "TEST_CHECKER_001", 0,
                        "IN_PROGRESS",
                        Timestamp.from(Instant.now().plusSeconds(120))));

        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("150000.00"));

        when(confirmationRepository.advanceStage(501L, 0, 1))
                .thenReturn(0);

        assertThrows(IllegalStateException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(confirmationRepository).advanceStage(501L, 0, 1);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldClearTrustedContextWhenRepositoryThrows() {
        when(confirmationRepository.findByConfirmationIdForUpdate(501L))
                .thenThrow(new IllegalStateException("Database error"));

        assertThrows(IllegalStateException.class,
                () -> service.verifyAndAdvance(
                        501L, 101L, "test-session-token", null));

        verify(trustedContextService).clear();
    }

    private Map<String, Object> validConfirmation(
            long confirmId,
            long sessionId,
            String userId,
            int stage,
            String status,
            Timestamp expiresAt) {

        Map<String, Object> row = new HashMap<>();
        row.put("CONFIRM_ID", confirmId);
        row.put("SESSION_ID", sessionId);
        row.put("USER_ID", userId);
        row.put("SERVICE_ID", 1L);
        row.put("REQUEST_KEY", "test-request-key");
        row.put("ACTION_CODE", "APPROVE");
        row.put("CURRENT_STAGE", stage);
        row.put("IDEMPOTENCY_KEY", "test-idempotency-key");
        row.put("REQUEST_AMOUNT", new BigDecimal("150000.00"));
        row.put("REQUEST_STATUS", status);
        row.put("CREATED_AT", Timestamp.from(Instant.now()));
        row.put("EXPIRES_AT", expiresAt);
        row.put("COMPLETED_AT", null);
        row.put("RESULT_AUTH_ID", null);

        return row;
    }
}
