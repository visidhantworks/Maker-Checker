
package com.lcode.makerchecker.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ConfirmReturnRequest(

        @NotBlank(message = "TPIN is required")
        @Pattern(
                regexp = com.lcode.makerchecker.service.PinProofTransactionService.PROOF_PATTERN,
                message = "A versioned PIN proof is required"
        )
        String tpin,

        @NotBlank(message = "Return remarks are required")
        @Size(min = 10, max = 500)
        String remarks

) {
}
