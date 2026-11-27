
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SubmissionTransactionService {

    private final TrustedContextTransactionService trustedContextService;
    private final SubmissionCreationService submissionCreationService;

    public SubmissionTransactionService(
            TrustedContextTransactionService trustedContextService,
            SubmissionCreationService submissionCreationService) {
        this.trustedContextService = trustedContextService;
        this.submissionCreationService = submissionCreationService;
    }

    /*
     * Internal wrapper retained for compatibility.
     * Do not expose through a controller.
     */
    @Transactional(rollbackFor = Exception.class)
    public SubmitResponse createPendingSubmission(
            long sessionId,
            String sessionToken,
            SubmitRequest request) {

        boolean contextEstablished = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            contextEstablished = true;

            return submissionCreationService.createPendingSubmission(request);
        } finally {
            if (contextEstablished) {
                trustedContextService.clear();
            }
        }
    }
}
