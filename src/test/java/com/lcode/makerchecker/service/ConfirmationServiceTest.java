package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfirmationServiceTest {

    @Mock
    private ConfirmationRequestRepository confirmationRepository;

    @Mock
    private ConfirmationStageZeroTransactionService stageZeroService;

    @Mock
    private EntityWorkflowConfigRepository entityWorkflowConfigRepository;

    private ConfirmationService confirmationService;

    @BeforeEach
    void setUp() {
        confirmationService = new ConfirmationService(
                entityWorkflowConfigRepository,
                confirmationRepository,
                stageZeroService,
                300L);
    }

    @Test
    void doesNotRequireOtpBelowThreshold() {
        when(stageZeroService.readTrustedEntityId(12L, "valid-token"))
                .thenReturn(1L);
        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("100000"));

        assertFalse(confirmationService.isOtpRequired(
                12L, "valid-token", new BigDecimal("99999.99")));
    }

    @Test
    void doesNotRequireOtpAtExactThreshold() {
        when(stageZeroService.readTrustedEntityId(12L, "valid-token"))
                .thenReturn(1L);
        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("100000"));

        assertFalse(confirmationService.isOtpRequired(
                12L, "valid-token", new BigDecimal("100000.00")));
    }

    @Test
    void requiresOtpAboveThreshold() {
        when(stageZeroService.readTrustedEntityId(12L, "valid-token"))
                .thenReturn(1L);
        when(entityWorkflowConfigRepository.findOtpAmountThreshold(1L))
                .thenReturn(new BigDecimal("100000"));

        assertTrue(confirmationService.isOtpRequired(
                12L, "valid-token", new BigDecimal("100000.01")));
    }

    @Test
    void rejectsNegativeAmountBeforeReadingTrustedIdentity() {
        assertThrows(
                IllegalArgumentException.class,
                () -> confirmationService.isOtpRequired(
                        12L, "valid-token", new BigDecimal("-1")));

        verifyNoInteractions(
                stageZeroService, entityWorkflowConfigRepository);
    }

    @Test
    void rejectsNullRequestBeforeDatabaseAccess() {
        assertInvalid(null);
    }

    @Test
    void rejectsMissingIdempotencyKeyBeforeDatabaseAccess() {
        assertInvalid(request(
                1L, 1L, "REF-1",
                new BigDecimal("100.00"), " "));
    }

    @Test
    void rejectsNegativeAmountBeforeDatabaseAccess() {
        assertInvalid(request(
                1L, 1L, "REF-1",
                new BigDecimal("-1.00"), "key-1"));
    }

    @Test
    void rejectsZeroServiceIdBeforeDatabaseAccess() {
        assertInvalid(request(
                0L, 1L, "REF-1",
                new BigDecimal("100.00"), "key-1"));
    }

    @Test
    void rejectsMissingAccountIdBeforeDatabaseAccess() {
        assertInvalid(request(
                1L, null, "REF-1",
                new BigDecimal("100.00"), "key-1"));
    }

    @Test
    void rejectsBlankBusinessReferenceBeforeDatabaseAccess() {
        assertInvalid(request(
                1L, 1L, " ",
                new BigDecimal("100.00"), "key-1"));
    }

    @Test
    void rejectsIdempotencyKeyLongerThan100CharactersBeforeDatabaseAccess() {
        assertInvalid(request(
                1L, 1L, "REF-1",
                new BigDecimal("100.00"), "k".repeat(101)));
    }

    @Test
    void createsConfirmationWhenNoExistingKeyIsFound() {
        SubmitRequest request = validRequest();

        when(stageZeroService.readTrustedUserId(1L, "test-token"))
                .thenReturn("TEST_MAKER_001");
        when(stageZeroService.findExisting(1L, "test-token", "key-1"))
                .thenReturn(Map.of());

        when(stageZeroService.insert(
                eq(1L),
                eq("test-token"),
                eq("TEST_MAKER_001"),
                eq(1L),
                anyString(),
                eq(new BigDecimal("100.00")),
                eq("SUBMIT"),
                eq("key-1"),
                any(Timestamp.class)))
                .thenReturn(101L);

        Map<String, Object> result =
                confirmationService.startSubmission(
                        1L, "test-token", request);

        assertEquals(101L, result.get("confirmId"));
        assertEquals(0, result.get("currentStage"));
        assertEquals("IN_PROGRESS", result.get("status"));

        verify(stageZeroService, times(1)).insert(
                eq(1L),
                eq("test-token"),
                eq("TEST_MAKER_001"),
                eq(1L),
                anyString(),
                eq(new BigDecimal("100.00")),
                eq("SUBMIT"),
                eq("key-1"),
                any(Timestamp.class));
    }

    @Test
    void returnsExistingConfirmationForSameIdempotencyKeyAndPayload() {
        SubmitRequest request = validRequest();

        when(stageZeroService.readTrustedUserId(1L, "test-token"))
                .thenReturn("TEST_MAKER_001");
        when(stageZeroService.findExisting(1L, "test-token", "key-1"))
                .thenReturn(existingRow(request, futureExpiry(), 101L));

        Map<String, Object> result =
                confirmationService.startSubmission(
                        1L, "test-token", request);

        assertEquals(101L, result.get("confirmId"));
        assertEquals("IN_PROGRESS", result.get("status"));
        assertEquals("Existing confirmation retrieved", result.get("message"));

        verify(stageZeroService, never()).insert(
                anyLong(),
                anyString(),
                anyString(),
                anyLong(),
                anyString(),
                any(BigDecimal.class),
                anyString(),
                anyString(),
                any(Timestamp.class));
    }

    @Test
    void rejectsSameIdempotencyKeyForDifferentPayload() {
        SubmitRequest original = validRequest();

        when(stageZeroService.readTrustedUserId(1L, "test-token"))
                .thenReturn("TEST_MAKER_001");
        when(stageZeroService.findExisting(1L, "test-token", "key-1"))
                .thenReturn(existingRow(original, futureExpiry(), 101L));

        SubmitRequest changed = request(
                1L, 1L, "REF-1",
                new BigDecimal("200.00"), "key-1");

        assertThrows(
                IllegalArgumentException.class,
                () -> confirmationService.startSubmission(
                        1L, "test-token", changed));

        verify(stageZeroService, never()).insert(
                anyLong(),
                anyString(),
                anyString(),
                anyLong(),
                anyString(),
                any(BigDecimal.class),
                anyString(),
                anyString(),
                any(Timestamp.class));
    }

    @Test
    void recoversFromDuplicateKeyByLoadingExistingConfirmation() {
        SubmitRequest request = validRequest();

        when(stageZeroService.readTrustedUserId(1L, "test-token"))
                .thenReturn("TEST_MAKER_001");
        when(stageZeroService.findExisting(1L, "test-token", "key-1"))
                .thenReturn(Map.of())
                .thenReturn(existingRow(request, futureExpiry(), 101L));

        when(stageZeroService.insert(
                eq(1L),
                eq("test-token"),
                eq("TEST_MAKER_001"),
                eq(1L),
                anyString(),
                eq(new BigDecimal("100.00")),
                eq("SUBMIT"),
                eq("key-1"),
                any(Timestamp.class)))
                .thenThrow(new DuplicateKeyException(
                        "Duplicate idempotency key"));

        Map<String, Object> result =
                confirmationService.startSubmission(
                        1L, "test-token", request);

        assertEquals(101L, result.get("confirmId"));
        assertEquals("Existing confirmation retrieved", result.get("message"));

        verify(stageZeroService, times(2))
                .findExisting(1L, "test-token", "key-1");
    }

    @Test
    void rejectsExpiredExistingConfirmation() {
        SubmitRequest request = validRequest();

        when(stageZeroService.readTrustedUserId(1L, "test-token"))
                .thenReturn("TEST_MAKER_001");
        when(stageZeroService.findExisting(1L, "test-token", "key-1"))
                .thenReturn(existingRow(
                        request,
                        Timestamp.from(Instant.now().minusSeconds(60)),
                        101L));

        assertThrows(
                IllegalStateException.class,
                () -> confirmationService.startSubmission(
                        1L, "test-token", request));
    }

    private void assertInvalid(SubmitRequest request) {
        assertThrows(
                IllegalArgumentException.class,
                () -> confirmationService.startSubmission(
                        1L, "test-token", request));

        verifyNoInteractions(confirmationRepository, stageZeroService);
    }

    private SubmitRequest validRequest() {
        return request(
                1L, 1L, "REF-1",
                new BigDecimal("100.00"), "key-1");
    }

    private SubmitRequest request(
            Long serviceId,
            Long accountId,
            String businessRef,
            BigDecimal amount,
            String idempotencyKey) {
        return new SubmitRequest(
                serviceId, accountId, businessRef, amount, idempotencyKey);
    }

    private Timestamp futureExpiry() {
        return Timestamp.from(Instant.now().plusSeconds(300));
    }

    private Map<String, Object> existingRow(
            SubmitRequest request,
            Timestamp expiresAt,
            long confirmationId) {

        Map<String, Object> row = new HashMap<>();
        row.put("CONFIRM_ID", confirmationId);
        row.put("SESSION_ID", 1L);
        row.put("USER_ID", "TEST_MAKER_001");
        row.put("SERVICE_ID", request.getServiceId());
        row.put("REQUEST_KEY", fingerprint(request));
        row.put("REQUEST_AMOUNT", request.getAmount());
        row.put("ACTION_CODE", "SUBMIT");
        row.put("CURRENT_STAGE", 0);
        row.put("IDEMPOTENCY_KEY", request.getIdempotencyKey());
        row.put("REQUEST_STATUS", "IN_PROGRESS");
        row.put("EXPIRES_AT", expiresAt);
        row.put("RESULT_AUTH_ID", null);
        return row;
    }

    private String fingerprint(SubmitRequest request) {
        String canonical = request.getServiceId() + "|"
                + request.getAccountId() + "|"
                + request.getBusinessRef().trim() + "|"
                + request.getAmount().stripTrailingZeros().toPlainString();

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
