
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ReturnRequest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReturnConfirmationServiceTest {

    @Mock
    private ReturnConfirmationTransactionService transactionService;

    private ReturnConfirmationService returnConfirmationService;

    private static final long SESSION_ID = 12L;
    private static final String SESSION_TOKEN = "valid-session-token";
    private static final long AUTH_ID = 1001L;
    private static final String IDEMPOTENCY_KEY = "return-request-001";
    private static final String REMARKS =
            "Please correct the beneficiary details.";

    @BeforeEach
    void setUp() {
        returnConfirmationService =
                new ReturnConfirmationService(transactionService, 300L);
    }

    private ReturnRequest validRequest() {
        return new ReturnRequest(
                AUTH_ID,
                IDEMPOTENCY_KEY,
                REMARKS
        );
    }

    @Test
    void startsReturnSuccessfully() {
        Map<String, Object> expected = Map.of(
                "confirmId", 501L,
                "authId", AUTH_ID,
                "currentStage", 0,
                "status", "IN_PROGRESS",
                "message", "Return confirmation initialized"
        );

        when(transactionService.initialize(
                eq(SESSION_ID),
                eq(SESSION_TOKEN),
                eq(AUTH_ID),
                eq(IDEMPOTENCY_KEY),
                eq(REMARKS),
                any(Timestamp.class)
        )).thenReturn(expected);

        Map<String, Object> actual =
                returnConfirmationService.startReturn(
                        SESSION_ID,
                        SESSION_TOKEN,
                        validRequest()
                );

        assertEquals(expected, actual);

        verify(transactionService).initialize(
                eq(SESSION_ID),
                eq(SESSION_TOKEN),
                eq(AUTH_ID),
                eq(IDEMPOTENCY_KEY),
                eq(REMARKS),
                any(Timestamp.class)
        );
    }

    @Test
    void passesExpiryApproximatelyFiveMinutesIntoFuture() {
        when(transactionService.initialize(
                anyLong(),
                anyString(),
                anyLong(),
                anyString(),
                anyString(),
                any(Timestamp.class)
        )).thenReturn(Map.of("confirmId", 501L));

        Instant beforeCall = Instant.now();

        returnConfirmationService.startReturn(
                SESSION_ID, SESSION_TOKEN, validRequest());

        Instant afterCall = Instant.now();

        ArgumentCaptor<Timestamp> expiryCaptor =
                ArgumentCaptor.forClass(Timestamp.class);

        verify(transactionService).initialize(
                eq(SESSION_ID),
                eq(SESSION_TOKEN),
                eq(AUTH_ID),
                eq(IDEMPOTENCY_KEY),
                eq(REMARKS),
                expiryCaptor.capture()
        );

        Instant actualExpiry = expiryCaptor.getValue().toInstant();

        assertFalse(actualExpiry.isBefore(
                beforeCall.plusSeconds(300)));

        assertFalse(actualExpiry.isAfter(
                afterCall.plusSeconds(300)));
    }

    @Test
    void rejectsNonPositiveSessionId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        0L, SESSION_TOKEN, validRequest())
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsBlankSessionToken() {
        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, " ", validRequest())
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsNullRequest() {
        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, null)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsInvalidAuthorizationId() {
        ReturnRequest request = new ReturnRequest(
                0L, IDEMPOTENCY_KEY, REMARKS);

        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, request)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsBlankIdempotencyKey() {
        ReturnRequest request = new ReturnRequest(
                AUTH_ID, " ", REMARKS);

        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, request)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsIdempotencyKeyLongerThan100Characters() {
        ReturnRequest request = new ReturnRequest(
                AUTH_ID, "K".repeat(101), REMARKS);

        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, request)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsBlankRemarks() {
        ReturnRequest request = new ReturnRequest(
                AUTH_ID, IDEMPOTENCY_KEY, "   ");

        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, request)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsRemarksShorterThan10Characters() {
        ReturnRequest request = new ReturnRequest(
                AUTH_ID, IDEMPOTENCY_KEY, "Too short");

        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, request)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsRemarksLongerThan500Characters() {
        ReturnRequest request = new ReturnRequest(
                AUTH_ID, IDEMPOTENCY_KEY, "R".repeat(501));

        assertThrows(
                IllegalArgumentException.class,
                () -> returnConfirmationService.startReturn(
                        SESSION_ID, SESSION_TOKEN, request)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsZeroConfirmationTtl() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReturnConfirmationService(
                        transactionService, 0L)
        );

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsNegativeConfirmationTtl() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReturnConfirmationService(
                        transactionService, -10L)
        );

        verifyNoInteractions(transactionService);
    }
}
