
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.SessionRepository;
import com.lcode.makerchecker.repository.TpinVerificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
public class TpinVerificationTransactionService {

    public enum VerificationResult {
        VERIFIED,
        INVALID_TPIN,
        LOCKED_OUT,
        UNAVAILABLE,
        UNKNOWN_USER
    }

    private final TpinVerificationRepository repository;
    private final PasswordHashService passwordHashService;
    private final SessionRepository sessionRepository;

    public TpinVerificationTransactionService(
            TpinVerificationRepository repository,
            PasswordHashService passwordHashService,
            SessionRepository sessionRepository) {
        this.repository = repository;
        this.passwordHashService = passwordHashService;
        this.sessionRepository = sessionRepository;
    }

    @Transactional(rollbackFor = Exception.class)
    public VerificationResult verifyAndRecord(
            String userId,
            String submittedTpin,
            long sessionId,
            String sessionToken) {

        Map<String, Object> user =
                repository.findUserForVerification(userId);

        if (user.isEmpty()) {
            return VerificationResult.UNKNOWN_USER;
        }

        String status = (String) user.get("USER_STATUS");
        String storedHash = (String) user.get("TPIN_HASH");

        Object failedValue = user.get("FAILED_TPIN_ATTEMPTS");
        int failedAttempts = failedValue == null
                ? 0
                : ((Number) failedValue).intValue();

        if (!"A".equalsIgnoreCase(status)
                || storedHash == null
                || storedHash.isBlank()
                || failedAttempts >= repository.maxFailedAttempts()) {
            return VerificationResult.UNAVAILABLE;
        }

        if (!passwordHashService.matches(submittedTpin, storedHash)) {
            int updated = repository.incrementFailedAttempts(userId);

            if (updated != 1) {
                throw new IllegalStateException(
                        "Failed to record TPIN attempt");
            }

            int attemptsAfterFailure = failedAttempts + 1;

            if (attemptsAfterFailure >= repository.maxFailedAttempts()) {
                // Check ownership before ending any session.
                if (!repository.isActiveSessionForUser(sessionId, userId)) {
                    throw new IllegalStateException(
                            "Authenticated session does not belong to TPIN user");
                }

                int locked = repository.lockUser(userId);

                if (locked != 1) {
                    throw new IllegalStateException(
                            "Failed to lock user after TPIN failures");
                }

                // Uses the existing Oracle procedure. It participates in
                // this Spring transaction; it must not commit independently.
                sessionRepository.endSession(sessionId, sessionToken);
                sessionRepository.endAllSessions(userId);

                return VerificationResult.LOCKED_OUT;
            }

            // Return normally so the failed-attempt transaction commits.
            return VerificationResult.INVALID_TPIN;
        }

        int reset = repository.resetFailedAttempts(userId);

        if (reset != 1) {
            throw new IllegalStateException(
                    "Failed to reset TPIN attempt counter");
        }

        return VerificationResult.VERIFIED;
    }
}
