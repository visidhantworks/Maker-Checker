# FSD acceptance test matrix

This matrix maps the FSD's T-01–T-26 scenarios to the automated test evidence currently present in the project ZIP. It is deliberately conservative: `Partial` means related behavior has tests, but the complete FSD expected result is not proven. `Gap` means no direct acceptance test was identified in the reviewed test sources/reports. Do not treat this matrix as UAT sign-off.

Statuses below are a **review baseline**, not dynamically inferred by the report script. Update each row only after adding/running a test that asserts the scenario's complete expected result.

| FSD ID | Scenario | Baseline status | Test evidence / next action |
|---|---|---|---|
| T-01 | Submit request; one-approver slab creates one queue row and notifies checker | Gap | Add API-level submit test and assert queue + notification rows. |
| T-02 | Maker is also linked checker and is excluded from queue | Gap | Add queue membership test with maker-checker overlap. |
| T-03 | Maker cannot approve own request | Partial | Add explicit API-level self-approval negative test if not already asserted by existing controller tests. |
| T-04 | First of two required checkers approves; request remains pending | Gap | Add multi-stage approval test and assert remaining queue row. |
| T-05 | Ordered rule prevents second checker acting before first | Gap | Add API-level ordered-stage negative test. |
| T-06 | Return without remarks is refused | Partial | `ReturnConfirmationStageOneServiceTest`; verify API response and no state mutation. |
| T-07 | Return with remarks updates status, clears queue, notifies maker, adds chat, never calls CBS | Partial | `ReturnConfirmationStageTwoOracleIntegrationTest`; verify all listed side effects in one test. |
| T-08 | Maker chats while request is returned | Gap | Add ChatController/ChatService Oracle-backed integration test. |
| T-09 | Nonparticipant or closed-chat user cannot post | Gap | Add negative chat authorization test. |
| T-10 | Changed amount moves resubmission into higher slab and rebuilds queue | Partial | `ResubmitConfirmationStageTwoOracleIntegrationTest`; assert rule/slab/queue and iteration. |
| T-11 | Unchanged resubmission allowed, iteration increments, remarks required | Partial | Add/extend resubmit test to cover unchanged amount and blank remarks. |
| T-12 | Fifth return becomes rejection with system note | Gap | Add full return/resubmit lifecycle test to configured maximum. |
| T-13 | Concurrent checkers: only one action succeeds | Gap | Add concurrency test with two transactions/threads and assert one winner. |
| T-14 | Return after prior approval preserves audit and requires full approval in new iteration | Gap | Add multi-iteration audit/approval test. |
| T-15 | Rejection is final and resubmit is refused | Partial | `RejectConfirmationStageTwoOracleIntegrationTest`; assert later resubmit is rejected. |
| T-16 | Returned request expires and maker is notified | Gap | Add expiry job/service integration test with controllable clock if available. |
| T-17 | Maker withdraws returned request; cannot resubmit | Gap | Add withdraw API + subsequent resubmit negative test. |
| T-18 | Repeated wrong TPIN locks user and ends session | Partial | `TpinVerificationOracleIntegrationTest`; confirm both lock and session termination assertions. |
| T-19 | OTP generated for Approve cannot be used for Return | Partial | Extend OTP integration test to prove cross-action OTP rejection and no mutation. |
| T-20 | Replay of captured stage-two call is refused | Partial | Confirmation stage-two tests exist; ensure replay specifically tests duplicate/out-of-order call. |
| T-21 | Session expires between stage one and stage two; nothing saved | Partial | Add/verify explicit Oracle test for expiry between stages and unchanged DB state. |
| T-22 | Altered request key cannot expose another customer's data | Partial | Add API-level cross-customer access test and assert no data leakage. |
| T-23 | Script tags in chat rejected under SEC-21 | Gap | Add chat input validation/security test with malicious HTML/script payload. |
| T-24 | CBS down; authorization remains approved and can be retried | Partial | `PostingServiceOracleIntegrationTest`; confirm approved status remains A and retry/reconciliation behavior. |
| T-25 | CBS timeout retry does not double-post | Partial | Posting tests use a mock; prove stable idempotency key and document real-CBS idempotency/reconciliation dependency. |
| T-26 | Logs contain no TPIN, OTP, salt, hash, or session ID | Gap | Add log-capture security test for representative successful and failed flows. |

## Existing relevant test classes

- `ApprovalConfirmationStageTwoOracleIntegrationTest`
- `RejectConfirmationStageTwoOracleIntegrationTest`
- `ReturnConfirmationStageOneOracleIntegrationTest`
- `ReturnConfirmationStageTwoOracleIntegrationTest`
- `ResubmitConfirmationStageTwoOracleIntegrationTest`
- `TpinVerificationOracleIntegrationTest`
- `OtpChallengeOracleIntegrationTest`
- `PostingServiceOracleIntegrationTest`

## Run everything

From the project root:

```bash
./scripts/run-acceptance-tests.sh
```

The script runs `./mvnw clean verify`, then generates `target/acceptance-report.md` from Surefire XML. Oracle-backed tests require the configured Oracle database/container and schema to be available. The script does not claim missing acceptance scenarios passed; this matrix must be updated as scenario-specific tests are implemented.
