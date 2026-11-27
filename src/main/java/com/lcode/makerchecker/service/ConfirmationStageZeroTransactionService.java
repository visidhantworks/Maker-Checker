package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@Service
public class ConfirmationStageZeroTransactionService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;

    public ConfirmationStageZeroTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService) {
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(rollbackFor = Exception.class)
    public String readTrustedUserId(long sessionId, String sessionToken) {
        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String userId = (String) identity.get("ACTOR_ID");
            Object trustedSessionId = identity.get("SESSION_ID");

            if (userId == null || userId.isBlank()
                    || trustedSessionId == null
                    || Long.parseLong(trustedSessionId.toString()) != sessionId) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            return userId;
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }
    @Transactional(rollbackFor = Exception.class)
    public long readTrustedEntityId(long sessionId, String sessionToken) {
        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            Object trustedSessionId = identity.get("SESSION_ID");
            Object trustedEntityId = identity.get("ENTITY_ID");

            if (trustedSessionId == null
                    || Long.parseLong(trustedSessionId.toString()) != sessionId
                    || trustedEntityId == null) {
                throw new SecurityException(
                        "Trusted entity identity does not match the session");
            }

            long entityId = Long.parseLong(trustedEntityId.toString());

            if (entityId <= 0) {
                throw new SecurityException(
                        "Trusted entity ID is invalid");
            }

            return entityId;
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> findExisting(
            long sessionId,
            String sessionToken,
            String idempotencyKey) {

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            List<Map<String, Object>> rows =
                    confirmationRepository.findByIdempotencyKeyForUpdate(
                            idempotencyKey);

            return rows.isEmpty() ? Map.of() : rows.get(0);
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }
    
    @Transactional(rollbackFor = Exception.class)
    public long insert(
        long sessionId,
        String sessionToken,
        String userId,
        long serviceId,
        String requestFingerprint,
        java.math.BigDecimal requestAmount,
        String actionCode,
        String idempotencyKey,
        Timestamp expiresAt) {

    if (requestAmount == null || requestAmount.signum() < 0) {
        throw new IllegalArgumentException(
                "Request amount must not be null or negative");
    }

    if (actionCode == null || actionCode.isBlank()) {
        throw new IllegalArgumentException(
                "Action code must not be blank");
    }

    boolean established = false;

    try {
        trustedContextService.establish(sessionId, sessionToken);
        established = true;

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
        if (established) {
            trustedContextService.clear();
        }
    }
    }

 
    }
