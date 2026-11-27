package com.lcode.makerchecker.security;

import com.lcode.makerchecker.service.ChatRateLimitException;
import com.lcode.makerchecker.service.CheckerActionUnavailableException;
import com.lcode.makerchecker.service.PinProtocolException;
import com.lcode.makerchecker.service.ScheduledReturnException;
import com.lcode.makerchecker.service.ResubmitPolicyException;
import com.lcode.makerchecker.validation.DecisionRemarks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

public final class ApiErrors {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);
    private ApiErrors() { }
    public record Error(int status, String code, String message) { }

    public static Error classify(Throwable failure) {
        if (failure instanceof SessionReplacedException replaced)
            return new Error(401, SessionReplacedException.CODE, replaced.getMessage());
        if (failure instanceof ChatRateLimitException)
            return new Error(429, "CHAT_RATE_LIMITED", failure.getMessage());
        if (failure instanceof DecisionRemarks.InvalidException)
            return new Error(400, "INVALID_REMARKS", failure.getMessage());
        if (failure instanceof CheckerActionUnavailableException) return retryRequired();
        if (failure instanceof ScheduledReturnException) return scheduledReturnPassed();
        if (failure instanceof ResubmitPolicyException policy) return resubmitPolicyError(policy.reason());
        if (failure instanceof com.lcode.makerchecker.service.PostingStateException)
            return new Error(409,"POSTING_RELOAD_REQUIRED",failure.getMessage());
        if (failure instanceof PinProtocolException pin)
            return new Error(pin.getStatus(), pin.getCode(), pin.getMessage());
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                var reason = ResubmitPolicyException.Reason.fromOracleCode(sql.getErrorCode());
                if (reason != null) return resubmitPolicyError(reason);
            }
            if (cause instanceof SQLException sql && sql.getErrorCode() == 20301) return scheduledReturnPassed();
            if (cause instanceof SQLException sql && sql.getErrorCode() == 20311)
                return new Error(503, "NOTIFICATION_TEMPLATE_UNAVAILABLE", "A required notification template is unavailable. Contact support before retrying.");
            if (cause instanceof SQLException sql && sql.getErrorCode() >= 20081 && sql.getErrorCode() <= 20087)
                return new Error(401, "INVALID_SESSION", "Session invalid or expired");
            if (cause instanceof SQLException sql && sql.getErrorCode() == 20110)
                return new Error(403, "ACCESS_DENIED", "This action is not permitted");
            if (cause instanceof SQLException sql && sql.getErrorCode() == 20148)
                return new Error(409, "WITHDRAW_REFUSED_AFTER_APPROVAL",
                        "You cannot withdraw a request after its first approval.");
            if (cause instanceof SQLException sql && (sql.getErrorCode() == 20201 || sql.getErrorCode() == 20202 || sql.getErrorCode() == 20205))
                return new Error(403, "ACCESS_DENIED", "This back-office action is not permitted");
            if (cause instanceof SQLException sql && sql.getErrorCode() == 20203)
                return new Error(400, "INVALID_RULE_CHANGE", "Check the proposed rule change");
            if (cause instanceof SQLException sql && (sql.getErrorCode() == 20204 || sql.getErrorCode() == 54 || sql.getErrorCode() == 30006))
                return retryRequired();
        }
        if (failure instanceof PessimisticLockingFailureException) return retryRequired();
        if (failure instanceof DataAccessException)
            return new Error(503, "DATA_SERVICE_UNAVAILABLE", "The data service is temporarily unavailable");
        if (failure instanceof SecurityException)
            return new Error(403, "ACCESS_DENIED", "This action is not permitted");
        if (failure instanceof IllegalArgumentException || failure instanceof MethodArgumentNotValidException
                || failure instanceof HttpMessageNotReadableException)
            return new Error(400, "INVALID_REQUEST", "Check the request and try again");
        if (failure instanceof IllegalStateException)
            return new Error(409, "REQUEST_NOT_ACTIONABLE", "Reload the request and try again");
        return new Error(500, "INTERNAL_ERROR", "The request could not be completed");
    }

    private static Error retryRequired() {
        return new Error(409, "RETRY_REQUIRED", "Reload the request and try again");
    }

    private static Error scheduledReturnPassed() {
        return new Error(409, ScheduledReturnException.CODE, ScheduledReturnException.MESSAGE);
    }

    private static Error resubmitPolicyError(ResubmitPolicyException.Reason reason) {
        int status = reason == ResubmitPolicyException.Reason.SERVICE_UNAVAILABLE ? 409 : 400;
        return new Error(status, reason.code(), reason.message());
    }

    public static Map<String, Object> body(Error error) {
        String id = UUID.randomUUID().toString();
        // Exception messages and SQL text can contain credentials or bind values.
        LOG.warn("Request rejected code={} correlation={}", error.code(), id);
        return Map.of("successful", false, "code", error.code(), "message", error.message(), "correlationId", id);
    }
}
