
package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.dto.request.ApproveRequest;
import com.lcode.makerchecker.dto.request.ConfirmApprovalRequest;
import com.lcode.makerchecker.dto.request.ConfirmStageOneRequest;
import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.request.RejectRequest;
import com.lcode.makerchecker.dto.request.ReturnRequest;
import com.lcode.makerchecker.dto.request.StartResubmitRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import com.lcode.makerchecker.service.ConfirmationService;
import com.lcode.makerchecker.service.ConfirmationRetryService;
import com.lcode.makerchecker.service.ApprovalConfirmationOtpService;
import com.lcode.makerchecker.service.ApprovalConfirmationService;
import com.lcode.makerchecker.service.ApprovalConfirmationStageOneTransactionService;
import com.lcode.makerchecker.service.ConfirmationOtpService;
import com.lcode.makerchecker.service.ConfirmationStageOneTransactionService;
import com.lcode.makerchecker.service.RejectConfirmationOtpService;
import com.lcode.makerchecker.service.RejectConfirmationService;
import com.lcode.makerchecker.service.RejectConfirmationStageOneTransactionService;
import com.lcode.makerchecker.service.ResubmitConfirmationOtpService;
import com.lcode.makerchecker.service.ResubmitConfirmationService;
import com.lcode.makerchecker.service.ResubmitConfirmationStageOneService;
import com.lcode.makerchecker.service.ReturnConfirmationOtpService;
import com.lcode.makerchecker.service.ReturnConfirmationService;
import com.lcode.makerchecker.service.ReturnConfirmationStageOneTransactionService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;

@RestController
@RequestMapping("/api/confirmations")
public class ConfirmationController {

