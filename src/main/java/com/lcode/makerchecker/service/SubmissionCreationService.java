
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import com.lcode.makerchecker.repository.SubmitRequestRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
public class SubmissionCreationService {

    private final JdbcTemplate jdbcTemplate;
    private final SubmitRequestRepository submitRequestRepository;

    public SubmissionCreationService(
            JdbcTemplate jdbcTemplate,
            SubmitRequestRepository submitRequestRepository) {
        this.jdbcTemplate = jdbcTemplate;
        this.submitRequestRepository = submitRequestRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY,rollbackFor = Exception.class)
    public SubmitResponse createPendingSubmission(SubmitRequest request) {
        return createSubmission(request, null);
    }

    @Transactional(propagation = Propagation.MANDATORY,rollbackFor = Exception.class)
    public SubmitResponse createConfirmedSubmission(SubmitRequest request, long confirmationId) {
        if (confirmationId <= 0) throw new IllegalArgumentException("Confirmation is required");
        return createSubmission(request, confirmationId);
    }

    private SubmitResponse createSubmission(SubmitRequest request, Long confirmationId) {
        validateInput(request);

        Map<String, Object> identity = jdbcTemplate.queryForMap("""
                SELECT
                    SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID') AS ACTOR_ID,
                    SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID') AS ENTITY_ID,
                    SYS_CONTEXT('MC_TRUSTED_CTX', 'CHANNEL') AS CHANNEL
                FROM DUAL
                """);

        String makerId = (String) identity.get("ACTOR_ID");
        String channel = (String) identity.get("CHANNEL");
        Object entityValue = identity.get("ENTITY_ID");

        if (makerId == null || makerId.isBlank()
                || channel == null || channel.isBlank()
                || entityValue == null) {
            throw new IllegalStateException(
                    "Trusted Oracle identity is missing");
        }

        long entityId = Long.parseLong(entityValue.toString());
        long serviceId = request.getServiceId();
        long accountId = request.getAccountId();
        BigDecimal amount = request.getAmount();

        if (!submitRequestRepository
                .isServiceActiveAndRequiresAuthorization(serviceId)) {
            throw new IllegalArgumentException(
                    "Service is inactive or does not require authorization");
        }

        if (!submitRequestRepository
                .isAccountActiveAndBelongsToEntity(accountId, entityId)) {
            throw new IllegalArgumentException(
                    "Account is inactive or does not belong to the session entity");
        }

        if (!submitRequestRepository
                .makerHasAccountPermission(makerId, accountId)) {
            throw new IllegalArgumentException(
                    "An active maker role is required for this account");
        }

        Long matchedRuleId = null;
        Long matchedSlabId = null;
        int matchingSlabCount = 0;

        List<Map<String, Object>> rules =
                submitRequestRepository.findActiveApprovalRules(serviceId);

        for (Map<String, Object> rule : rules) {
            long ruleId =
                    ((Number) rule.get("RULE_ID")).longValue();

            List<Map<String, Object>> slabs =
                    submitRequestRepository.findMatchingSlabs(
                            ruleId, accountId, amount);

            for (Map<String, Object> slab : slabs) {
                matchingSlabCount++;
                matchedRuleId = ruleId;
                matchedSlabId =
                        ((Number) slab.get("SLAB_ID")).longValue();
            }
        }

        if (matchingSlabCount == 0) {
            throw new IllegalArgumentException(
                    "No active approval slab matches this submission");
        }

        if (matchingSlabCount > 1) {
            throw new IllegalStateException(
                    "Approval configuration is ambiguous");
        }


        long authId =
                submitRequestRepository.insertPendingAuthorization(
                        makerId,
                        serviceId,
                        request.getBusinessRef(),
                        matchedRuleId,
                        matchedSlabId,
                        accountId,
                        amount);

        long iterationId =
                submitRequestRepository.insertFirstIteration(authId);

        jdbcTemplate.update("""
                INSERT INTO CORPAUTH_AUDIT (ITERATION_ID,ACTOR_ID,ACTION_CODE,CHANNEL)
                VALUES (?,?,'S',?)
                """, iterationId, makerId, channel);

        if (confirmationId != null && submitRequestRepository.isAutoAuthorisationAllowed(makerId, matchedRuleId)) {
            submitRequestRepository.autoAuthorise(authId, confirmationId);
            return new SubmitResponse(authId, "A", "Request automatically authorised and queued for posting");
        }

        jdbcTemplate.update("BEGIN MC_RULE_ENGINE.BUILD_QUEUE(?,?); END;", authId, iterationId);
        jdbcTemplate.queryForList("SELECT DISTINCT CHECKER_ID FROM CORPAUTHQ WHERE ITERATION_ID=?", String.class, iterationId)
                .forEach(checker -> submitRequestRepository.insertSubmissionNotification(authId, checker));

        return new SubmitResponse(
                authId,
                "P",
                "Pending authorization created internally");
    }

    private void validateInput(SubmitRequest request) {
        if (request == null
                || request.getServiceId() == null
                || request.getServiceId() <= 0
                || request.getAccountId() == null
                || request.getAccountId() <= 0
                || request.getAmount() == null
                || request.getAmount().compareTo(BigDecimal.ZERO) < 0
                || request.getBusinessRef() == null
                || request.getBusinessRef().isBlank()
                || request.getIdempotencyKey() == null
                || request.getIdempotencyKey().isBlank()
                || request.getIdempotencyKey().length() > 100) {
            throw new IllegalArgumentException(
                    "Invalid submission input");
        }
    }
}
