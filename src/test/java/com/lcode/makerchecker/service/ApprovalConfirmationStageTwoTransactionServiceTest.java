package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ApprovalConfirmationRepository;
import com.lcode.makerchecker.repository.ApprovalWorkflowRepository;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.service.TpinVerificationTransactionService.VerificationResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApprovalConfirmationStageTwoTransactionServiceTest {

    private static final long CONFIRM_ID = 501L;
    private static final long SESSION_ID = 10L;
    private static final long AUTH_ID = 101L;
    private static final long ITERATION_ID = 201L;
    private static final long SERVICE_ID = 7L;

    private static final String USER_ID = "checker-01";
    private static final String SESSION_TOKEN = "session-token";
    private static final String IDEMPOTENCY_KEY = "approve-key-001";
    private static final PinAuthorization TPIN = mock(PinAuthorization.class);

    @Mock
    private ConfirmationRequestRepository confirmationRepository;

    @Mock
    private ApprovalConfirmationRepository approvalRepository;

    @Mock
    private ApprovalWorkflowRepository approvalWorkflowRepository;

    @Mock
    private TrustedContextTransactionService trustedContextService;

    @Mock
    private PinProofTransactionService tpinVerificationService;

    private ApprovalConfirmationStageTwoTransactionService service;

    @BeforeEach
    void setUp() {
        service = new ApprovalConfirmationStageTwoTransactionService(
                confirmationRepository,
                approvalRepository,
                approvalWorkflowRepository,
                trustedContextService,
                tpinVerificationService
        );

        when(confirmationRepository.readTrustedIdentity())
                .thenReturn(identity());

        when(confirmationRepository.findByConfirmationIdForUpdate(CONFIRM_ID))
                .thenReturn(confirmation());
    }

    @Test
    void invalidTpinShouldNotExecuteApproval() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.INVALID_TPIN);

        Map<String, Object> result = service.execute(
                CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN);

        assertEquals(false, result.get("successful"));
        assertEquals("INVALID_TPIN", result.get("code"));
        assertEquals(1, result.get("currentStage"));

        verify(tpinVerificationService).revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE");

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(confirmationRepository, never())
                .advanceStage(anyLong(), anyInt(), anyInt());

        verify(confirmationRepository, never())
                .complete(anyLong(), anyLong(), anyInt());

        verify(trustedContextService).clear();
    }

    @Test
    void lockedOutUserShouldNotExecuteApproval() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.LOCKED_OUT);

        Map<String, Object> result = service.execute(
                CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN);

        assertEquals(false, result.get("successful"));
        assertEquals("LOCKED_OUT", result.get("code"));

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(confirmationRepository, never())
                .advanceStage(anyLong(), anyInt(), anyInt());

        verify(confirmationRepository, never())
                .complete(anyLong(), anyLong(), anyInt());

        verify(trustedContextService).clear();
    }

    @Test
    void staleIterationShouldBeRejectedBeforeTpinVerification() {
        Map<String, Object> staleAuthorization = authorization();
        staleAuthorization.put("ITERATION_ID", 999L);

        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(staleAuthorization);

        assertThrows(
                IllegalStateException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verifyNoInteractions(tpinVerificationService);

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(confirmationRepository, never())
                .advanceStage(anyLong(), anyInt(), anyInt());

        verify(trustedContextService).clear();
    }

    @Test
    void successfulTpinShouldApproveAndCompleteConfirmation() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.VERIFIED);

        when(confirmationRepository.advanceStage(CONFIRM_ID, 1, 2))
                .thenReturn(1);

        when(confirmationRepository.complete(CONFIRM_ID, AUTH_ID, 2))
                .thenReturn(1);

        Map<String, Object> result = service.execute(
                CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN);

        assertEquals(true, result.get("successful"));
        assertEquals("APPROVAL_COMPLETED", result.get("code"));
        assertEquals(2, result.get("currentStage"));

        verify(confirmationRepository).advanceStage(CONFIRM_ID, 1, 2);

        verify(approvalWorkflowRepository).approveRequest(
                SESSION_ID, AUTH_ID, IDEMPOTENCY_KEY);

        verify(confirmationRepository).complete(CONFIRM_ID, AUTH_ID, 2);

        verify(trustedContextService).clear();
    }

    @Test
    void approvalPackageFailureShouldPreventConfirmationCompletion() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.VERIFIED);

        when(confirmationRepository.advanceStage(CONFIRM_ID, 1, 2))
                .thenReturn(1);

        doThrow(new IllegalStateException("Oracle approval failed"))
                .when(approvalWorkflowRepository)
                .approveRequest(SESSION_ID, AUTH_ID, IDEMPOTENCY_KEY);

        assertThrows(
                IllegalStateException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verify(confirmationRepository).advanceStage(CONFIRM_ID, 1, 2);

        verify(approvalWorkflowRepository).approveRequest(
                SESSION_ID, AUTH_ID, IDEMPOTENCY_KEY);

        verify(confirmationRepository, never())
                .complete(anyLong(), anyLong(), anyInt());

        verify(trustedContextService).clear();
    }

    @Test
    void mismatchedConfirmationSessionShouldBeRejected() {
        Map<String, Object> mismatched = confirmation();
        mismatched.put("SESSION_ID", SESSION_ID + 1);

        when(confirmationRepository.findByConfirmationIdForUpdate(CONFIRM_ID))
                .thenReturn(mismatched);

        assertThrows(
                SecurityException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verifyNoInteractions(tpinVerificationService);

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(trustedContextService).clear();
    }

    @Test
    void expiredConfirmationShouldBeRejectedBeforeTpinVerification() {
        Map<String, Object> expired = confirmation();
        expired.put(
                "EXPIRES_AT",
                Timestamp.from(Instant.now().minusSeconds(60)));

        when(confirmationRepository.findByConfirmationIdForUpdate(CONFIRM_ID))
                .thenReturn(expired);

        assertThrows(
                IllegalStateException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verifyNoInteractions(tpinVerificationService);

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(trustedContextService).clear();
    }

    @Test
    void trustedContextShouldBeClearedWhenConfirmationValidationFails() {
        Map<String, Object> invalid = confirmation();
        invalid.put("ACTION_CODE", "SUBMIT");

        when(confirmationRepository.findByConfirmationIdForUpdate(CONFIRM_ID))
                .thenReturn(invalid);

        assertThrows(
                IllegalStateException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verify(trustedContextService).establish(SESSION_ID, SESSION_TOKEN);
        verify(trustedContextService).clear();

        verifyNoInteractions(tpinVerificationService);

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());
    }

    @Test
    void unavailableTpinServiceShouldNotExecuteApproval() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.UNAVAILABLE);

        Map<String, Object> result = service.execute(
                CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN);

        assertEquals(false, result.get("successful"));
        assertEquals("UNAVAILABLE", result.get("code"));

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(confirmationRepository, never())
                .advanceStage(anyLong(), anyInt(), anyInt());
    }

    @Test
    void stageAdvanceFailureShouldNotExecuteApprovalPackage() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.VERIFIED);

        when(confirmationRepository.advanceStage(CONFIRM_ID, 1, 2))
                .thenReturn(0);

        assertThrows(
                IllegalStateException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(confirmationRepository, never())
                .complete(anyLong(), anyLong(), anyInt());

        verify(trustedContextService).clear();
    }

    @Test
    void completionFailureShouldPropagateAfterApprovalPackageReturns() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        when(tpinVerificationService.revalidate(TPIN, USER_ID, SESSION_ID, CONFIRM_ID, "APPROVE"))
                .thenReturn(VerificationResult.VERIFIED);

        when(confirmationRepository.advanceStage(CONFIRM_ID, 1, 2))
                .thenReturn(1);

        when(confirmationRepository.complete(CONFIRM_ID, AUTH_ID, 2))
                .thenReturn(0);

        assertThrows(
                IllegalStateException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verify(approvalWorkflowRepository)
                .approveRequest(SESSION_ID, AUTH_ID, IDEMPOTENCY_KEY);

        verify(confirmationRepository)
                .complete(CONFIRM_ID, AUTH_ID, 2);

        verify(trustedContextService).clear();
    }

    @Test
    void mismatchedConfirmationServiceShouldRejectBeforeTpinVerification() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        Map<String, Object> mismatchedConfirmation = confirmation();
        mismatchedConfirmation.put("SERVICE_ID", SERVICE_ID + 1);

        when(confirmationRepository.findByConfirmationIdForUpdate(CONFIRM_ID))
                .thenReturn(mismatchedConfirmation);

        assertThrows(
                SecurityException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verifyNoInteractions(tpinVerificationService);

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(trustedContextService).clear();
    }

    @Test
    void mismatchedConfirmationAmountShouldRejectBeforeTpinVerification() {
        when(approvalRepository.findActionableAuthorizationForUpdate(AUTH_ID))
                .thenReturn(authorization());

        Map<String, Object> mismatchedConfirmation = confirmation();
        mismatchedConfirmation.put(
                "REQUEST_AMOUNT", new BigDecimal("999.00"));

        when(confirmationRepository.findByConfirmationIdForUpdate(CONFIRM_ID))
                .thenReturn(mismatchedConfirmation);

        assertThrows(
                SecurityException.class,
                () -> service.execute(
                        CONFIRM_ID, SESSION_ID, SESSION_TOKEN, TPIN)
        );

        verifyNoInteractions(tpinVerificationService);

        verify(approvalWorkflowRepository, never())
                .approveRequest(anyLong(), anyLong(), anyString());

        verify(trustedContextService).clear();
    }

    private Map<String, Object> identity() {
        Map<String, Object> map = new HashMap<>();
        map.put("ACTOR_ID", USER_ID);
        map.put("SESSION_ID", SESSION_ID);
        map.put("ENTITY_ID", 1L);
        return map;
    }

    private Map<String, Object> confirmation() {
        Map<String, Object> map = new HashMap<>();
        map.put("CONFIRM_ID", CONFIRM_ID);
        map.put("SESSION_ID", SESSION_ID);
        map.put("USER_ID", USER_ID);
        map.put("SERVICE_ID", SERVICE_ID);
        map.put("REQUEST_AMOUNT", new BigDecimal("1000.00"));
        map.put("ACTION_CODE", "APPROVE");
        map.put("CURRENT_STAGE", 1);
        map.put("IDEMPOTENCY_KEY", IDEMPOTENCY_KEY);
        map.put("REQUEST_STATUS", "IN_PROGRESS");
        map.put(
                "EXPIRES_AT",
                Timestamp.from(Instant.now().plusSeconds(300)));
        map.put("RELATED_AUTH_ID", AUTH_ID);
        map.put("RELATED_ITERATION_ID", ITERATION_ID);
        return map;
    }

    private Map<String, Object> authorization() {
        Map<String, Object> map = new HashMap<>();
        map.put("AUTH_ID", AUTH_ID);
        map.put("CR_BY", "maker-01");
        map.put("SERVICE_ID", SERVICE_ID);
        map.put("AMOUNT", new BigDecimal("1000.00"));
        map.put("ITERATION_ID", ITERATION_ID);
        return map;
    }
}
