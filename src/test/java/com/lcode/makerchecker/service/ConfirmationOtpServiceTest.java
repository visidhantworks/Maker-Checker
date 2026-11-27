package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;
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
class ConfirmationOtpServiceTest {

    private static final long CONFIRM_ID = 501L;
    private static final long SESSION_ID = 101L;
    private static final long SERVICE_ID = 1L;
    private static final long ENTITY_ID = 1L;

    private static final String USER_ID = "TEST_MAKER_001";
    private static final String SESSION_TOKEN = "test-session-token";

    private static final BigDecimal THRESHOLD =
            new BigDecimal("100000.00");

    @Mock
    private ConfirmationRequestRepository confirmationRepository;

    @Mock
    private TrustedContextTransactionService trustedContextService;

    @Mock
    private EntityWorkflowConfigRepository entityWorkflowConfigRepository;

    @Mock
    private OtpChallengeService otpChallengeService;

    @InjectMocks
    private ConfirmationOtpService service;

    @Test
    void shouldReturnOtpNotRequiredWhenAmountEqualsThreshold() {
        prepareConfirmation(new BigDecimal("100000.00"));

        Map<String, Object> result =
                service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN);

        assertTrue((Boolean) result.get("successful"));
        assertEquals("OTP_NOT_REQUIRED", result.get("code"));

        verify(otpChallengeService, never()).issue(
                anyLong(), anyString(), anyLong(),
                anyString(), anyString());

        verify(trustedContextService).clear();
    }

    @Test
    void shouldReturnOtpNotRequiredWhenAmountIsBelowThreshold() {
        prepareConfirmation(new BigDecimal("99999.99"));

        Map<String, Object> result =
                service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN);

        assertTrue((Boolean) result.get("successful"));
        assertEquals("OTP_NOT_REQUIRED", result.get("code"));

        verifyNoInteractions(otpChallengeService);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldIssueOtpWhenAmountExceedsThreshold() {
        prepareConfirmation(new BigDecimal("100000.01"));

        when(otpChallengeService.issue(
                SESSION_ID,
                USER_ID,
                SERVICE_ID,
                "test-request-key",
                "SUBMIT"
        )).thenReturn(new OtpChallengeService.IssueResult(
                true, "482193", "OTP challenge created"));

        Map<String, Object> result =
                service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN);

        assertTrue((Boolean) result.get("successful"));
        assertEquals("OTP_ISSUED", result.get("code"));

        // The raw OTP must never appear in the service response.
        assertFalse(result.containsKey("otp"));
        assertFalse(result.containsValue("482193"));

        verify(otpChallengeService).issue(
                SESSION_ID,
                USER_ID,
                SERVICE_ID,
                "test-request-key",
                "SUBMIT");

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectConfirmationOwnedByAnotherUser() {
        prepareTrustedIdentity();

        Map<String, Object> confirmation =
                validConfirmation(new BigDecimal("150000.00"));
        confirmation.put("USER_ID", "OTHER_USER");

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID)).thenReturn(confirmation);

        assertThrows(SecurityException.class,
                () -> service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(otpChallengeService);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectConfirmationFromAnotherSession() {
        prepareTrustedIdentity();

        Map<String, Object> confirmation =
                validConfirmation(new BigDecimal("150000.00"));
        confirmation.put("SESSION_ID", 999L);

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID)).thenReturn(confirmation);

        assertThrows(SecurityException.class,
                () -> service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(otpChallengeService);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectConfirmationAtWrongStage() {
        prepareTrustedIdentity();

        Map<String, Object> confirmation =
                validConfirmation(new BigDecimal("150000.00"));
        confirmation.put("CURRENT_STAGE", 1);

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID)).thenReturn(confirmation);

        assertThrows(IllegalStateException.class,
                () -> service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(otpChallengeService);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectCompletedConfirmation() {
        prepareTrustedIdentity();

        Map<String, Object> confirmation =
                validConfirmation(new BigDecimal("150000.00"));
        confirmation.put("REQUEST_STATUS", "COMPLETED");

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID)).thenReturn(confirmation);

        assertThrows(IllegalStateException.class,
                () -> service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(otpChallengeService);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectExpiredConfirmation() {
        prepareTrustedIdentity();

        Map<String, Object> confirmation =
                validConfirmation(new BigDecimal("150000.00"));
        confirmation.put(
                "EXPIRES_AT",
                Timestamp.from(Instant.now().minusSeconds(60)));

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID)).thenReturn(confirmation);

        assertThrows(IllegalStateException.class,
                () -> service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(otpChallengeService);
        verify(trustedContextService).clear();
    }

    @Test
    void shouldReturnIssueFailedWhenActiveChallengeAlreadyExists() {
        prepareConfirmation(new BigDecimal("150000.00"));

        when(otpChallengeService.issue(
                SESSION_ID,
                USER_ID,
                SERVICE_ID,
                "test-request-key",
                "SUBMIT"))
                .thenReturn(new OtpChallengeService.IssueResult(
                        false, null,
                        "An active OTP challenge already exists. Use regeneration."));

        Map<String, Object> result =
                service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN);

        assertFalse((Boolean) result.get("successful"));
        assertEquals("OTP_ISSUE_FAILED", result.get("code"));
        assertFalse(result.containsKey("otp"));

        verify(trustedContextService).clear();
    }

    @Test
    void shouldClearTrustedContextWhenRepositoryThrows() {
        prepareTrustedIdentity();

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID))
                .thenThrow(new IllegalStateException("Database error"));

        assertThrows(IllegalStateException.class,
                () -> service.issueIfRequired(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN));

        verify(trustedContextService).clear();
    }

    @Test
    void shouldRejectInvalidInputBeforeEstablishingContext() {
        assertThrows(IllegalArgumentException.class,
                () -> service.issueIfRequired(
                        0, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(trustedContextService);
        verifyNoInteractions(confirmationRepository);
    }

    private void prepareConfirmation(BigDecimal amount) {
        prepareTrustedIdentity();

        when(confirmationRepository.findByConfirmationIdForUpdate(
                CONFIRM_ID))
                .thenReturn(validConfirmation(amount));

        when(entityWorkflowConfigRepository.findOtpAmountThreshold(
                ENTITY_ID))
                .thenReturn(THRESHOLD);
    }

    private void prepareTrustedIdentity() {
        when(confirmationRepository.readTrustedIdentity())
                .thenReturn(Map.of(
                        "ACTOR_ID", USER_ID,
                        "SESSION_ID", SESSION_ID,
                        "ENTITY_ID", ENTITY_ID));
    }

    private Map<String, Object> validConfirmation(BigDecimal amount) {
        Map<String, Object> row = new HashMap<>();

        row.put("CONFIRM_ID", CONFIRM_ID);
        row.put("SESSION_ID", SESSION_ID);
        row.put("USER_ID", USER_ID);
        row.put("SERVICE_ID", SERVICE_ID);
        row.put("REQUEST_KEY", "test-request-key");
        row.put("REQUEST_AMOUNT", amount);
        row.put("ACTION_CODE", "SUBMIT");
        row.put("CURRENT_STAGE", 0);
        row.put("REQUEST_STATUS", "IN_PROGRESS");
        row.put(
                "EXPIRES_AT",
                Timestamp.from(Instant.now().plusSeconds(300)));

        return row;
    }
}