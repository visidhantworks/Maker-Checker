WHENEVER SQLERROR EXIT SQL.SQLCODE
WHENEVER OSERROR EXIT FAILURE
-- Run as DBA in a PDB with CURRENT_SCHEMA=MAKER_CHECKER after V20261126_01.
-- Only WITHDRAW_REQUEST differs from V20261126_01; existing history is unchanged.
DECLARE
    N NUMBER;
BEGIN
    IF SYS_CONTEXT('USERENV','CURRENT_SCHEMA') <> 'MAKER_CHECKER'
       OR SYS_CONTEXT('USERENV','CON_NAME') IN ('CDB$ROOT','PDB$SEED') THEN
        RAISE_APPLICATION_ERROR(-20999,'Wrong schema or container for withdrawal policy migration');
    END IF;
    SELECT COUNT(*) INTO N FROM ALL_SOURCE
    WHERE OWNER='MAKER_CHECKER' AND NAME='MC_WORKFLOW_PKG' AND TYPE='PACKAGE BODY'
      AND TEXT LIKE '%FROM ENTITY_WORKFLOW_CONFIG%' AND LINE < 80;
    IF N=0 THEN
        RAISE_APPLICATION_ERROR(-20999,'Entity idle timeout migration is required');
    END IF;
END;
/
CREATE OR REPLACE PACKAGE BODY MC_WORKFLOW_PKG AS

    PROCEDURE VALIDATE_SESSION (
        p_session_id IN USER_SESSION.SESSION_ID%TYPE,
        p_user_id    OUT APP_USER.USER_ID%TYPE,
        p_channel    OUT USER_SESSION.CHANNEL%TYPE
    )
    IS
        v_entity_id           USER_SESSION.ENTITY_ID%TYPE;
        v_last_activity       USER_SESSION.LAST_ACTIVITY_AT%TYPE;
        v_expires_at          USER_SESSION.EXPIRES_AT%TYPE;
        v_absolute_expires_at USER_SESSION.ABSOLUTE_EXPIRES_AT%TYPE;
        v_session_status      USER_SESSION.SESSION_STATUS%TYPE;
        v_user_status         APP_USER.USER_STATUS%TYPE;
        v_idle_timeout        NUMBER;
    BEGIN
        SELECT s.USER_ID, s.CHANNEL, s.ENTITY_ID, s.LAST_ACTIVITY_AT,
               s.EXPIRES_AT, s.ABSOLUTE_EXPIRES_AT,
               s.SESSION_STATUS, u.USER_STATUS
          INTO p_user_id, p_channel, v_entity_id, v_last_activity,
               v_expires_at, v_absolute_expires_at,
               v_session_status, v_user_status
          FROM USER_SESSION s
          JOIN APP_USER u ON u.USER_ID = s.USER_ID
         WHERE s.SESSION_ID = p_session_id;

        IF v_session_status <> 'ACTIVE'
           OR v_user_status <> 'A'
           OR v_last_activity IS NULL
           OR v_expires_at IS NULL
           OR v_absolute_expires_at IS NULL
           OR SYSTIMESTAMP >= v_expires_at
           OR SYSTIMESTAMP >= v_absolute_expires_at
        THEN
            RAISE_APPLICATION_ERROR(-20001, 'SESSION_INVALID_OR_EXPIRED');
        END IF;

        SELECT TO_NUMBER(CONFIG_VALUE)
          INTO v_idle_timeout
          FROM ENTITY_WORKFLOW_CONFIG
         WHERE ENTITY_ID = v_entity_id
           AND CONFIG_KEY =
               CASE p_channel
                   WHEN 'MOBILE' THEN 'MOBILE_IDLE_TIMEOUT_MIN'
                   WHEN 'WEB'    THEN 'WEB_IDLE_TIMEOUT_MIN'
               END;

        IF v_idle_timeout IS NULL OR v_idle_timeout <= 0
           OR SYSTIMESTAMP >= v_last_activity + NUMTODSINTERVAL(v_idle_timeout, 'MINUTE')
        THEN
            RAISE_APPLICATION_ERROR(-20001, 'SESSION_INVALID_OR_EXPIRED');
        END IF;

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            RAISE_APPLICATION_ERROR(-20001, 'SESSION_INVALID_OR_EXPIRED');
    END VALIDATE_SESSION;


    PROCEDURE REQUIRE_ACCOUNT_ROLE(P_ACCOUNT NUMBER, P_ROLE VARCHAR2) IS
        V_ALLOWED NUMBER;
    BEGIN
        SELECT COUNT(*) INTO V_ALLOWED
        FROM CORPORATE_ACCOUNT C JOIN CORPORATE_ENTITY E ON E.ENTITY_ID=C.ENTITY_ID
        JOIN USER_ACCOUNT_ROLE L ON L.ACCOUNT_ID=C.ACCOUNT_ID
        JOIN WORKFLOW_ROLE W ON W.ROLE_ID=L.ROLE_ID
        WHERE C.ACCOUNT_ID=P_ACCOUNT AND C.ACTIVE_FLAG='Y' AND E.ACTIVE_FLAG='Y'
        AND E.ENTITY_ID=TO_NUMBER(SYS_CONTEXT('MC_TRUSTED_CTX','ENTITY_ID'))
        AND E.CUSTOMER_CODE=SYS_CONTEXT('MC_TRUSTED_CTX','CUSTOMER_CODE')
        AND L.USER_ID=SYS_CONTEXT('MC_TRUSTED_CTX','ACTOR_ID') AND L.ACTIVE_FLAG='Y'
        AND W.ROLE_CODE IN (P_ROLE,'MC');
        IF V_ALLOWED=0 THEN
            RAISE_APPLICATION_ERROR(-20110,'CURRENT_ACCOUNT_ROLE_AND_ENTITY_REQUIRED');
        END IF;
    END REQUIRE_ACCOUNT_ROLE;


    PROCEDURE CHECK_SEC10_MAKER (
        p_session_id IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id    IN CORPAUTH.AUTH_ID%TYPE
    )
    IS
        v_session_user_id APP_USER.USER_ID%TYPE;
        v_channel         USER_SESSION.CHANNEL%TYPE;
        v_actor_id        APP_USER.USER_ID%TYPE;
        v_context_session VARCHAR2(100);
        v_maker_id        CORPAUTH.CR_BY%TYPE;
        v_account_id      CORPAUTH.ACCOUNT_ID%TYPE;
    BEGIN
        VALIDATE_SESSION(
            p_session_id => p_session_id,
            p_user_id    => v_session_user_id,
            p_channel    => v_channel
        );

        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');
        v_context_session := SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID');

        IF v_actor_id IS NULL
           OR v_context_session IS NULL
           OR v_context_session <> TO_CHAR(p_session_id)
           OR v_actor_id <> v_session_user_id
        THEN
            RAISE_APPLICATION_ERROR(-20110, 'TRUSTED_SESSION_REQUIRED');
        END IF;

        SELECT CR_BY, ACCOUNT_ID
          INTO v_maker_id, v_account_id
          FROM CORPAUTH
         WHERE AUTH_ID = p_auth_id;

        IF v_actor_id = v_maker_id THEN
            RAISE_APPLICATION_ERROR(
                -20111, 'MAKER_CANNOT_AUTHORIZE_OWN_REQUEST'
            );
        END IF;

        REQUIRE_ACCOUNT_ROLE(v_account_id,'C');

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            RAISE_APPLICATION_ERROR(
                -20112, 'SESSION_OR_REQUEST_NOT_FOUND'
            );
    END CHECK_SEC10_MAKER;


    PROCEDURE NOT_IMPLEMENTED IS
    BEGIN
        RAISE_APPLICATION_ERROR(
            -20090, 'WORKFLOW_OPERATION_NOT_IMPLEMENTED'
        );
    END NOT_IMPLEMENTED;


    PROCEDURE SUBMIT_REQUEST (
        p_session_id      IN USER_SESSION.SESSION_ID%TYPE,
        p_service_id      IN SERVICES.SERVICE_ID%TYPE,
        p_account_id      IN CORPORATE_ACCOUNT.ACCOUNT_ID%TYPE,
        p_business_ref    IN CORPAUTH.BUSINESS_REF%TYPE,
        p_amount          IN CORPAUTH.AMOUNT%TYPE,
        p_idempotency_key IN VARCHAR2,
        p_auth_id         OUT CORPAUTH.AUTH_ID%TYPE
    )
    IS
        v_user_id          APP_USER.USER_ID%TYPE;
        v_channel          USER_SESSION.CHANNEL%TYPE;
        v_actor_id         VARCHAR2(100);
        v_context_session  VARCHAR2(100);
        v_entity_text      VARCHAR2(100);
        v_entity_id        CORPORATE_ACCOUNT.ENTITY_ID%TYPE;
        v_account_entity   CORPORATE_ACCOUNT.ENTITY_ID%TYPE;
        v_service_active   SERVICES.ACTIVE_FLAG%TYPE;
        v_auth_required    SERVICES.AUTH_REQUIRED%TYPE;
        v_rule_id          APPROVAL_RULE.RULE_ID%TYPE;
        v_slab_id          APPROVAL_RULE_SLAB.SLAB_ID%TYPE;
        v_match_count      NUMBER;
        v_role_count       NUMBER;
        v_iteration_id     CORPAUTH_ITERATION.ITERATION_ID%TYPE;
        v_stage_order      APPROVAL_RULE_STAGE.STAGE_ORDER%TYPE;
        v_required_role    APPROVAL_RULE_STAGE.REQUIRED_ROLE%TYPE;
        v_required_count   APPROVAL_RULE_STAGE.REQUIRED_COUNT%TYPE;
        v_assigned_count   NUMBER;
        v_checker_id       APP_USER.USER_ID%TYPE;
        v_stage_found      BOOLEAN := FALSE;
    BEGIN
        SAVEPOINT submit_request_start;

        -- Validate required inputs.
        IF p_session_id IS NULL
           OR p_service_id IS NULL
           OR p_account_id IS NULL
           OR p_amount IS NULL
           OR p_amount < 0
           OR p_business_ref IS NULL
           OR LENGTH(TRIM(p_business_ref)) = 0
           OR p_idempotency_key IS NULL
           OR LENGTH(TRIM(p_idempotency_key)) = 0
        THEN
            RAISE_APPLICATION_ERROR(-20200, 'INVALID_SUBMISSION_INPUT');
        END IF;

        -- Validate the session using the existing package logic.
        VALIDATE_SESSION(
            p_session_id => p_session_id,
            p_user_id    => v_user_id,
            p_channel    => v_channel
        );

        -- Require trusted context established by
        -- MC_SESSION_SECURITY_PKG.ESTABLISH_CONTEXT.
        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');
        v_context_session := SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID');
        v_entity_text := SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID');

        IF v_actor_id IS NULL
           OR v_context_session IS NULL
           OR v_entity_text IS NULL
           OR v_actor_id <> v_user_id
           OR v_context_session <> TO_CHAR(p_session_id)
        THEN
            RAISE_APPLICATION_ERROR(-20110, 'TRUSTED_SESSION_REQUIRED');
        END IF;

        v_entity_id := TO_NUMBER(v_entity_text);

        -- The account must be active and belong to this session's entity.
        SELECT ENTITY_ID
          INTO v_account_entity
          FROM CORPORATE_ACCOUNT
         WHERE ACCOUNT_ID = p_account_id
           AND ACTIVE_FLAG = 'Y';

        IF v_account_entity <> v_entity_id THEN
            RAISE_APPLICATION_ERROR(-20201, 'ACCOUNT_ENTITY_MISMATCH');
        END IF;

        -- The service must be active and require authorization.
        SELECT ACTIVE_FLAG, AUTH_REQUIRED
          INTO v_service_active, v_auth_required
          FROM SERVICES
         WHERE SERVICE_ID = p_service_id;

        IF v_service_active <> 'Y' OR v_auth_required <> 'Y' THEN
            RAISE_APPLICATION_ERROR(
                -20202, 'SERVICE_INACTIVE_OR_AUTH_NOT_REQUIRED'
            );
        END IF;

        -- The maker must have an active M or MC role for this account.
        SELECT COUNT(*)
          INTO v_role_count
          FROM USER_ACCOUNT_ROLE uar
          JOIN WORKFLOW_ROLE wr
            ON wr.ROLE_ID = uar.ROLE_ID
         WHERE uar.USER_ID = v_user_id
           AND uar.ACCOUNT_ID = p_account_id
           AND uar.ACTIVE_FLAG = 'Y'
           AND wr.ROLE_CODE IN ('M', 'MC');

        IF v_role_count = 0 THEN
            RAISE_APPLICATION_ERROR(
                -20203, 'ACTIVE_MAKER_ROLE_REQUIRED'
            );
        END IF;

        -- Resolve exactly one active rule and slab for the service,
        -- account, and amount.
        SELECT COUNT(*)
          INTO v_match_count
          FROM APPROVAL_RULE r
          JOIN APPROVAL_RULE_SLAB s
            ON s.RULE_ID = r.RULE_ID
         WHERE r.SERVICE_ID = p_service_id
           AND r.ACTIVE_FLAG = 'Y'
           AND s.ACCOUNT_ID = p_account_id
           AND s.ACTIVE_FLAG = 'Y'
           AND p_amount >= s.MIN_AMOUNT
           AND (s.MAX_AMOUNT IS NULL OR p_amount <= s.MAX_AMOUNT);

        IF v_match_count = 0 THEN
            RAISE_APPLICATION_ERROR(-20204, 'NO_ACTIVE_APPROVAL_SLAB');
        ELSIF v_match_count > 1 THEN
            RAISE_APPLICATION_ERROR(-20205, 'AMBIGUOUS_APPROVAL_SLAB');
        END IF;

        SELECT r.RULE_ID, s.SLAB_ID
          INTO v_rule_id, v_slab_id
          FROM APPROVAL_RULE r
          JOIN APPROVAL_RULE_SLAB s
            ON s.RULE_ID = r.RULE_ID
         WHERE r.SERVICE_ID = p_service_id
           AND r.ACTIVE_FLAG = 'Y'
           AND s.ACCOUNT_ID = p_account_id
           AND s.ACTIVE_FLAG = 'Y'
           AND p_amount >= s.MIN_AMOUNT
           AND (s.MAX_AMOUNT IS NULL OR p_amount <= s.MAX_AMOUNT);

        -- Create the pending authorization.
        INSERT INTO CORPAUTH (
            CR_BY,
            SERVICE_ID,
            BUSINESS_REF,
            AUTH_STATUS,
            RULE_SL,
            DTL_SL,
            ITER_SL,
            COMP_STEPS,
            NXT_STEP,
            ACCOUNT_ID,
            AMOUNT
        )
        VALUES (
            v_user_id,
            p_service_id,
            TRIM(p_business_ref),
            'P',
            v_rule_id,
            v_slab_id,
            1,
            0,
            1,
            p_account_id,
            p_amount
        )
        RETURNING AUTH_ID INTO p_auth_id;

        -- Create iteration 1.
        INSERT INTO CORPAUTH_ITERATION (
            AUTH_ID,
            ITERATION_NO,
            ITERATION_STATUS
        )
        VALUES (
            p_auth_id,
            1,
            'P'
        )
        RETURNING ITERATION_ID INTO v_iteration_id;

        MC_RULE_ENGINE.BUILD_QUEUE(p_auth_id, v_iteration_id);

    EXCEPTION
        WHEN OTHERS THEN
            ROLLBACK TO submit_request_start;
            RAISE;
    END SUBMIT_REQUEST;


    PROCEDURE APPROVE_REQUEST(p_session_id IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id IN CORPAUTH.AUTH_ID%TYPE, p_idempotency_key IN VARCHAR2)
    IS BEGIN
        CHECK_SEC10_MAKER(p_session_id,p_auth_id);
        IF p_idempotency_key IS NULL THEN RAISE_APPLICATION_ERROR(-20118,'IDEMPOTENCY_KEY_REQUIRED'); END IF;
        MC_RULE_ENGINE.APPROVE(p_auth_id,p_session_id);
    END APPROVE_REQUEST;

    PROCEDURE REJECT_REQUEST (
        p_session_id      IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id         IN CORPAUTH.AUTH_ID%TYPE,
        p_remarks         IN VARCHAR2,
        p_idempotency_key IN VARCHAR2
    )
    IS
        v_actor_id       APP_USER.USER_ID%TYPE;
        v_channel        USER_SESSION.CHANNEL%TYPE;
        v_auth_status    CORPAUTH.AUTH_STATUS%TYPE;
        v_current_stage  CORPAUTH.NXT_STEP%TYPE;
        v_iteration_id   CORPAUTH_ITERATION.ITERATION_ID%TYPE;
        v_queue_id       CORPAUTHQ.QUEUE_ID%TYPE;
    BEGIN
        SAVEPOINT reject_request_start;

        -- Validate session and prevent maker self-authorization.
        CHECK_SEC10_MAKER(p_session_id, p_auth_id);

        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');

        -- Validate required remarks (10-500 characters).
        IF p_remarks IS NULL
           OR LENGTH(TRIM(p_remarks)) < 10
           OR LENGTH(TRIM(p_remarks)) > 500
        THEN
            RAISE_APPLICATION_ERROR(
                -20120,
                'REJECTION_REMARKS_MUST_BE_10_TO_500_CHARACTERS'
            );
        END IF;

        IF p_idempotency_key IS NULL
           OR LENGTH(TRIM(p_idempotency_key)) = 0
        THEN
            RAISE_APPLICATION_ERROR(
                -20118,
                'IDEMPOTENCY_KEY_REQUIRED'
            );
        END IF;

        -- Lock the request and ensure it is pending.
        SELECT AUTH_STATUS, NXT_STEP
          INTO v_auth_status, v_current_stage
          FROM CORPAUTH
         WHERE AUTH_ID = p_auth_id
           FOR UPDATE;

        IF v_auth_status <> 'P' THEN
            RAISE_APPLICATION_ERROR(-20117, 'REQUEST_NOT_PENDING');
        END IF;

        -- Locate the latest iteration.
        SELECT ITERATION_ID
          INTO v_iteration_id
          FROM CORPAUTH_ITERATION
         WHERE AUTH_ID = p_auth_id
           AND ITERATION_NO = (
               SELECT MAX(ITERATION_NO)
                 FROM CORPAUTH_ITERATION
                WHERE AUTH_ID = p_auth_id
           )
           AND ITERATION_STATUS = 'P';

        -- SEC-11: the actor must have a pending assignment
        -- for this request's current approval stage.
        SELECT QUEUE_ID
          INTO v_queue_id
          FROM CORPAUTHQ
         WHERE ITERATION_ID = v_iteration_id
           AND CHECKER_ID = v_actor_id
           AND (STAGE_ORDER = v_current_stage OR EXISTS (
               SELECT 1 FROM MC_ITERATION_STAGE S WHERE S.ITERATION_ID=v_iteration_id
                 AND S.STAGE_ORDER=CORPAUTHQ.STAGE_ORDER AND S.ORDERED_FLAG='N'))
           AND QUEUE_STATUS = 'P'
           AND ROWNUM=1
           FOR UPDATE NOWAIT;

        -- Obtain the channel from the validated session.
        SELECT CHANNEL
          INTO v_channel
          FROM USER_SESSION
         WHERE SESSION_ID = p_session_id
           AND USER_ID = v_actor_id
           AND SESSION_STATUS = 'ACTIVE';

        -- Reject the request and clear pending assignments.
        UPDATE CORPAUTH
           SET AUTH_STATUS = 'R'
         WHERE AUTH_ID = p_auth_id;

        UPDATE CORPAUTHQ
           SET QUEUE_STATUS = 'X',
               ACTED_AT = SYSTIMESTAMP
         WHERE ITERATION_ID = v_iteration_id
           AND QUEUE_STATUS = 'P';

        -- Record the rejection action.
        INSERT INTO CORPAUTHACTIONS (
            ITERATION_ID, ACTOR_ID, ACTION_CODE,
            REMARKS, CHANNEL
        )
        VALUES (
            v_iteration_id, v_actor_id, 'R',
            TRIM(p_remarks), v_channel
        );

        -- Append the audit event.
        INSERT INTO CORPAUTH_AUDIT (
            ITERATION_ID, ACTOR_ID, ACTION_CODE,
            REMARKS, CHANNEL, SESSION_ID_HASH
        )
        VALUES (
            v_iteration_id,
            v_actor_id,
            'R',
            TRIM(p_remarks),
            v_channel,
            STANDARD_HASH(TO_CHAR(p_session_id), 'SHA256')
        );

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            ROLLBACK TO reject_request_start;
            RAISE_APPLICATION_ERROR(
                -20121,
                'REQUEST_ITERATION_OR_PENDING_CHECKER_ASSIGNMENT_NOT_FOUND'
            );
        WHEN OTHERS THEN
            ROLLBACK TO reject_request_start;
            RAISE;
    END REJECT_REQUEST;


    PROCEDURE RETURN_REQUEST (
        p_session_id      IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id         IN CORPAUTH.AUTH_ID%TYPE,
        p_remarks         IN VARCHAR2,
        p_idempotency_key IN VARCHAR2
    )
    IS
        v_actor_id       APP_USER.USER_ID%TYPE;
        v_channel        USER_SESSION.CHANNEL%TYPE;
        v_auth_status    CORPAUTH.AUTH_STATUS%TYPE;
        v_current_stage  CORPAUTH.NXT_STEP%TYPE;
        v_iteration_id   CORPAUTH_ITERATION.ITERATION_ID%TYPE;
        v_queue_id       CORPAUTHQ.QUEUE_ID%TYPE;
        v_iteration_no   CORPAUTH_ITERATION.ITERATION_NO%TYPE;
        v_max_iterations NUMBER;
    BEGIN
        SAVEPOINT return_request_start;

        -- Validate the session and prevent maker self-authorization.
        CHECK_SEC10_MAKER(p_session_id, p_auth_id);

        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');

        -- FSD: return remarks must contain 10-500 characters.
        IF p_remarks IS NULL
           OR LENGTH(TRIM(p_remarks)) < 10
           OR LENGTH(TRIM(p_remarks)) > 500
        THEN
            RAISE_APPLICATION_ERROR(
                -20122,
                'RETURN_REMARKS_MUST_BE_10_TO_500_CHARACTERS'
            );
        END IF;

        IF p_idempotency_key IS NULL
           OR LENGTH(TRIM(p_idempotency_key)) = 0
        THEN
            RAISE_APPLICATION_ERROR(
                -20118,
                'IDEMPOTENCY_KEY_REQUIRED'
            );
        END IF;

        -- Lock the request and ensure it is pending.
        SELECT AUTH_STATUS, NXT_STEP, ITER_SL
          INTO v_auth_status, v_current_stage, v_iteration_no
          FROM CORPAUTH
         WHERE AUTH_ID = p_auth_id
           FOR UPDATE;

        IF v_auth_status <> 'P' THEN
            RAISE_APPLICATION_ERROR(-20117, 'REQUEST_NOT_PENDING');
        END IF;

        -- Locate the current pending iteration.
        SELECT ITERATION_ID
          INTO v_iteration_id
          FROM CORPAUTH_ITERATION
         WHERE AUTH_ID = p_auth_id
           AND ITERATION_NO = v_iteration_no
           AND ITERATION_STATUS = 'P';

        -- SEC-11: only a checker assigned to this current stage
        -- may return the request.
        SELECT QUEUE_ID
          INTO v_queue_id
          FROM CORPAUTHQ
         WHERE ITERATION_ID = v_iteration_id
           AND CHECKER_ID = v_actor_id
           AND (STAGE_ORDER = v_current_stage OR EXISTS (
               SELECT 1 FROM MC_ITERATION_STAGE S WHERE S.ITERATION_ID=v_iteration_id
                 AND S.STAGE_ORDER=CORPAUTHQ.STAGE_ORDER AND S.ORDERED_FLAG='N'))
           AND QUEUE_STATUS = 'P'
           AND ROWNUM=1
           FOR UPDATE NOWAIT;

        -- Read the channel from the validated session.
        SELECT CHANNEL
          INTO v_channel
          FROM USER_SESSION
         WHERE SESSION_ID = p_session_id
           AND USER_ID = v_actor_id
           AND SESSION_STATUS = 'ACTIVE';

        -- Count configured iterations allowed for this workflow.
        SELECT TO_NUMBER(CONFIG_VALUE)
          INTO v_max_iterations
          FROM WORKFLOW_CONFIG
         WHERE CONFIG_KEY = 'MAX_ITERATIONS';

        -- The clock may cross the cutoff while the checker confirms or waits for a lock.
        UPDATE CORPAUTH
           SET AUTH_STATUS = CASE WHEN v_iteration_no >= v_max_iterations THEN 'R' ELSE 'Q' END
         WHERE AUTH_ID = p_auth_id
           AND (SCHEDULED_AT IS NULL OR SCHEDULED_AT > LOCALTIMESTAMP);

        IF SQL%ROWCOUNT <> 1 THEN
            RAISE_APPLICATION_ERROR(-20301, 'SCHEDULED_EXECUTION_DATE_PASSED');
        END IF;

        -- If this is the last allowed iteration, the FSD says
        -- the return must instead result in a system rejection.
        IF v_iteration_no >= v_max_iterations THEN

            UPDATE CORPAUTHQ
               SET QUEUE_STATUS = 'X',
                   ACTED_AT = SYSTIMESTAMP
             WHERE ITERATION_ID = v_iteration_id
               AND QUEUE_STATUS = 'P';

            INSERT INTO CORPAUTHACTIONS (
                ITERATION_ID, ACTOR_ID, ACTION_CODE,
                REMARKS, CHANNEL
            )
            VALUES (
                v_iteration_id, v_actor_id, 'R',
                'Maximum iterations reached. System rejection. '
                    || TRIM(p_remarks),
                v_channel
            );

            INSERT INTO CORPAUTH_AUDIT (
                ITERATION_ID, ACTOR_ID, ACTION_CODE,
                REMARKS, CHANNEL, SESSION_ID_HASH
            )
            VALUES (
                v_iteration_id, v_actor_id, 'R',
                'Maximum iterations reached. System rejection. '
                    || TRIM(p_remarks),
                v_channel,
                STANDARD_HASH(TO_CHAR(p_session_id), 'SHA256')
            );

        ELSE
            -- Clear all outstanding assignments for this iteration.
            UPDATE CORPAUTHQ
               SET QUEUE_STATUS = 'X',
                   ACTED_AT = SYSTIMESTAMP
             WHERE ITERATION_ID = v_iteration_id
               AND QUEUE_STATUS = 'P';

            -- Record the return action.
            INSERT INTO CORPAUTHACTIONS (
                ITERATION_ID, ACTOR_ID, ACTION_CODE,
                REMARKS, CHANNEL
            )
            VALUES (
                v_iteration_id, v_actor_id, 'Q',
                TRIM(p_remarks), v_channel
            );

            -- Append the return audit event.
            INSERT INTO CORPAUTH_AUDIT (
                ITERATION_ID, ACTOR_ID, ACTION_CODE,
                REMARKS, CHANNEL, SESSION_ID_HASH
            )
            VALUES (
                v_iteration_id,
                v_actor_id,
                'Q',
                TRIM(p_remarks),
                v_channel,
                STANDARD_HASH(TO_CHAR(p_session_id), 'SHA256')
            );
        END IF;

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            ROLLBACK TO return_request_start;
            RAISE_APPLICATION_ERROR(
                -20123,
                'REQUEST_ITERATION_QUEUE_OR_CONFIG_NOT_FOUND'
            );
        WHEN OTHERS THEN
            ROLLBACK TO return_request_start;
            RAISE;
    END RETURN_REQUEST;




    PROCEDURE RESUBMIT_REQUEST (
        p_session_id      IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id         IN CORPAUTH.AUTH_ID%TYPE,
        p_business_ref    IN CORPAUTH.BUSINESS_REF%TYPE,
        p_amount          IN CORPAUTH.AMOUNT%TYPE,
        p_idempotency_key IN VARCHAR2
    )
    IS
        v_actor_id        APP_USER.USER_ID%TYPE;
        v_session_user    APP_USER.USER_ID%TYPE;
        v_channel         USER_SESSION.CHANNEL%TYPE;
        v_context_session VARCHAR2(100);
        v_entity_context  VARCHAR2(100);

        v_maker_id        CORPAUTH.CR_BY%TYPE;
        v_auth_status     CORPAUTH.AUTH_STATUS%TYPE;
        v_account_id      CORPAUTH.ACCOUNT_ID%TYPE;
        v_service_id      CORPAUTH.SERVICE_ID%TYPE;
        v_old_iteration   CORPAUTH.ITER_SL%TYPE;
        v_old_business_ref CORPAUTH.BUSINESS_REF%TYPE;
        v_old_amount CORPAUTH.AMOUNT%TYPE;
        v_financial CHAR(1);
        v_service_active CHAR(1);
        v_auth_required CHAR(1);
        v_amount_editable CHAR(1);

        v_entity_id       CORPORATE_ACCOUNT.ENTITY_ID%TYPE;
        v_rule_id         APPROVAL_RULE.RULE_ID%TYPE;
        v_slab_id         APPROVAL_RULE_SLAB.SLAB_ID%TYPE;
        v_new_iteration_id CORPAUTH_ITERATION.ITERATION_ID%TYPE;

        v_max_iterations  NUMBER;
        v_required_count  NUMBER;
        v_role_id         WORKFLOW_ROLE.ROLE_ID%TYPE;
        v_stage_count     NUMBER := 0;
        v_assigned_count  NUMBER;
    BEGIN
        SAVEPOINT resubmit_request_start;

        -- Validate session expiry and retrieve its user/channel.
        VALIDATE_SESSION(
            p_session_id,
            v_session_user,
            v_channel
        );

        -- Require a matching trusted session context.
        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');
        v_context_session := SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID');
        v_entity_context := SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID');

        IF v_actor_id IS NULL
           OR v_context_session IS NULL
           OR v_context_session <> TO_CHAR(p_session_id)
           OR v_actor_id <> v_session_user
        THEN
            RAISE_APPLICATION_ERROR(-20110, 'TRUSTED_SESSION_REQUIRED');
        END IF;

        IF p_idempotency_key IS NULL
           OR LENGTH(TRIM(p_idempotency_key)) = 0
        THEN
            RAISE_APPLICATION_ERROR(-20118, 'IDEMPOTENCY_KEY_REQUIRED');
        END IF;

        IF p_amount IS NULL OR p_amount < 0 THEN
            RAISE_APPLICATION_ERROR(-20124, 'INVALID_RESUBMISSION_AMOUNT');
        END IF;

        -- Lock the request and retrieve its current state.
        SELECT CR_BY, AUTH_STATUS, ACCOUNT_ID, SERVICE_ID,
               ITER_SL, BUSINESS_REF, AMOUNT
          INTO v_maker_id, v_auth_status, v_account_id, v_service_id,
               v_old_iteration, v_old_business_ref, v_old_amount
          FROM CORPAUTH
         WHERE AUTH_ID = p_auth_id
           FOR UPDATE;

        -- Only the original maker may resubmit.
        IF v_actor_id <> v_maker_id THEN
            RAISE_APPLICATION_ERROR(
                -20125,
                'ONLY_ORIGINAL_MAKER_CAN_RESUBMIT'
            );
        END IF;

        -- Only returned requests may be resubmitted.
        IF v_auth_status <> 'Q' THEN
            RAISE_APPLICATION_ERROR(
                -20126,
                'REQUEST_NOT_IN_RETURNED_STATUS'
            );
        END IF;

        -- The trusted entity must match the account's entity.
        SELECT ENTITY_ID
          INTO v_entity_id
          FROM CORPORATE_ACCOUNT
         WHERE ACCOUNT_ID = v_account_id
           AND ACTIVE_FLAG = 'Y';

        IF v_entity_context IS NULL
           OR TO_NUMBER(v_entity_context) <> v_entity_id
        THEN
            RAISE_APPLICATION_ERROR(
                -20127,
                'ENTITY_ACCOUNT_MISMATCH'
            );
        END IF;

        REQUIRE_ACCOUNT_ROLE(v_account_id,'M');

        -- Confirm the maker still has an active entity assignment.
        DECLARE
            v_entity_assignment_count NUMBER;
        BEGIN
            SELECT COUNT(*)
              INTO v_entity_assignment_count
              FROM USER_ENTITY
             WHERE USER_ID = v_actor_id
               AND ENTITY_ID = v_entity_id
               AND ACTIVE_FLAG = 'Y';

            IF v_entity_assignment_count = 0 THEN
                RAISE_APPLICATION_ERROR(
                    -20128,
                    'MAKER_ENTITY_ASSIGNMENT_INACTIVE'
                );
            END IF;
        END;

        IF TRIM(p_business_ref) IS NOT NULL
           AND (v_old_business_ref IS NULL OR TRIM(p_business_ref) <> v_old_business_ref)
        THEN
            RAISE_APPLICATION_ERROR(-20306, 'RESUBMIT_REFERENCE_NOT_EDITABLE');
        END IF;

        SELECT S.FINANCIAL_FLAG, S.ACTIVE_FLAG, S.AUTH_REQUIRED, NVL(P.AMOUNT_EDITABLE, S.FINANCIAL_FLAG)
          INTO v_financial, v_service_active, v_auth_required, v_amount_editable
          FROM SERVICES S LEFT JOIN MC_SERVICE_RESUBMIT_POLICY P ON P.SERVICE_ID = S.SERVICE_ID
         WHERE S.SERVICE_ID = v_service_id;

        IF v_service_active <> 'Y' OR v_auth_required <> 'Y' THEN
            RAISE_APPLICATION_ERROR(-20307, 'RESUBMIT_SERVICE_UNAVAILABLE');
        END IF;
        IF p_amount = 0 AND v_financial = 'Y' THEN
            RAISE_APPLICATION_ERROR(-20124, 'INVALID_RESUBMISSION_AMOUNT');
        END IF;
        IF p_amount <> v_old_amount AND v_amount_editable <> 'Y' THEN
            RAISE_APPLICATION_ERROR(-20305, 'RESUBMIT_AMOUNT_NOT_EDITABLE');
        END IF;

        -- Enforce the configured maximum iteration count.
        SELECT TO_NUMBER(CONFIG_VALUE)
          INTO v_max_iterations
          FROM WORKFLOW_CONFIG
         WHERE CONFIG_KEY = 'MAX_ITERATIONS';

        IF v_old_iteration >= v_max_iterations THEN
            RAISE_APPLICATION_ERROR(
                -20129,
                'MAXIMUM_ITERATIONS_REACHED'
            );
        END IF;

        -- Re-evaluate the active rule and amount slab.
        SELECT R.RULE_ID, S.SLAB_ID
          INTO v_rule_id, v_slab_id
          FROM APPROVAL_RULE R
          JOIN APPROVAL_RULE_SLAB S
            ON S.RULE_ID = R.RULE_ID
         WHERE R.SERVICE_ID = v_service_id
           AND R.ACTIVE_FLAG = 'Y'
           AND S.ACCOUNT_ID = v_account_id
           AND S.ACTIVE_FLAG = 'Y'
           AND p_amount >= S.MIN_AMOUNT
           AND (S.MAX_AMOUNT IS NULL OR p_amount <= S.MAX_AMOUNT);

        -- Create a new iteration; retain the previous iteration's records.
        INSERT INTO CORPAUTH_ITERATION (
            AUTH_ID, ITERATION_NO, ITERATION_STATUS
        )
        VALUES (
            p_auth_id, v_old_iteration + 1, 'P'
        )
        RETURNING ITERATION_ID INTO v_new_iteration_id;

        -- Update the parent request with the recalculated rule/slab.
        UPDATE CORPAUTH
           SET AMOUNT = p_amount,
               RULE_SL = v_rule_id,
               DTL_SL = v_slab_id,
               ITER_SL = v_old_iteration + 1,
               COMP_STEPS = 0,
               NXT_STEP = 1,
               AUTH_STATUS = 'P'
         WHERE AUTH_ID = p_auth_id;

        MC_RULE_ENGINE.BUILD_QUEUE(p_auth_id, v_new_iteration_id);

        -- Record the resubmission event.
        INSERT INTO CORPAUTHACTIONS (
            ITERATION_ID, ACTOR_ID, ACTION_CODE, CHANNEL, REMARKS
        )
        VALUES (
            v_new_iteration_id,
            v_actor_id,
            'T',
            v_channel,
            'Request resubmitted'
        );

        INSERT INTO CORPAUTH_AUDIT (
            ITERATION_ID, ACTOR_ID, ACTION_CODE,
            CHANNEL, SESSION_ID_HASH, REMARKS
        )
        VALUES (
            v_new_iteration_id,
            v_actor_id,
            'T',
            v_channel,
            STANDARD_HASH(TO_CHAR(p_session_id), 'SHA256'),
            'Request resubmitted'
        );

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            ROLLBACK TO resubmit_request_start;
            RAISE_APPLICATION_ERROR(
                -20132,
                'REQUEST_RULE_SLAB_STAGE_ROLE_OR_SESSION_NOT_FOUND'
            );
        WHEN TOO_MANY_ROWS THEN
            ROLLBACK TO resubmit_request_start;
            RAISE_APPLICATION_ERROR(
                -20133,
                'MULTIPLE_ACTIVE_RULES_OR_SLABS_MATCH'
            );
        WHEN OTHERS THEN
            ROLLBACK TO resubmit_request_start;
            RAISE;
    END RESUBMIT_REQUEST;



    PROCEDURE WITHDRAW_REQUEST (
        p_session_id      IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id         IN CORPAUTH.AUTH_ID%TYPE,
        p_idempotency_key IN VARCHAR2
    )
    IS
        v_actor_id       USER_SESSION.USER_ID%TYPE;
        v_session_user   USER_SESSION.USER_ID%TYPE;
        v_channel        USER_SESSION.CHANNEL%TYPE;
        v_context_actor  USER_SESSION.USER_ID%TYPE;
        v_context_session USER_SESSION.SESSION_ID%TYPE;
        v_context_entity USER_SESSION.ENTITY_ID%TYPE;

        v_maker_id       CORPAUTH.CR_BY%TYPE;
        v_auth_status    CORPAUTH.AUTH_STATUS%TYPE;
        v_account_id     CORPAUTH.ACCOUNT_ID%TYPE;
        v_entity_id      CORPORATE_ACCOUNT.ENTITY_ID%TYPE;
        v_iteration_id   CORPAUTH_ITERATION.ITERATION_ID%TYPE;
        v_iteration_no   CORPAUTH_ITERATION.ITERATION_NO%TYPE;
        v_prior_approval NUMBER;
    BEGIN
        SAVEPOINT withdraw_request_start;

        VALIDATE_SESSION(
            p_session_id,
            v_session_user,
            v_channel
        );

        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');

        v_context_session :=
            SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID');

        v_context_entity :=
            SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID');

        IF v_actor_id IS NULL
           OR TO_CHAR(v_actor_id) <> TO_CHAR(v_session_user)
           OR TO_CHAR(v_context_session) <> TO_CHAR(p_session_id)
        THEN
            RAISE_APPLICATION_ERROR(
                -20141,
                'WITHDRAW_SESSION_CONTEXT_MISMATCH'
            );
        END IF;

        IF p_idempotency_key IS NULL
           OR LENGTH(TRIM(p_idempotency_key)) = 0
        THEN
            RAISE_APPLICATION_ERROR(
                -20142,
                'IDEMPOTENCY_KEY_REQUIRED'
            );
        END IF;

        SELECT CR_BY, AUTH_STATUS, ACCOUNT_ID
          INTO v_maker_id, v_auth_status, v_account_id
          FROM CORPAUTH
         WHERE AUTH_ID = p_auth_id
           FOR UPDATE;

        IF v_actor_id <> v_maker_id THEN
            RAISE_APPLICATION_ERROR(
                -20143,
                'ONLY_MAKER_CAN_WITHDRAW'
            );
        END IF;

        IF v_auth_status <> 'Q' THEN
            RAISE_APPLICATION_ERROR(
                -20144,
                'WITHDRAW_ALLOWED_ONLY_FOR_RETURNED_REQUEST'
            );
        END IF;

        SELECT ENTITY_ID
          INTO v_entity_id
          FROM CORPORATE_ACCOUNT
         WHERE ACCOUNT_ID = v_account_id
           AND ACTIVE_FLAG = 'Y';

        IF TO_CHAR(v_context_entity) <> TO_CHAR(v_entity_id) THEN
            RAISE_APPLICATION_ERROR(
                -20145,
                'REQUEST_ENTITY_MISMATCH'
            );
        END IF;

        REQUIRE_ACCOUNT_ROLE(v_account_id,'M');

        -- The authorization lock above also protects decisions and resubmissions.
        SELECT COUNT(*) INTO v_prior_approval
          FROM CORPAUTH_ITERATION i
         WHERE i.AUTH_ID = p_auth_id
           AND (EXISTS (
                    SELECT 1 FROM CORPAUTHACTIONS a
                     WHERE a.ITERATION_ID = i.ITERATION_ID AND a.ACTION_CODE = 'A'
                ) OR EXISTS (
                    SELECT 1 FROM CORPAUTH_AUDIT a
                     WHERE a.ITERATION_ID = i.ITERATION_ID AND a.ACTION_CODE = 'A'
                ))
           AND ROWNUM = 1;

        IF v_prior_approval > 0 THEN
            RAISE_APPLICATION_ERROR(-20148, 'WITHDRAW_REFUSED_AFTER_APPROVAL');
        END IF;

        SELECT ITERATION_ID, ITERATION_NO
          INTO v_iteration_id, v_iteration_no
          FROM CORPAUTH_ITERATION
         WHERE AUTH_ID = p_auth_id
           AND ITERATION_NO = (
               SELECT MAX(ITERATION_NO)
                 FROM CORPAUTH_ITERATION
                WHERE AUTH_ID = p_auth_id
           )
           FOR UPDATE;

        UPDATE CORPAUTHQ
           SET QUEUE_STATUS = 'X',
               ACTED_AT = SYSTIMESTAMP
         WHERE ITERATION_ID = v_iteration_id
           AND QUEUE_STATUS = 'P';

        UPDATE CORPAUTH
           SET AUTH_STATUS = 'X'
         WHERE AUTH_ID = p_auth_id;

        INSERT INTO CORPAUTHACTIONS (
            ITERATION_ID,
            ACTOR_ID,
            ACTION_CODE,
            REMARKS,
            ACTION_AT,
            CHANNEL
        )
        VALUES (
            v_iteration_id,
            v_actor_id,
            'W',
            'Request withdrawn by maker',
            SYSTIMESTAMP,
            v_channel
        );

        INSERT INTO CORPAUTH_AUDIT (
            ITERATION_ID,
            ACTOR_ID,
            ACTION_CODE,
            REMARKS,
            CREATED_AT,
            CHANNEL,
            SESSION_ID_HASH
        )
        VALUES (
            v_iteration_id,
            v_actor_id,
            'W',
            'Request withdrawn by maker',
            SYSTIMESTAMP,
            v_channel,
            STANDARD_HASH(TO_CHAR(p_session_id), 'SHA256')
        );

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            ROLLBACK TO withdraw_request_start;
            RAISE_APPLICATION_ERROR(
                -20146,
                'REQUEST_ACCOUNT_OR_ITERATION_NOT_FOUND'
            );

        WHEN TOO_MANY_ROWS THEN
            ROLLBACK TO withdraw_request_start;
            RAISE_APPLICATION_ERROR(
                -20147,
                'WITHDRAW_REQUEST_DATA_INCONSISTENT'
            );

        WHEN OTHERS THEN
            ROLLBACK TO withdraw_request_start;
            RAISE;
    END WITHDRAW_REQUEST;




    PROCEDURE POST_CHAT_MESSAGE (
        p_session_id   IN USER_SESSION.SESSION_ID%TYPE,
        p_auth_id      IN CORPAUTH.AUTH_ID%TYPE,
        p_message_text IN VARCHAR2
    )
    IS
        v_actor_id        USER_SESSION.USER_ID%TYPE;
        v_session_user    USER_SESSION.USER_ID%TYPE;
        v_channel         USER_SESSION.CHANNEL%TYPE;
        v_context_session USER_SESSION.SESSION_ID%TYPE;
        v_context_entity  USER_SESSION.ENTITY_ID%TYPE;

        v_maker_id        CORPAUTH.CR_BY%TYPE;
        v_auth_status     CORPAUTH.AUTH_STATUS%TYPE;
        v_account_id      CORPAUTH.ACCOUNT_ID%TYPE;
        v_entity_id       CORPORATE_ACCOUNT.ENTITY_ID%TYPE;
        v_iteration_id    CORPAUTH_ITERATION.ITERATION_ID%TYPE;
        v_return_checker  CORPAUTHACTIONS.ACTOR_ID%TYPE;
        v_return_count    NUMBER;
        v_chat_count      NUMBER;
    BEGIN
        SAVEPOINT post_chat_message_start;

        VALIDATE_SESSION(
            p_session_id,
            v_session_user,
            v_channel
        );

        v_actor_id := SYS_CONTEXT('MC_TRUSTED_CTX', 'ACTOR_ID');
        v_context_session :=
            SYS_CONTEXT('MC_TRUSTED_CTX', 'SESSION_ID');
        v_context_entity :=
            SYS_CONTEXT('MC_TRUSTED_CTX', 'ENTITY_ID');

        IF v_actor_id IS NULL
           OR v_actor_id <> v_session_user
           OR TO_CHAR(v_context_session) <> TO_CHAR(p_session_id)
        THEN
            RAISE_APPLICATION_ERROR(
                -20151,
                'CHAT_SESSION_CONTEXT_MISMATCH'
            );
        END IF;

        IF p_message_text IS NULL
           OR LENGTH(TRIM(p_message_text)) < 1
           OR LENGTH(TRIM(p_message_text)) > 1000
        THEN
            RAISE_APPLICATION_ERROR(
                -20152,
                'CHAT_MESSAGE_LENGTH_INVALID'
            );
        END IF;

        SELECT CR_BY, AUTH_STATUS, ACCOUNT_ID
          INTO v_maker_id, v_auth_status, v_account_id
          FROM CORPAUTH
         WHERE AUTH_ID = p_auth_id
           FOR UPDATE;

        SELECT ENTITY_ID
          INTO v_entity_id
          FROM CORPORATE_ACCOUNT
         WHERE ACCOUNT_ID = v_account_id
           AND ACTIVE_FLAG = 'Y';

        IF TO_CHAR(v_context_entity) <> TO_CHAR(v_entity_id) THEN
            RAISE_APPLICATION_ERROR(
                -20153,
                'CHAT_REQUEST_ENTITY_MISMATCH'
            );
        END IF;

        IF v_actor_id=v_maker_id THEN
            REQUIRE_ACCOUNT_ROLE(v_account_id,'M');
        ELSE
            REQUIRE_ACCOUNT_ROLE(v_account_id,'C');
        END IF;

        SELECT ITERATION_ID
          INTO v_iteration_id
          FROM CORPAUTH_ITERATION
         WHERE AUTH_ID = p_auth_id
           AND ITERATION_NO = (
               SELECT MAX(ITERATION_NO)
                 FROM CORPAUTH_ITERATION
                WHERE AUTH_ID = p_auth_id
           )
           FOR UPDATE;

        IF v_auth_status = 'Q' THEN

            IF v_actor_id <> v_maker_id THEN

                SELECT COUNT(*)
                  INTO v_return_count
                  FROM CORPAUTHACTIONS
                 WHERE ITERATION_ID = v_iteration_id
                   AND ACTION_CODE = 'Q'
                   AND ACTOR_ID = v_actor_id;

                IF v_return_count = 0 THEN
                    RAISE_APPLICATION_ERROR(
                        -20154,
                        'ONLY_MAKER_OR_RETURNING_CHECKER_CAN_CHAT'
                    );
                END IF;
            END IF;

        ELSIF v_auth_status = 'P' THEN

            IF v_actor_id = v_maker_id THEN
                NULL;
            ELSE
                SELECT COUNT(*)
                  INTO v_chat_count
                  FROM CORPAUTHQ
                 WHERE ITERATION_ID = v_iteration_id
                   AND CHECKER_ID = v_actor_id
                   AND QUEUE_STATUS IN ('P', 'C');

                IF v_chat_count = 0 THEN
                    RAISE_APPLICATION_ERROR(
                        -20155,
                        'CHECKER_NOT_ASSIGNED_TO_CURRENT_ITERATION'
                    );
                END IF;
            END IF;

        ELSE
            RAISE_APPLICATION_ERROR(
                -20156,
                'CHAT_NOT_ALLOWED_FOR_REQUEST_STATUS'
            );
        END IF;

        INSERT INTO CORPAUTH_CHAT (
            ITERATION_ID,
            SENDER_ID,
            MESSAGE_TYPE,
            MESSAGE_TEXT,
            CREATED_AT,
            REQ_FROM,
            SESSION_ID_HASH
        )
        VALUES (
            v_iteration_id,
            v_actor_id,
            'CHAT',
            TRIM(p_message_text),
            SYSTIMESTAMP,
            v_channel,
            STANDARD_HASH(TO_CHAR(p_session_id), 'SHA256')
        );

    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            ROLLBACK TO post_chat_message_start;
            RAISE_APPLICATION_ERROR(
                -20157,
                'CHAT_REQUEST_ACCOUNT_OR_ITERATION_NOT_FOUND'
            );

        WHEN TOO_MANY_ROWS THEN
            ROLLBACK TO post_chat_message_start;
            RAISE_APPLICATION_ERROR(
                -20158,
                'CHAT_REQUEST_DATA_INCONSISTENT'
            );

        WHEN OTHERS THEN
            ROLLBACK TO post_chat_message_start;
            RAISE;
    END POST_CHAT_MESSAGE;

END MC_WORKFLOW_PKG;
/
DECLARE
    N NUMBER;
BEGIN
    SELECT COUNT(*) INTO N FROM ALL_OBJECTS
    WHERE OWNER='MAKER_CHECKER' AND OBJECT_NAME='MC_WORKFLOW_PKG'
      AND OBJECT_TYPE='PACKAGE BODY' AND STATUS='VALID';
    IF N<>1 THEN
        RAISE_APPLICATION_ERROR(-20999,'Withdrawal policy package body is invalid');
    END IF;
END;
/
