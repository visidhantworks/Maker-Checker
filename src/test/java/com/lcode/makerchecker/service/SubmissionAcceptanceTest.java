
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ApproveRequest;
import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.request.RejectRequest;
import com.lcode.makerchecker.dto.request.StartResubmitRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.request.ReturnRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import com.lcode.makerchecker.repository.SessionRepository;
import com.lcode.makerchecker.validation.DecisionRemarks;
import com.lcode.makerchecker.cbs.CbsClient;
import com.lcode.makerchecker.cbs.CbsOutcomeUnknownException;
import com.lcode.makerchecker.cbs.CbsPostingRequest;
import com.lcode.makerchecker.cbs.CbsPostingResponse;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@org.springframework.context.annotation.Import(PinProofTestSupport.Configuration.class)
@SpringBootTest
class SubmissionAcceptanceTest {
    @Autowired private PinProofTestSupport pinProofs;
    @Autowired private PinConfirmationFacade pinFacade;


    private static final String VALID_TPIN = "4826";
    private static final BigDecimal TEST_AMOUNT =
            new BigDecimal("100.00");

    @Autowired
    private ConfirmationService confirmationService;

    @Autowired
    private ConfirmationStageOneTransactionService stageOneService;

    @Autowired
    private ConfirmationStageTwoTransactionService stageTwoService;

    @MockitoSpyBean
    private SubmissionCreationService submissionCreationService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private SessionTokenService sessionTokenService;

    @Autowired
    private PasswordHashService passwordHashService;


    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApprovalConfirmationService approvalConfirmationService;

    @Autowired
    private ApprovalConfirmationStageOneTransactionService approvalStageOneService;

    @Autowired
    private ApprovalConfirmationStageTwoTransactionService approvalStageTwoService;

    @Autowired
    private ReturnConfirmationService returnConfirmationService;

    @Autowired
    private ReturnConfirmationStageOneTransactionService returnStageOneService;

    @Autowired
    private ReturnConfirmationStageTwoTransactionService returnStageTwoService;

    @Autowired
    private WithdrawalService withdrawalService;

    @Autowired
    private ReturnedRequestExpiryService returnedRequestExpiryService;

    @Autowired
    private ChatService chatService;

    @Autowired
    private ResubmitConfirmationService resubmitConfirmationService;

    @Autowired
    private ResubmitConfirmationStageOneService resubmitStageOneService;

    @Autowired
    private ResubmitConfirmationStageTwoTransactionService resubmitStageTwoService;

    @Autowired
    private RejectConfirmationService rejectConfirmationService;

    @Autowired
    private RejectConfirmationStageOneTransactionService rejectStageOneService;

    @Autowired
    private RejectConfirmationStageTwoTransactionService rejectStageTwoService;

    @Autowired
    private TpinVerificationTransactionService tpinTransactionService;

    @Autowired
    private com.lcode.makerchecker.repository.TpinVerificationRepository tpinRepository;

    @Autowired
    private OtpChallengeService otpChallengeService;

    @Autowired
    private PostingService postingService;

    @MockitoBean
    private CbsClient cbsClient;

    private String makerId;
    private String sessionToken;
    private long sessionId;
    private long entityId;
    private long accountId;
    private long serviceId;
    private long ruleId;
    private long slabId;

    private String originalUserStatus;
    private Integer originalFailedAttempts;
    private String originalTpinHash;

    @BeforeEach
    void prepareMakerSession() {

        jdbcTemplate.update("DELETE FROM PIN_CONFIRM_FAILURE");

        Map<String, Object> config = jdbcTemplate.queryForMap("""
            SELECT maker.USER_ID AS MAKER_ID,
                   acct.ENTITY_ID,
                   acct.ACCOUNT_ID,
                   svc.SERVICE_ID,
                   r.RULE_ID,
                   slab.SLAB_ID
            FROM CORPORATE_ACCOUNT acct
            JOIN CORPORATE_ENTITY ent
              ON ent.ENTITY_ID = acct.ENTITY_ID
             AND ent.ACTIVE_FLAG = 'Y'
            JOIN SERVICES svc
              ON svc.ACTIVE_FLAG = 'Y'
             AND svc.AUTH_REQUIRED = 'Y'
            JOIN APPROVAL_RULE r
              ON r.SERVICE_ID = svc.SERVICE_ID
             AND r.ACTIVE_FLAG = 'Y'
            JOIN APPROVAL_RULE_SLAB slab
              ON slab.RULE_ID = r.RULE_ID
             AND slab.ACCOUNT_ID = acct.ACCOUNT_ID
             AND slab.ACTIVE_FLAG = 'Y'
            JOIN APP_USER maker
              ON maker.USER_STATUS = 'A'
            JOIN USER_ENTITY makerEntity
              ON makerEntity.USER_ID = maker.USER_ID
             AND makerEntity.ENTITY_ID = acct.ENTITY_ID
             AND makerEntity.ACTIVE_FLAG = 'Y'
            JOIN USER_ACCOUNT_ROLE makerRole
              ON makerRole.USER_ID = maker.USER_ID
             AND makerRole.ACCOUNT_ID = acct.ACCOUNT_ID
             AND makerRole.ACTIVE_FLAG = 'Y'
            JOIN WORKFLOW_ROLE makerWorkflowRole
              ON makerWorkflowRole.ROLE_ID = makerRole.ROLE_ID
             AND makerWorkflowRole.ROLE_CODE IN ('M', 'MC')
            WHERE acct.ACTIVE_FLAG = 'Y'
              AND ? >= slab.MIN_AMOUNT
              AND (
                  slab.MAX_AMOUNT IS NULL
                  OR ? <= slab.MAX_AMOUNT
              )
              AND EXISTS (
                  SELECT 1
                  FROM APPROVAL_RULE_STAGE st
                  WHERE st.RULE_ID = r.RULE_ID
              )
              AND NOT EXISTS (
                  SELECT 1
                  FROM APPROVAL_RULE_STAGE st
                  WHERE st.RULE_ID = r.RULE_ID
                    AND (
                        SELECT COUNT(DISTINCT checker.USER_ID)
                        FROM APP_USER checker
                        WHERE checker.USER_STATUS = 'A'
                          AND checker.USER_ID <> maker.USER_ID
                          AND EXISTS (
                              SELECT 1
                              FROM USER_ENTITY ue
                              WHERE ue.USER_ID = checker.USER_ID
                                AND ue.ENTITY_ID = acct.ENTITY_ID
                                AND ue.ACTIVE_FLAG = 'Y'
                          )
                          AND EXISTS (
                              SELECT 1
                              FROM USER_ACCOUNT_ROLE uar
                              JOIN WORKFLOW_ROLE wr
                                ON wr.ROLE_ID = uar.ROLE_ID
                              WHERE uar.USER_ID = checker.USER_ID
                                AND uar.ACCOUNT_ID = acct.ACCOUNT_ID
                                AND uar.ACTIVE_FLAG = 'Y'
                                AND (
                                    wr.ROLE_CODE = st.REQUIRED_ROLE
                                    OR (
                                        st.REQUIRED_ROLE IN ('C', 'M')
                                        AND wr.ROLE_CODE = 'MC'
                                    )
                                )
                          )
                    ) < st.REQUIRED_COUNT
              )
              AND ROWNUM = 1
            """, TEST_AMOUNT, TEST_AMOUNT);

        makerId = (String) config.get("MAKER_ID");
        entityId = ((Number) config.get("ENTITY_ID")).longValue();
        accountId = ((Number) config.get("ACCOUNT_ID")).longValue();
        serviceId = ((Number) config.get("SERVICE_ID")).longValue();
        ruleId = ((Number) config.get("RULE_ID")).longValue();
        slabId = ((Number) config.get("SLAB_ID")).longValue();

        assertNotNull(makerId, "A configured maker must be available");

        Map<String, Object> user = jdbcTemplate.queryForMap("""
            SELECT USER_STATUS, FAILED_TPIN_ATTEMPTS, TPIN_HASH
            FROM APP_USER
            WHERE USER_ID = ?
            """, makerId);

        originalUserStatus = (String) user.get("USER_STATUS");

        Object failedAttempts = user.get("FAILED_TPIN_ATTEMPTS");
        originalFailedAttempts = failedAttempts == null
                ? 0
                : ((Number) failedAttempts).intValue();

        originalTpinHash = (String) user.get("TPIN_HASH");

        jdbcTemplate.update("""
            UPDATE APP_USER
            SET USER_STATUS = 'A',
                FAILED_TPIN_ATTEMPTS = 0,
                TPIN_HASH = ?
            WHERE USER_ID = ?
            """,
            passwordHashService.hashPassword(VALID_TPIN),
            makerId);

        sessionToken = sessionTokenService.generateToken();

        String sessionSalt = sessionTokenService.generateSalt();

        Number createdSessionId = sessionRepository.createSession(
                makerId,
                entityId,
                "WEB",
                sessionToken,
                sessionSalt);

        assertNotNull(createdSessionId);
        sessionId = createdSessionId.longValue();
        assertTrue(sessionId > 0);
    }

