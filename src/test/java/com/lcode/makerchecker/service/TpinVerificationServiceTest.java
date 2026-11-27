
package com.lcode.makerchecker.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static com.lcode.makerchecker.service.TpinVerificationTransactionService.VerificationResult;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TpinVerificationServiceTest {

    private static final String USER_ID = "TEST_MAKER_001";
    private static final String VALID_TPIN = "1234";
    private static final String INVALID_TPIN = "9999";
    private static final long SESSION_ID = 100L;
    private static final String SESSION_TOKEN = "test-session-token";

    @Mock
    private TpinVerificationTransactionService transactionService;

    private TpinVerificationService service;

    @BeforeEach
    void setUp() {
        service = new TpinVerificationService(transactionService);
    }

    @Test
    void acceptsCorrectTpin() {
        when(transactionService.verifyAndRecord(
                USER_ID, VALID_TPIN, SESSION_ID, SESSION_TOKEN))
                .thenReturn(VerificationResult.VERIFIED);

        assertDoesNotThrow(() -> service.verify(
                USER_ID, VALID_TPIN, SESSION_ID, SESSION_TOKEN));

        verify(transactionService).verifyAndRecord(
                USER_ID, VALID_TPIN, SESSION_ID, SESSION_TOKEN);
    }

    @Test
    void rejectsIncorrectTpinAfterTransactionReturns() {
        when(transactionService.verifyAndRecord(
                USER_ID, INVALID_TPIN, SESSION_ID, SESSION_TOKEN))
                .thenReturn(VerificationResult.INVALID_TPIN);

        assertThrows(IllegalArgumentException.class,
                () -> service.verify(
                        USER_ID, INVALID_TPIN, SESSION_ID, SESSION_TOKEN));

        verify(transactionService).verifyAndRecord(
                USER_ID, INVALID_TPIN, SESSION_ID, SESSION_TOKEN);
    }

    @Test
    void rejectsUnavailableTpinVerification() {
        when(transactionService.verifyAndRecord(
                USER_ID, VALID_TPIN, SESSION_ID, SESSION_TOKEN))
                .thenReturn(VerificationResult.UNAVAILABLE);

        assertThrows(IllegalStateException.class,
                () -> service.verify(
                        USER_ID, VALID_TPIN, SESSION_ID, SESSION_TOKEN));
    }

    @Test
    void reportsUnavailableAfterLockout() {
        when(transactionService.verifyAndRecord(
                USER_ID, INVALID_TPIN, SESSION_ID, SESSION_TOKEN))
                .thenReturn(VerificationResult.LOCKED_OUT);

        assertThrows(IllegalStateException.class,
                () -> service.verify(
                        USER_ID, INVALID_TPIN, SESSION_ID, SESSION_TOKEN));
    }

    @Test
    void rejectsUnknownUser() {
        when(transactionService.verifyAndRecord(
                "UNKNOWN_USER", VALID_TPIN, SESSION_ID, SESSION_TOKEN))
                .thenReturn(VerificationResult.UNKNOWN_USER);

        assertThrows(IllegalArgumentException.class,
                () -> service.verify(
                        "UNKNOWN_USER", VALID_TPIN,
                        SESSION_ID, SESSION_TOKEN));
    }

    @Test
    void rejectsInvalidTpinFormatBeforeTransaction() {
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(
                        USER_ID, "12ab", SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsBlankUserIdBeforeTransaction() {
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(
                        " ", VALID_TPIN, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsNullTpinBeforeTransaction() {
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(
                        USER_ID, null, SESSION_ID, SESSION_TOKEN));

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsInvalidSessionBeforeTransaction() {
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(USER_ID, VALID_TPIN, 0L, SESSION_TOKEN));

        verifyNoInteractions(transactionService);
    }

    @Test
    void rejectsBlankSessionTokenBeforeTransaction() {
        assertThrows(IllegalArgumentException.class,
                () -> service.verify(USER_ID, VALID_TPIN, SESSION_ID, " "));

        verifyNoInteractions(transactionService);
    }
}
