package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.Map;

@Service
public class ConfirmationInsertService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;

    public ConfirmationInsertService(
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService) {
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class
    )
    public long insertWithTrustedContext(
            long sessionId,
            String sessionToken,
            String userId,
            long serviceId,
            String requestFingerprint,
            BigDecimal requestAmount,
            String actionCode,
            String idempotencyKey,
            Timestamp expiresAt) {

        if (requestAmount == null || requestAmount.signum() < 0) {
            throw new IllegalArgumentException(
                    "Request amount must not be null or negative");
        }

        boolean contextEstablished = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            contextEstablished = true;

            // Never trust a user ID supplied by the calling service alone.
            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String trustedUserId = (String) identity.get("ACTOR_ID");
            Object trustedSessionId = identity.get("SESSION_ID");

            if (trustedUserId == null
                    || !trustedUserId.equals(userId)
                    || trustedSessionId == null
                    || Long.parseLong(trustedSessionId.toString()) != sessionId) {
                throw new SecurityException(
                        "Trusted identity does not match the confirmation request");
            }

            return confirmationRepository.insertStageZero(
                    sessionId,
                    trustedUserId,
                    serviceId,
                    requestFingerprint,
                    requestAmount,
                    actionCode,
                    idempotencyKey,
                    expiresAt);

        } finally {
            if (contextEstablished) {
                trustedContextService.clear();
            }
        }
    }
}
