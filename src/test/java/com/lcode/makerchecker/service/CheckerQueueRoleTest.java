package com.lcode.makerchecker.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lcode.makerchecker.repository.CheckerQueueRepository;
import org.junit.jupiter.api.Test;

class CheckerQueueRoleTest {
    @Test
    void checksRoleWithinTrustedContext() {
        CheckerQueueRepository repository = mock(CheckerQueueRepository.class);
        TrustedContextTransactionService context = mock(TrustedContextTransactionService.class);
        when(repository.hasCheckerRole()).thenReturn(true, false);
        CheckerQueueService service = new CheckerQueueService(repository, context);

        assertTrue(service.hasCheckerRole(42L, "token"));
        assertFalse(service.hasCheckerRole(42L, "token"));
        verify(context, org.mockito.Mockito.times(2)).clear();
    }

    @Test
    void clearsTrustedContextWhenRoleLookupFails() {
        CheckerQueueRepository repository = mock(CheckerQueueRepository.class);
        TrustedContextTransactionService context = mock(TrustedContextTransactionService.class);
        when(repository.hasCheckerRole()).thenThrow(new IllegalStateException("lookup failed"));
        CheckerQueueService service = new CheckerQueueService(repository, context);

        assertThrows(IllegalStateException.class, () -> service.hasCheckerRole(42L, "token"));
        verify(context).clear();
    }
}
