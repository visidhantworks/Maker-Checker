package com.lcode.makerchecker.cbs;

import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("!cbs-real & !prod & !production")
public class MockCbsClient implements CbsClient {
    private final String outcome;
    private final JdbcTemplate jdbc;
    public MockCbsClient(@Value("${makerchecker.cbs.mock-outcome:SUCCESS}") String outcome,JdbcTemplate jdbc) {
        if (outcome==null || !outcome.matches("(?i)SUCCESS|REJECTED|TIMEOUT|TIMEOUT_AFTER_SUCCESS"))
            throw new IllegalArgumentException("Unsupported CBS mock outcome");
        this.outcome=outcome.toUpperCase(java.util.Locale.ROOT); this.jdbc=jdbc;
    }
    @Override public boolean demo() { return true; }
    @Override public CbsPostingResponse post(CbsPostingRequest request) {
        var existing=jdbc.queryForList("SELECT AUTH_ID,CBS_REFERENCE FROM MC_DEMO_CBS_LEDGER WHERE IDEMPOTENCY_KEY=?",request.idempotencyKey());
        if (!existing.isEmpty()) {
            if (((Number)existing.getFirst().get("AUTH_ID")).longValue()!=request.authorizationId())
                throw new IllegalStateException("Demo CBS key belongs to another authorization");
            return success((String)existing.getFirst().get("CBS_REFERENCE"));
        }
        if ("TIMEOUT".equals(outcome)) throw new CbsOutcomeUnknownException("Demo CBS outcome is unknown");
        if ("REJECTED".equals(outcome)) return new CbsPostingResponse(CbsPostingResponse.Status.REJECTED,null,"DEMO_CBS_REJECTED","Demo CBS confirmed rejection");
        String reference="DEMO-CBS-"+request.authorizationId();
        try {
            jdbc.update("INSERT INTO MC_DEMO_CBS_LEDGER (IDEMPOTENCY_KEY,AUTH_ID,CBS_REFERENCE) VALUES (?,?,?)",
                    request.idempotencyKey(),request.authorizationId(),reference);
        } catch (DuplicateKeyException concurrent) {
            var saved=jdbc.queryForMap("SELECT AUTH_ID,CBS_REFERENCE FROM MC_DEMO_CBS_LEDGER WHERE IDEMPOTENCY_KEY=?",request.idempotencyKey());
            if (((Number)saved.get("AUTH_ID")).longValue()!=request.authorizationId())
                throw new IllegalStateException("Demo CBS key belongs to another authorization");
            return success((String)saved.get("CBS_REFERENCE"));
        }
        // Model a posted transaction whose reply was lost; lookup remains authoritative after restart.
        if ("TIMEOUT_AFTER_SUCCESS".equals(outcome)) throw new CbsOutcomeUnknownException("Demo CBS reply was lost after posting");
        return success(reference);
    }
    @Override public Optional<CbsPostingResponse> lookup(String key) {
        return jdbc.queryForList("SELECT CBS_REFERENCE FROM MC_DEMO_CBS_LEDGER WHERE IDEMPOTENCY_KEY=?",key).stream()
                .findFirst().map(row->success((String)row.get("CBS_REFERENCE")));
    }
    private static CbsPostingResponse success(String reference) {
        return new CbsPostingResponse(CbsPostingResponse.Status.SUCCESS,reference,null,null);
    }
}
