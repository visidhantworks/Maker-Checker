
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.config.OtpProperties;
import com.lcode.makerchecker.repository.OtpPolicyRepository;
import com.lcode.makerchecker.repository.OtpChallengeRepository;
import com.lcode.makerchecker.repository.SessionSecurityRepository;
import com.lcode.makerchecker.repository.OtpChallengeRepository.OtpChallenge;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
public class OtpChallengeService {
    private final OtpDeliveryService otpDeliveryService;
    private final OtpChallengeRepository repository;
    private final OtpGeneratorService otpGeneratorService;
    private final OtpHashService otpHashService;
    private final OtpPolicyRepository policies;
    private final SessionSecurityRepository sessionSecurityRepository;
    private final com.lcode.makerchecker.repository.PinProofRepository failures;
    private final com.lcode.makerchecker.repository.TpinVerificationRepository users;
    public OtpChallengeService(
            OtpDeliveryService otpDeliveryService,
            OtpChallengeRepository repository,
            OtpGeneratorService otpGeneratorService,
            OtpHashService otpHashService,
            OtpPolicyRepository policies,
            SessionSecurityRepository sessionSecurityRepository,
            com.lcode.makerchecker.repository.PinProofRepository failures,
            com.lcode.makerchecker.repository.TpinVerificationRepository users
    ) {
        this.repository = repository;
        this.otpGeneratorService = otpGeneratorService;
        this.otpHashService = otpHashService;
        this.policies = policies;
        this.sessionSecurityRepository = sessionSecurityRepository;
        this.otpDeliveryService = otpDeliveryService;
        this.failures = failures;
        this.users = users;
    }

    @Transactional
    public IssueResult issue(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {
        validateBinding(
                sessionId, userId, serviceId, requestKey, actionCode
        );
        sessionSecurityRepository.lockActiveSessionForOtp(sessionId , userId);
        OtpProperties otpProperties = policies.forSession(sessionId, userId);
        Optional<OtpChallenge> existing =
                repository.findActiveForUpdate(
                        sessionId, userId, serviceId,
                        requestKey, actionCode
                );

        if (existing.isPresent()) {
            return new IssueResult(
                    false,
                    null,
                    "An active OTP challenge already exists. Use regeneration."
            );
        }

        String otp = otpGeneratorService.generateOtp();
        String otpHash = otpHashService.hash(otp);

        int inserted = repository.insert(
                sessionId,
                userId,
                serviceId,
                requestKey,
                actionCode,
                otpHash,
                Math.toIntExact(otpProperties.getTtlSeconds())
        );

        if (inserted != 1) {
            throw new IllegalStateException(
                    "OTP challenge could not be created"
            );
        }
        otpDeliveryService.deliver(sessionId,userId,serviceId,requestKey,actionCode,otp);

        /*
         * Internal service result only.
         * Do not expose this OTP through a production API or logs.
         * A trusted delivery component must consume it.
         */
        return new IssueResult(true, otp, "OTP challenge created");
    }

    @Transactional
    public IssueResult regenerate(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {
        validateBinding(
                sessionId, userId, serviceId, requestKey, actionCode
        );
        OtpProperties otpProperties = policies.forSession(sessionId, userId);

        OtpChallenge challenge = repository.findActiveForUpdate(
                sessionId, userId, serviceId,
                requestKey, actionCode
        ).orElse(null);

        if (challenge == null) {
            return new IssueResult(
                    false, null, "No active OTP challenge exists"
            );
        }

        if (challenge.expired()) {
        return new IssueResult(false, null, "OTP challenge has expired");
        }

        if (challenge.regenerationCount()
                >= otpProperties.getMaxRegenerations()) {
            return new IssueResult(
                    false, null, "OTP regeneration limit reached"
            );
        }
        Instant now = Instant.now();
        Instant issuedAt = challenge.lastIssuedAt().toInstant();
        long secondsSinceIssue =
                java.time.Duration.between(issuedAt, now).getSeconds();

        if (secondsSinceIssue
                < otpProperties.getRegenerationIntervalSeconds()) {
            return new IssueResult(
                    false, null, "OTP regeneration cooldown has not elapsed"
            );
        }

        String newOtp = otpGeneratorService.generateOtp();
        String newHash = otpHashService.hash(newOtp);

        int updated = repository.regenerate(
                challenge.challengeId(),
                newHash,
                Math.toIntExact(otpProperties.getTtlSeconds()),
                otpProperties.getMaxRegenerations()
        );

        if (updated != 1) {
            return new IssueResult(
                    false, null, "OTP challenge could not be regenerated"
            );
        }
        otpDeliveryService.deliver(sessionId,userId,serviceId,requestKey,actionCode,newOtp);
        return new IssueResult(
                true, newOtp, "OTP challenge regenerated"
        );
    }

    @Transactional
    public VerificationResult verify(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode,
            String submittedOtp
    ) {
        validateBinding(
                sessionId, userId, serviceId, requestKey, actionCode
        );
        OtpProperties otpProperties = policies.forSession(sessionId, userId);
        users.findUserForVerification(userId);
        if (failures.recentFailures(userId) >= 5) return VerificationResult.RATE_LIMITED;

        OtpChallenge challenge = repository.findActiveForUpdate(
                sessionId, userId, serviceId,
                requestKey, actionCode
        ).orElse(null);

        if (challenge == null) {
            return VerificationResult.INVALID_OR_UNAVAILABLE;
        }

        if (challenge.usedAt() != null) {
            return VerificationResult.ALREADY_USED;
        }

        if (challenge.expired()) {
            return VerificationResult.EXPIRED;
        }

        if (challenge.attemptCount()
                >= otpProperties.getMaxAttempts()) {
            return VerificationResult.ATTEMPTS_EXHAUSTED;
        }

        boolean matches = otpHashService.matches(
                submittedOtp, challenge.otpHash()
        );

        if (!matches) {
            failures.recordFailure(userId);
            int updated = repository.incrementAttempt(
                    challenge.challengeId(),
                    otpProperties.getMaxAttempts()
            );

            if (updated != 1) {
                return VerificationResult.INVALID_OR_UNAVAILABLE;
            }

            if (challenge.attemptCount() + 1
                    >= otpProperties.getMaxAttempts()) {
                return VerificationResult.ATTEMPTS_EXHAUSTED;
            }

            return VerificationResult.INVALID;
        }

        int used = repository.markUsed(challenge.challengeId());

        if (used != 1) {
            return VerificationResult.INVALID_OR_UNAVAILABLE;
        }

        return VerificationResult.VALID;
    }

    private void validateBinding(
            long sessionId,
            String userId,
            long serviceId,
            String requestKey,
            String actionCode
    ) {
        if (sessionId <= 0
                || serviceId <= 0
                || userId == null
                || userId.isBlank()
                || requestKey == null
                || requestKey.isBlank()
                || actionCode == null
                || actionCode.isBlank()) {
            throw new IllegalArgumentException(
                    "OTP challenge binding fields are required"
            );
        }
    }

    public record IssueResult(
            boolean successful,
            String otp,
            String message
    ) {
    }

    public enum VerificationResult {
        VALID,
        INVALID,
        EXPIRED,
        ALREADY_USED,
        ATTEMPTS_EXHAUSTED,
        RATE_LIMITED,
        INVALID_OR_UNAVAILABLE
    }
}
