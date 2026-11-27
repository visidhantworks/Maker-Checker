package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
public class WithdrawalService {

    private final TrustedContextTransactionService trustedContextService;
    private final ConfirmationRequestRepository confirmationRepository;
    private final JdbcTemplate jdbcTemplate;

    public WithdrawalService(
            TrustedContextTransactionService trustedContextService,
            ConfirmationRequestRepository confirmationRepository,
            JdbcTemplate jdbcTemplate) {
        this.trustedContextService = trustedContextService;
        this.confirmationRepository = confirmationRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(rollbackFor = Exception.class)
    public void withdraw(
            long sessionId,
            String sessionToken,
            long authId,
            String idempotencyKey) {
        if (sessionId <= 0 || authId <= 0 || sessionToken == null
                || sessionToken.isBlank() || idempotencyKey == null
                || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException("Invalid withdrawal request");
        }

        boolean established = false;
        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity = confirmationRepository.readTrustedIdentity();
            if (!(identity.get("ACTOR_ID") instanceof String actorId)
                    || actorId.isBlank()
                    || identity.get("SESSION_ID") == null
                    || Long.parseLong(identity.get("SESSION_ID").toString()) != sessionId) {
                throw new SecurityException("Trusted session identity does not match the request");
            }

            jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
                try (var statement = connection.prepareCall(
                        "{ call MC_WORKFLOW_PKG.WITHDRAW_REQUEST(?, ?, ?) }")) {
                    statement.setLong(1, sessionId);
                    statement.setLong(2, authId);
                    statement.setString(3, idempotencyKey.trim());
                    statement.execute();
                    return null;
                }
            });
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }
}
