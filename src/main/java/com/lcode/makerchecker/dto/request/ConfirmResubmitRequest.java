
package com.lcode.makerchecker.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public class ConfirmResubmitRequest {

    @NotBlank(message = "TPIN is required")
    @Pattern(
                regexp = com.lcode.makerchecker.service.PinProofTransactionService.PROOF_PATTERN,
                message = "A versioned PIN proof is required"
    )
    private String tpin;

    public ConfirmResubmitRequest() {
    }

    public ConfirmResubmitRequest(String tpin) {
        this.tpin = tpin;
    }

    public String getTpin() {
        return tpin;
    }

    public void setTpin(String tpin) {
        this.tpin = tpin;
    }
}
