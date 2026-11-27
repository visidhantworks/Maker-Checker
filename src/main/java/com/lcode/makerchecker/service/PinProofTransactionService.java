package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.PinProofRepository;
import com.lcode.makerchecker.repository.ReturnConfirmationRepository;
import com.lcode.makerchecker.repository.TpinVerificationRepository;
import com.lcode.makerchecker.repository.SessionRepository;
import com.lcode.makerchecker.security.PinProofCrypto;
import com.lcode.makerchecker.security.PinVerifierCipher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import static com.lcode.makerchecker.service.TpinVerificationTransactionService.VerificationResult;

@Service
public class PinProofTransactionService {
    public static final String PROOF_PATTERN = "v2:[A-Za-z0-9_-]{43}:[A-Za-z0-9+/]{43}=";
    private static final String CLIENT_LABEL = "makerchecker/pin-client/v2:";
    private static final String SERVER_LABEL = "makerchecker/pin-server/v2:";
    private final TrustedContextTransactionService context;
    private final ConfirmationRequestRepository confirmations;
    private final PinProofRepository repository;
    private final TpinVerificationRepository users;
    private final TpinVerificationTransactionService legacyVerifier;
    private final SessionRepository sessions;
    private final SessionTokenService random;
    private final ReturnConfirmationRepository returns;
    private final PinVerifierCipher verifierCipher;

    public PinProofTransactionService(TrustedContextTransactionService context,
            ConfirmationRequestRepository confirmations, PinProofRepository repository,
            TpinVerificationRepository users, TpinVerificationTransactionService legacyVerifier,
            SessionRepository sessions, SessionTokenService random, ReturnConfirmationRepository returns,
            PinVerifierCipher verifierCipher) {
        this.context = context;
        this.confirmations = confirmations;
        this.repository = repository;
        this.users = users;
        this.legacyVerifier = legacyVerifier;
        this.sessions = sessions;
        this.random = random;
        this.returns = returns;
        this.verifierCipher = verifierCipher;
    }

