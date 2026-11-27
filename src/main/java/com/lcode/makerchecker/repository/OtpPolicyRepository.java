package com.lcode.makerchecker.repository;

import com.lcode.makerchecker.config.OtpProperties;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OtpPolicyRepository {
    private final JdbcTemplate jdbc;
    private final OtpProperties defaults;
    public OtpPolicyRepository(JdbcTemplate jdbc, OtpProperties defaults) { this.jdbc = jdbc; this.defaults = defaults; }

    public OtpProperties forSession(long sessionId, String userId) {
        Long entity = jdbc.queryForObject("SELECT ENTITY_ID FROM USER_SESSION WHERE SESSION_ID=? AND USER_ID=? AND SESSION_STATUS='ACTIVE'",
                Long.class, sessionId, userId);
        Map<String, BigDecimal> values = new HashMap<>();
        jdbc.query("SELECT CONFIG_KEY, CONFIG_VALUE FROM ENTITY_WORKFLOW_CONFIG WHERE ENTITY_ID=? AND CONFIG_KEY IN "
                + "('OTP_TTL_SECONDS','OTP_MAX_ATTEMPTS','OTP_MAX_REGENERATIONS','OTP_REGENERATION_INTERVAL_SECONDS')",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> values.put(row.getString(1), row.getBigDecimal(2)), entity);
        OtpProperties policy = new OtpProperties();
        policy.setTtlSeconds(value(values, "OTP_TTL_SECONDS", defaults.getTtlSeconds(), 1, 3600));
        policy.setMaxAttempts((int) value(values, "OTP_MAX_ATTEMPTS", defaults.getMaxAttempts(), 1, 10));
        policy.setMaxRegenerations((int) value(values, "OTP_MAX_REGENERATIONS", defaults.getMaxRegenerations(), 0, 10));
        policy.setRegenerationIntervalSeconds(value(values, "OTP_REGENERATION_INTERVAL_SECONDS", defaults.getRegenerationIntervalSeconds(), 1, 3600));
        return policy;
    }

    private long value(Map<String, BigDecimal> values, String key, long fallback, long min, long max) {
        long result = values.containsKey(key) ? values.get(key).longValueExact() : fallback;
        if (result < min || result > max) throw new IllegalStateException("Invalid entity OTP policy");
        return result;
    }
}
