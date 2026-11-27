package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfirmationStageTwoTransactionServiceTest {

    @Mock private ConfirmationRequestRepository confirmationRepository;
    @Mock private TrustedContextTransactionService trustedContextService;
    @Mock private PinProofTransactionService tpinVerificationService;
    @Mock private PinAuthorization authorization;
    @Mock private SubmissionCreationService submissionCreationService;

    private ConfirmationStageTwoTransactionService service;

    @BeforeEach
    void setUp() {
        service = new ConfirmationStageTwoTransactionService(
                confirmationRepository, trustedContextService,
                tpinVerificationService, submissionCreationService);
    }

    @Test
    void executesOnlyAfterAStageOneConfirmationAndCompletesIt() {
        ConfirmSubmissionRequest request = request();
        when(confirmationRepository.readTrustedIdentity()).thenReturn(Map.of(
                "ACTOR_ID", "MAKER", "SESSION_ID", "9"));
        when(confirmationRepository.findByConfirmationIdForUpdate(71L))
                .thenReturn(confirmation(request.getSubmission()));
        when(confirmationRepository.advanceStage(71L, 1, 2)).thenReturn(1);
        when(submissionCreationService.createConfirmedSubmission(request.getSubmission(), 71L))
                .thenReturn(new SubmitResponse(800L, "P", "Created"));
        when(confirmationRepository.complete(71L, 800L, 2)).thenReturn(1);
        when(tpinVerificationService.revalidate(authorization, "MAKER", 9L, 71L, "SUBMIT"))
                .thenReturn(TpinVerificationTransactionService.VerificationResult.VERIFIED);

        SubmitResponse result = service.execute(9L, "session-token", request, authorization);

        assertEquals(800L, result.getAuthId());
        verify(tpinVerificationService).revalidate(authorization, "MAKER", 9L, 71L, "SUBMIT");
        verify(confirmationRepository).advanceStage(71L, 1, 2);
        verify(confirmationRepository).complete(71L, 800L, 2);
        verify(trustedContextService).clear();
    }

    @Test
    void rejectsAPayloadThatDiffersFromTheStageZeroIntent() {
        ConfirmSubmissionRequest request = request();
        request.getSubmission().setAmount(new BigDecimal("11.00"));
        when(confirmationRepository.readTrustedIdentity()).thenReturn(Map.of(
                "ACTOR_ID", "MAKER", "SESSION_ID", "9"));
        when(confirmationRepository.findByConfirmationIdForUpdate(71L))
                .thenReturn(confirmation(new SubmitRequest(
                        1L, 5L, "REF-1", new BigDecimal("10.00"), "key")));

        assertThrows(SecurityException.class,
                () -> service.execute(9L, "session-token", request, authorization));

        verifyNoInteractions(tpinVerificationService, submissionCreationService);
        verify(confirmationRepository, never()).advanceStage(anyLong(), anyInt(), anyInt());
        verify(trustedContextService).clear();
    }

    private ConfirmSubmissionRequest request() {
        ConfirmSubmissionRequest request = new ConfirmSubmissionRequest();
        request.setConfirmId(71L);
        request.setTpin("1234");
        request.setSubmission(new SubmitRequest(
                1L, 5L, "REF-1", new BigDecimal("10.00"), "key"));
        return request;
    }

    private Map<String, Object> confirmation(SubmitRequest request) {
        Map<String, Object> row = new HashMap<>();
        row.put("SESSION_ID", 9L);
        row.put("USER_ID", "MAKER");
        row.put("SERVICE_ID", 1L);
        row.put("ACTION_CODE", "SUBMIT");
        row.put("CURRENT_STAGE", 1);
        row.put("REQUEST_STATUS", "IN_PROGRESS");
        row.put("EXPIRES_AT", Timestamp.from(Instant.now().plusSeconds(60)));
        row.put("REQUEST_AMOUNT", request.getAmount());
        row.put("REQUEST_KEY", fingerprint(request));
        return row;
    }

    private String fingerprint(SubmitRequest request) {
        try {
            String canonical = request.getServiceId() + "|" + request.getAccountId()
                    + "|" + request.getBusinessRef() + "|"
                    + request.getAmount().stripTrailingZeros().toPlainString();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
