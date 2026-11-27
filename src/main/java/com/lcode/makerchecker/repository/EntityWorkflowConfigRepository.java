package com.lcode.makerchecker.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;

@Repository
public class EntityWorkflowConfigRepository {

    private static final String OTP_AMOUNT_THRESHOLD =
            "OTP_AMOUNT_THRESHOLD";

    private final JdbcTemplate jdbcTemplate;

    public EntityWorkflowConfigRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Reads the OTP amount threshold configured for a corporate entity.
     *
     * Must be called inside a transaction where the appropriate
     * Oracle trusted context has already been established.
     */
    public BigDecimal findOtpAmountThreshold(long entityId) {
        if (entityId <= 0) {
            throw new IllegalArgumentException(
                    "Entity ID must be positive");
        }

        BigDecimal threshold = jdbcTemplate.queryForObject(
                """
                SELECT CONFIG_VALUE
                FROM ENTITY_WORKFLOW_CONFIG
                WHERE ENTITY_ID = ?
                  AND CONFIG_KEY = ?
                """,
                BigDecimal.class,
                entityId,
                OTP_AMOUNT_THRESHOLD
        );

        if (threshold == null || threshold.signum() < 0) {
            throw new IllegalStateException(
                    "OTP amount threshold is missing or invalid "
                            + "for entity " + entityId);
        }

        return threshold;
    }

    public boolean isOtpForced(long entityId) {
        if (entityId <= 0) throw new IllegalArgumentException("Entity ID must be positive");
        var values = jdbcTemplate.queryForList("""
                SELECT CONFIG_VALUE FROM ENTITY_WORKFLOW_CONFIG
                WHERE ENTITY_ID=? AND CONFIG_KEY='FORCE_OTP'
                """, BigDecimal.class, entityId);
        if (values.isEmpty()) return false;
        BigDecimal value = values.getFirst();
        if (value == null || (value.compareTo(BigDecimal.ZERO) != 0 && value.compareTo(BigDecimal.ONE) != 0))
            throw new IllegalStateException("Invalid entity OTP flag");
        return value.compareTo(BigDecimal.ONE) == 0;
    }
}
