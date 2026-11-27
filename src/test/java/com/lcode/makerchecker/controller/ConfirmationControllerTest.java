package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.dto.request.ConfirmApprovalRequest;
import com.lcode.makerchecker.dto.request.ConfirmStageOneRequest;
import com.lcode.makerchecker.dto.request.RejectRequest;
import com.lcode.makerchecker.dto.request.StartResubmitRequest;
import com.lcode.makerchecker.service.ApprovalConfirmationOtpService;
import com.lcode.makerchecker.service.ApprovalConfirmationService;
import com.lcode.makerchecker.service.ApprovalConfirmationStageOneTransactionService;
import com.lcode.makerchecker.service.ConfirmationOtpService;
import com.lcode.makerchecker.service.ConfirmationService;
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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfirmationControllerRejectEndpointTest {

    @Mock
    private ConfirmationStageOneTransactionService stageOneService;

    @Mock
    private ConfirmationOtpService confirmationOtpService;

    @Mock
    private ConfirmationService confirmationService;

    @Mock
    private com.lcode.makerchecker.service.PinConfirmationFacade pinFacade;

    @Mock
    private ApprovalConfirmationService approvalConfirmationService;

    @Mock
    private ApprovalConfirmationOtpService approvalConfirmationOtpService;

    @Mock
    private ApprovalConfirmationStageOneTransactionService
            approvalConfirmationStageOneService;

    

    @Mock
    private ReturnConfirmationService returnConfirmationService;

    @Mock
    private ReturnConfirmationOtpService returnConfirmationOtpService;

    @Mock
    private ReturnConfirmationStageOneTransactionService
            returnConfirmationStageOneService;

    @Mock
    private RejectConfirmationService rejectConfirmationService;

    @Mock
    private RejectConfirmationOtpService rejectConfirmationOtpService;

    @Mock
    private RejectConfirmationStageOneTransactionService
            rejectConfirmationStageOneService;

    

    @Mock
    private ResubmitConfirmationService resubmitConfirmationService;
    @Mock
    private ResubmitConfirmationStageOneService resubmitConfirmationStageOneService;

    @Mock 
    private ResubmitConfirmationOtpService resubmitConfirmationOtpService;

    @Mock
    private com.lcode.makerchecker.service.ConfirmationRetryService confirmationRetries;

    

    @Mock
    private HttpServletRequest httpRequest;

    private ConfirmationController controller;

    @BeforeEach
    void setUp() {
        controller = new ConfirmationController(
                approvalConfirmationService,
                stageOneService,
                confirmationOtpService,
                confirmationService,
                pinFacade,
                approvalConfirmationOtpService,
                approvalConfirmationStageOneService,
                returnConfirmationService,
                returnConfirmationOtpService,
                returnConfirmationStageOneService,
                rejectConfirmationService,
                rejectConfirmationOtpService,
                rejectConfirmationStageOneService,
                resubmitConfirmationService,
                resubmitConfirmationStageOneService,
                resubmitConfirmationOtpService,
                confirmationRetries
        );
    }

    private void mockAuthenticatedSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(10L);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN"))
                .thenReturn("session-token");
    }

    // POST /api/confirmations/rejections

    @Test
    void startRejectionShouldReturnCreatedWhenSessionIsValid() {
        mockAuthenticatedSession();
        RejectRequest request = new RejectRequest(
                101L, "reject-key-001",
                "Rejecting this request due to invalid details");

        Map<String, Object> result = Map.of(
                "successful", true,
                "confirmId", 501L,
                "authId", 101L,
                "code", "REJECT_CONFIRMATION_STARTED");

        when(rejectConfirmationService.startReject(
                10L, "session-token", request)).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.startRejection(request, httpRequest);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals(true, response.getBody().get("successful"));
        assertEquals(501L, response.getBody().get("confirmId"));
        verify(rejectConfirmationService).startReject(
                10L, "session-token", request);
    }

        @Test
        void verifyResubmitStageOneShouldReturnOkWhenSuccessful() {
        mockAuthenticatedSession();

        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(701L);
        request.setOtp("123456");

        Map<String, Object> result = Map.of(
                "successful", true,
                "confirmId", 701L,
                "currentStage", 1,
                "code", "STAGE_1_VERIFIED");

        when(resubmitConfirmationStageOneService.verifyAndAdvance(
                701L, 10L, "session-token", "123456"))
                .thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.verifyResubmitStageOne(
                        701L, request, httpRequest);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(
                "STAGE_1_VERIFIED",
                response.getBody().get("code"));

        verify(resubmitConfirmationStageOneService).verifyAndAdvance(
                701L, 10L, "session-token", "123456");
        }

        @Test
        void executeResubmitStageTwoShouldReturnOkWhenSuccessful() {
        mockAuthenticatedSession();

        ConfirmApprovalRequest request = new ConfirmApprovalRequest("4826");

        Map<String, Object> result = Map.of(
                "successful", true,
                "confirmId", 701L,
                "authId", 101L,
                "currentStage", 2,
                "code", "RESUBMIT_COMPLETED"
        );

        when(pinFacade.resubmit(
                701L, 10L, "session-token", "4826"
        )).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.executeResubmitStageTwo(
                        701L, request, httpRequest
                );

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(
                "RESUBMIT_COMPLETED",
                response.getBody().get("code")
        );
        assertEquals(
                2,
                response.getBody().get("currentStage")
        );

        verify(pinFacade).resubmit(
                701L, 10L, "session-token", "4826"
        );
        }

        @Test
        void executeResubmitStageTwoShouldRejectInvalidConfirmationId() {
        ConfirmApprovalRequest request =
                new ConfirmApprovalRequest("4826");

        ResponseEntity<Map<String, Object>> response =
                controller.executeResubmitStageTwo(
                        0L, request, httpRequest
                );

        assertEquals(
                HttpStatus.BAD_REQUEST,
                response.getStatusCode()
        );
        assertEquals(
                "INVALID_CONFIRMATION_ID",
                response.getBody().get("code")
        );

        verifyNoInteractions(pinFacade);
        }

        @Test
        void executeResubmitStageTwoShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID"))
                .thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN"))
                .thenReturn(null);

        ConfirmApprovalRequest request =
                new ConfirmApprovalRequest("4826");

        ResponseEntity<Map<String, Object>> response =
                controller.executeResubmitStageTwo(
                        701L, request, httpRequest
                );

        assertEquals(
                HttpStatus.UNAUTHORIZED,
                response.getStatusCode()
        );
        assertEquals(
                "SESSION_REQUIRED",
                response.getBody().get("code")
        );

        verifyNoInteractions(pinFacade);
        }

        @Test
        void executeResubmitStageTwoShouldReturnLockedWhenLockedOut() {
        mockAuthenticatedSession();

        ConfirmApprovalRequest request =
                new ConfirmApprovalRequest("4826");

        Map<String, Object> result = Map.of(
                "successful", false,
                "confirmId", 701L,
                "code", "LOCKED_OUT"
        );

        when(pinFacade.resubmit(
                701L, 10L, "session-token", "4826"
        )).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.executeResubmitStageTwo(
                        701L, request, httpRequest
                );

        assertEquals(
                HttpStatus.LOCKED,
                response.getStatusCode()
        );
        assertEquals(
                "LOCKED_OUT",
                response.getBody().get("code")
        );
        }

        @Test
        void verifyResubmitStageOneShouldRejectMismatchedConfirmationId() {
        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(999L);
        request.setOtp("123456");

        ResponseEntity<Map<String, Object>> response =
                controller.verifyResubmitStageOne(
                        701L, request, httpRequest);

        assertEquals(
                HttpStatus.BAD_REQUEST,
                response.getStatusCode());

        assertEquals(
                "CONFIRMATION_ID_MISMATCH",
                response.getBody().get("code"));

        verifyNoInteractions(resubmitConfirmationStageOneService);
        }

        @Test
        void verifyResubmitStageOneShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);

        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(701L);
        request.setOtp("123456");

        ResponseEntity<Map<String, Object>> response =
                controller.verifyResubmitStageOne(
                        701L, request, httpRequest);

        assertEquals(
                HttpStatus.UNAUTHORIZED,
                response.getStatusCode());

        assertEquals(
                "SESSION_REQUIRED",
                response.getBody().get("code"));

        verifyNoInteractions(resubmitConfirmationStageOneService);
        }

    @Test
    void startRejectionShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);
        RejectRequest request = new RejectRequest(
                101L, "reject-key-002",
                "Rejecting this request due to invalid details");

        ResponseEntity<Map<String, Object>> response =
                controller.startRejection(request, httpRequest);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("SESSION_REQUIRED", response.getBody().get("code"));
        verifyNoInteractions(rejectConfirmationService);
    }

    // POST /api/confirmations/rejections/{confirmId}/otp

    @Test
    void issueRejectOtpShouldReturnOkWhenSuccessful() {
        mockAuthenticatedSession();
        Map<String, Object> result = Map.of(
                "successful", true, "confirmId", 501L, "code", "OTP_ISSUED");

        when(rejectConfirmationOtpService.issueIfRequired(
                501L, 10L, "session-token")).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.issueRejectOtp(501L, httpRequest);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("OTP_ISSUED", response.getBody().get("code"));
        verify(rejectConfirmationOtpService).issueIfRequired(
                501L, 10L, "session-token");
    }

    @Test
    void issueRejectOtpShouldRejectInvalidConfirmationId() {
        ResponseEntity<Map<String, Object>> response =
                controller.issueRejectOtp(0L, httpRequest);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("INVALID_CONFIRMATION_ID", response.getBody().get("code"));
        verifyNoInteractions(rejectConfirmationOtpService);
    }

    @Test
    void issueRejectOtpShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);

        ResponseEntity<Map<String, Object>> response =
                controller.issueRejectOtp(501L, httpRequest);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("SESSION_REQUIRED", response.getBody().get("code"));
        verifyNoInteractions(rejectConfirmationOtpService);
    }

    // POST /api/confirmations/rejections/{confirmId}/stage-one

    @Test
    void verifyRejectStageOneShouldReturnOkWhenSuccessful() {
        mockAuthenticatedSession();
        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(501L);
        request.setOtp("123456");

        Map<String, Object> result = Map.of(
                "successful", true,
                "confirmId", 501L,
                "code", "STAGE_ONE_VERIFIED");

        when(rejectConfirmationStageOneService.verifyAndAdvance(
                501L, 10L, "session-token", "123456")).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.verifyRejectStageOne(501L, request, httpRequest);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("STAGE_ONE_VERIFIED", response.getBody().get("code"));
        verify(rejectConfirmationStageOneService).verifyAndAdvance(
                501L, 10L, "session-token", "123456");
    }

    @Test
    void verifyRejectStageOneShouldRejectMismatchedConfirmationId() {
        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(999L);
        request.setOtp("123456");

        ResponseEntity<Map<String, Object>> response =
                controller.verifyRejectStageOne(501L, request, httpRequest);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("CONFIRMATION_ID_MISMATCH", response.getBody().get("code"));
        verifyNoInteractions(rejectConfirmationStageOneService);
    }

    @Test
    void verifyRejectStageOneShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);
        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(501L);
        request.setOtp("123456");

        ResponseEntity<Map<String, Object>> response =
                controller.verifyRejectStageOne(501L, request, httpRequest);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("SESSION_REQUIRED", response.getBody().get("code"));
        verifyNoInteractions(rejectConfirmationStageOneService);
    }

    @Test
    void verifyRejectStageOneShouldReturnBadRequestWhenOtpFails() {
        mockAuthenticatedSession();
        ConfirmStageOneRequest request = new ConfirmStageOneRequest();
        request.setConfirmId(501L);
        request.setOtp("000000");

        Map<String, Object> result = Map.of(
                "successful", false, "confirmId", 501L, "code", "INVALID_OTP");

        when(rejectConfirmationStageOneService.verifyAndAdvance(
                501L, 10L, "session-token", "000000")).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.verifyRejectStageOne(501L, request, httpRequest);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("INVALID_OTP", response.getBody().get("code"));
    }

    // POST /api/confirmations/rejections/{confirmId}/stage-two

    @Test
    void executeRejectStageTwoShouldReturnOkWhenSuccessful() {
        mockAuthenticatedSession();
        ConfirmApprovalRequest request = new ConfirmApprovalRequest("1234");
        Map<String, Object> result = Map.of(
                "successful", true,
                "confirmId", 501L,
                "currentStage", 2,
                "code", "REJECT_COMPLETED");

        when(pinFacade.reject(
                501L, 10L, "session-token", "1234")).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.executeRejectStageTwo(501L, request, httpRequest);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("REJECT_COMPLETED", response.getBody().get("code"));
        verify(pinFacade).reject(
                501L, 10L, "session-token", "1234");
    }

    @Test
    void executeRejectStageTwoShouldRejectInvalidConfirmationId() {
        ConfirmApprovalRequest request = new ConfirmApprovalRequest("1234");

        ResponseEntity<Map<String, Object>> response =
                controller.executeRejectStageTwo(0L, request, httpRequest);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("INVALID_CONFIRMATION_ID", response.getBody().get("code"));
        verifyNoInteractions(pinFacade);
    }

    @Test
    void executeRejectStageTwoShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);
        ConfirmApprovalRequest request = new ConfirmApprovalRequest("1234");

        ResponseEntity<Map<String, Object>> response =
                controller.executeRejectStageTwo(501L, request, httpRequest);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("SESSION_REQUIRED", response.getBody().get("code"));
        verifyNoInteractions(pinFacade);
    }

    @Test
    void executeRejectStageTwoShouldReturnLockedWhenLockedOut() {
        mockAuthenticatedSession();
        ConfirmApprovalRequest request = new ConfirmApprovalRequest("1234");
        Map<String, Object> result = Map.of(
                "successful", false, "confirmId", 501L, "code", "LOCKED_OUT");

        when(pinFacade.reject(
                501L, 10L, "session-token", "1234")).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.executeRejectStageTwo(501L, request, httpRequest);

        assertEquals(HttpStatus.LOCKED, response.getStatusCode());
        assertEquals("LOCKED_OUT", response.getBody().get("code"));
    }

    // POST /api/confirmations/resubmissions

    @Test
    void startResubmissionShouldReturnCreatedWhenSessionIsValid() {
        mockAuthenticatedSession();
        StartResubmitRequest request = new StartResubmitRequest(
                101L, new BigDecimal("12500.00"), null, "resubmit-key-001", "Reviewed the request");

        Map<String, Object> result = Map.of(
                "successful", true,
                "confirmId", 701L,
                "authId", 101L,
                "currentStage", 0,
                "status", "IN_PROGRESS",
                "message", "Resubmit confirmation initialized");

        when(resubmitConfirmationService.startResubmit(
                10L, "session-token", request)).thenReturn(result);

        ResponseEntity<Map<String, Object>> response =
                controller.startResubmission(request, httpRequest);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals(701L, response.getBody().get("confirmId"));
        assertEquals(0, response.getBody().get("currentStage"));
        verify(resubmitConfirmationService).startResubmit(
                10L, "session-token", request);
    }

    @Test
    void startResubmissionShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);
        StartResubmitRequest request = new StartResubmitRequest(
                101L, new BigDecimal("12500.00"), null, "resubmit-key-002", "Reviewed the request");

        ResponseEntity<Map<String, Object>> response =
                controller.startResubmission(request, httpRequest);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("SESSION_REQUIRED", response.getBody().get("code"));
        verifyNoInteractions(resubmitConfirmationService);
    }
    @Test
        void issueResubmitOtpShouldReturnOkWhenOtpIsIssued() {
        mockAuthenticatedSession();

        when(resubmitConfirmationOtpService.issueIfRequired(
                701L, 10L, "session-token"))
                .thenReturn(Map.of(
                        "successful", true,
                        "confirmId", 701L,
                        "code", "OTP_ISSUED",
                        "message", "Resubmit OTP challenge created"));

        ResponseEntity<Map<String, Object>> response =
                controller.issueResubmitOtp(701L, httpRequest);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("OTP_ISSUED", response.getBody().get("code"));

        verify(resubmitConfirmationOtpService).issueIfRequired(
                701L, 10L, "session-token");
        }

        @Test
        void issueResubmitOtpShouldReturnOkWhenOtpIsNotRequired() {
        mockAuthenticatedSession();

        when(resubmitConfirmationOtpService.issueIfRequired(
                701L, 10L, "session-token"))
                .thenReturn(Map.of(
                        "successful", true,
                        "confirmId", 701L,
                        "code", "OTP_NOT_REQUIRED",
                        "message", "OTP is not required for this Resubmit"));

        ResponseEntity<Map<String, Object>> response =
                controller.issueResubmitOtp(701L, httpRequest);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("OTP_NOT_REQUIRED", response.getBody().get("code"));
        }

        @Test
        void issueResubmitOtpShouldRejectInvalidConfirmationId() {
        ResponseEntity<Map<String, Object>> response =
                controller.issueResubmitOtp(0L, httpRequest);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(
                "INVALID_CONFIRMATION_ID",
                response.getBody().get("code"));

        verifyNoInteractions(resubmitConfirmationOtpService);
        }

        @Test
        void issueResubmitOtpShouldRejectMissingSession() {
        when(httpRequest.getAttribute("MC_SESSION_ID")).thenReturn(null);
        when(httpRequest.getAttribute("MC_SESSION_TOKEN")).thenReturn(null);

        ResponseEntity<Map<String, Object>> response =
                controller.issueResubmitOtp(701L, httpRequest);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());

        verifyNoInteractions(resubmitConfirmationOtpService);
        }
    @Test
    void completedRetryReturnsReferenceWithoutCallingTheWorkflowService() {
        mockAuthenticatedSession();
        var request = new RejectRequest(101L, "completed-key", "Rejecting this demo request");
        var reference = Map.<String,Object>of("confirmId", 501L, "status", "COMPLETED", "resultAuthId", "101", "replayed", true);
        when(confirmationRetries.findExisting(eq(10L), eq("session-token"), any())).thenReturn(reference);
        var response = controller.startRejection(request, httpRequest);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(reference, response.getBody());
        verifyNoInteractions(rejectConfirmationService, pinFacade);
    }

    @Test
    void concurrentDuplicateInitializationReturnsTheValidatedExistingReference() {
        mockAuthenticatedSession();
        var request = new RejectRequest(101L, "concurrent-key", "Rejecting this demo request");
        var reference = Map.<String,Object>of("confirmId", 501L, "status", "IN_PROGRESS", "reused", true);
        when(confirmationRetries.findExisting(eq(10L), eq("session-token"), any()))
                .thenReturn(Map.of()).thenReturn(reference);
        when(rejectConfirmationService.startReject(10L, "session-token", request))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("Concurrent initialization"));
        var response = controller.startRejection(request, httpRequest);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(reference, response.getBody());
    }

    @Test
    void duplicateWithoutAValidatedReferenceIsNotReportedAsSuccess() {
        mockAuthenticatedSession();
        var request = new RejectRequest(101L, "missing-key", "Rejecting this demo request");
        when(rejectConfirmationService.startReject(10L, "session-token", request))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("Unverified duplicate"));
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> controller.startRejection(request, httpRequest));
    }

    @Test
    void mismatchedTokenIsRefusedBeforeInitializingAnything() {
        mockAuthenticatedSession();
        var request = new RejectRequest(101L, "mismatch-key", "Rejecting this demo request");
        when(confirmationRetries.findExisting(eq(10L), eq("session-token"), any()))
                .thenThrow(new IllegalArgumentException("Different request"));
        assertThrows(IllegalArgumentException.class, () -> controller.startRejection(request, httpRequest));
        verifyNoInteractions(rejectConfirmationService, pinFacade);
    }
}
