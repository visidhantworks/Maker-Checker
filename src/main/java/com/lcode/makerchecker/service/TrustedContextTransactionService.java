package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionSecurityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class TrustedContextTransactionService {

    private final SessionSecurityRepository sessionSecurityRepository;

    public TrustedContextTransactionService(SessionSecurityRepository sessionSecurityRepository) {
        this.sessionSecurityRepository = sessionSecurityRepository;
    }

    public void establish(long sessionId, String sessionToken) {
        requireActiveTransaction();
        sessionSecurityRepository.establishContext(sessionId, sessionToken);
        try {
            sessionSecurityRepository.attachRequestMetadata();
        } catch (RuntimeException failure) {
            sessionSecurityRepository.clearContext();
            throw failure;
        }
    }

    public void clear() {
        requireActiveTransaction();
        sessionSecurityRepository.clearContext();
    }

    private void requireActiveTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException(
                    "Trusted Oracle context requires an active Spring transaction"
            );
        }
    }
}
