# RolloutGuard implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Release report v2 to stable cohorts and prove that measured regressions safely restore v1 across two applications.

**Architecture:** One Spring Boot control plane publishes immutable PostgreSQL snapshots. A plain Java SDK evaluates locally, and a controller uses completed outcomes to decide the next revision.

**Tech Stack:** Java 21+, Maven, JUnit, Spring MVC, Security, JDBC, Flyway, PostgreSQL, Testcontainers, Docker Compose, Java HTTP client, SSE, JMH and k6.

**Spec:** [Project requirements](../../../project-requirements.md) · [Weekly milestones and starter code](../../../implementation-plan.md)

## Global constraints

- Use local synthetic data. Scope every operation to authenticated tenant, project and environment. Keep reader and reporter credentials separate. Bind demo ports to loopback.
- Boolean flags start OFF. Allow direct targeting and enabling only in staging. Limit each environment to 100 unarchived flags, 256 KiB serialized configuration and one live rollout including paused.
- Keep Spring and JDBC out of the evaluator and SDK. Read one immutable snapshot per decision with zero evaluation I/O. The demo always supplies false.
- Preserve the exact six-field assignment and frozen `guard-v1` rules in §§5–10. Rollback changes only the affected flag at a higher revision. It affects new requests.
- Budget 13 hours a week for seven weeks, including setup already done. Record actuals. If behind, use HTTP scripts and defer dashboard polish, the provider and richer tracing before cutting core tests. Keep §15 integrations outside this release.

---

## How to work one chunk at a time