    private final ConfirmationStageOneTransactionService stageOneService;
    private final ConfirmationOtpService confirmationOtpService;
    private final ConfirmationService confirmationService;
    private final com.lcode.makerchecker.service.PinConfirmationFacade pinFacade;
    private final ApprovalConfirmationService approvalConfirmationService;
    private final ApprovalConfirmationOtpService approvalConfirmationOtpService;
    private final ApprovalConfirmationStageOneTransactionService approvalConfirmationStageOneService;
    private final ReturnConfirmationService returnConfirmationService;
    private final ReturnConfirmationOtpService returnConfirmationOtpService;
    private final ReturnConfirmationStageOneTransactionService returnConfirmationStageOneService;
    private final RejectConfirmationService rejectConfirmationService;
    private final RejectConfirmationOtpService rejectConfirmationOtpService;
    private final RejectConfirmationStageOneTransactionService rejectConfirmationStageOneService;
    private final ResubmitConfirmationService resubmitConfirmationService;
    private final ResubmitConfirmationStageOneService resubmitConfirmationStageOneService;
    private final ResubmitConfirmationOtpService resubmitConfirmationOtpService;
    private final ConfirmationRetryService confirmationRetries;
    public ConfirmationController(
            ApprovalConfirmationService approvalConfirmationService,
            ConfirmationStageOneTransactionService stageOneService,
            ConfirmationOtpService confirmationOtpService,
            ConfirmationService confirmationService,
            com.lcode.makerchecker.service.PinConfirmationFacade pinFacade,
            ApprovalConfirmationOtpService approvalConfirmationOtpService,
            ApprovalConfirmationStageOneTransactionService approvalConfirmationStageOneService,
            ReturnConfirmationService returnConfirmationService,
            ReturnConfirmationOtpService returnConfirmationOtpService,
            ReturnConfirmationStageOneTransactionService returnConfirmationStageOneService,
            RejectConfirmationService rejectConfirmationService,
            RejectConfirmationOtpService rejectConfirmationOtpService,
            RejectConfirmationStageOneTransactionService rejectConfirmationStageOneService,
            ResubmitConfirmationService resubmitConfirmationService,
            ResubmitConfirmationStageOneService resubmitConfirmationStageOneService,
            ResubmitConfirmationOtpService resubmitConfirmationOtpService,
            ConfirmationRetryService confirmationRetries) {
 
        this.stageOneService = stageOneService;
        this.confirmationOtpService = confirmationOtpService;
        this.confirmationService = confirmationService;
        this.pinFacade = pinFacade;
        this.approvalConfirmationService = approvalConfirmationService;
        this.approvalConfirmationOtpService = approvalConfirmationOtpService;
        this.approvalConfirmationStageOneService = approvalConfirmationStageOneService;
        this.returnConfirmationService = returnConfirmationService;
        this.returnConfirmationOtpService = returnConfirmationOtpService;
        this.returnConfirmationStageOneService = returnConfirmationStageOneService;
        this.rejectConfirmationService = rejectConfirmationService;
        this.rejectConfirmationOtpService = rejectConfirmationOtpService;
        this.rejectConfirmationStageOneService = rejectConfirmationStageOneService;
        this.resubmitConfirmationService = resubmitConfirmationService;
        this.resubmitConfirmationStageOneService = resubmitConfirmationStageOneService;
        this.resubmitConfirmationOtpService = resubmitConfirmationOtpService;
        this.confirmationRetries = confirmationRetries;
        
    } 
    @PostMapping("/approvals")
        public ResponseEntity<Map<String, Object>> startApproval(
                @Valid @RequestBody ApproveRequest request,
                HttpServletRequest httpRequest) {

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        return startConfirmation(session, ConfirmationRetryService.Request.approval(request),
                () -> approvalConfirmationService.startApproval(session.sessionId(), session.sessionToken(), request));
        }
    @PostMapping
    public ResponseEntity<Map<String, Object>> start(
            @Valid @RequestBody SubmitRequest request,
            HttpServletRequest httpRequest) {
        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
            return sessionRequired();
        }
        return startConfirmation(session, ConfirmationRetryService.Request.submission(request),
                () -> confirmationService.startSubmission(session.sessionId(), session.sessionToken(), request));
    }

    @PostMapping("/{confirmId}/otp")
    public ResponseEntity<Map<String, Object>> issueOtpIfRequired(
            @PathVariable long confirmId,
            HttpServletRequest request) {

        if (confirmId <= 0) {
            return ResponseEntity.badRequest().body(
                    Map.of(
                            "successful", false,
                            "code", "INVALID_CONFIRMATION_ID",
                            "message", "Confirmation ID must be positive"
                    )
            );
        }

        SessionDetails session = sessionDetails(request);
        if (session == null) {
            return sessionRequired();
        }

        Map<String, Object> result =
                confirmationOtpService.issueIfRequired(
                        confirmId, session.sessionId(), session.sessionToken()
                );

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        return ResponseEntity
                .status(successful ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
    }

    @PostMapping("/{confirmId}/stage-one")
    public ResponseEntity<Map<String, Object>> verifyStageOne(
            @PathVariable long confirmId,
            @Valid @RequestBody ConfirmStageOneRequest request,
            HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
            return ResponseEntity.badRequest().body(
                    Map.of(
                            "successful", false,
                            "code", "INVALID_CONFIRMATION_ID",
                            "message", "Confirmation ID must be positive"
                    )
            );
        }

        if (request.getConfirmId() == null
                || request.getConfirmId() != confirmId) {
            return ResponseEntity.badRequest().body(
                    Map.of(
                            "successful", false,
                            "code", "CONFIRMATION_ID_MISMATCH",
                            "message", "Confirmation ID does not match the request"
                    )
            );
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
            return sessionRequired();
        }

        Map<String, Object> result =
                stageOneService.verifyAndAdvance(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.getOtp()
                );

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        return ResponseEntity
                .status(successful ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
    }

    @PostMapping("/{confirmId}/stage-two")
    public ResponseEntity<?> executeStageTwo(
            @PathVariable long confirmId,
            @Valid @RequestBody ConfirmSubmissionRequest request,
            HttpServletRequest httpRequest) {
        if (confirmId <= 0 || request.getConfirmId() == null
                || request.getConfirmId() != confirmId) {
            return ResponseEntity.badRequest().body(Map.of(
                    "successful", false,
                    "code", "CONFIRMATION_ID_MISMATCH",
                    "message", "Confirmation ID does not match the request"));
        }
        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
            return sessionRequired();
        }

        SubmitResponse response = pinFacade.submit(
                session.sessionId(), session.sessionToken(), request);
        return ResponseEntity.ok(response);
    }

    private SessionDetails sessionDetails(HttpServletRequest request) {
        Object sessionIdValue = request.getAttribute("MC_SESSION_ID");
        Object sessionTokenValue = request.getAttribute("MC_SESSION_TOKEN");
        if (sessionIdValue instanceof Long sessionId
                && sessionTokenValue instanceof String sessionToken
                && !sessionToken.isBlank()) {
            return new SessionDetails(sessionId, sessionToken);
        }
        return null;
    }

    private ResponseEntity<Map<String,Object>> startConfirmation(SessionDetails session,
            ConfirmationRetryService.Request request, Supplier<Map<String,Object>> initialize) {
        var existing = confirmationRetries.findExisting(session.sessionId(), session.sessionToken(), request);
        if (!existing.isEmpty()) return ResponseEntity.ok(existing);
        try {
            var result = initialize.get();
            if ("COMPLETED".equals(result.get("status"))) {
                existing = confirmationRetries.findExisting(session.sessionId(), session.sessionToken(), request);
                if (!existing.isEmpty()) return ResponseEntity.ok(existing);
            }
            return ResponseEntity.status(HttpStatus.CREATED).body(result);
        } catch (DuplicateKeyException | EmptyResultDataAccessException conflict) {
            // Another call may have created or completed this confirmation after the first lookup.
            existing = confirmationRetries.findExisting(session.sessionId(), session.sessionToken(), request);
            if (existing.isEmpty()) throw conflict;
            return ResponseEntity.ok(existing);
        }
    }

    private ResponseEntity<Map<String, Object>> sessionRequired() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "successful", false,
                "code", "SESSION_REQUIRED",
                "message", "Authenticated session is required"));
    }

    private record SessionDetails(long sessionId, String sessionToken) {
    }
    @PostMapping("/{confirmId}/approval-otp")
        public ResponseEntity<Map<String, Object>> issueApprovalOtp(
                @PathVariable long confirmId,
                HttpServletRequest request) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(
                        Map.of(
                                "successful", false,
                                "code", "INVALID_CONFIRMATION_ID",
                                "message", "Confirmation ID must be positive"
                        )
                );
        }

        SessionDetails session = sessionDetails(request);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                approvalConfirmationOtpService.issueIfRequired(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken()
                );

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        return ResponseEntity
                .status(successful ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
        }
        
        @PostMapping("/{confirmId}/approval-stage-one")
        public ResponseEntity<Map<String, Object>> verifyApprovalStageOne(
                @PathVariable long confirmId,
                @RequestBody ConfirmStageOneRequest request,
                HttpServletRequest httpRequest) {
        if (confirmId <= 0) {
        return ResponseEntity.badRequest().body(Map.of(
                "successful", false,
                "code", "INVALID_CONFIRMATION_ID",
                "message", "Confirmation ID must be positive"
        ));
        }
        if (request.getConfirmId() != null
                && request.getConfirmId() != confirmId) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "CONFIRM_ID_MISMATCH",
                        "message", "Confirmation ID does not match the URL"
                ));
        }

        Object sessionIdValue = httpRequest.getAttribute("MC_SESSION_ID");
        Object sessionTokenValue = httpRequest.getAttribute("MC_SESSION_TOKEN");

        if (!(sessionIdValue instanceof Number sessionId)
                || !(sessionTokenValue instanceof String sessionToken)
                || sessionToken.isBlank()) {
                return ResponseEntity.status(401).body(Map.of(
                        "successful", false,
                        "code", "INVALID_SESSION",
                        "message", "A valid authenticated session is required"
                ));
        }

        Map<String, Object> result =
                approvalConfirmationStageOneService.verifyAndAdvance(
                        confirmId,
                        sessionId.longValue(),
                        sessionToken,
                        request.getOtp()
                );

        boolean successful = Boolean.TRUE.equals(result.get("successful"));

        return ResponseEntity.status(successful ? 200 : 400).body(result);
        }

        @PostMapping("/{confirmId}/approval-stage-two")
        public ResponseEntity<Map<String, Object>> executeApprovalStageTwo(
                @PathVariable long confirmId,
                @Valid @RequestBody ConfirmApprovalRequest request,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"
                ));
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                pinFacade.approve(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.tpin()
                );

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        String code = String.valueOf(result.get("code"));

        HttpStatus status;
        if (successful) {
                status = HttpStatus.OK;
        } else if ("LOCKED_OUT".equals(code)) {
                status = HttpStatus.LOCKED;
        } else if ("UNAVAILABLE".equals(code)) {
                status = HttpStatus.SERVICE_UNAVAILABLE;
        } else if ("UNKNOWN_USER".equals(code)) {
                status = HttpStatus.UNAUTHORIZED;
        } else {
                status = HttpStatus.BAD_REQUEST;
        }

        return ResponseEntity.status(status).body(result);
        }
        @PostMapping("/returns")
        public ResponseEntity<Map<String, Object>> startReturn(
                @Valid @RequestBody ReturnRequest request,
                HttpServletRequest httpRequest) {

        SessionDetails session = sessionDetails(httpRequest);

        if (session == null) {
                return sessionRequired();
        }

        return startConfirmation(session, ConfirmationRetryService.Request.returned(request),
                () -> returnConfirmationService.startReturn(session.sessionId(), session.sessionToken(), request));
        }

        @PostMapping("/returns/{confirmId}/otp")
        public ResponseEntity<Map<String, Object>> issueReturnOtp(
                @PathVariable long confirmId,
                HttpServletRequest request) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"));
        }

        SessionDetails session = sessionDetails(request);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                returnConfirmationOtpService.issueIfRequired(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken());

        return ResponseEntity
                .status(Boolean.TRUE.equals(result.get("successful"))
                        ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
        }

        @PostMapping("/returns/{confirmId}/stage-one")
        public ResponseEntity<Map<String, Object>> verifyReturnStageOne(
                @PathVariable long confirmId,
                @Valid @RequestBody ConfirmStageOneRequest request,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0
                || request.getConfirmId() == null
                || request.getConfirmId() != confirmId) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "CONFIRMATION_ID_MISMATCH",
                        "message", "Confirmation ID does not match the request"));
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                returnConfirmationStageOneService.verifyAndAdvance(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.getOtp());

        return ResponseEntity
                .status(Boolean.TRUE.equals(result.get("successful"))
                        ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
        }
        // Start Reject confirmation (Stage 0)
        @PostMapping("/rejections")
        public ResponseEntity<Map<String, Object>> startRejection(
                @Valid @RequestBody RejectRequest request,
                HttpServletRequest httpRequest) {

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        return startConfirmation(session, ConfirmationRetryService.Request.rejection(request),
                () -> rejectConfirmationService.startReject(session.sessionId(), session.sessionToken(), request));
        }


        // Issue Reject OTP if required
        @PostMapping("/rejections/{confirmId}/otp")
        public ResponseEntity<Map<String, Object>> issueRejectOtp(
                @PathVariable long confirmId,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"));
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                rejectConfirmationOtpService.issueIfRequired(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken());

        return ResponseEntity
                .status(Boolean.TRUE.equals(result.get("successful"))
                        ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
        }


        // Verify Reject Stage 1 (OTP)
        @PostMapping("/rejections/{confirmId}/stage-one")
        public ResponseEntity<Map<String, Object>> verifyRejectStageOne(
                @PathVariable long confirmId,
                @Valid @RequestBody ConfirmStageOneRequest request,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0
                || request.getConfirmId() == null
                || request.getConfirmId() != confirmId) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "CONFIRMATION_ID_MISMATCH",
                        "message", "Confirmation ID does not match the request"));
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                rejectConfirmationStageOneService.verifyAndAdvance(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.getOtp());

        return ResponseEntity
                .status(Boolean.TRUE.equals(result.get("successful"))
                        ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
        }


        // Execute Reject Stage 2 (TPIN verification and rejection)
        @PostMapping("/rejections/{confirmId}/stage-two")
        public ResponseEntity<Map<String, Object>> executeRejectStageTwo(
                @PathVariable long confirmId,
                @Valid @RequestBody ConfirmApprovalRequest request,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"));
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                pinFacade.reject(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.tpin());

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        String code = String.valueOf(result.get("code"));

        HttpStatus status;
        if (successful) {
                status = HttpStatus.OK;
        } else if ("LOCKED_OUT".equals(code)) {
                status = HttpStatus.LOCKED;
        } else if ("UNAVAILABLE".equals(code)) {
                status = HttpStatus.SERVICE_UNAVAILABLE;
        } else if ("UNKNOWN_USER".equals(code)) {
                status = HttpStatus.UNAUTHORIZED;
        } else {
                status = HttpStatus.BAD_REQUEST;
        }

        return ResponseEntity.status(status).body(result);
        }

        @PostMapping("/resubmissions")
        public ResponseEntity<Map<String, Object>> startResubmission(
                @Valid @RequestBody StartResubmitRequest request,
                HttpServletRequest httpRequest) {

        SessionDetails session = sessionDetails(httpRequest);

        if (session == null) {
                return sessionRequired();
        }

        return startConfirmation(session, ConfirmationRetryService.Request.resubmission(request),
                () -> resubmitConfirmationService.startResubmit(session.sessionId(), session.sessionToken(), request));
        }

        @PostMapping("/resubmissions/{confirmId}/stage-one")
        public ResponseEntity<Map<String, Object>> verifyResubmitStageOne(
                @PathVariable long confirmId,
                @Valid @RequestBody ConfirmStageOneRequest request,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"));
        }

        if (request.getConfirmId() == null
                || request.getConfirmId() != confirmId) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "CONFIRMATION_ID_MISMATCH",
                        "message", "Confirmation ID does not match the request"));
        }

        SessionDetails session = sessionDetails(httpRequest);

        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                resubmitConfirmationStageOneService.verifyAndAdvance(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.getOtp());

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        return ResponseEntity
                .status(successful ? HttpStatus.OK : HttpStatus.BAD_REQUEST)
                .body(result);
        }

        @PostMapping("/resubmissions/{confirmId}/otp")
        public ResponseEntity<Map<String, Object>> issueResubmitOtp(
                @PathVariable long confirmId,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"));
        }

        SessionDetails session = sessionDetails(httpRequest);
        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                resubmitConfirmationOtpService.issueIfRequired(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken());

        return ResponseEntity
                .status(Boolean.TRUE.equals(result.get("successful"))
                        ? HttpStatus.OK
                        : HttpStatus.BAD_REQUEST)
                .body(result);
        }

        @PostMapping("/resubmissions/{confirmId}/stage-two")
        public ResponseEntity<Map<String, Object>> executeResubmitStageTwo(
                @PathVariable long confirmId,
                @Valid @RequestBody ConfirmApprovalRequest request,
                HttpServletRequest httpRequest) {

        if (confirmId <= 0) {
                return ResponseEntity.badRequest().body(Map.of(
                        "successful", false,
                        "code", "INVALID_CONFIRMATION_ID",
                        "message", "Confirmation ID must be positive"));
        }

        SessionDetails session = sessionDetails(httpRequest);

        if (session == null) {
                return sessionRequired();
        }

        Map<String, Object> result =
                pinFacade.resubmit(
                        confirmId,
                        session.sessionId(),
                        session.sessionToken(),
                        request.tpin());

        boolean successful =
                Boolean.TRUE.equals(result.get("successful"));

        String code = String.valueOf(result.get("code"));

        HttpStatus status;

        if (successful) {
                status = HttpStatus.OK;
        } else if ("LOCKED_OUT".equals(code)) {
                status = HttpStatus.LOCKED;
        } else if ("UNAVAILABLE".equals(code)) {
                status = HttpStatus.SERVICE_UNAVAILABLE;
        } else if ("UNKNOWN_USER".equals(code)) {
                status = HttpStatus.UNAUTHORIZED;
        } else {
                status = HttpStatus.BAD_REQUEST;
        }

        return ResponseEntity.status(status).body(result);
        }



}
