package com.lcode.makerchecker.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "makerchecker.workflow.jobs-enabled", havingValue = "true")
public class PostingDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(PostingDispatcher.class);
    private final JdbcTemplate jdbc;
    private final PostingService posting;

    public PostingDispatcher(JdbcTemplate jdbc, PostingService posting) {
        this.jdbc = jdbc;
        this.posting = posting;
    }

    @Scheduled(fixedDelayString = "${makerchecker.workflow.posting-delay-ms:5000}",
            initialDelayString = "${makerchecker.workflow.posting-initial-delay-ms:5000}")
    public void dispatch() {
        for (Long auth : jdbc.queryForList("""
                SELECT AUTH_ID FROM MC_POSTING_OUTBOX ORDER BY CREATED_AT
                FETCH FIRST 50 ROWS ONLY
                """, Long.class)) {
            try {
                posting.postApproved(auth, "AUTO-" + auth);
                jdbc.update("DELETE FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", auth);
            } catch (RuntimeException exception) {
                // Leave the durable item for another run; never infer a failed CBS outcome.
                LOG.warn("Posting dispatch deferred for authorization {} ({})", auth,
                        exception.getClass().getSimpleName());
            }
        }
    }
}