Continue at [**17A**](#17--publish-committed-hints). Each box is a stopping point. Read the named requirement and inspect the diff before checking a box. A letter describes a reviewable outcome, not a fixed duration. Repeat the red → green cycle for each case inside a larger chunk.

| Chunk | Finish when |
| --- | --- |
| A · Specify | Add the named failing test or reproduction. Run it and confirm the expected failure. A missing planned class is expected for a new module. Check that the named test actually runs once the class exists. The Maven filter allows upstream modules to have no matching tests. |
| B · Build | Make the smallest change that passes A. Rerun that test. |
| C · Challenge | Add the listed counterexample first, reproduce it, then fix it and rerun both cases. |
| D · Review | Run the check, inspect the stated evidence and review the diff. Commit just this task once green. |

Run from the repository root. Each task depends on the preceding tasks unless marked optional. Tasks 01–16 are complete. Commands referring to future modules and scripts become available in the task that introduces them.

- Java file paths use these package roots under `<module>/src/main/java/dev/delivery/`. Tests mirror them under `src/test/java/dev/delivery/`. A class name implies a file of the same name with the `.java` suffix.
- **E** = `evaluator` → `evaluator/`, **C** = `control-plane` → `controlplane/`, **S** = `sdk-java` → `sdk/`, **R** = `demo-reports` → `reports/`, **P** = `provider-openfeature` → `provider/`. Put each named test beside its subject in the mirrored test tree. SQL migrations live in `control-plane/src/main/resources/db/migration/`.
- Register each new module in the root POM and add its own POM before its first test. For database tests use real PostgreSQL via Testcontainers. For time boundaries inject a clock. For contention use two connections with barriers.
- Run the focused command printed under each Java task at A, B and C. At D check the full module with dependencies. For example, for task 01 run the following after reviewing new files.

```bash
./mvnw -B -pl evaluator -am verify
git status --short
git add evaluator/src/main/java/dev/delivery/evaluator/Cohort.java evaluator/src/test/java/dev/delivery/evaluator/CohortTest.java
git diff --cached --check
git diff --cached
git commit -m "feat: reproduce staging cohort assignments in Java"
```

At each weekly gate run `./mvnw -B verify` and demonstrate the stated behavior. Record the commit, command, actual result and time in the review log below. A passing unit test alone does not close a multi-module acceptance test.

| Week | Tasks | Demonstration |
| --- | --- | --- |
| [1 · Stable assignments and storage](#week-1--stable-assignments-and-storage) | 01–06 | Reproduce a staging assignment after restart and show a stored OFF flag returning false for both users. |
| [2 · Safe operator changes](#week-2--safe-operator-changes) | 07–10 | Race two edits, recover a lost receipt after a later edit and show the corresponding audit history. |
| [3 · Java SDK and report application](#week-3--java-sdk-and-report-application) | 11–14 | Switch a real report between generators, then disconnect configuration and demonstrate safe fallback at 60 seconds. |
| [4 · Manual rollout and distribution](#week-4--manual-rollout-and-distribution) | 15–19 | Start a live 10% rollout, drop updates, disable the flag and compare connected and isolated clients. |
| [5 · Trustworthy measurements](#week-5--trustworthy-measurements) | 20–24 | Replay the six policy fixtures and account for accepted, ignored and dropped observations separately. |
| [6 · Automated decisions and recovery](#week-6--automated-decisions-and-recovery) | 25–28 | Prove exactly one durable decision for a contested window and demonstrate healthy, failed and disconnected releases. |
| [7 · Release evidence](#week-7--release-evidence) | 29–33 | Reproduce the core from a clean checkout and distinguish measured results from targets and deferred P1 work. |

## Week 1 · Stable assignments and storage

### 01 · Compute a stable bucket

**Files** `evaluator` · Cohort and `CohortTest`

**Check** `./mvnw -B -pl evaluator -am -Dtest=CohortTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §5.3 · AT-06

- [x] **01A** Use the [first task and exact Java examples](../../../implementation-plan.md#first-two-hours). Run the baseline build, then assert `user-002` maps to 546. Confirm the missing `Cohort` failure.
- [x] **01B** Implement `bucket(tenant, project, environment, flagKey, salt, targetingKey) → int` with UTF-8, pipe separators and `crc.getValue() % 10_000L`.
- [x] **01C** Check all four vectors in order, 8376, 546, 2180 and 6199. Run twice in separate JVMs.
- [x] **01D** Show the exact bytes for the second user. Explain why a revision change cannot move them.

### 02 · Select users by percentage

**Files** `evaluator` · Cohort and `CohortTest`

**Check** `./mvnw -B -pl evaluator -am -Dtest=CohortTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §5.3 · AT-06

- [x] **02A** Use [starter task 2](../../../implementation-plan.md#first-two-hours). Assert `selected(999, 1000)` and reject `selected(1000, 1000)`.
- [x] **02B** Implement `selected(int bucket, int basisPoints) → boolean` with `bucket < basisPoints`.
- [x] **02C** Test thresholds 0 and 10,000. Reject buckets outside 0–9,999 and thresholds outside 0–10,000. Check nested membership across all buckets.
- [x] **02D** Show that user-003 joins at 25% while user-002 remains selected.

### 03 · Prove cross-language stability

**Files** `evaluator` · Cohort, `scripts/check-cohorts.py` and `CohortParityTest`

**Check** `./mvnw -B -pl evaluator -am -Dtest=CohortParityTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §5.3 · AT-07

- [x] **03A** Generate expected CSV rows for `user-001` through `user-10000` using Python `zlib.crc32(text.encode("utf-8")) % 10000` and the §5.3 prefix. Fail on a missing Java result.
- [x] **03B** Have the Java test export subject and bucket to `evaluator/target/cohorts.csv` using `Cohort.bucket`. Compare every row in order with the script.
- [x] **03C** Save the first output, rerun in another JVM and compare both outputs. Change one copied bucket and expect the script to report that subject.
- [x] **03D** Run `python3 scripts/check-cohorts.py evaluator/target/cohorts.csv`. Expect zero mismatches and 1,007, 2,526 and 5,045 selections at the three thresholds.

**Review of 01–03.** The exact UTF-8 input for user-002 is `acme|research|staging|report-v2|cohort-1|user-002` without a newline. Revision and percentage are absent, so the bucket stays 546. At 25% user-003 joins with bucket 2,180. Two JVM runs produced identical CSV files and Python matched all 10,000 rows. Changing bucket 546 to 547 in a copy correctly flagged user-002.

### 04 · Evaluate a Boolean flag

**Files** `evaluator` · FlagEvaluator, Snapshot, EvaluationContext, Decision and `FlagEvaluatorTest`

**Check** `./mvnw -B -pl evaluator -am -Dtest=FlagEvaluatorTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §5.1–5.2 · AT-03, AT-04, AT-06

- [x] **04A** Compare a missing key and OFF with default false. Assert `FLAG_NOT_FOUND` with no variation versus `STATIC` with control.
- [x] **04B** Implement `evaluate(Snapshot, String key, boolean fallback, EvaluationContext) → Decision`. Cover ON, OFF, exact subject or group match, and ROLLOUT via Cohort. Return reason, variation, revision, bucket and rollout metadata together.
- [x] **04C** Test both defaults, missing subject, malformed or duplicate groups, 11 context groups and invalid scope separators. Validate §5 lengths and case rules. Never randomize a missing key.
- [x] **04D** Preview a synthetic 10% snapshot for users 001 and 002. Only the second gets candidate. Verify no transport or Spring dependencies.

### 05 · Persist isolated environments

**Files** `control-plane` · storage/Bootstrap, `control-plane/pom.xml`, `compose.yaml`, `V1__configuration.sql` and `BootstrapTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=BootstrapTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §3.1, 11 · AT-01, AT-35

- [x] **05A** Start PostgreSQL in Testcontainers. Expect an empty revision 0 per fixture scope and fail on the missing schema.
- [x] **05B** Add JDBC, Flyway, PostgreSQL and test dependencies. Migrate environments, flags and snapshots per §11. Seed acme staging, acme demo-prod and orbit staging transactionally with insert-if-absent. Keep the smoke test runnable with its test database.
- [x] **05C** Seed twice around a saved staging edit. Restart against the same volume. Check no changed head, copied flags or duplicate revisions.
- [x] **05D** Run `docker compose up -d --wait` with a PostgreSQL health check. Query each scoped head and show distinct histories.

### 06 · Save and preview staging rules

**Files** `control-plane` · control/FlagRules, control/PreviewService, `control-plane/pom.xml` and `FlagRulesTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=FlagRulesTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §5, 8.2 · AT-01, AT-03, AT-04

- [x] **06A** Create report-v2 in a scoped fixture transaction and expect OFF for users 001 and 002 through the shared evaluator.
- [x] **06B** Depend on evaluator. Map scoped flag rows to an in-memory snapshot. Apply CREATE and TARGET inside the fixture transaction. Keep public writes disabled until task 09.
- [x] **06C** Target user-002 and a group. Reject duplicates, 51 subjects, 11 groups and edits to immutable salt or key. Check orbit still sees its own flags.
- [x] **06D** Roll back the fixture transaction. Confirm preview persisted no targeting context. Show the difference between OFF and a synthetic split.

**Week 1 review.** FlagEvaluatorTest covers static, targeted, missing and split decisions. BootstrapTest and a separate Compose restart confirmed that seeding preserves existing history. FlagRulesTest verifies OFF for both users, scoped targeting, read-only preview and fixture rollback. No management routes are exposed yet.

## Week 2 · Safe operator changes

### 07 · Authorize scoped access

**Files** `control-plane` · security/ScopeGrants, security/SecurityConfig, `control-plane/pom.xml`, `contracts/openapi.yaml` and `ScopeGrantsTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=ScopeGrantsTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §8.1, 13 · AT-01, AT-02

- [x] **07A** Use a staging credential against demo-prod and a reporter against control. Require denial before any lookup. Check anonymous access returns 401.
- [x] **07B** Add Spring Security and model the §13 grant matrix. Resolve tenant from authentication. Define the §8 prefix and GET control contract. Protect each route by default and preserve local health.
- [x] **07C** Test identical keys across both tenants, tenant overrides, revoked credentials and on-call limits. Preserve operator capacity when reporters saturate ingestion.
- [x] **07D** Compare the principal, permitted action and queried environment in each case without logging credentials.

### 08 · Compile a complete snapshot

**Files** `control-plane` · control/SnapshotCompiler, `contracts/snapshot.schema.json`, `contracts/staging.json` and `SnapshotCompilerTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=SnapshotCompilerTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §7.1 · AT-04, AT-05

- [x] **08A** Compile revision 0 with no flags and revision 2 with the §7.1 staging fixture. Assert deterministic bytes despite reversed input order.
- [x] **08B** Implement `compile(scope, revision, flags) → UTF-8 snapshot`. Sort deterministically, include schema and evaluation fields and exclude archived flags and operator metadata.
- [x] **08C** Reject the 101st live flag and a payload over 256 KiB before publication. Check equality at the limits and no head movement on rejection.
- [x] **08D** Validate fixture bytes against the schema. Show that an archived key stays reserved in storage.

### 09 · Commit one operator command

**Files** `control-plane` · control/CommandService, control/FlagRules, `V2__rollouts_and_history.sql` and `CommandServiceTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=CommandServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §8.2, 8.4, 12.1 · AT-03, AT-05, AT-16, AT-23, AT-24

- [x] **09A** Race two distinct commands from revision 7. Expect one revision 8 and one stale result. Create rollouts and its single-live index first because audit_events references it. Then add audit_events and command_receipts from §11.
- [x] **09B** Within one transaction authorize, lock the environment, compare the original receipt, check the expected head, apply rules, compile, persist head, snapshot, audit and receipt. Add staging ENABLE, DISABLE and OFF-only ARCHIVE.
- [x] **09C** Replay after another edit. Return the original receipt. Reject changed input or expected revision under the same key. Force audit insertion failure and verify full rollback.
- [x] **09D** Prove only one audit event per accepted edit. Check demo-prod rejects ENABLE and TARGET, and archived keys cannot be reused.

**Review of 07–09.** ScopeGrantsTest checks credentials, access and ingestion capacity. SnapshotCompilerTest checks schema, ordering and exact size limits. CommandServiceTest checks committed history, contention, replay, archival and rollback. ControlApiTest covers the corresponding management HTTP responses.

### 10 · Expose management HTTP operations

**Files** `control-plane` · control/ControlApi, control/AuditApi, `contracts/openapi.yaml` and `ControlApiTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=ControlApiTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §8, 13 · AT-01, AT-02, AT-03, AT-04, AT-05, AT-16, AT-23, AT-24

- [x] **10A** Exercise GET and PATCH `/control`, POST `/preview` and GET `/audit` with the §8.3 exchange. Assert a strong `"rev-N"` ETag and scoped receipt.
- [x] **10B** Wire CommandService and PreviewService. Require a strong If-Match, idempotency key and reason. Map §8.4 errors and bind audit cursors to scope, order and filters.
- [x] **10C** Test missing precondition 428, stale 412, conflicting reuse 409, malformed JSON 400 and over 16 KiB 413. Reject duplicate fields and cross-tenant cursors.
- [x] **10D** Replay the original PATCH after a later edit. Inspect unchanged current head, original receipt, redacted audit and zero writes from preview.

**Week 2 review.** Race two edits, recover a lost receipt after a later edit and show the corresponding audit history.

## Week 3 · Java SDK and report application

### 11 · Serve versioned configuration

**Files** `control-plane` · distribution/SnapshotApi, `contracts/openapi.yaml` and `SnapshotApiTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=SnapshotApiTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §7.1–7.2 · AT-02, AT-11, AT-12

- [x] **11A** Fetch GET `/snapshot` with an SDK reader. Expect 200, scoped revision 2, `ETag: "cfg-2"` and `Cache-Control: private, no-cache`.
- [x] **11B** Read the authoritative committed head. Return 304 only for a matching If-None-Match after authorization. Reuse compiled snapshot bytes.
- [x] **11C** Change the head on another replica. An old validator now gets 200. Deny a reporter and a reader from another environment.
- [x] **11D** Show the three responses 200 → 304 → 200. Explain why management and snapshot validators differ.

**Review of 10–11.** Two packaged control planes shared PostgreSQL. An edit through the first changed the second's response from 304 to 200 with a new configuration ETag. A rejected stale edit kept the old ETag. Both returned identical bytes for the same revision. The control ETag protects writes while the configuration ETag avoids downloading the same snapshot twice.

### 12 · Refresh a verified snapshot

**Files** `sdk-java` · SnapshotSync, VerifiedSnapshot and `SnapshotSyncTest`

**Check** `./mvnw -B -pl sdk-java -am -Dtest=SnapshotSyncTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §6.2, 7 · AT-12, AT-13, AT-14

- [x] **12A** Use a fake monotonic clock and scripted HTTP responses. Verify a failed refresh cannot extend a cached snapshot beyond 59,999 ms.
- [x] **12B** Add evaluator dependency. Validate the entire 200 before atomic replacement. Store request start time with the snapshot. Renew only on exact 304. Schedule one in-flight request every 15 seconds with up to 1 second jitter and bounded retry.
- [x] **12C** Test wrong scope, invalid schema, same revision with changed bytes, downgrade, orphan 304 and delayed success after close. On 401 or 403 clear state and validator immediately.
- [x] **12D** Show a slow request consumes freshness time. Demonstrate valid recovery after a transient failure and full restart after revocation.

### 13 · Evaluate locally through the SDK

**Files** `sdk-java` · FlagClient and `FlagClientTest`

**Check** `./mvnw -B -pl sdk-java -am -Dtest=FlagClientTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §6.1–6.2 · AT-08, AT-09, AT-12, AT-13, AT-14

- [x] **13A** Assert `booleanDetails(key, fallback, context)` returns immediately with NOT_READY before startup. Exercise both Boolean defaults.
- [x] **13B** Implement start, awaitReady, status, booleanDetails, booleanValue and close per §6. Load one VerifiedSnapshot and delegate to FlagEvaluator. Return STALE at 60,000 ms.
- [x] **13C** Suspend refresh, instrument HTTP, SQL and disk, then make 100,000 decisions. Swap two distinct snapshots concurrently. Reject mixed metadata. Close twice during refresh.
- [x] **13D** Show zero evaluation I/O, no leaked workers and CLOSED after a delayed response. Check status contains no credentials or targets.

**Review of 12–13.** SnapshotSyncTest checks the exact expiry boundary, validation and single-flight refresh. FlagClientTest exercises 100,000 calls with polling suspended, records file and socket events, counts fetches and races readers against 200 new revisions. The evaluator and SDK have no direct JDBC dependency. SdkIntegrationTest uses real HTTP and PostgreSQL to observe an edit, a matching 304 and revoked scope access.

### 14 · Serve both report versions

**Files** `demo-reports` · ReportApi, Generators, `demo-reports/src/main/resources/cloud-01.json`, `compose.yaml` and `ReportApiTest`

**Check** `./mvnw -B -pl demo-reports -am -Dtest=ReportApiTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §3.1, 6.1 · AT-33, AT-36

- [x] **14A** Pin the required report facts for a synthetic cloud-01 dataset. POST `/demo/reports` for user-002 and verify v1 with OFF.
- [x] **14B** Add Spring MVC and sdk-java. Evaluate once at entry with default false. Run exactly one generator, preserve required facts and expose generator, reason and revision in demo mode. Start two instances.
- [x] **14C** Change the snapshot while a request is running. Expect the original generator to finish. Reject unknown fixtures. Keep fault controls absent outside the demo profile.
- [x] **14D** Send the same request to both instances under OFF and staging ON. Compare facts and prove both switch without restarting.

**Week 3 review.** Switch a real report between generators, then disconnect configuration and demonstrate safe fallback at 60 seconds.

## Week 4 · Manual rollout and distribution

### 15 · Start one live release

**Files** `control-plane` · rollout/RolloutCommands, control/CommandService and `RolloutCommandsTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=RolloutCommandsTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §9, 11, 12 · AT-15, AT-21

- [x] **15A** Submit 100 simultaneous START commands with one key from OFF. Require one rollout UUID, one revision and identical receipts.
- [x] **15B** Use the single-live constraint from task 09. Route START through CommandService. Freeze guard-v1 at stage 0, epoch 1, threshold 1,000 and next window 0.
- [x] **15C** Try another start on a different flag in the same environment. Reject with 409. Reject an unsupported policy and START from TARGETED.
- [x] **15D** Compare row counts, receipts, change event and snapshot metadata. Confirm an independent environment can start.

### 16 · Pause, resume and recover manually

**Files** `control-plane` · rollout/RolloutCommands, control/ControlApi and `RolloutLifecycleTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=RolloutLifecycleTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §8.2, 9 · AT-21, AT-22

- [x] **16A** Pause a running release and assert unchanged bucket assignments, no measurement and a retained live slot.
- [x] **16B** Implement PAUSE, RESUME, ABORT and emergency DISABLE. Resume at the same stage with a new epoch, fresh clock and zero window cursor. End live releases on abort or disable.
- [x] **16C** Reject a mismatched rollout ID. Abort while paused and disable while running without telemetry. Confirm both publish OFF and release the slot.
- [x] **16D** Show revision and epoch before and after resume. Check on-call can pause and abort but cannot resume.

**Review of 14–16.** ReportApiTest switches two instances between versions and holds a v2 request open during a configuration change. RolloutCommandsTest sends 100 identical STARTs and checks one committed release. RolloutLifecycleTest verifies that pausing keeps assignments, resuming advances the epoch and disabling another flag preserves the live release. Follow the [manual rollout walkthrough](../../../README.md#try-a-manual-rollout) to compare the two report instances.

**Architecture review after Task 16.** The SDK and preview share strict snapshot decoding in `snapshot-wire`. Snapshot construction rejects more than one live rollout. V3 separates runtime grants from Flyway ownership. ConfigurationPublisher builds one new revision and writes the snapshot, head and audit event in the existing transaction. CommandService retains retry handling and the receipt. Regression tests cover restricted history writes, unknown fields, two live rollouts and the 101st flag.

### 17 · Publish committed hints

**Files** `control-plane` · distribution/RevisionWatcher, distribution/StreamApi and `RevisionWatcherTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=RevisionWatcherTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §7.2, 13 · AT-02, AT-10, AT-11, AT-23

- [ ] **17A** Write between initial GET and subscription. Assert GET `/stream` immediately announces the latest committed revision.
- [ ] **17B** Subscribe before head comparison. Poll subscribed heads on each replica every 500 ms. Emit §7.2 SSE frames, 10-second heartbeats and one bounded pending hint per subscriber.
- [ ] **17C** Reconnect with a stale or invalid cursor. Reauthorize and close revoked or persistently slow streams. Force task 09 audit failure and confirm no hint.
- [ ] **17D** Write on replica A and receive on B. Inspect the event for revision only and check an unauthorized scope is denied.

### 18 · Recover missed revisions

**Files** `sdk-java` · RevisionStream, SnapshotSync and `RevisionStreamTest`

**Check** `./mvnw -B -pl sdk-java -am -Dtest=RevisionStreamTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §7.2–7.3 · AT-10, AT-11

- [ ] **18A** Start at revision 2. Disconnect, publish 3 through 5 and reconnect. Assert one complete snapshot at 5, then ignore a late 3.
- [ ] **18B** Send Last-Event-ID from the applied revision. Coalesce hints, fetch conditionally, recheck pending work and reconnect after 30 seconds of silence.
- [ ] **18C** Drop every hint while keeping HTTP available. Verify polling catches up. Simulate a hint ahead of the database and bound retries.
- [ ] **18D** Count concurrent refreshes and require a maximum of one. Show no downgrade or renewal from heartbeats.

### 19 · Operate a live demo

**Files** `scripts/flags`, `scripts/dev-init`, `scripts/bootstrap`, `scripts/check-manual`, `compose.yaml`, `.env.example`, `.gitignore`

**Check** `./scripts/check-manual`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §3.2, 8, 16 · AT-21, AT-22, AT-33

- [ ] **19A** Write a shell check that starts at OFF, starts 10% and compares users 001 and 002 across two report instances. Expect v1 and v2 respectively.
- [ ] **19B** Generate ignored local credentials, build loopback containers, seed through Bootstrap and implement status, preview, edits, release controls and audit via authenticated HTTP. Require confirmation and reason for disable.
- [ ] **19C** Isolate one client from configuration only. Disable on the other. Require immediate v1 after applying OFF and fallback by age 60 seconds on the isolated client.
- [ ] **19D** Reconnect, verify both applied revisions and retain the audit trail. Add rollout history reads in task 26.

**Week 4 review.** Start a live 10% rollout, drop updates, disable the flag and compare connected and isolated clients.

## Week 5 · Trustworthy measurements

### 20 · Capture terminal outcomes

**Files** `demo-reports` · OutcomeReporter, ReportApi and `OutcomeReporterTest`

**Check** `./mvnw -B -pl demo-reports -am -Dtest=OutcomeReporterTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §10.1 · AT-27, AT-33

- [ ] **20A** With a blocked transport, finish a success, a failure and a 2,000 ms timeout. Assert one eligible outcome per request, including late completion after timeout.
- [ ] **20B** Time the chosen handler. Offer immutable decision metadata and duration to a 1,024-item queue without waiting. Use reporter credentials and retry the same event ID at most twice within five seconds.
- [ ] **20C** Fill the queue and assert prompt responses, visible drops and no fallback or paused evidence. Treat 202 as final. Stop the demo for investigation on material loss.
- [ ] **20D** Compare request totals with sent, pending and dropped counts. Inspect serialized events for absence of subject and report data.

### 21 · Accept each observation once

**Files** `control-plane` · observations/ObservationApi, observations/ObservationStore, `V3__observations.sql` and `ObservationApiTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=ObservationApiTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §10.1, 12.2 · AT-25, AT-26

- [ ] **21A** POST two concurrent identical `/observations` events. Expect one 201, one 200 and a single stored row.
- [ ] **21B** Validate reporter grant, 2 KiB limit, fields and referenced snapshot. Lock scoped rollout FOR SHARE. Check replay before eligibility. Insert with ON CONFLICT DO NOTHING RETURNING and reselect on collision.
- [ ] **21C** Reject conflicting duplicates, wrong arm, foreign scope and fabricated revisions. Return 202 for valid warm-up, old epoch or stopped release. Accept a valid older revision in the same epoch.
- [ ] **21D** Replay after pause. Check original acknowledgement and unchanged database receipt time. Verify no subject column.

### 22 · Close measurement windows

**Files** `control-plane` · observations/WindowQuery and `WindowQueryTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=WindowQueryTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §10.2, 11.2 · AT-26, AT-30

- [ ] **22A** Use epoch start 10:00:00 UTC. Place receipts just before 05 seconds, exactly at 05 and exactly at 35. Only the middle one belongs to window 0.
- [ ] **22B** Capture database time after locking. Query `[T + 5s + 30s*n, T + 35s + 30s*n)` by rollout and epoch. Return totals, errors and nearest-rank p95 per arm.
- [ ] **22C** Include timeouts, empty arms and a retry delivered later. Verify an empty p95 is undefined and a replay does not move windows.
- [ ] **22D** Compare SQL against hand-sorted durations using one-based rank `ceil(0.95 * count)`. Repeat at the next window boundary.

### 23 · Classify a closed window

**Files** `control-plane` · rollout/GuardV1 and `GuardV1Test`

**Check** `./mvnw -B -pl control-plane -am -Dtest=GuardV1Test -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §10.3–10.5 · AT-18, AT-19

- [ ] **23A** Parameterize all six §10.5 rows. Expect healthy, regression, regression, healthy, inconclusive, inconclusive in that order.
- [ ] **23B** Implement `classify(control, candidate)`. Require 50 per arm, then check baseline errors ≥5% or p95 ≥1,000 ms. Compare unrounded error gap ≥0.05 and latency ratio ≥1.5 with gap ≥100 ms.
- [ ] **23C** Probe 49 versus 50 samples, zero control latency, exact equality and simultaneous error and latency regressions. Retain both triggered checks.
- [ ] **23D** Show why 80 → 140 ms is healthy and 200 → 300 ms regresses. Check raw metrics and guard-v1 are available to persist.

### 24 · Choose the next action

**Files** `control-plane` · rollout/GuardV1 and `GuardActionTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=GuardActionTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §10.4 · AT-17, AT-18, AT-19, AT-27

- [ ] **24A** Feed two healthy windows, two regressions and three inconclusive windows separately. Expect advance, rollback and pause.
- [ ] **24B** Implement `decide(stage, previousTwo, current)` using adjacent windows of the same epoch. Hold otherwise. Warn on the first regression and complete after two healthy windows at stage 2.
- [ ] **24C** Test healthy → inconclusive → healthy and regression → healthy → regression. Both hold. Reset across resume and stage changes. With zero samples never promote.
- [ ] **24D** Replay six healthy windows across three epochs. Confirm actions HOLD, ADVANCE, HOLD, ADVANCE, HOLD, COMPLETE without database access.

**Week 5 review.** Replay the six policy fixtures and account for accepted, ignored and dropped observations separately.

## Week 6 · Automated decisions and recovery

### 25 · Commit a controller tick

**Files** `control-plane` · rollout/RolloutController, `V4__window_decisions.sql` and `RolloutControllerTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=RolloutControllerTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §9, 12.3 · AT-17, AT-18, AT-19, AT-20, AT-21, AT-22

- [ ] **25A** Migrate window_decisions with the §11 composite key. Seed closed windows and assert six healthy decisions complete the release with ON and no seventh comparison.
- [ ] **25B** Scan each second. Lock environment with SKIP LOCKED, then rollout and flag. Recheck state, epoch and cursor. Read database time and aggregate in a fresh statement. Persist GuardV1 evidence, transition and audit atomically.
- [ ] **25C** On HOLD increment only the cursor and record evidence. Advance with a fresh epoch. Pause on three inconclusive windows or ≥30 seconds overdue. Regress twice after an unrelated edit and verify only report-v2 switches OFF.
- [ ] **25D** Inspect ordered rows and revisions. Check paused, aborted and disabled releases cannot advance. Verify an open window never produces a decision.

### 26 · Explain a decision over HTTP

**Files** `control-plane` · rollout/HistoryApi, `contracts/openapi.yaml`, `scripts/flags` and `HistoryApiTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=HistoryApiTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §8.1, 10.4 · AT-01, AT-19, AT-32

- [ ] **26A** Request GET `/rollouts/{id}` and `/rollouts/{id}/windows` after rollback. Require linked policy, counts, durations, reasons, action and audit identity.
- [ ] **26B** Expose scoped history with cursor pagination in epoch and window order. Add history and windows reads to the operator script.
- [ ] **26C** Disable monitoring and repeat a rollout. Deny foreign IDs and cross-scope cursors. Verify the durable decision remains readable.
- [ ] **26D** Reconstruct the OFF revision from two windows and the audit event without consulting dashboards.

### 27 · Survive competing processes

**Files** `control-plane` · rollout/RolloutController, observations/ObservationStore and `ControllerRaceTest`

**Check** `./mvnw -B -pl control-plane -am -Dtest=ControllerRaceTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §12.3–12.4 · AT-20, AT-22, AT-28, AT-29, AT-30

- [ ] **27A** Use two real sessions and barriers at the same due window. Expect one committed decision and at most one publication.
- [ ] **27B** Recheck the cursor after locking, abandon duplicate attempts and bound transient deadlock or timeout retries to three with jitter. Re-read durable state after a restart.
- [ ] **27C** Stop a worker before and after commit. Hold a receiver transaction across close. Race DISABLE with advancement and test a full extra window of downtime.
- [ ] **27D** Show one observation counted once, no duplicate revision, PAUSED on the gap and no stale worker undoing an operator action.

### 28 · Reproduce three releases

**Files** `scripts/demo`, `scripts/check-demo`, `compose.yaml`, R Generators

**Check** `./scripts/check-demo`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §3, 10, 19.2 · AT-17, AT-19, AT-22, AT-27, AT-33, AT-36

- [ ] **28A** Write assertions for healthy → ON, failed → OFF and isolated → STALE then recovery. Require fresh rollout IDs and retained history.
- [ ] **28B** Implement `./scripts/demo healthy`, `rollback` and `disconnected` with sustained synthetic traffic. In demo mode only add 400 ms to v2 or fail each tenth candidate. Keep the fault active after OFF.
- [ ] **28C** Cut only the second client's configuration after the first regression. Check connected recovery and isolated expiry from the last verification start. Stop on material telemetry loss.
- [ ] **28D** Record raw timelines including warm-up and propagation. Allow at least 195 seconds for healthy progression and 65 seconds for rollback. Verify 100 new connected requests use v1.

**Week 6 review.** Prove exactly one durable decision for a contested window and demonstrate healthy, failed and disconnected releases.

## Week 7 · Release evidence

### 29 · Verify the local release path

**Files** `scripts/check-release`, `scripts/dev-init`, `scripts/bootstrap`, `.github/workflows/verify.yml`, `README.md`

**Check** `./scripts/check-release`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §16, 19.1 · AT-35, AT-36

- [ ] **29A** In an isolated checkout run the [release commands](../../../implementation-plan.md#release-check-from-a-clean-checkout). Record any undocumented prerequisites.
- [ ] **29B** Make local setup repeatable. Build images, wait for readiness, bootstrap twice, execute a rollback, restart without deleting volumes and compare history.
- [ ] **29C** Test fresh and forward migrations, normal versus demo profiles, no default fault route and no credentials in fixtures or CI logs. Keep CI verification on Java 21.
- [ ] **29D** Compare before and after IDs, head and audit counts. Document prerequisites, commands and failures in README.

### 30 · Trace release propagation

**Files** `operations/dashboard.json`, `operations/collector.yaml`, `compose.yaml`, `scripts/check-telemetry`, C distribution/RevisionWatcher, R ReportApi

**Check** `./scripts/check-telemetry`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §14 · AT-31, AT-32

- [ ] **30A** Trace a staging edit through commit, hint, snapshot application and report selection. Check for missing spans and exposed credentials or subjects.
- [ ] **30B** Add §14 metrics, bounded labels and OpenTelemetry correlation. Show revision lag, freshness, observation drops, controller gaps and decisions. Keep richer dashboards optional.
- [ ] **30C** Switch off the monitoring stack. Repeat a regression and inspect the stored decision. Scan exported telemetry for synthetic targeting values and authorization headers.
- [ ] **30D** Compare trace timestamps against the committed revision. Verify monitoring loss cannot cause a promotion.

### 31 · Measure latency and recovery

**Files** `benchmarks/pom.xml`, `benchmarks/src/main/java/dev/delivery/benchmarks/EvaluationBenchmark.java`, `benchmarks/report-load.js`, `scripts/benchmark`, `benchmarks/README.md`

**Check** `./scripts/benchmark`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §17.2 · AT-08, AT-11, AT-12, AT-19, AT-27

- [ ] **31A** Capture hardware, JVM, baseline without flags and test duration. Require raw per-trial data, including failures and queue loss.
- [ ] **31B** Use JMH sample time with 100 cached flags, 1 and 8 threads, 2 forks, 5 warm-ups and 10 measured iterations. Run k6 at 40 requests/s for 5 minutes over 10,000 subjects on both instances.
- [ ] **31C** Measure 100 connected changes, 20 randomized polling trials, rollback and isolation separately. Repeat end-to-end trials at least three times. Record p50, p95, p99, max, resource usage and losses.
- [ ] **31D** Compare against §17.2 targets including p99 below 1 ms locally, connected p95 under 2 seconds, polling within 20 seconds, rollback under 70 seconds and no candidate at age 60 seconds. Report misses.

### 32 · Adapt OpenFeature if capacity permits

**Files** `provider-openfeature` · DeliveryProvider and `DeliveryProviderTest`

**Check** `./mvnw -B -pl provider-openfeature -am -Dtest=DeliveryProviderTest -Dsurefire.failIfNoSpecifiedTests=false test`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §6.3 · AT-33, AT-34

- [ ] **32A** After the native tests pass, pin a Java OpenFeature version. Compare native and provider decisions for the staging vectors.
- [ ] **32B** Delegate Boolean evaluation to FlagClient. Map targeting key, groups, variations and supported reasons. Preserve internal reason and revision in metadata.
- [ ] **32C** Test missing context, unsupported types, stale snapshots and both caller defaults. Forward supported lifecycle events and close the client once.
- [ ] **32D** Show identical native and provider decisions across both demo instances. If deferred, mark AT-34 and the provider portion of AT-33 pending.

### 33 · Publish the review package

**Files** `docs/runbook.md`, `docs/decisions.md`, `docs/incident.md`, `README.md`, `benchmarks/README.md`

**Check** `./mvnw -B verify`

[**Coverage**](../../../project-requirements.md#17-acceptance-tests-and-benchmarks) §19–20 · AT-31, AT-35, AT-36

- [ ] **33A** Walk through a failed release using only the documented commands. Identify missing steps to find the rollout, inspect evidence and disable safely.
- [ ] **33B** Write the incident timeline, recovery and verification steps. Record three §20 decisions with trade-offs and conditions for revisiting them. Link raw benchmark evidence.
- [ ] **33C** Record the full failed run and the §19.2 ninety-second walkthrough. Label skipped time. Scan recordings and output for secrets and identifiers.
- [ ] **33D** Recheck all 36 acceptance tests against evidence. Label delivered and deferred P0 and P1 items separately. Keep unsupported performance claims out of README.

**Week 7 review.** Reproduce the core from a clean checkout and distinguish measured results from targets and deferred P1 work.

## Review log

Copy one row per review. Record a failed check and the next chunk to revisit before moving on.

| Task or chunk | Commit | Check and observed result | Time spent | Next chunk |
| --- | --- | --- | --- | --- |
| | | | | |