    @AfterEach
    void restoreMakerState() {

        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            if (sessionId > 0 && sessionToken != null) {
                try {
                    sessionRepository.endSession(
                            sessionId, sessionToken);
                } catch (Exception ignored) {
                    // The session may already have ended.
                }
            }

            if (makerId != null && originalUserStatus != null) {
                jdbcTemplate.update("""
                    UPDATE APP_USER
                    SET USER_STATUS = ?,
                        FAILED_TPIN_ATTEMPTS = ?,
                        TPIN_HASH = ?
                    WHERE USER_ID = ?
                    """,
                    originalUserStatus,
                    originalFailedAttempts,
                    originalTpinHash,
                    makerId);
            }
        });
    }

    @Test
    void makerSubmissionCreatesAuthorizationAndCheckerQueue() {

        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        assertThrows(
                ForceRollback.class,
                () -> tx.executeWithoutResult(status -> {

                    SubmitRequest submission = new SubmitRequest(
                            serviceId,
                            accountId,
                            "SUBMIT-" + UUID.randomUUID(),
                            TEST_AMOUNT,
                            "IDEM-" + UUID.randomUUID());

                    Map<String, Object> started =
                            confirmationService.startSubmission(
                                    sessionId,
                                    sessionToken,
                                    submission);

                    long confirmId =
                            ((Number) started.get("confirmId"))
                                    .longValue();

                    assertEquals(
                            0,
                            ((Number) started.get("currentStage"))
                                    .intValue());

                    assertEquals(
                            "IN_PROGRESS",
                            started.get("status"));

                    Map<String, Object> stageOne =
                            stageOneService.verifyAndAdvance(
                                    confirmId,
                                    sessionId,
                                    sessionToken,
                                    null);

                    assertEquals(
                            Boolean.TRUE,
                            stageOne.get("successful"),
                            "Stage one failed: " + stageOne);

                    assertEquals(
                            "STAGE_1_VERIFIED",
                            stageOne.get("code"));

                    ConfirmSubmissionRequest stageTwoRequest =
                            new ConfirmSubmissionRequest();

                    stageTwoRequest.setConfirmId(confirmId);
                    stageTwoRequest.setTpin(VALID_TPIN);
                    stageTwoRequest.setSubmission(submission);

                    SubmitResponse response =
                            stageTwoService.execute(sessionId, sessionToken, stageTwoRequest, pinProofs.authorize(stageTwoRequest.getConfirmId(), sessionId, sessionToken, stageTwoRequest.getTpin()));

                    assertNotNull(response);
                    assertTrue(response.getAuthId() > 0);
                    assertEquals("P", response.getStatus());

                    long authId = response.getAuthId();

                    Map<String, Object> auth =
                            jdbcTemplate.queryForMap("""
                                SELECT AUTH_STATUS,
                                       SERVICE_ID,
                                       ACCOUNT_ID,
                                       AMOUNT,
                                       ITER_SL,
                                       COMP_STEPS,
                                       NXT_STEP,
                                       RULE_SL,
                                       DTL_SL
                                FROM CORPAUTH
                                WHERE AUTH_ID = ?
                                """, authId);

                    assertEquals("P", auth.get("AUTH_STATUS"));

                    assertEquals(
                            serviceId,
                            ((Number) auth.get("SERVICE_ID")).longValue());

                    assertEquals(
                            accountId,
                            ((Number) auth.get("ACCOUNT_ID")).longValue());

                    assertEquals(
                            0,
                            ((BigDecimal) auth.get("AMOUNT"))
                                    .compareTo(TEST_AMOUNT));

                    assertEquals(
                            1, ((Number) auth.get("ITER_SL")).intValue());

                    assertEquals(
                            0, ((Number) auth.get("COMP_STEPS")).intValue());

                    assertEquals(
                            1, ((Number) auth.get("NXT_STEP")).intValue());

                    assertEquals(
                            ruleId,
                            ((Number) auth.get("RULE_SL")).longValue());

                    assertEquals(
                            slabId,
                            ((Number) auth.get("DTL_SL")).longValue());

                    Long iterationId =
                            jdbcTemplate.queryForObject("""
                                SELECT ITERATION_ID
                                FROM CORPAUTH_ITERATION
                                WHERE AUTH_ID = ?
                                  AND ITERATION_NO = 1
                                """,
                                Long.class,
                                authId);

                    assertNotNull(iterationId);

                    assertEquals(
                            1,
                            jdbcTemplate.queryForObject("""
                                SELECT COUNT(*)
                                FROM CORPAUTH_ITERATION
                                WHERE AUTH_ID = ?
                                  AND ITERATION_NO = 1
                                  AND ITERATION_STATUS = 'P'
                                """,
                                Integer.class,
                                authId));

                    assertTrue(
                            jdbcTemplate.queryForObject("""
                                SELECT COUNT(*)
                                FROM CORPAUTHQ
                                WHERE ITERATION_ID = ?
                                  AND QUEUE_STATUS = 'P'
                                """,
                                Integer.class,
                                iterationId) > 0,
                            "Pending checker queue entries were not created");

                    assertTrue(
                            jdbcTemplate.queryForObject("""
                                SELECT COUNT(*)
                                FROM NOTIFICATION
                                WHERE AUTH_ID = ?
                                  AND EVENT_TYPE = 'SUBMISSION_PENDING'
                                """,
                                Integer.class,
                                authId) > 0,
                            "Submission-pending notifications were not created");

                    assertEquals(
                            "COMPLETED",
                            jdbcTemplate.queryForObject("""
                                SELECT REQUEST_STATUS
                                FROM CONFIRM_REQUEST
                                WHERE CONFIRM_ID = ?
                                """,
                                String.class,
                                confirmId));

                    // Roll back all workflow changes made in this transaction.
                    throw new ForceRollback();
                })
        );
    }
    @Test
    void t02_makerWhoIsAlsoLinkedCheckerIsExcludedFromQueue() {

        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () ->
            tx.executeWithoutResult(status -> {

                // Find the checker role required by the first approval stage.
                Map<String, Object> stage = jdbcTemplate.queryForMap("""
                    SELECT wr.ROLE_ID, st.REQUIRED_ROLE
                    FROM APPROVAL_RULE_STAGE st
                    JOIN WORKFLOW_ROLE wr
                    ON wr.ROLE_CODE = st.REQUIRED_ROLE
                    WHERE st.RULE_ID = ?
                    ORDER BY st.STAGE_ORDER
                    FETCH FIRST 1 ROW ONLY
                    """, ruleId);

                long checkerRoleId =
                        ((Number) stage.get("ROLE_ID")).longValue();

                // Link the maker to the checker role for this account.
                // If the link already exists, preserve it.
                Integer existingRoleCount =
                        jdbcTemplate.queryForObject("""
                            SELECT COUNT(*)
                            FROM USER_ACCOUNT_ROLE
                            WHERE USER_ID = ?
                            AND ACCOUNT_ID = ?
                            AND ROLE_ID = ?
                            AND ACTIVE_FLAG = 'Y'
                            """,
                            Integer.class,
                            makerId,
                            accountId,
                            checkerRoleId);

                if (existingRoleCount == null || existingRoleCount == 0) {
                    jdbcTemplate.update("""
                    INSERT INTO USER_ACCOUNT_ROLE (
                        USER_ACCOUNT_ROLE_ID,
                        USER_ID,
                        ACCOUNT_ID,
                        ROLE_ID,
                        ACTIVE_FLAG
                    )
                    VALUES (
                        (SELECT NVL(MAX(USER_ACCOUNT_ROLE_ID), 0) + 1
                        FROM USER_ACCOUNT_ROLE),
                        ?, ?, ?, 'Y'
                    )
                    """,
                    makerId,
                    accountId,
                    checkerRoleId);
                }

                // Prove that the test setup really makes the maker a checker.
                assertEquals(
                        1,
                        jdbcTemplate.queryForObject("""
                            SELECT COUNT(*)
                            FROM USER_ACCOUNT_ROLE
                            WHERE USER_ID = ?
                            AND ACCOUNT_ID = ?
                            AND ROLE_ID = ?
                            AND ACTIVE_FLAG = 'Y'
                            """,
                            Integer.class,
                            makerId,
                            accountId,
                            checkerRoleId));

                SubmitRequest submission = new SubmitRequest(
                        serviceId,
                        accountId,
                        "T02-" + UUID.randomUUID(),
                        TEST_AMOUNT,
                        "T02-IDEM-" + UUID.randomUUID());

                Map<String, Object> started =
                        confirmationService.startSubmission(
                                sessionId,
                                sessionToken,
                                submission);

                long confirmId =
                        ((Number) started.get("confirmId")).longValue();

                Map<String, Object> stageOne =
                        stageOneService.verifyAndAdvance(
                                confirmId,
                                sessionId,
                                sessionToken,
                                null);

                assertEquals(
                        Boolean.TRUE,
                        stageOne.get("successful"),
                        "Stage one failed: " + stageOne);

                ConfirmSubmissionRequest stageTwoRequest =
                        new ConfirmSubmissionRequest();

                stageTwoRequest.setConfirmId(confirmId);
                stageTwoRequest.setTpin(VALID_TPIN);
                stageTwoRequest.setSubmission(submission);

                SubmitResponse response =
                        stageTwoService.execute(sessionId, sessionToken, stageTwoRequest, pinProofs.authorize(stageTwoRequest.getConfirmId(), sessionId, sessionToken, stageTwoRequest.getTpin()));

                assertNotNull(response);
                assertEquals("P", response.getStatus());

                long authId = response.getAuthId();

                Long iterationId =
                        jdbcTemplate.queryForObject("""
                            SELECT ITERATION_ID
                            FROM CORPAUTH_ITERATION
                            WHERE AUTH_ID = ?
                            AND ITERATION_NO = 1
                            """,
                            Long.class,
                            authId);

                assertNotNull(iterationId);

                // The maker must not appear anywhere in this iteration's queue.
                assertEquals(
                        0,
                        jdbcTemplate.queryForObject("""
                            SELECT COUNT(*)
                            FROM CORPAUTHQ
                            WHERE ITERATION_ID = ?
                            AND CHECKER_ID = ?
                            """,
                            Integer.class,
                            iterationId,
                            makerId),
                        "T-02 failed: the maker was included in the checker queue");

                // Ensure the workflow still assigned at least one eligible checker.
                assertTrue(
                        jdbcTemplate.queryForObject("""
                            SELECT COUNT(*)
                            FROM CORPAUTHQ
                            WHERE ITERATION_ID = ?
                            AND QUEUE_STATUS = 'P'
                            """,
                            Integer.class,
                            iterationId) > 0,
                        "No pending eligible checker was assigned");

                // Roll back test data after assertions.
                throw new ForceRollback();
            })
        );
    }

    @Test
    void t03_makerCannotApproveOwnAuthorization() {

        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        assertThrows(
                ForceRollback.class,
                () -> tx.executeWithoutResult(status -> {

                    // Arrange: create an authorization using the real
                    // submission workflow.
                    SubmitRequest submission = new SubmitRequest(
                            serviceId,
                            accountId,
                            "T03-" + UUID.randomUUID(),
                            TEST_AMOUNT,
                            "T03-SUBMIT-" + UUID.randomUUID());

                    Map<String, Object> started =
                            confirmationService.startSubmission(
                                    sessionId,
                                    sessionToken,
                                    submission);

                    long submitConfirmId =
                            ((Number) started.get("confirmId")).longValue();

                    Map<String, Object> stageOne =
                            stageOneService.verifyAndAdvance(
                                    submitConfirmId,
                                    sessionId,
                                    sessionToken,
                                    null);

                    assertEquals(
                            Boolean.TRUE,
                            stageOne.get("successful"),
                            "Submission stage one failed: " + stageOne);

                    ConfirmSubmissionRequest submitStageTwo =
                            new ConfirmSubmissionRequest();

                    submitStageTwo.setConfirmId(submitConfirmId);
                    submitStageTwo.setTpin(VALID_TPIN);
                    submitStageTwo.setSubmission(submission);

                    SubmitResponse submitted =
                            stageTwoService.execute(sessionId, sessionToken, submitStageTwo, pinProofs.authorize(submitStageTwo.getConfirmId(), sessionId, sessionToken, submitStageTwo.getTpin()));

                    assertNotNull(submitted);
                    assertEquals("P", submitted.getStatus());

                    long authId = submitted.getAuthId();

                    // Verify that this authorization belongs to the maker.
                    String createdBy = jdbcTemplate.queryForObject("""
                            SELECT CR_BY
                            FROM CORPAUTH
                            WHERE AUTH_ID = ?
                            """,
                            String.class,
                            authId);

                    assertEquals(makerId, createdBy);
                    
                    Map<String, Object> authDetails = jdbcTemplate.queryForMap("""
                        SELECT ca.NXT_STEP, i.ITERATION_ID
                        FROM CORPAUTH ca
                        JOIN CORPAUTH_ITERATION i
                        ON i.AUTH_ID = ca.AUTH_ID
                        AND i.ITERATION_NO = ca.ITER_SL
                        WHERE ca.AUTH_ID = ?
                        AND i.ITERATION_STATUS = 'P'
                        """, authId);

                    long iterationId =
                        ((Number) authDetails.get("ITERATION_ID")).longValue();

                    int stageOrder =
                        ((Number) authDetails.get("NXT_STEP")).intValue();

                    // Security-test setup: simulate an incorrectly assigned maker queue entry.
                    Integer existingMakerQueueEntry = jdbcTemplate.queryForObject("""
                        SELECT COUNT(*)
                        FROM CORPAUTHQ
                        WHERE ITERATION_ID = ?
                        AND CHECKER_ID = ?
                        AND STAGE_ORDER = ?
                        AND QUEUE_STATUS = 'P'
                        """, Integer.class, iterationId, makerId, stageOrder);

                    assertEquals(0, existingMakerQueueEntry,
                        "Maker should not already have a pending checker queue entry");

                    jdbcTemplate.update("""
                        INSERT INTO CORPAUTHQ
                            (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS)
                        VALUES (?, ?, ?, 'P')
                        """, iterationId, makerId, stageOrder);

                    // Act: attempt approval using the same maker session.
                    ApproveRequest approveRequest = new ApproveRequest(
                            authId,
                            "T03-APPROVE-" + UUID.randomUUID());

                    SecurityException rejection = assertThrows(
                            SecurityException.class,
                            () -> approvalConfirmationService.startApproval(
                                    sessionId,
                                    sessionToken,
                                    approveRequest),
                            "A maker must not be allowed to approve their own authorization");

                    assertEquals(
                            "A maker cannot approve their own authorization",
                            rejection.getMessage());

                    // Assert: the authorization remains pending.
                    String authStatus = jdbcTemplate.queryForObject("""
                            SELECT AUTH_STATUS
                            FROM CORPAUTH
                            WHERE AUTH_ID = ?
                            """,
                            String.class,
                            authId);

                    assertEquals(
                            "P",
                            authStatus,
                            "Self-approval must not change authorization status");

                    // Assert: no approval confirmation was created for this attempt.
                    Integer approvalConfirmations = jdbcTemplate.queryForObject("""
                            SELECT COUNT(*)
                            FROM CONFIRM_REQUEST
                            WHERE RELATED_AUTH_ID = ?
                            AND ACTION_CODE = 'APPROVE'
                            AND IDEMPOTENCY_KEY = ?
                            """,
                            Integer.class,
                            authId,
                            approveRequest.getIdempotencyKey());

                    assertEquals(
                            0,
                            approvalConfirmations,
                            "Rejected self-approval must not create an approval confirmation");

                    // Roll back the test's submission and all associated data.
                    throw new ForceRollback();
                })
        );
    }

    @Test
    void t04_firstOfTwoRequiredApprovalsKeepsRequestPending() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            Map<String, Object> stage = jdbcTemplate.queryForMap("""
                    SELECT STAGE_ORDER, REQUIRED_ROLE
                    FROM APPROVAL_RULE_STAGE
                    WHERE RULE_ID = ?
                    ORDER BY STAGE_ORDER FETCH FIRST 1 ROW ONLY
                    """, ruleId);
            int stageOrder = ((Number) stage.get("STAGE_ORDER")).intValue();
            String requiredRole = (String) stage.get("REQUIRED_ROLE");
            List<String> checkers = jdbcTemplate.queryForList("""
                    SELECT DISTINCT uar.USER_ID
                    FROM USER_ACCOUNT_ROLE uar
                    JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                    JOIN USER_ENTITY ue ON ue.USER_ID = uar.USER_ID
                    JOIN APP_USER u ON u.USER_ID = uar.USER_ID
                    WHERE uar.ACCOUNT_ID = ? AND uar.ACTIVE_FLAG = 'Y'
                      AND ue.ENTITY_ID = ? AND ue.ACTIVE_FLAG = 'Y'
                      AND u.USER_STATUS = 'A' AND uar.USER_ID <> ?
                      AND (wr.ROLE_CODE = ? OR (? IN ('C', 'M') AND wr.ROLE_CODE = 'MC'))
                    ORDER BY uar.USER_ID
                    FETCH FIRST 2 ROWS ONLY
                    """, String.class, accountId, entityId, makerId, requiredRole, requiredRole);
            assertEquals(2, checkers.size(), "T-04 requires two eligible checkers");

            jdbcTemplate.update("UPDATE APPROVAL_RULE_STAGE SET REQUIRED_COUNT = 2 WHERE RULE_ID = ? AND STAGE_ORDER = ?",
                    ruleId, stageOrder);
            long authId = createPendingAuthorization("T04-");
            long iterationId = jdbcTemplate.queryForObject("SELECT ITERATION_ID FROM CORPAUTH_ITERATION WHERE AUTH_ID = ?", Long.class, authId);
            jdbcTemplate.update("DELETE FROM CORPAUTHQ WHERE ITERATION_ID = ?", iterationId);
            for (String checker : checkers) {
                jdbcTemplate.update("INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS) VALUES (?, ?, ?, 'P')",
                        iterationId, checker, stageOrder);
            }

            CheckerSession checker = openCheckerSession(checkers.getFirst());
            Map<String, Object> started = approvalConfirmationService.startApproval(
                    checker.sessionId(), checker.token(), new ApproveRequest(authId, "T04-" + UUID.randomUUID()));
            long confirmId = ((Number) started.get("confirmId")).longValue();
            assertEquals(Boolean.TRUE, approvalStageOneService.verifyAndAdvance(confirmId, checker.sessionId(), checker.token(), null).get("successful"));
            assertEquals(Boolean.TRUE, approvalStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN)).get("successful"));
            assertEquals("P", jdbcTemplate.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM CORPAUTHQ WHERE ITERATION_ID = ? AND QUEUE_STATUS = 'P'", Integer.class, iterationId));
            throw new ForceRollback();
        }));
    }

    @Test
    void t05_secondCheckerCannotActBeforeTheFirstOrderedStage() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            Map<String, Object> stage = jdbcTemplate.queryForMap("""
                    SELECT STAGE_ORDER, REQUIRED_ROLE FROM APPROVAL_RULE_STAGE
                    WHERE RULE_ID = ? ORDER BY STAGE_ORDER FETCH FIRST 1 ROW ONLY
                    """, ruleId);
            int firstStage = ((Number) stage.get("STAGE_ORDER")).intValue();
            String role = (String) stage.get("REQUIRED_ROLE");
            List<String> checkers = jdbcTemplate.queryForList("""
                    SELECT DISTINCT uar.USER_ID FROM USER_ACCOUNT_ROLE uar
                    JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                    JOIN USER_ENTITY ue ON ue.USER_ID = uar.USER_ID
                    JOIN APP_USER u ON u.USER_ID = uar.USER_ID
                    WHERE uar.ACCOUNT_ID = ? AND ue.ENTITY_ID = ? AND uar.ACTIVE_FLAG = 'Y'
                      AND ue.ACTIVE_FLAG = 'Y' AND u.USER_STATUS = 'A' AND uar.USER_ID <> ?
                      AND (wr.ROLE_CODE = ? OR (? IN ('C', 'M') AND wr.ROLE_CODE = 'MC'))
                    ORDER BY uar.USER_ID FETCH FIRST 2 ROWS ONLY
                    """, String.class, accountId, entityId, makerId, role, role);
            assertEquals(2, checkers.size(), "T-05 requires two eligible checkers");
            jdbcTemplate.update("INSERT INTO APPROVAL_RULE_STAGE (RULE_ID, STAGE_ORDER, REQUIRED_ROLE, REQUIRED_COUNT) VALUES (?, ?, ?, 1)",
                    ruleId, firstStage + 1, role);
            long authId = createPendingAuthorization("T05-");
            long iterationId = jdbcTemplate.queryForObject("SELECT ITERATION_ID FROM CORPAUTH_ITERATION WHERE AUTH_ID = ?", Long.class, authId);
            jdbcTemplate.update("DELETE FROM CORPAUTHQ WHERE ITERATION_ID = ?", iterationId);
            jdbcTemplate.update("INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS) VALUES (?, ?, ?, 'P')", iterationId, checkers.get(0), firstStage);
            jdbcTemplate.update("INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS) VALUES (?, ?, ?, 'P')", iterationId, checkers.get(1), firstStage + 1);
            CheckerSession laterChecker = openCheckerSession(checkers.get(1));
            assertThrows(IllegalArgumentException.class, () -> approvalConfirmationService.startApproval(
                    laterChecker.sessionId(), laterChecker.token(), new ApproveRequest(authId, "T05-" + UUID.randomUUID())));
            assertEquals("P", jdbcTemplate.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            throw new ForceRollback();
        }));
    }

    private long createPendingAuthorization(String refPrefix) {
        Long authId = jdbcTemplate.execute((java.sql.Connection connection) -> {
            try (var statement = connection.prepareCall("""
                    BEGIN INSERT INTO CORPAUTH (CR_BY, SERVICE_ID, BUSINESS_REF, AUTH_STATUS, RULE_SL, DTL_SL, ITER_SL, COMP_STEPS, NXT_STEP, ACCOUNT_ID, AMOUNT)
                    VALUES (?, ?, ?, 'P', ?, ?, 1, 0, 1, ?, ?) RETURNING AUTH_ID INTO ?; END;
                    """)) {
                statement.setString(1, makerId); statement.setLong(2, serviceId); statement.setString(3, refPrefix + UUID.randomUUID());
                statement.setLong(4, ruleId); statement.setLong(5, slabId); statement.setLong(6, accountId); statement.setBigDecimal(7, TEST_AMOUNT);
                statement.registerOutParameter(8, java.sql.Types.NUMERIC); statement.execute(); return statement.getLong(8);
            }
        });
        jdbcTemplate.update("INSERT INTO CORPAUTH_ITERATION (AUTH_ID, ITERATION_NO, ITERATION_STATUS) VALUES (?, 1, 'P')", authId);
        return authId;
    }

    private CheckerSession openCheckerSession(String checkerId) {
        jdbcTemplate.update("UPDATE APP_USER SET TPIN_HASH = ?, FAILED_TPIN_ATTEMPTS = 0 WHERE USER_ID = ?",
                passwordHashService.hashPassword(VALID_TPIN), checkerId);
        String token = sessionTokenService.generateToken();
        long id = sessionRepository.createSession(checkerId, entityId, "WEB", token, sessionTokenService.generateSalt()).longValue();
        return new CheckerSession(id, token);
    }

    private record CheckerSession(long sessionId, String token) { }

    private record ConcurrentActionResult(boolean successful, String outcome) { }

    private record UserSecurityState(String userStatus, int failedAttempts, String tpinHash) { }

    @Test
    void t06_returnWithoutMandatoryRemarksIsRefusedBeforeStateChanges() {
        ReturnRequest request = new ReturnRequest(
                1L,
                "T06-" + UUID.randomUUID(),
                "too short");

        DecisionRemarks.InvalidException exception = assertThrows(
                DecisionRemarks.InvalidException.class,
                () -> returnConfirmationService.startReturn(
                        sessionId, sessionToken, request));

        assertEquals("Remarks must contain 10 to 500 characters.", exception.getMessage());
    }

    @Test
    void t07_returnWithRemarksReturnsToMakerAndOpensConversation() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createPendingAuthorization("T07-");
            long iterationId = jdbcTemplate.queryForObject(
                    "SELECT ITERATION_ID FROM CORPAUTH_ITERATION WHERE AUTH_ID = ?", Long.class, authId);
            String checkerId = jdbcTemplate.queryForObject("""
                    SELECT uar.USER_ID FROM USER_ACCOUNT_ROLE uar
                    JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                    JOIN USER_ENTITY ue ON ue.USER_ID = uar.USER_ID
                    JOIN APP_USER u ON u.USER_ID = uar.USER_ID
                    WHERE uar.ACCOUNT_ID = ? AND ue.ENTITY_ID = ?
                      AND uar.ACTIVE_FLAG = 'Y' AND ue.ACTIVE_FLAG = 'Y'
                      AND u.USER_STATUS = 'A' AND uar.USER_ID <> ?
                      AND wr.ROLE_CODE IN ('C', 'MC')
                    ORDER BY uar.USER_ID FETCH FIRST 1 ROW ONLY
                    """, String.class, accountId, entityId, makerId);
            assertNotNull(checkerId, "T-07 requires an eligible checker");
            jdbcTemplate.update("INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS) VALUES (?, ?, 1, 'P')",
                    iterationId, checkerId);
            CheckerSession checker = openCheckerSession(checkerId);
            String remarks = "Please correct the beneficiary account details.";
            Map<String, Object> started = returnConfirmationService.startReturn(checker.sessionId(), checker.token(),
                    new ReturnRequest(authId, "T07-" + UUID.randomUUID(), remarks));
            long confirmId = ((Number) started.get("confirmId")).longValue();
            assertEquals(Boolean.TRUE, returnStageOneService.verifyAndAdvance(confirmId, checker.sessionId(), checker.token(), null).get("successful"));
            assertEquals(Boolean.TRUE, returnStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN)).get("successful"));
            assertEquals("Q", jdbcTemplate.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM CORPAUTHQ WHERE ITERATION_ID = ? AND QUEUE_STATUS = 'P'", Integer.class, iterationId));
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM CORPAUTH_CHAT WHERE ITERATION_ID = ? AND MESSAGE_TYPE = 'RETURN' AND MESSAGE_TEXT = ?", Integer.class, iterationId, remarks));
            assertTrue(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID = ? AND RECIPIENT_ID = ? AND EVENT_TYPE = 'RETURNED_TO_MAKER'", Integer.class, authId, makerId) > 0);
            throw new ForceRollback();
        }));
    }

    @Test
    void t08_makerCanReplyInChatWhileRequestIsReturned() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("T08-");
            jdbcTemplate.update("INSERT INTO CORPAUTHACTIONS (ITERATION_ID,ACTOR_ID,ACTION_CODE,REMARKS) VALUES (?,?,'Q','Please correct the payment details')", currentIterationId(authId), findEligibleChecker());
            var response = chatService.postMessage(authId, sessionId, sessionToken,
                    "I have corrected the requested payment details.", "127.0.0.1", "acceptance-test");
            assertEquals(makerId, response.getSenderId());
            assertEquals("CHAT", response.getMessageType());
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_CHAT c
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = c.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND c.SENDER_ID = ? AND c.MESSAGE_TYPE = 'CHAT'
                    """, Integer.class, authId, makerId));
            throw new ForceRollback();
        }));
    }

    @Test
    void t09_nonParticipantCannotPostToReturnedRequestChat() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("T09-");
            String otherUser = jdbcTemplate.queryForObject("""
                    SELECT USER_ID FROM APP_USER
                    WHERE USER_STATUS = 'A' AND USER_ID <> ?
                    ORDER BY USER_ID FETCH FIRST 1 ROW ONLY
                    """, String.class, makerId);
            assertNotNull(otherUser);
            CheckerSession outsider = openCheckerSession(otherUser);
            assertThrows(SecurityException.class, () -> chatService.postMessage(authId,
                    outsider.sessionId(), outsider.token(), "I should not be able to post.",
                    "127.0.0.1", "acceptance-test"));
            assertEquals(0, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_CHAT c
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = c.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND c.SENDER_ID = ? AND c.MESSAGE_TYPE = 'CHAT'
                    """, Integer.class, authId, otherUser));
            throw new ForceRollback();
        }));
    }

    @Test
    void t10_resubmitWithHigherAmountUsesHigherRuleAndCreatesSecondIteration() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            BigDecimal higherAmount = new BigDecimal("101.00");

            // Make the existing slab the low band, then create a distinct
            // higher band with the same known-good approval stages.
            jdbcTemplate.update("UPDATE APPROVAL_RULE_SLAB SET MAX_AMOUNT = ? WHERE SLAB_ID = ?",
                    TEST_AMOUNT, slabId);
            long higherRuleId = createHigherApprovalRule();
            long higherSlabId = jdbcTemplate.queryForObject(
                    "SELECT NVL(MAX(SLAB_ID), 0) + 1 FROM APPROVAL_RULE_SLAB",
                    Long.class);
            jdbcTemplate.update("""
                    INSERT INTO APPROVAL_RULE_SLAB (
                        SLAB_ID, RULE_ID, ACCOUNT_ID, MIN_AMOUNT, MAX_AMOUNT, ACTIVE_FLAG
                    ) VALUES (?, ?, ?, ?, NULL, 'Y')
                    """, higherSlabId, higherRuleId, accountId, higherAmount);

            assertTrue(higherSlabId > 0);
            jdbcTemplate.update("""
                    UPDATE ENTITY_WORKFLOW_CONFIG
                    SET CONFIG_VALUE = 1000000
                    WHERE ENTITY_ID = ? AND CONFIG_KEY = 'OTP_AMOUNT_THRESHOLD'
                    """, entityId);

            long authId = createReturnedAuthorization("T10-");
            Map<String, Object> started = resubmitConfirmationService.startResubmit(
                    sessionId,
                    sessionToken,
                    new StartResubmitRequest(
                            authId,
                            higherAmount,
                            null,
                            "T10-RESUBMIT-" + UUID.randomUUID(), "Updated amount"));
            long confirmId = ((Number) started.get("confirmId")).longValue();

            assertEquals(Boolean.TRUE, resubmitStageOneService.verifyAndAdvance(
                    confirmId, sessionId, sessionToken, null).get("successful"));
            assertEquals(Boolean.TRUE, resubmitStageTwoService.execute(confirmId, sessionId, sessionToken, pinProofs.authorize(confirmId, sessionId, sessionToken, VALID_TPIN)).get("successful"));

            Map<String, Object> authorization = jdbcTemplate.queryForMap("""
                    SELECT AUTH_STATUS, AMOUNT, RULE_SL, DTL_SL, ITER_SL
                    FROM CORPAUTH WHERE AUTH_ID = ?
                    """, authId);
            assertEquals("P", authorization.get("AUTH_STATUS"));
            assertEquals(0, higherAmount.compareTo((BigDecimal) authorization.get("AMOUNT")));
            assertEquals(higherRuleId, ((Number) authorization.get("RULE_SL")).longValue());
            assertEquals(higherSlabId, ((Number) authorization.get("DTL_SL")).longValue());
            assertEquals(2, ((Number) authorization.get("ITER_SL")).intValue());
            assertEquals(2, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_ITERATION
                    WHERE AUTH_ID = ?
                    """, Integer.class, authId));
            assertTrue(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHQ q
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = q.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND i.ITERATION_NO = 2 AND q.QUEUE_STATUS = 'P'
                    """, Integer.class, authId) > 0);
            throw new ForceRollback();
        }));
    }

    @Test
    void t11_unchangedResubmitCreatesNextIterationAfterARecordedReturn() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("T11-");
            long returnedIterationId = currentIterationId(authId);
            String returnRemarks = "Please correct the beneficiary name before resubmitting.";
            String makerRemarks = "Reviewed the request and resubmitting unchanged.";
            String resubmitKey = "T11-RESUBMIT-" + UUID.randomUUID();

            assertThrows(IllegalArgumentException.class, () -> resubmitConfirmationService.startResubmit(
                    sessionId, sessionToken, new StartResubmitRequest(authId, TEST_AMOUNT, null,
                            "T11-EMPTY-" + UUID.randomUUID(), "  ")));
            assertEquals("Q", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));

            // A returned request is only valid because the checker supplied
            // mandatory remarks; preserve that reason on iteration one.
            jdbcTemplate.update("""
                    INSERT INTO CORPAUTHACTIONS (
                        ITERATION_ID, ACTOR_ID, ACTION_CODE, REMARKS, CHANNEL
                    ) VALUES (?, ?, 'Q', ?, 'WEB')
                    """, returnedIterationId, makerId, returnRemarks);

            Map<String, Object> started = resubmitConfirmationService.startResubmit(
                    sessionId,
                    sessionToken,
                    new StartResubmitRequest(
                            authId,
                            TEST_AMOUNT,
                            null,
                            resubmitKey, makerRemarks));
            long confirmId = ((Number) started.get("confirmId")).longValue();

            assertThrows(IllegalArgumentException.class, () -> resubmitConfirmationService.startResubmit(
                    sessionId, sessionToken, new StartResubmitRequest(authId, TEST_AMOUNT, null,
                            resubmitKey, "A different maker remark")));

            assertEquals(Boolean.TRUE, resubmitStageOneService.verifyAndAdvance(
                    confirmId, sessionId, sessionToken, null).get("successful"));
            assertEquals(Boolean.TRUE, resubmitStageTwoService.execute(confirmId, sessionId, sessionToken, pinProofs.authorize(confirmId, sessionId, sessionToken, VALID_TPIN)).get("successful"));

            assertEquals(2, jdbcTemplate.queryForObject(
                    "SELECT ITER_SL FROM CORPAUTH WHERE AUTH_ID = ?", Integer.class, authId));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_CHAT c
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = c.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND i.ITERATION_NO = 2
                      AND c.MESSAGE_TYPE = 'RESUBMIT' AND c.MESSAGE_TEXT = ? AND c.SENDER_ID = ?
                    """, Integer.class, authId, makerRemarks, makerId));
            assertEquals("P", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            assertEquals(0, TEST_AMOUNT.compareTo(jdbcTemplate.queryForObject(
                    "SELECT AMOUNT FROM CORPAUTH WHERE AUTH_ID = ?", BigDecimal.class, authId)));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHACTIONS
                    WHERE ITERATION_ID = ? AND ACTION_CODE = 'Q' AND REMARKS = ?
                    """, Integer.class, returnedIterationId, returnRemarks));
            assertTrue(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHACTIONS a
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = a.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND i.ITERATION_NO = 2 AND a.ACTION_CODE = 'T'
                    """, Integer.class, authId) > 0);
            throw new ForceRollback();
        }));
    }

    @Test
    void t12_fifthReturnBecomesSystemRejectionWithSystemNote() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            jdbcTemplate.update("""
                    UPDATE WORKFLOW_CONFIG SET CONFIG_VALUE = 5
                    WHERE CONFIG_KEY = 'MAX_ITERATIONS'
                    """);
            long authId = createPendingAuthorization("T12-", 5);
            long iterationId = currentIterationId(authId);
            String checkerId = findEligibleChecker();
            jdbcTemplate.update("""
                    INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS)
                    VALUES (?, ?, 1, 'P')
                    """, iterationId, checkerId);
            CheckerSession checker = openCheckerSession(checkerId);

            Map<String, Object> started = returnConfirmationService.startReturn(
                    checker.sessionId(), checker.token(), new ReturnRequest(
                            authId,
                            "T12-RETURN-" + UUID.randomUUID(),
                            "The final returned iteration needs a correction."));
            long confirmId = ((Number) started.get("confirmId")).longValue();

            assertEquals(Boolean.TRUE, returnStageOneService.verifyAndAdvance(
                    confirmId, checker.sessionId(), checker.token(), null).get("successful"));
            Map<String, Object> completed = returnStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN));
            assertEquals(Boolean.TRUE, completed.get("successful"));
            assertEquals("RETURN_REJECTED_MAX_ITERATIONS", completed.get("code"));
            assertEquals("R", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHACTIONS
                    WHERE ITERATION_ID = ? AND ACTION_CODE = 'R'
                      AND REMARKS LIKE 'Maximum iterations reached. System rejection.%'
                    """, Integer.class, iterationId));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_CHAT
                    WHERE ITERATION_ID = ? AND SENDER_ID = 'SYSTEM'
                      AND MESSAGE_TYPE = 'SYSTEM'
                      AND MESSAGE_TEXT = 'Maximum iterations reached. System rejection.'
                    """, Integer.class, iterationId));
            throw new ForceRollback();
        }));
    }

    @Test
    void t15_rejectedRequestCannotBeResubmitted() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createPendingAuthorization("T15-");
            long iterationId = currentIterationId(authId);
            String checkerId = findEligibleChecker();
            jdbcTemplate.update("""
                    INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS)
                    VALUES (?, ?, 1, 'P')
                    """, iterationId, checkerId);
            CheckerSession checker = openCheckerSession(checkerId);

            Map<String, Object> started = rejectConfirmationService.startReject(
                    checker.sessionId(), checker.token(), new RejectRequest(
                            authId,
                            "T15-REJECT-" + UUID.randomUUID(),
                            "The supporting document does not meet policy."));
            long confirmId = ((Number) started.get("confirmId")).longValue();

            assertEquals(Boolean.TRUE, rejectStageOneService.verifyAndAdvance(
                    confirmId, checker.sessionId(), checker.token(), null).get("successful"));
            assertEquals(Boolean.TRUE, rejectStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN)).get("successful"));
            assertEquals("R", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));

            assertThrows(IllegalArgumentException.class, () -> resubmitConfirmationService.startResubmit(
                    sessionId,
                    sessionToken,
                    new StartResubmitRequest(
                            authId,
                            TEST_AMOUNT,
                            null,
                            "T15-RESUBMIT-" + UUID.randomUUID(), "Demo resubmission")));
            throw new ForceRollback();
        }));
    }

    @Test
    void t14_returnAfterPriorApprovalPreservesAuditAndRebuildsFullQueue() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            Map<String, Object> firstStage = jdbcTemplate.queryForMap("""
                    SELECT STAGE_ORDER, REQUIRED_ROLE
                    FROM APPROVAL_RULE_STAGE
                    WHERE RULE_ID = ?
                    ORDER BY STAGE_ORDER FETCH FIRST 1 ROW ONLY
                    """, ruleId);
            int stageOrder = ((Number) firstStage.get("STAGE_ORDER")).intValue();
            String roleCode = (String) firstStage.get("REQUIRED_ROLE");
            List<String> checkers = jdbcTemplate.queryForList("""
                    SELECT DISTINCT uar.USER_ID
                    FROM USER_ACCOUNT_ROLE uar
                    JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                    JOIN USER_ENTITY ue ON ue.USER_ID = uar.USER_ID
                    JOIN APP_USER u ON u.USER_ID = uar.USER_ID
                    WHERE uar.ACCOUNT_ID = ? AND ue.ENTITY_ID = ?
                      AND uar.ACTIVE_FLAG = 'Y' AND ue.ACTIVE_FLAG = 'Y'
                      AND u.USER_STATUS = 'A' AND uar.USER_ID <> ?
                      AND wr.ROLE_CODE = ?
                    ORDER BY uar.USER_ID FETCH FIRST 2 ROWS ONLY
                    """, String.class, accountId, entityId, makerId, roleCode);
            assertEquals(2, checkers.size(), "T-14 requires two checkers for the first stage");

            jdbcTemplate.update("""
                    UPDATE APPROVAL_RULE_STAGE SET REQUIRED_COUNT = 2
                    WHERE RULE_ID = ? AND STAGE_ORDER = ?
                    """, ruleId, stageOrder);
            long authId = createPendingAuthorization("T14-");
            long firstIterationId = currentIterationId(authId);
            for (String checkerId : checkers) {
                jdbcTemplate.update("""
                        INSERT INTO CORPAUTHQ (
                            ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS
                        ) VALUES (?, ?, ?, 'P')
                        """, firstIterationId, checkerId, stageOrder);
            }

            CheckerSession approvingChecker = openCheckerSession(checkers.getFirst());
            long approvalConfirmId = ((Number) approvalConfirmationService.startApproval(
                    approvingChecker.sessionId(), approvingChecker.token(), new ApproveRequest(
                            authId, "T14-APPROVE-" + UUID.randomUUID())).get("confirmId")).longValue();
            assertEquals(Boolean.TRUE, approvalStageOneService.verifyAndAdvance(
                    approvalConfirmId, approvingChecker.sessionId(), approvingChecker.token(), null).get("successful"));
            assertEquals(Boolean.TRUE, approvalStageTwoService.execute(approvalConfirmId, approvingChecker.sessionId(), approvingChecker.token(), pinProofs.authorize(approvalConfirmId, approvingChecker.sessionId(), approvingChecker.token(), VALID_TPIN)).get("successful"));
            assertEquals("P", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));

            CheckerSession returningChecker = openCheckerSession(checkers.get(1));
            long returnConfirmId = ((Number) returnConfirmationService.startReturn(
                    returningChecker.sessionId(), returningChecker.token(), new ReturnRequest(
                            authId,
                            "T14-RETURN-" + UUID.randomUUID(),
                            "Please correct the document and resubmit for review.")).get("confirmId")).longValue();
            assertEquals(Boolean.TRUE, returnStageOneService.verifyAndAdvance(
                    returnConfirmId, returningChecker.sessionId(), returningChecker.token(), null).get("successful"));
            assertEquals(Boolean.TRUE, returnStageTwoService.execute(returnConfirmId, returningChecker.sessionId(), returningChecker.token(), pinProofs.authorize(returnConfirmId, returningChecker.sessionId(), returningChecker.token(), VALID_TPIN)).get("successful"));
            assertEquals("Q", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));

            long resubmitConfirmId = ((Number) resubmitConfirmationService.startResubmit(
                    sessionId,
                    sessionToken,
                    new StartResubmitRequest(
                            authId,
                            TEST_AMOUNT,
                            null,
                            "T14-RESUBMIT-" + UUID.randomUUID(), "Demo resubmission")).get("confirmId")).longValue();
            assertEquals(Boolean.TRUE, resubmitStageOneService.verifyAndAdvance(
                    resubmitConfirmId, sessionId, sessionToken, null).get("successful"));
            assertEquals(Boolean.TRUE, resubmitStageTwoService.execute(resubmitConfirmId, sessionId, sessionToken, pinProofs.authorize(resubmitConfirmId, sessionId, sessionToken, VALID_TPIN)).get("successful"));

            long secondIterationId = currentIterationId(authId);
            assertNotEquals(firstIterationId, secondIterationId);
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHACTIONS
                    WHERE ITERATION_ID = ? AND ACTOR_ID = ? AND ACTION_CODE = 'A'
                    """, Integer.class, firstIterationId, checkers.getFirst()));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_AUDIT
                    WHERE ITERATION_ID = ? AND ACTOR_ID = ? AND ACTION_CODE = 'A'
                    """, Integer.class, firstIterationId, checkers.getFirst()));
            assertEquals(2, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHQ
                    WHERE ITERATION_ID = ? AND STAGE_ORDER = ? AND QUEUE_STATUS = 'P'
                    """, Integer.class, secondIterationId, stageOrder));
            assertEquals(0, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHQ
                    WHERE ITERATION_ID = ? AND QUEUE_STATUS = 'C'
                    """, Integer.class, secondIterationId));
            throw new ForceRollback();
        }));
    }

    @Test
    void t13_concurrentCheckerActionsProduceOneWinnerAndOneStaleAction() throws Exception {
        Map<String, Object> firstStage = jdbcTemplate.queryForMap("""
                SELECT STAGE_ORDER, REQUIRED_ROLE, REQUIRED_COUNT
                FROM APPROVAL_RULE_STAGE
                WHERE RULE_ID = ?
                ORDER BY STAGE_ORDER FETCH FIRST 1 ROW ONLY
                """, ruleId);
        int stageOrder = ((Number) firstStage.get("STAGE_ORDER")).intValue();
        int originalRequiredCount = ((Number) firstStage.get("REQUIRED_COUNT")).intValue();
        String roleCode = (String) firstStage.get("REQUIRED_ROLE");
        List<String> checkers = jdbcTemplate.queryForList("""
                SELECT DISTINCT uar.USER_ID
                FROM USER_ACCOUNT_ROLE uar
                JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                JOIN USER_ENTITY ue ON ue.USER_ID = uar.USER_ID
                JOIN APP_USER u ON u.USER_ID = uar.USER_ID
                WHERE uar.ACCOUNT_ID = ? AND ue.ENTITY_ID = ?
                  AND uar.ACTIVE_FLAG = 'Y' AND ue.ACTIVE_FLAG = 'Y'
                  AND u.USER_STATUS = 'A' AND uar.USER_ID <> ?
                  AND wr.ROLE_CODE = ?
                ORDER BY uar.USER_ID FETCH FIRST 2 ROWS ONLY
                """, String.class, accountId, entityId, makerId, roleCode);
        assertEquals(2, checkers.size(), "T-13 requires two eligible checkers");

        long authId = 0;
        CheckerSession firstSession = null;
        CheckerSession secondSession = null;
        ExecutorService executor = Executors.newFixedThreadPool(2);
        UserSecurityState firstCheckerState = captureUserSecurityState(checkers.getFirst());
        UserSecurityState secondCheckerState = captureUserSecurityState(checkers.get(1));

        try {
            jdbcTemplate.update("""
                    UPDATE APPROVAL_RULE_STAGE SET REQUIRED_COUNT = 1
                    WHERE RULE_ID = ? AND STAGE_ORDER = ?
                    """, ruleId, stageOrder);
            authId = createPendingAuthorization("T13-");
            long iterationId = currentIterationId(authId);
            for (String checkerId : checkers) {
                jdbcTemplate.update("""
                        INSERT INTO CORPAUTHQ (
                            ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS
                        ) VALUES (?, ?, ?, 'P')
                        """, iterationId, checkerId, stageOrder);
            }

            firstSession = openCheckerSession(checkers.getFirst());
            secondSession = openCheckerSession(checkers.get(1));
            long firstConfirmId = startApprovalAtStageOne(authId, firstSession, "T13-A-");
            long secondConfirmId = startApprovalAtStageOne(authId, secondSession, "T13-B-");

            CountDownLatch firstActionLocked = new CountDownLatch(1);
            CountDownLatch releaseFirstAction = new CountDownLatch(1);
            long concurrentAuthId = authId;
            CheckerSession finalFirstSession = firstSession;
            CheckerSession finalSecondSession = secondSession;
            Future<ConcurrentActionResult> first = executor.submit(() -> executeApprovalWhileHoldingLock(
                    concurrentAuthId, firstConfirmId, finalFirstSession, firstActionLocked, releaseFirstAction));
            assertTrue(firstActionLocked.await(5, TimeUnit.SECONDS),
                    "The first checker should hold the request lock");
            Future<ConcurrentActionResult> second = executor.submit(() -> executeConcurrentApproval(
                    secondConfirmId, finalSecondSession));
            ConcurrentActionResult secondResult = second.get(20, TimeUnit.SECONDS);
            releaseFirstAction.countDown();
            ConcurrentActionResult firstResult = first.get(20, TimeUnit.SECONDS);
            assertFalse(secondResult.successful());
            assertEquals("RETRY_REQUIRED", secondResult.outcome());
            assertTrue(firstResult.successful(), "The lock holder should complete its action");
            assertEquals("P", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            assertEquals(0, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHACTIONS a
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = a.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND a.ACTION_CODE = 'A'
                    """, Integer.class, authId));
        } finally {
            executor.shutdownNow();
            if (firstSession != null) {
                sessionRepository.endSession(firstSession.sessionId(), firstSession.token());
            }
            if (secondSession != null) {
                sessionRepository.endSession(secondSession.sessionId(), secondSession.token());
            }
            restoreUserSecurityState(checkers.getFirst(), firstCheckerState);
            restoreUserSecurityState(checkers.get(1), secondCheckerState);
            jdbcTemplate.update("""
                    UPDATE APPROVAL_RULE_STAGE SET REQUIRED_COUNT = ?
                    WHERE RULE_ID = ? AND STAGE_ORDER = ?
                    """, originalRequiredCount, ruleId, stageOrder);
            if (authId > 0) {
                deleteAuthorizationFixture(authId);
            }
        }
    }

    @Test
    void t16_returnedRequestExpiresAndNotifiesMaker() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("T16-");
            jdbcTemplate.update("""
                    UPDATE CORPAUTH
                    SET RETURNED_AT = LOCALTIMESTAMP - NUMTODSINTERVAL(8, 'DAY')
                    WHERE AUTH_ID = ?
                    """, authId);

            assertTrue(returnedRequestExpiryService.expireDueRequests(7) >= 1,
                    "The due returned request should be expired");
            assertEquals("E", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?",
                    String.class, authId));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM NOTIFICATION
                    WHERE AUTH_ID = ? AND RECIPIENT_ID = ?
                      AND EVENT_TYPE = 'RETURN_EXPIRED'
                    """, Integer.class, authId, makerId));
            throw new ForceRollback();
        }));
    }

    @Test
    void returnedWarningIsOncePerIterationAndExpiryIsAuditedOnce() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("WARN-");
            jdbcTemplate.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP-INTERVAL '6' DAY WHERE AUTH_ID=?", authId);
            returnedRequestExpiryService.warnDueRequests(7);
            returnedRequestExpiryService.warnDueRequests(7);
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_WARNING'", Integer.class, authId));
            returnedRequestExpiryService.expireDueRequests(7);
            assertEquals("Q", jdbcTemplate.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?", String.class, authId));
            jdbcTemplate.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP-INTERVAL '8' DAY WHERE AUTH_ID=?", authId);
            returnedRequestExpiryService.expireDueRequests(7);
            returnedRequestExpiryService.expireDueRequests(7);
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_AUDIT X JOIN CORPAUTH_ITERATION I ON I.ITERATION_ID=X.ITERATION_ID
                    WHERE I.AUTH_ID=? AND X.ACTION_CODE='E'
                    """, Integer.class, authId));
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATION WHERE AUTH_ID=? AND EVENT_TYPE='RETURN_EXPIRED'", Integer.class, authId));
            throw new ForceRollback();
        }));
    }

    @Test
    void oldSubmissionRecentlyReturnedMustNotExpire() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("RECENT-");
            jdbcTemplate.update("UPDATE CORPAUTH_ITERATION SET STARTED_AT=LOCALTIMESTAMP-INTERVAL '30' DAY WHERE AUTH_ID=?", authId);
            jdbcTemplate.update("UPDATE CORPAUTH SET RETURNED_AT=LOCALTIMESTAMP WHERE AUTH_ID=?", authId);
            returnedRequestExpiryService.expireDueRequests(7);
            assertEquals("Q", jdbcTemplate.queryForObject("SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID=?", String.class, authId));
            throw new ForceRollback();
        }));
    }

    @Test
    void t17_makerWithdrawsReturnedRequestAndCannotResubmitIt() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("T17-");
            withdrawalService.withdraw(sessionId, sessionToken, authId,
                    "T17-WITHDRAW-" + UUID.randomUUID());

            assertEquals("X", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?",
                    String.class, authId));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTHACTIONS a
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = a.ITERATION_ID
                    WHERE i.AUTH_ID = ? AND a.ACTOR_ID = ? AND a.ACTION_CODE = 'W'
                    """, Integer.class, authId, makerId));
            assertEquals(0, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH
                    WHERE AUTH_ID = ? AND AUTH_STATUS = 'Q'
                    """, Integer.class, authId));
            assertThrows(IllegalArgumentException.class, () -> resubmitConfirmationService.startResubmit(
                    sessionId, sessionToken, new StartResubmitRequest(
                            authId, TEST_AMOUNT, null, "T17-RESUBMIT-" + UUID.randomUUID(), "Demo resubmission")));
            throw new ForceRollback();
        }));
    }

    @Test
    void t18_wrongTpinLocksUserAndEndsSession() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            int limit = tpinRepository.maxFailedAttempts();
            for (int attempt = 1; attempt <= limit; attempt++) {
                var result = tpinTransactionService.verifyAndRecord(
                        makerId, "9999", sessionId, sessionToken);
                assertEquals(attempt == limit
                                ? TpinVerificationTransactionService.VerificationResult.LOCKED_OUT
                                : TpinVerificationTransactionService.VerificationResult.INVALID_TPIN,
                        result);
            }
            assertEquals("L", jdbcTemplate.queryForObject(
                    "SELECT USER_STATUS FROM APP_USER WHERE USER_ID = ?", String.class, makerId));
            assertNotEquals("ACTIVE", jdbcTemplate.queryForObject(
                    "SELECT SESSION_STATUS FROM USER_SESSION WHERE SESSION_ID = ?", String.class, sessionId));
            throw new ForceRollback();
        }));
    }

    @Test
    void submissionWrongPinCommitsAttemptsAndLockoutWithoutCreatingBusinessData() {
        SubmitRequest submission = new SubmitRequest(serviceId, accountId,
                "PIN-REGRESSION-" + UUID.randomUUID(), TEST_AMOUNT,
                "PIN-REGRESSION-" + UUID.randomUUID());
        ConfirmSubmissionRequest request = prepareSubmissionStageTwo(submission);
        pinProofs.enrollIfNeeded(sessionId, sessionToken, VALID_TPIN);
        for (int attempt = 1; attempt <= tpinRepository.maxFailedAttempts(); attempt++) {
            request.setTpin(pinProofs.proof(request.getConfirmId(), sessionId, sessionToken, "9999"));
            assertThrows(RuntimeException.class,
                    () -> pinFacade.submit(sessionId, sessionToken, request));
            assertEquals(attempt, jdbcTemplate.queryForObject(
                    "SELECT FAILED_TPIN_ATTEMPTS FROM APP_USER WHERE USER_ID = ?",
                    Integer.class, makerId));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF = ?",
                    Integer.class, submission.getBusinessRef()));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID = ?",
                    Integer.class, request.getConfirmId()));
        }
        assertEquals("L", jdbcTemplate.queryForObject(
                "SELECT USER_STATUS FROM APP_USER WHERE USER_ID = ?", String.class, makerId));
        assertNotEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT SESSION_STATUS FROM USER_SESSION WHERE SESSION_ID = ?", String.class, sessionId));
    }

    @Test
    void submissionBusinessFailureStillRollsBackAllWrites() {
        SubmitRequest submission = new SubmitRequest(serviceId, accountId,
                "PIN-ROLLBACK-" + UUID.randomUUID(), TEST_AMOUNT,
                "PIN-ROLLBACK-" + UUID.randomUUID());
        ConfirmSubmissionRequest request = prepareSubmissionStageTwo(submission);
        pinProofs.enrollIfNeeded(sessionId, sessionToken, VALID_TPIN);
        request.setTpin(pinProofs.proof(request.getConfirmId(), sessionId, sessionToken, VALID_TPIN));
        jdbcTemplate.update("UPDATE APP_USER SET FAILED_TPIN_ATTEMPTS = 2 WHERE USER_ID = ?", makerId);
        long notificationsBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATION", Long.class);
        long queueBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM CORPAUTHQ", Long.class);
        SubmissionCreationService target = org.springframework.test.util.AopTestUtils
                .getUltimateTargetObject(submissionCreationService);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("Simulated failure after business writes");
        }).when(target).createConfirmedSubmission(submission, request.getConfirmId());

        assertThrows(IllegalStateException.class,
                () -> pinFacade.submit(sessionId, sessionToken, request));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF = ?",
                Integer.class, submission.getBusinessRef()));
        assertEquals(notificationsBefore, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATION", Long.class));
        assertEquals(queueBefore, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM CORPAUTHQ", Long.class));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT FAILED_TPIN_ATTEMPTS FROM APP_USER WHERE USER_ID = ?", Integer.class, makerId));
        assertEquals("Y", jdbcTemplate.queryForObject(
                "SELECT USED_FLAG FROM PIN_CHALLENGE WHERE CONFIRM_ID=?", String.class, request.getConfirmId()));
        assertThrows(PinProtocolException.class, () -> pinFacade.submit(sessionId, sessionToken, request));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID = ?", Integer.class, request.getConfirmId()));
    }

    @Test
    void t19_approvalOtpCannotBeUsedForReturn() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            String key = "T19-" + UUID.randomUUID();
            var issued = otpChallengeService.issue(sessionId, makerId, serviceId, key, "APPROVE");
            assertTrue(issued.successful());
            assertEquals(OtpChallengeService.VerificationResult.INVALID_OR_UNAVAILABLE,
                    otpChallengeService.verify(sessionId, makerId, serviceId, key, "RETURN", issued.otp()));
            assertEquals(OtpChallengeService.VerificationResult.VALID,
                    otpChallengeService.verify(sessionId, makerId, serviceId, key, "APPROVE", issued.otp()));
            throw new ForceRollback();
        }));
    }

    @Test
    void t20_replayedSubmissionStageTwoIsRefused() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            SubmitRequest submission = new SubmitRequest(serviceId, accountId,
                    "T20-" + UUID.randomUUID(), TEST_AMOUNT, "T20-IDEM-" + UUID.randomUUID());
            ConfirmSubmissionRequest request = prepareSubmissionStageTwo(submission);
            SubmitResponse result = stageTwoService.execute(sessionId, sessionToken, request, pinProofs.authorize(request.getConfirmId(), sessionId, sessionToken, request.getTpin()));
            assertNotNull(result);
            assertThrows(IllegalStateException.class,
                    () -> stageTwoService.execute(sessionId, sessionToken, request, pinProofs.authorize(request.getConfirmId(), sessionId, sessionToken, request.getTpin())));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF = ?",
                    Integer.class, submission.getBusinessRef()));
            throw new ForceRollback();
        }));
    }

    @Test
    void t21_expiredSessionBetweenStagesDoesNotCreateSubmission() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            SubmitRequest submission = new SubmitRequest(serviceId, accountId,
                    "T21-" + UUID.randomUUID(), TEST_AMOUNT, "T21-IDEM-" + UUID.randomUUID());
            ConfirmSubmissionRequest request = prepareSubmissionStageTwo(submission);
            jdbcTemplate.update("""
                    UPDATE USER_SESSION
                    SET CREATED_AT = SYSTIMESTAMP - INTERVAL '2' MINUTE,
                        EXPIRES_AT = SYSTIMESTAMP - INTERVAL '1' MINUTE
                    WHERE SESSION_ID = ?
                    """, sessionId);
            assertThrows(org.springframework.dao.DataAccessException.class,
                    () -> stageTwoService.execute(sessionId, sessionToken, request, pinProofs.authorize(request.getConfirmId(), sessionId, sessionToken, request.getTpin())));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM CORPAUTH WHERE BUSINESS_REF = ?",
                    Integer.class, submission.getBusinessRef()));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT CURRENT_STAGE FROM CONFIRM_REQUEST WHERE CONFIRM_ID = ?",
                    Integer.class, request.getConfirmId()));
            throw new ForceRollback();
        }));
    }

    @Test
    void t22_otherEntityRequestCannotBeReadUsingAlteredAuthorizationId() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long otherEntity = jdbcTemplate.queryForObject(
                    "SELECT NVL(MAX(ENTITY_ID), 0) + 1 FROM CORPORATE_ENTITY", Long.class);
            long otherAccount = jdbcTemplate.queryForObject(
                    "SELECT NVL(MAX(ACCOUNT_ID), 0) + 1 FROM CORPORATE_ACCOUNT", Long.class);
            String marker = UUID.randomUUID().toString();
            jdbcTemplate.update("""
                    INSERT INTO CORPORATE_ENTITY (ENTITY_ID, ENTITY_CODE, ENTITY_NAME, CUSTOMER_CODE, ACTIVE_FLAG)
                    VALUES (?, ?, ?, ?, 'Y')
                    """, otherEntity, "T22-" + marker, "T22 customer", "T22-" + marker);
            jdbcTemplate.update("""
                    INSERT INTO CORPORATE_ACCOUNT (ACCOUNT_ID, ENTITY_ID, ACCOUNT_REF, ACTIVE_FLAG)
                    VALUES (?, ?, ?, 'Y')
                    """, otherAccount, otherEntity, "T22-" + marker);
            long ownAuthId = createReturnedAuthorization("T22-OWN-");
            long otherAuthId = createReturnedAuthorization("T22-OTHER-");
            jdbcTemplate.update("UPDATE CORPAUTH SET ACCOUNT_ID = ? WHERE AUTH_ID = ?", otherAccount, otherAuthId);
            assertNotNull(chatService.getMessages(ownAuthId, sessionId, sessionToken));
            assertThrows(SecurityException.class,
                    () -> chatService.getMessages(otherAuthId, sessionId, sessionToken));
            assertThrows(IllegalArgumentException.class, () -> resubmitConfirmationService.startResubmit(
                    sessionId, sessionToken, new StartResubmitRequest(
                            otherAuthId, TEST_AMOUNT, null, "T22-RESUBMIT-" + UUID.randomUUID(), "Demo resubmission")));
            throw new ForceRollback();
        }));
    }

    @Test
    void t23_scriptTagsInChatAreRejectedWithoutSaving() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
            long authId = createReturnedAuthorization("T23-");
            assertThrows(IllegalArgumentException.class, () -> chatService.postMessage(
                    authId, sessionId, sessionToken, "<script>alert('xss')</script>",
                    "127.0.0.1", "acceptance-test"));
            assertEquals(0, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM CORPAUTH_CHAT c
                    JOIN CORPAUTH_ITERATION i ON i.ITERATION_ID = c.ITERATION_ID
                    WHERE i.AUTH_ID = ?
                    """, Integer.class, authId));
            throw new ForceRollback();
        }));
    }

    @Test
    void t24_definiteCbsFailureKeepsApprovalAndAllowsRetry() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        long authId = tx.execute(status -> {
            long id = createPendingAuthorization("T24-");
            jdbcTemplate.update("UPDATE CORPAUTH SET AUTH_STATUS = 'A' WHERE AUTH_ID = ?", id);
            return id;
        });
        try {
            when(cbsClient.post(any(CbsPostingRequest.class)))
                    .thenReturn(new CbsPostingResponse(CbsPostingResponse.Status.REJECTED,
                            null, "CBS_UNAVAILABLE", "CBS temporarily unavailable"))
                    .thenReturn(new CbsPostingResponse(CbsPostingResponse.Status.SUCCESS,
                            "CBS-T24-" + UUID.randomUUID(), null, null));
            PostingService.PostingResult failed = postingService.postApproved(authId, "T24-FAIL-" + UUID.randomUUID());
            assertEquals("FAILED", failed.status());
            assertEquals("A", jdbcTemplate.queryForObject(
                    "SELECT AUTH_STATUS FROM CORPAUTH WHERE AUTH_ID = ?", String.class, authId));
            assertEquals("FAILED", jdbcTemplate.queryForObject("""
                    SELECT POSTING_STATUS FROM POSTING_ATTEMPT WHERE POSTING_ATTEMPT_ID = ?
                    """, String.class, failed.postingAttemptId()));
            PostingService.PostingResult retry = postingService.postApproved(authId, "T24-RETRY-" + UUID.randomUUID());
            assertEquals("SUCCESS", retry.status());
            var requests = org.mockito.ArgumentCaptor.forClass(CbsPostingRequest.class);
            verify(cbsClient, times(2)).post(requests.capture());
            assertEquals(requests.getAllValues().getFirst().idempotencyKey(),
                    requests.getAllValues().get(1).idempotencyKey());
        } finally {
            tx.executeWithoutResult(status -> deleteAuthorizationFixture(authId));
        }
    }

    @Test
    void t25_timeoutReplayDoesNotSendAnotherCbsPosting() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        long authId = tx.execute(status -> {
            long id = createPendingAuthorization("T25-");
            jdbcTemplate.update("UPDATE CORPAUTH SET AUTH_STATUS = 'A' WHERE AUTH_ID = ?", id);
            return id;
        });
        try {
            when(cbsClient.post(any(CbsPostingRequest.class)))
                    .thenThrow(new CbsOutcomeUnknownException("CBS response timed out"));
            String key = "T25-TIMEOUT-" + UUID.randomUUID();
            PostingService.PostingResult first = postingService.postApproved(authId, key);
            PostingService.PostingResult replay = postingService.postApproved(authId, key);
            assertEquals("PENDING", first.status());
            assertEquals("PENDING", replay.status());
            assertEquals(first.postingAttemptId(), replay.postingAttemptId());
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM POSTING_ATTEMPT WHERE AUTH_ID = ?", Integer.class, authId));
            var request = org.mockito.ArgumentCaptor.forClass(CbsPostingRequest.class);
            verify(cbsClient, times(1)).post(request.capture());
            assertEquals("MC-AUTH-" + authId, request.getValue().idempotencyKey());
        } finally {
            tx.executeWithoutResult(status -> deleteAuthorizationFixture(authId));
        }
    }

    @Test
    void t26_confirmationLogsDoNotContainSecuritySecrets() {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        root.addAppender(captured);
        try {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            assertThrows(ForceRollback.class, () -> tx.executeWithoutResult(status -> {
                Map<String, Object> secrets = jdbcTemplate.queryForMap("""
                        SELECT SESSION_SALT, SESSION_ID_HASH FROM USER_SESSION WHERE SESSION_ID = ?
                        """, sessionId);
                String tpinHash = jdbcTemplate.queryForObject(
                        "SELECT TPIN_HASH FROM APP_USER WHERE USER_ID = ?", String.class, makerId);
                String key = "T26-OTP-" + UUID.randomUUID();
                var issued = otpChallengeService.issue(sessionId, makerId, serviceId, key, "APPROVE");
                assertTrue(issued.successful());
                long authId = createPendingAuthorization("T26-");
                long iterationId = currentIterationId(authId);
                String checkerId = findEligibleChecker();
                jdbcTemplate.update("""
                        INSERT INTO CORPAUTHQ (ITERATION_ID, CHECKER_ID, STAGE_ORDER, QUEUE_STATUS)
                        VALUES (?, ?, 1, 'P')
                        """, iterationId, checkerId);
                CheckerSession checker = openCheckerSession(checkerId);
                assertEquals(TpinVerificationTransactionService.VerificationResult.INVALID_TPIN,
                        tpinTransactionService.verifyAndRecord(checkerId, "9999", checker.sessionId(), checker.token()));
                long confirmId = startApprovalAtStageOne(authId, checker, "T26-APPROVE-");
                assertEquals(Boolean.TRUE, approvalStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN)).get("successful"));

                String logs = captured.list.stream()
                        .map(ILoggingEvent::getFormattedMessage)
                        .collect(java.util.stream.Collectors.joining("\n"));
                for (String secret : List.of(VALID_TPIN, "9999", issued.otp(), sessionToken, checker.token(),
                        (String) secrets.get("SESSION_SALT"),
                        (String) secrets.get("SESSION_ID_HASH"), tpinHash)) {
                    assertNotNull(secret);
                    assertFalse(logs.contains(secret), "A security secret appeared in application logs");
                }
                assertFalse(java.util.regex.Pattern.compile("(?<![0-9])"
                        + java.util.regex.Pattern.quote(Long.toString(sessionId)) + "(?![0-9])")
                        .matcher(logs).find(), "Session ID appeared in application logs");
                throw new ForceRollback();
            }));
        } finally {
            root.detachAppender(captured);
            captured.stop();
        }
    }

    private ConfirmSubmissionRequest prepareSubmissionStageTwo(SubmitRequest submission) {
        Map<String, Object> started = confirmationService.startSubmission(sessionId, sessionToken, submission);
        long confirmId = ((Number) started.get("confirmId")).longValue();
        assertEquals(Boolean.TRUE, stageOneService.verifyAndAdvance(
                confirmId, sessionId, sessionToken, null).get("successful"));
        ConfirmSubmissionRequest request = new ConfirmSubmissionRequest();
        request.setConfirmId(confirmId);
        request.setTpin(VALID_TPIN);
        request.setSubmission(submission);
        return request;
    }

    private long createReturnedAuthorization(String businessRefPrefix) {
        Long authId = jdbcTemplate.execute((java.sql.Connection connection) -> {
            try (var statement = connection.prepareCall("""
                    BEGIN
                        INSERT INTO CORPAUTH (CR_BY, SERVICE_ID, BUSINESS_REF, AUTH_STATUS,
                            RULE_SL, DTL_SL, ITER_SL, COMP_STEPS, NXT_STEP, ACCOUNT_ID, AMOUNT, RETURNED_AT)
                        VALUES (?, ?, ?, 'Q', ?, ?, 1, 0, 1, ?, ?, LOCALTIMESTAMP)
                        RETURNING AUTH_ID INTO ?;
                    END;
                    """)) {
                statement.setString(1, makerId);
                statement.setLong(2, serviceId);
                statement.setString(3, businessRefPrefix + UUID.randomUUID());
                statement.setLong(4, ruleId);
                statement.setLong(5, slabId);
                statement.setLong(6, accountId);
                statement.setBigDecimal(7, TEST_AMOUNT);
                statement.registerOutParameter(8, java.sql.Types.NUMERIC);
                statement.execute();
                return statement.getLong(8);
            }
        });
        assertNotNull(authId);

        jdbcTemplate.update("""
                INSERT INTO CORPAUTH_ITERATION (AUTH_ID, ITERATION_NO, ITERATION_STATUS)
                VALUES (?, 1, 'Q')
                """, authId);
        return authId;
    }

    private long createPendingAuthorization(String refPrefix, int iterationNo) {
        Long authId = jdbcTemplate.execute((java.sql.Connection connection) -> {
            try (var statement = connection.prepareCall("""
                    BEGIN
                        INSERT INTO CORPAUTH (CR_BY, SERVICE_ID, BUSINESS_REF, AUTH_STATUS,
                            RULE_SL, DTL_SL, ITER_SL, COMP_STEPS, NXT_STEP, ACCOUNT_ID, AMOUNT)
                        VALUES (?, ?, ?, 'P', ?, ?, ?, 0, 1, ?, ?)
                        RETURNING AUTH_ID INTO ?;
                    END;
                    """)) {
                statement.setString(1, makerId);
                statement.setLong(2, serviceId);
                statement.setString(3, refPrefix + UUID.randomUUID());
                statement.setLong(4, ruleId);
                statement.setLong(5, slabId);
                statement.setInt(6, iterationNo);
                statement.setLong(7, accountId);
                statement.setBigDecimal(8, TEST_AMOUNT);
                statement.registerOutParameter(9, java.sql.Types.NUMERIC);
                statement.execute();
                return statement.getLong(9);
            }
        });
        assertNotNull(authId);
        jdbcTemplate.update("""
                INSERT INTO CORPAUTH_ITERATION (AUTH_ID, ITERATION_NO, ITERATION_STATUS)
                VALUES (?, ?, 'P')
                """, authId, iterationNo);
        return authId;
    }

    private long currentIterationId(long authId) {
        return jdbcTemplate.queryForObject("""
                SELECT ITERATION_ID FROM CORPAUTH_ITERATION
                WHERE AUTH_ID = ? AND ITERATION_STATUS IN ('P', 'Q')
                ORDER BY ITERATION_NO DESC FETCH FIRST 1 ROW ONLY
                """, Long.class, authId);
    }

    private String findEligibleChecker() {
        String checkerId = jdbcTemplate.queryForObject("""
                SELECT uar.USER_ID FROM USER_ACCOUNT_ROLE uar
                JOIN WORKFLOW_ROLE wr ON wr.ROLE_ID = uar.ROLE_ID
                JOIN USER_ENTITY ue ON ue.USER_ID = uar.USER_ID
                JOIN APP_USER u ON u.USER_ID = uar.USER_ID
                WHERE uar.ACCOUNT_ID = ? AND ue.ENTITY_ID = ?
                  AND uar.ACTIVE_FLAG = 'Y' AND ue.ACTIVE_FLAG = 'Y'
                  AND u.USER_STATUS = 'A' AND uar.USER_ID <> ?
                  AND wr.ROLE_CODE IN ('C', 'MC')
                ORDER BY uar.USER_ID FETCH FIRST 1 ROW ONLY
                """, String.class, accountId, entityId, makerId);
        assertNotNull(checkerId, "An eligible checker is required");
        return checkerId;
    }

    private long startApprovalAtStageOne(
            long authId,
            CheckerSession checker,
            String idempotencyPrefix) {

        long confirmId = ((Number) approvalConfirmationService.startApproval(
                checker.sessionId(), checker.token(), new ApproveRequest(
                        authId, idempotencyPrefix + UUID.randomUUID())).get("confirmId")).longValue();
        assertEquals(Boolean.TRUE, approvalStageOneService.verifyAndAdvance(
                confirmId, checker.sessionId(), checker.token(), null).get("successful"));
        return confirmId;
    }

    private ConcurrentActionResult executeApprovalWhileHoldingLock(
            long authId,
            long confirmId,
            CheckerSession checker,
            CountDownLatch locked,
            CountDownLatch release) {

        try {
            return new TransactionTemplate(transactionManager).execute(status -> {
                status.setRollbackOnly();
                jdbcTemplate.queryForObject(
                        "SELECT AUTH_ID FROM CORPAUTH WHERE AUTH_ID = ? FOR UPDATE",
                        Long.class,
                        authId);
                locked.countDown();
                boolean released;
                try {
                    released = release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return new ConcurrentActionResult(false, "INTERRUPTED");
                }
                if (!released) {
                    return new ConcurrentActionResult(false, "RELEASE_TIMEOUT");
                }
                Map<String, Object> result = approvalStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN));
                status.setRollbackOnly();
                return new ConcurrentActionResult(
                        Boolean.TRUE.equals(result.get("successful")),
                        String.valueOf(result.get("code")));
            });
        } catch (Exception exception) {
            return new ConcurrentActionResult(false, exception.getClass().getSimpleName());
        }
    }

    private ConcurrentActionResult executeConcurrentApproval(
            long confirmId,
            CheckerSession checker) {

        try {
            Map<String, Object> result = approvalStageTwoService.execute(confirmId, checker.sessionId(), checker.token(), pinProofs.authorize(confirmId, checker.sessionId(), checker.token(), VALID_TPIN));
            return new ConcurrentActionResult(
                    Boolean.TRUE.equals(result.get("successful")),
                    String.valueOf(result.get("code")));
        } catch (Exception exception) {
            return new ConcurrentActionResult(false, exception.getClass().getSimpleName());
        }
    }

    private UserSecurityState captureUserSecurityState(String userId) {
        Map<String, Object> user = jdbcTemplate.queryForMap("""
                SELECT USER_STATUS, FAILED_TPIN_ATTEMPTS, TPIN_HASH
                FROM APP_USER WHERE USER_ID = ?
                """, userId);
        Object failedAttempts = user.get("FAILED_TPIN_ATTEMPTS");
        return new UserSecurityState(
                (String) user.get("USER_STATUS"),
                failedAttempts == null ? 0 : ((Number) failedAttempts).intValue(),
                (String) user.get("TPIN_HASH"));
    }

    private void restoreUserSecurityState(String userId, UserSecurityState state) {
        jdbcTemplate.update("""
                UPDATE APP_USER
                SET USER_STATUS = ?, FAILED_TPIN_ATTEMPTS = ?, TPIN_HASH = ?
                WHERE USER_ID = ?
                """, state.userStatus(), state.failedAttempts(), state.tpinHash(), userId);
    }

    private void deleteAuthorizationFixture(long authId) {
        jdbcTemplate.update("DELETE FROM MC_POSTING_OUTBOX WHERE AUTH_ID=?", authId);
        jdbcTemplate.update("DELETE FROM POSTING_ATTEMPT WHERE AUTH_ID=?", authId);
        jdbcTemplate.update("DELETE FROM NOTIFICATION WHERE AUTH_ID = ?", authId);
        jdbcTemplate.update("""
                DELETE FROM CORPAUTHACTIONS WHERE ITERATION_ID IN (
                    SELECT ITERATION_ID FROM CORPAUTH_ITERATION WHERE AUTH_ID = ?
                )
                """, authId);
        jdbcTemplate.update("""
                DELETE FROM CORPAUTHQ WHERE ITERATION_ID IN (
                    SELECT ITERATION_ID FROM CORPAUTH_ITERATION WHERE AUTH_ID = ?
                )
                """, authId);
        jdbcTemplate.update("DELETE FROM PIN_CHALLENGE WHERE CONFIRM_ID IN (SELECT CONFIRM_ID FROM CONFIRM_REQUEST WHERE RELATED_AUTH_ID=?)", authId);
        jdbcTemplate.update("DELETE FROM CONFIRM_REQUEST WHERE RELATED_AUTH_ID = ?", authId);
        jdbcTemplate.update("DELETE FROM CORPAUTH_ITERATION WHERE AUTH_ID = ?", authId);
        jdbcTemplate.update("DELETE FROM CORPAUTH WHERE AUTH_ID = ?", authId);
    }

    private long createHigherApprovalRule() {
        Map<String, Object> sourceRule = jdbcTemplate.queryForMap("""
                SELECT SERVICE_ID, RULE_TYPE, MIN_APPROVERS
                FROM APPROVAL_RULE
                WHERE RULE_ID = ?
                """, ruleId);
        long higherRuleId = jdbcTemplate.queryForObject(
                "SELECT NVL(MAX(RULE_ID), 0) + 1 FROM APPROVAL_RULE", Long.class);
        jdbcTemplate.update("""
                INSERT INTO APPROVAL_RULE (
                    RULE_ID, SERVICE_ID, RULE_NAME, RULE_TYPE, MIN_APPROVERS, ACTIVE_FLAG
                ) VALUES (?, ?, ?, ?, ?, 'Y')
                """, higherRuleId,
                ((Number) sourceRule.get("SERVICE_ID")).longValue(),
                "T10 higher approval rule",
                (String) sourceRule.get("RULE_TYPE"),
                ((Number) sourceRule.get("MIN_APPROVERS")).intValue());
        jdbcTemplate.update("""
                INSERT INTO APPROVAL_RULE_STAGE (
                    RULE_ID, STAGE_ORDER, REQUIRED_ROLE, REQUIRED_COUNT
                )
                SELECT ?, STAGE_ORDER, REQUIRED_ROLE, REQUIRED_COUNT
                FROM APPROVAL_RULE_STAGE
                WHERE RULE_ID = ?
                """, higherRuleId, ruleId);
        return higherRuleId;
    }


    private static final class ForceRollback extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private ForceRollback() {
            super("Intentional rollback after acceptance assertions");
        }
    }
}
