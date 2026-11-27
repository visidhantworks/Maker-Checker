package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.*;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.ReturnConfirmationRepository;
import com.lcode.makerchecker.validation.DecisionRemarks;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the original confirmation/result reference; it never executes an action. */
@Service
public class ConfirmationRetryService {
    private final ConfirmationRequestRepository confirmations;
    private final TrustedContextTransactionService context;
    private final JdbcTemplate jdbc;
    private final ReturnConfirmationRepository returns;

    public ConfirmationRetryService(ConfirmationRequestRepository confirmations,
            TrustedContextTransactionService context, JdbcTemplate jdbc, ReturnConfirmationRepository returns) {
        this.confirmations = confirmations;
        this.context = context;
        this.jdbc = jdbc;
        this.returns = returns;
    }

    public record Request(String action, String key, Long authId, Long serviceId,
                          Long accountId, String businessRef, BigDecimal amount, String remarks) {
        public static Request submission(SubmitRequest request) {
            return new Request("SUBMIT", request.getIdempotencyKey(), null, request.getServiceId(),
                    request.getAccountId(), request.getBusinessRef(), request.getAmount(), null);
        }
        public static Request approval(ApproveRequest request) {
            return new Request("APPROVE", request.getIdempotencyKey(), request.getAuthId(), null, null, null, null, null);
        }
        public static Request returned(ReturnRequest request) {
            return new Request("RETURN", request.getIdempotencyKey(), request.getAuthId(), null, null, null, null,
                    DecisionRemarks.normalize(request.getRemarks()));
        }
        public static Request rejection(RejectRequest request) {
            return new Request("REJECT", request.getIdempotencyKey(), request.getAuthId(), null, null, null, null,
                    DecisionRemarks.normalize(request.getRemarks()));
        }
        public static Request resubmission(StartResubmitRequest request) {
            if (request.getBusinessRef() != null && !request.getBusinessRef().isBlank())
                throw new ResubmitPolicyException(ResubmitPolicyException.Reason.REFERENCE_NOT_EDITABLE);
            return new Request("RESUBMIT", request.getIdempotencyKey(), request.getAuthId(), null, null, null,
                    request.getAmount(), ResubmitRemarks.normalize(request.getRemarks()));
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String,Object> findExisting(long sessionId, String token, Request request) {
        if (sessionId <= 0 || token == null || token.isBlank() || request == null
                || request.key() == null || request.key().isBlank() || request.key().length() > 100)
            throw new IllegalArgumentException("A valid session and idempotency token are required");
        boolean established = false;
        try {
            context.establish(sessionId, token);
            established = true;
            var identity = confirmations.readTrustedIdentity();
            if (!(identity.get("ACTOR_ID") instanceof String actor) || actor.isBlank()
                    || identity.get("SESSION_ID") == null
                    || Long.parseLong(identity.get("SESSION_ID").toString()) != sessionId)
                throw new SecurityException("Trusted session identity does not match the request");
            var rows = confirmations.findForRetry(request.key());
            if (rows.isEmpty()) return Map.of();
            var row = rows.getFirst();
            if (positive(row.get("SESSION_ID")) != sessionId || !actor.equals(row.get("USER_ID")))
                throw new SecurityException("The confirmation does not belong to this session");
            if (!request.action().equals(row.get("ACTION_CODE"))
                    || (request.authId() != null && positive(row.get("RELATED_AUTH_ID")) != request.authId())
                    || (request.serviceId() != null && positive(row.get("SERVICE_ID")) != request.serviceId())
                    || !fingerprint(request, row).equals(row.get("REQUEST_KEY")))
                throw new IllegalArgumentException("Idempotency token was already used for a different request");
            requireCurrentReadAccess(request);

            int stage = ((Number) row.get("CURRENT_STAGE")).intValue();
            boolean completed = "COMPLETED".equals(row.get("REQUEST_STATUS"));
            if (completed) {
                long resultAuth = positive(row.get("RESULT_AUTH_ID"));
                if (stage != 2 || row.get("COMPLETED_AT") == null
                        || (request.authId() != null && resultAuth != request.authId()))
                    throw new IllegalStateException("Completed confirmation has no valid result reference");
            } else {
                if (!"IN_PROGRESS".equals(row.get("REQUEST_STATUS")) || stage < 0 || stage > 1)
                    throw new IllegalStateException("Confirmation is not available for retry");
                if (!(row.get("EXPIRES_AT") instanceof Timestamp expiry) || !expiry.toInstant().isAfter(Instant.now()))
                    throw new PinProtocolException("CONFIRMATION_EXPIRED", 409, "Confirmation expired; start a new confirmation");
                if ("RETURN".equals(request.action())) returns.requireScheduleOpen(row);
            }

            Map<String,Object> result = new HashMap<>();
            result.put("confirmId", positive(row.get("CONFIRM_ID")));
            result.put("currentStage", stage);
            result.put("status", row.get("REQUEST_STATUS"));
            result.put("action", request.action());
            result.put("reused", true);
            result.put("replayed", completed);
            result.put("resultAuthId", completed ? row.get("RESULT_AUTH_ID").toString() : "");
            if (request.authId() != null) result.put("authId", request.authId());
            if ("RESUBMIT".equals(request.action())) result.put("iterationId", positive(row.get("RELATED_ITERATION_ID")));
            if (completed) {
                long authId = positive(row.get("RESULT_AUTH_ID"));
                result.put("authId", authId);
                result.put("result", Map.of("authId", authId, "confirmId", positive(row.get("CONFIRM_ID")),
                        "action", request.action(), "completed", true));
                result.put("message", "This operation already completed. The original result reference is returned without executing again.");
            } else result.put("message", "Existing confirmation retrieved; no new confirmation was created");
            return Map.copyOf(result);
        } finally {
            if (established) context.clear();
        }
    }

    private void requireCurrentReadAccess(Request request) {
        String accountScope = request.accountId() != null ? "A.ACCOUNT_ID=?"
                : "A.ACCOUNT_ID=(SELECT ACCOUNT_ID FROM CORPAUTH WHERE AUTH_ID=?)";
        Integer allowed = jdbc.queryForObject("""
                SELECT COUNT(*) FROM CORPORATE_ACCOUNT A JOIN CORPORATE_ENTITY E ON E.ENTITY_ID=A.ENTITY_ID
                WHERE A.ACTIVE_FLAG='Y' AND E.ACTIVE_FLAG='Y'
                AND E.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
                AND EXISTS (SELECT 1 FROM USER_ACCOUNT_ROLE R JOIN WORKFLOW_ROLE W ON W.ROLE_ID=R.ROLE_ID
                    WHERE R.ACCOUNT_ID=A.ACCOUNT_ID AND R.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID')
                    AND R.ACTIVE_FLAG='Y' AND W.ROLE_CODE IN ('M','MC','C','V'))
                AND
                """ + accountScope, Integer.class, request.accountId() != null ? request.accountId() : request.authId());
        if (allowed == null || allowed != 1) throw new SecurityException("Request access is no longer permitted");
    }

    private String fingerprint(Request request, Map<String,Object> row) {
        String canonical = switch (request.action()) {
            case "SUBMIT" -> request.serviceId() + "|" + request.accountId() + "|"
                    + request.businessRef().trim() + "|" + request.amount().stripTrailingZeros().toPlainString();
            case "APPROVE" -> "APPROVE|" + request.authId();
            case "RETURN", "REJECT" -> request.action() + "|" + request.authId() + "|"
                    + positive(row.get("RELATED_ITERATION_ID")) + "|" + request.remarks();
            case "RESUBMIT" -> "RESUBMIT|" + request.authId() + "|" + positive(row.get("RELATED_ITERATION_ID"))
                    + "|" + request.amount().stripTrailingZeros().toPlainString() + "|" + request.remarks();
            default -> throw new IllegalArgumentException("Unsupported confirmation action");
        };
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private long positive(Object value) {
        if (!(value instanceof Number number) || number.longValue() <= 0)
            throw new IllegalStateException("Stored confirmation reference is invalid");
        return number.longValue();
    }
}
