
package com.lcode.makerchecker.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record ConfirmApprovalRequest(

        @NotBlank(message = "TPIN is required")
        @Pattern(
                regexp = com.lcode.makerchecker.service.PinProofTransactionService.PROOF_PATTERN,
                message = "A versioned PIN proof is required"
        )
        String tpin

) {
}
