package com.lcode.makerchecker.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PostingDispatcherTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PostingService posting = mock(PostingService.class);
    private final PostingDispatcher dispatcher = new PostingDispatcher(jdbc, posting);

    @Test void emptyQueueNeverCallsCbsService() {
        when(jdbc.queryForList(anyString(), eq(Long.class))).thenReturn(List.of());
        dispatcher.dispatch();
        verifyNoInteractions(posting);
    }

    @Test void aTransientFailureRetainsItsItemButDoesNotBlockTheNextItem() {
        when(jdbc.queryForList(anyString(), eq(Long.class))).thenReturn(List.of(10L, 11L));
        when(posting.postApproved(10, "AUTO-10")).thenThrow(new IllegalStateException("Unavailable"));
        when(posting.postApproved(11, "AUTO-11")).thenReturn(new PostingService.PostingResult(20, "SUCCESS", "Recorded"));
        dispatcher.dispatch();
        verify(jdbc, never()).update(anyString(), eq(10L));
        verify(jdbc).update("DELETE FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", 11L);
    }

    @Test void anUncertainRecordedOutcomeIsNotAutomaticallyRetried() {
        when(jdbc.queryForList(anyString(), eq(Long.class))).thenReturn(List.of(12L));
        when(posting.postApproved(12, "AUTO-12")).thenReturn(new PostingService.PostingResult(21, "PENDING", "Reconcile first"));
        dispatcher.dispatch();
        verify(posting).postApproved(12, "AUTO-12");
        verify(jdbc).update("DELETE FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", 12L);
    }
}