    public record Outcome(PinAuthorization authorization, String code) {
        @Override public String toString() { return "PinOutcome[redacted]"; }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> enroll(long sessionId, String token, String pin) {
        if (pin == null || !pin.matches("\\d{4,8}")) throw invalid("INVALID_PIN_FORMAT", 400);
        boolean established = false;
        byte[] salted = null;
        char[] characters = pin.toCharArray();
        try {
            context.establish(sessionId, token);
            established = true;
            String userId = actor();
            Map<String, Object> user = users.findUserForVerification(userId);
            if (repository.recentFailures(userId) >= 5) return failure("PIN_RATE_LIMITED");
            VerificationResult result = legacyVerifier.verifyAndRecord(userId, pin, sessionId, token);
            if (result != VerificationResult.VERIFIED) {
                if (result == VerificationResult.INVALID_TPIN || result == VerificationResult.LOCKED_OUT)
                    repository.recordFailure(userId);
                return failure(result.name());
            }
            // Enrollment preserves the existing PIN and BCrypt hash; it adds a versioned verifier.
            byte[] salt = java.util.Base64.getUrlDecoder().decode(random.generateSalt());
            salted = PinProofCrypto.derive(characters, salt, PinProofCrypto.ITERATIONS);
            String version = random.generateToken();
            repository.enroll(userId, version, fingerprint(user), PinProofCrypto.encode(salt),
                    PinProofCrypto.ITERATIONS, verifierCipher.encrypt(userId, version, salted));
            return Map.of("successful", true, "code", "PIN_ENROLLED", "version", 2);
        } finally {
            Arrays.fill(characters, '\0');
            if (salted != null) Arrays.fill(salted, (byte) 0);
            if (established) context.clear();
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> challenge(long confirmId, long sessionId, String token, String clientNonce) {
        if (clientNonce == null || !clientNonce.matches("[A-Za-z0-9_-]{43}"))
            throw invalid("INVALID_CLIENT_NONCE", 400);
        boolean established = false;
        try {
            context.establish(sessionId, token);
            established = true;
            String userId = actor();
            Map<String, Object> confirmation = confirmations.findByConfirmationIdForUpdate(confirmId);
            validate(confirmation, userId, sessionId, null);
            if ("RETURN".equals(confirmation.get("ACTION_CODE"))) returns.requireScheduleOpen(confirmation);
            Map<String, Object> user = users.findUserForVerification(userId);
            Map<String, Object> credential = repository.credential(userId);
            if (!credentialCurrent(credential, user)) throw invalid("PIN_ENROLLMENT_REQUIRED", 428);
            String sessionSalt = repository.sessionSalt(sessionId, userId);
            if (sessionSalt == null || sessionSalt.isBlank()) throw invalid("INVALID_SESSION", 401);
            String id = random.generateToken();
            String action = (String) confirmation.get("ACTION_CODE");
            String transcript = confirmId + "." + action + "." + clientNonce + "." + sessionSalt + "." + id;
            Instant expiry = ((Timestamp) confirmation.get("EXPIRES_AT")).toInstant();
            Instant limit = Instant.now().plusSeconds(60);
            if (expiry.isAfter(limit)) expiry = limit;
            repository.issue(confirmId, id, (String) credential.get("VERSION_ID"),
                    PinProofCrypto.fingerprint(sessionSalt), transcript, hashFor(credential, userId, CLIENT_LABEL, transcript),
                    Timestamp.from(expiry));
            return Map.of("version", 2, "mechanism", "PIN-HMAC-SHA-256", "challengeId", id,
                    "confirmationId", confirmId, "action", action, "clientNonce", clientNonce,
                    "sessionSalt", sessionSalt, "credentialSalt", credential.get("KDF_SALT"),
                    "iterations", credential.get("KDF_ITERATIONS"), "expiresAt", expiry.toString());
        } finally {
            if (established) context.clear();
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public ClaimOutcome claim(long confirmId, long sessionId, String token, String action, String proof) {
        boolean established = false;
        try {
            context.establish(sessionId, token);
            established = true;
            String userId = actor();
            Map<String, Object> confirmation = confirmations.findByConfirmationIdForUpdate(confirmId);
            validate(confirmation, userId, sessionId, null);
            Map<String, Object> challenge = repository.challenge(confirmId);
            if (challenge.isEmpty() || !"N".equals(challenge.get("USED_FLAG")))
                return new ClaimOutcome(null, "PIN_PROOF_REPLAY");
            String currentSalt = repository.lockSessionSalt(sessionId, userId);
            if (currentSalt == null) throw invalid("INVALID_SESSION", 401);
            if (!PinProofCrypto.fingerprint(currentSalt).equals(challenge.get("SESSION_SALT_HASH")))
                return new ClaimOutcome(null, "PIN_PROOF_EXPIRED");

            // Commit consumption and rotation together so a later proof or business failure cannot undo either.
            // The consumed row now binds verified execution to the new salt; its signed transcript is unchanged.
            String nextSalt = random.generateSalt();
            String nextSaltHash = PinProofCrypto.fingerprint(nextSalt);
            if (!repository.consume(confirmId, (String) challenge.get("CHALLENGE_ID"), nextSaltHash))
                return new ClaimOutcome(null, "PIN_PROOF_REPLAY");
            if (!repository.rotateSessionSalt(sessionId, userId, nextSalt)) throw invalid("INVALID_SESSION", 401);
            if (proof == null || !proof.matches(PROOF_PATTERN)) return new ClaimOutcome(null, "PIN_PROOF_REQUIRED");
            String[] parts = proof.split(":", 3);
            if (!parts[1].equals(challenge.get("CHALLENGE_ID"))) return new ClaimOutcome(null, "PIN_PROOF_REPLAY");
            if (!action.equals(confirmation.get("ACTION_CODE"))) return new ClaimOutcome(null, "CONFIRMATION_NOT_READY");
            return new ClaimOutcome(new PinProofClaim(userId, sessionId, confirmId, action,
                    (String) challenge.get("CREDENTIAL_VERSION"), nextSaltHash,
                    ((Timestamp) challenge.get("EXPIRES_AT")).toInstant(), (String) challenge.get("AUTH_MESSAGE"),
                    (String) challenge.get("EXPECTED_CLIENT_HASH"), parts[2]), "CLAIMED");
        } finally {
            if (established) context.clear();
        }
    }

    public record ClaimOutcome(PinProofClaim claim, String code) {
        @Override public String toString() { return "PinClaimOutcome[redacted]"; }
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome verifyClaim(PinProofClaim claim, String token) {
        if (claim == null) return new Outcome(null, "PIN_PROOF_REQUIRED");
        long sessionId = claim.sessionId;
        long confirmId = claim.confirmId;
        String action = claim.action;
        boolean established = false;
        try {
            context.establish(sessionId, token);
            established = true;
            String userId = actor();
            if (!userId.equals(claim.userId)) return new Outcome(null, "UNAVAILABLE");
            validate(confirmations.findByConfirmationIdForUpdate(confirmId), userId, sessionId, action);
            Map<String, Object> user = users.findUserForVerification(userId);
            Map<String, Object> credential = repository.credential(userId);
            String sessionSalt = repository.sessionSalt(sessionId, userId);
            if (!usable(user) || !credentialCurrent(credential, user)
                    || !credential.get("VERSION_ID").equals(claim.credentialVersion))
                return new Outcome(null, "UNAVAILABLE");
            Instant expiry = claim.expiresAt;
            if (!expiry.isAfter(Instant.now()) || sessionSalt == null
                    || !PinProofCrypto.fingerprint(sessionSalt).equals(claim.sessionSaltHash))
                return new Outcome(null, "PIN_PROOF_EXPIRED");
            if (repository.recentFailures(userId) >= 5) return new Outcome(null, "PIN_RATE_LIMITED");
            String authMessage = claim.authMessage;
            if (claim.expectedClientHash == null) return new Outcome(null, "UNAVAILABLE");
            if (!java.security.MessageDigest.isEqual(PinProofCrypto.decode(claim.proof),
                    PinProofCrypto.decode(claim.expectedClientHash))) {
                repository.recordFailure(userId);
                if (users.incrementFailedAttempts(userId) != 1) throw invalid("PIN_COUNTER_CONFLICT", 409);
                int attempts = ((Number) user.get("FAILED_TPIN_ATTEMPTS")).intValue() + 1;
                if (attempts >= users.maxFailedAttempts()) {
                    if (users.lockUser(userId) != 1) throw invalid("PIN_COUNTER_CONFLICT", 409);
                    sessions.endSession(sessionId, token);
                    sessions.endAllSessions(userId);
                    return new Outcome(null, "LOCKED_OUT");
                }
                return new Outcome(null, "INVALID_TPIN");
            }
            if (users.resetFailedAttempts(userId) != 1) throw invalid("PIN_COUNTER_CONFLICT", 409);
            if (!repository.markVerified(confirmId, claim.credentialVersion, claim.authMessage))
                return new Outcome(null, "UNAVAILABLE");
            String serverProof = hashFor(credential, userId, SERVER_LABEL, authMessage);
            return new Outcome(new PinAuthorization(userId, sessionId, confirmId, action,
                    (String) credential.get("VERSION_ID"), claim.sessionSaltHash,
                    expiry, serverProof), "VERIFIED");
        } finally {
            if (established) context.clear();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public VerificationResult revalidate(PinAuthorization authorization, String userId,
                                         long sessionId, long confirmId, String action) {
        if (authorization == null || !userId.equals(authorization.userId)
                || sessionId != authorization.sessionId || confirmId != authorization.confirmId
                || !action.equals(authorization.action) || !authorization.expiresAt.isAfter(Instant.now()))
            return VerificationResult.UNAVAILABLE;
        // Only short freshness checks run under this user lock, never password derivation.
        Map<String, Object> user = users.findUserForVerification(userId);
        Map<String, Object> credential = repository.credential(userId);
        String salt = repository.lockSessionSalt(sessionId, userId);
        return usable(user) && credentialCurrent(credential, user)
                && authorization.credentialVersion.equals(credential.get("VERSION_ID"))
                && salt != null && authorization.sessionSaltHash.equals(PinProofCrypto.fingerprint(salt))
                ? VerificationResult.VERIFIED : VerificationResult.UNAVAILABLE;
    }

    private String actor() {
        Object actor = confirmations.readTrustedIdentity().get("ACTOR_ID");
        if (!(actor instanceof String value) || value.isBlank()) throw invalid("INVALID_SESSION", 401);
        return value;
    }

    private void validate(Map<String, Object> confirmation, String userId, long sessionId, String action) {
        if (!userId.equals(confirmation.get("USER_ID"))
                || ((Number) confirmation.get("SESSION_ID")).longValue() != sessionId)
            throw invalid("CONFIRMATION_ACCESS_DENIED", 403);
        if ((action != null && !action.equals(confirmation.get("ACTION_CODE")))
                || ((Number) confirmation.get("CURRENT_STAGE")).intValue() != 1
                || !"IN_PROGRESS".equals(confirmation.get("REQUEST_STATUS"))
                || !((Timestamp) confirmation.get("EXPIRES_AT")).toInstant().isAfter(Instant.now()))
            throw invalid("CONFIRMATION_NOT_READY", 409);
    }

    private boolean usable(Map<String, Object> user) {
        return "A".equals(user.get("USER_STATUS"))
                && ((Number) user.get("FAILED_TPIN_ATTEMPTS")).intValue() < users.maxFailedAttempts();
    }

    private boolean credentialCurrent(Map<String, Object> credential, Map<String, Object> user) {
        return credential.get("VERIFIER_CIPHERTEXT") instanceof String value && !value.isBlank()
                && credential.get("BCRYPT_FINGERPRINT").equals(fingerprint(user));
    }

    private String hashFor(Map<String, Object> credential, String userId, String label, String transcript) {
        byte[] key = verifierCipher.decrypt(userId, (String) credential.get("VERSION_ID"),
                (String) credential.get("VERIFIER_CIPHERTEXT"));
        try { return PinProofCrypto.encode(PinProofCrypto.hmac(key, label + transcript)); }
        finally { Arrays.fill(key, (byte) 0); }
    }

    private String fingerprint(Map<String, Object> user) {
        Object hash = user.get("TPIN_HASH");
        return hash instanceof String value ? PinProofCrypto.fingerprint(value) : "";
    }

    private Map<String, Object> failure(String code) {
        return Map.of("successful", false, "code", code, "message", "PIN enrollment could not be completed");
    }

    private PinProtocolException invalid(String code, int status) {
        return new PinProtocolException(code, status, "PIN confirmation is unavailable; restart confirmation or sign in again");
    }
}
