package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.PostingConsoleService;
import com.lcode.makerchecker.service.PostingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PostingControllerTest {
    private PostingService posting;
    private PostingConsoleService console;
    private MockMvc mvc;
    @BeforeEach void setup() {
        posting=mock(PostingService.class); console=mock(PostingConsoleService.class);
        mvc=MockMvcBuilders.standaloneSetup(new PostingController(console,posting)).build();
    }
    @Test void retryUsesTrustedRequestSessionAndExpectedAttempt() throws Exception {
        when(posting.retryApproved(12,"retry-key-123456789",5,7,"trusted-token"))
                .thenReturn(new PostingService.PostingResult(6,"SUCCESS","Confirmed"));
        mvc.perform(post("/api/backoffice/postings/12/retry").requestAttr("MC_SESSION_ID",7L).requestAttr("MC_SESSION_TOKEN","trusted-token")
                .contentType("application/json").content("{\"expectedAttemptId\":5,\"idempotencyKey\":\"retry-key-123456789\",\"userId\":\"forged\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.postingAttemptId").value(6));
        verify(posting).retryApproved(12,"retry-key-123456789",5,7,"trusted-token");
    }
    @Test void retryRequiresPositiveAttemptAndBoundedKey() throws Exception {
        for (String body:new String[]{"{}","{\"expectedAttemptId\":-1,\"idempotencyKey\":\"retry-key-123456789\"}","{\"expectedAttemptId\":5,\"idempotencyKey\":\"short\"}"}) {
            mvc.perform(post("/api/backoffice/postings/12/retry").contentType("application/json").content(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(posting);
    }
    @Test void reconciliationRequiresSpecificAttempt() throws Exception {
        mvc.perform(post("/api/backoffice/postings/12/reconcile").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(posting);
    }
    @Test void reconciliationDelegatesWithoutClientIdentity() throws Exception {
        when(posting.reconcileForUser(12,5,7,"trusted-token")).thenReturn(new PostingService.PostingResult(5,"PENDING","Unconfirmed"));
        mvc.perform(post("/api/backoffice/postings/12/reconcile").requestAttr("MC_SESSION_ID",7L).requestAttr("MC_SESSION_TOKEN","trusted-token")
                .contentType("application/json").content("{\"expectedAttemptId\":5}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        verify(posting).reconcileForUser(12,5,7,"trusted-token");
    }
}
