package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfirmationStageZeroTransactionServiceTest {

    @Mock
    private ConfirmationRequestRepository confirmationRepository;

    @Mock
    private TrustedContextTransactionService trustedContextService;

    private ConfirmationStageZeroTransactionService service;

    @BeforeEach
    void setUp() {
        service = new ConfirmationStageZeroTransactionService(
                confirmationRepository,
                trustedContextService);
    }

    @Test
    void returnsTrustedEntityIdForMatchingSession() {
        when(confirmationRepository.readTrustedIdentity())
                .thenReturn(Map.of(
                        "SESSION_ID", "12",
                        "ENTITY_ID", "1"));

        long entityId = service.readTrustedEntityId(12L, "valid-token");

        assertEquals(1L, entityId);
        verify(trustedContextService).establish(12L, "valid-token");
        verify(trustedContextService).clear();
    }

    @Test
    void rejectsTrustedSessionIdMismatch() {
        when(confirmationRepository.readTrustedIdentity())
                .thenReturn(Map.of(
                        "SESSION_ID", "99",
                        "ENTITY_ID", "1"));

        assertThrows(
                SecurityException.class,
                () -> service.readTrustedEntityId(12L, "valid-token"));

        verify(trustedContextService).clear();
    }

    @Test
    void rejectsMissingTrustedEntityId() {
        when(confirmationRepository.readTrustedIdentity())
                .thenReturn(Map.of("SESSION_ID", "12"));

        assertThrows(
                SecurityException.class,
                () -> service.readTrustedEntityId(12L, "valid-token"));

        verify(trustedContextService).clear();
    }

    @Test
    void clearsContextWhenEstablishFails() {
        doThrow(new SecurityException("Invalid session"))
                .when(trustedContextService)
                .establish(12L, "invalid-token");

        assertThrows(
                SecurityException.class,
                () -> service.readTrustedEntityId(12L, "invalid-token"));

        verify(trustedContextService, never()).clear();
        verifyNoInteractions(confirmationRepository);
    }
}