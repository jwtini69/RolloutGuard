# Progressive Delivery and Feature Management Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Release a second report generator to a stable group of users, compare real outcomes and switch back to the original generator when the new one performs poorly, without redeploying the application.

**Architecture:** A Spring Boot control service publishes versioned configurations to PostgreSQL. Two instances of a sample report service use a Java library to choose the generator locally. A controller inside the control service compares report outcomes and publishes the next configuration.

**Tech Stack:** Java 21+, Maven Wrapper, Spring Boot, Spring Security, JDBC, Flyway, PostgreSQL, Java HTTP client, server-sent events (SSE), JUnit, Testcontainers, Docker Compose and GitHub Actions.

**Spec:** [Progressive Delivery and Feature Management Platform, v1.0](project-requirements.md). Use §§3, 17–19 for the scenario, tests, budget and release criteria. Week 1 here replaces roadmap week 10. No calendar start date is assumed.

## Global Constraints

- One Maven repository, one modular control service, a standalone Java SDK and an independent report application. Keep Spring and JDBC out of the evaluator and SDK.
- Use synthetic data, local credentials and local infrastructure. Scope every operation to the authenticated tenant, project and environment. Keep SDK reader and reporter credentials separate.
- Boolean flags only. Start OFF. All report callers supply `false` as their fallback. Direct targeting and enabling are staging-only. One live rollout per environment, including paused rollouts.
- No network, database or disk access during evaluation. Use one immutable snapshot per decision. Limit each environment to 100 unarchived flags and 256 KiB of serialized SDK configuration.
- Use `guard-v1` and the exact assignment, timing and comparison rules in §§5–10. A rollback publishes a higher revision that changes only the affected flag. It affects new evaluations.
- Budget 7 weeks × 13 hours = 91 hours, including setup, tests and evidence. This is a planning limit. Record actual effort each week.

---

## Understand it in one minute

**[Open the step-by-step checklist](docs/superpowers/plans/2027-01-01-rolloutguard.md)** for 33 tasks across seven weeks. Continue with **17A**. Each task has four independently reviewable chunks and identifies the relevant acceptance tests by ID. Use this page for milestones and starter code, and track individual chunks in the checklist.

Imagine both versions of the report generator are already running in the same application. An operator wants a few people to try v2. A feature flag called `report-v2` answers one question for each request. Should this user get the new generator?

1. **Configure.** An operator starts a 10% release. PostgreSQL stores the new settings as revision 2. Both application instances download a copy in the background.
2. **Choose.** A request arrives at `POST /demo/reports`. The Java SDK maps the user to a stable number from 0 to 9,999. At 10%, numbers below 1,000 get v2. The application makes this choice once per request.
3. **Observe.** After the selected handler finishes, the application queues its outcome and duration. The comparison uses completed requests, including failures and timeouts.
4. **Act.** The controller compares v1 and v2. Two consecutive healthy windows move the release forward. Two consecutive regressions switch the flag OFF. Each instance learns the new setting in the background.

| Staging user | Bucket | 10% | 25% | 50% | After rollback |
|---|---:|---|---|---|---|
| `user-001` | 8,376 | v1 | v1 | v1 | v1 |
| `user-002` | 546 | v2 | v2 | v2 | v1 |
| `user-003` | 2,180 | v1 | v2 | v2 | v1 |

The number stays fixed when the percentage changes. This keeps the same people on v2 as the group grows. Actual request shares depend on how often those users make requests.

## Seven weekly milestones

| Week | Work | What we can show at the end | Hours to date |
|---|---|---|---:|
| 1 | Assignment and storage | Restart the process and reproduce the same user decisions. Seed a scoped staging flag. | 13 |
| 2 | Management API | Two operators race to edit one flag. One wins and the other sees a conflict. Retrying a lost response is safe. | 26 |
| 3 | SDK and report service | Switch a real report between v1 and v2. Disconnect configuration access and see the safe fallback. | 39 |
| 4 | Manual rollout | Two applications agree on the 10% group. Disable v2 live and recover from missed updates. | 52 |
| 5 | Outcome comparison | Replay measured results and explain why the controller would hold, advance, pause or roll back. | 65 |
| 6 | Automatic rollout | Show a healthy release to 100% and a separate failed release back to OFF, including a controller restart. | 78 |
| 7 | Reproduction and portfolio | Run the demos from a clean checkout, publish measured results and record the failure walkthrough. | 91 |

Each week reserves **8 hours to build, 4 hours for tests and operations, 1 hour for review**. The first two hours are detailed [below](#first-two-hours). The first six-hour session is included in week 1. Week 4 is the first complete manual demo. Week 6 is the core automation target.

## File map

Paths are relative to this repository. The Maven build, CI workflow, Spring Boot control plane, evaluator, PostgreSQL bootstrap, HTTP management and Java SDK are in place. The remaining paths describe planned work. Under each Java module use `src/main/java/dev/delivery/` for production code and `src/test/java/dev/delivery/` for tests in matching packages.

| Path | Responsibility |
|---|---|
| `pom.xml`, `mvnw`, `.github/workflows/verify.yml`, `compose.yaml`, `.env.example` | Build, CI, local topology and credential names |
| `contracts/openapi.yaml`, `contracts/snapshot.schema.json`, `contracts/staging.json` | Shared API, wire format and deterministic fixtures |
| `evaluator/` | Pure assignment and Boolean decisions, shared by preview and the SDK |
| `snapshot-wire/` | Strict JSON snapshot decoding for both preview and SDK refresh |
| `control-plane/` | Scope authorization, commands, snapshot distribution, outcome ingestion and controller |
| `sdk-java/`, `provider-openfeature/` | Background synchronization and local decisions, then an optional compatibility adapter |
| `demo-reports/` | Two implementations of one report and asynchronous outcome reporting |
| `scripts/`, `operations/`, `benchmarks/`, `docs/` | Setup and demonstrations, monitoring, measurements and operator instructions |

## Weekly build and acceptance checklist

The numbered tests below refer to the exact experiments in §17.1. Choose one observable behavior at a time. Write its failing test, confirm the intended failure, implement the smallest change that passes, rerun the module and commit. Use a fake clock for time boundaries and synchronized real PostgreSQL sessions for races. Run `./mvnw -B verify` at every weekly checkpoint. Use the detailed checklist for each subsystem and revisit its proposed interfaces when the input contracts are working.

### Week 1 · Stable assignments and saved flags

- [x] **First six hours, §18.** Maven and CI setup is complete (45 min budgeted). Spend 75 min on the bucket tests and function, 60 min on Boolean evaluation and defaults, 90 min on Compose and Flyway, 60 min on a local staging preview and 30 min reviewing the next failing test. Use a synthetic ROLLOUT snapshot for percentage previews. A newly stored OFF flag must return false for both users.
- [x] **Remaining seven hours.** Complete `evaluator/Cohort.java` and `evaluator/FlagEvaluator.java` in the evaluator package. Validate inputs per §5, distinguish a real OFF decision from a fallback and compare 10,000 assignments with an independent Python CRC-32 check across JVM restarts.
- [x] Create `control-plane/src/main/resources/db/migration/V1__configuration.sql` from §11. Seed revision 0 for acme/research in staging and demo-prod, plus orbit/research in staging. Run bootstrap twice without changing existing history. Exercise create-OFF and staging targeting through scoped service tests before exposing writes.
- [x] **Check AT-06, AT-07.** Prove equality at the four golden vectors and stable membership from 10% to 25% to 50%. Begin AT-01 with isolated database fixtures.

### Week 2 · Safe operator changes

Tasks 07–10 are complete. Stream authorization and commit visibility over SSE remain part of week 4.

- [x] Add `control/CommandService.java`, `control/ControlApi.java`, `control/SnapshotCompiler.java`, `security/ScopeGrants.java` and `V2__rollouts_and_history.sql` in the control-plane module. Define contracts for GET and PATCH `/control`, POST `/preview` and GET `/audit` under the §8 scope prefix. Implement CREATE, TARGET, ENABLE, DISABLE and ARCHIVE.
- [x] Follow §12.1. Authorize every attempt, lock the environment, check the original receipt before checking the head, and commit the change, snapshot, audit row and receipt together. Preview uses the same evaluator and stores no subject. Enforce §13 roles, body limits and protected environment rules.
- [x] **Check AT-01–05, AT-16, AT-23–24.** Assert one winner and one HTTP 412 in a two-writer race, 409 for changed input under the same key, and the original receipt on an exact replay after another edit. Force audit failure and verify no partial state. Recheck stream isolation and publication in week 4.

### Week 3 · Two report generators and the Java client

- [x] Implement GET `/snapshot` in `distribution/SnapshotApi.java` and verify conditional reads across two replicas.
- [x] Implement the §6 client in `sdk/FlagClient.java` and `sdk/SnapshotSync.java`. Use an atomic snapshot with verification time measured from request start. Validate the entire 200 response or renew only on an exact 304. Poll every 15 seconds with up to one second of jitter. Limit refresh to one request at a time.
- [x] Add `reports/ReportApi.java` and `reports/Generators.java`. Route `POST /demo/reports` once via `client.booleanDetails("report-v2", false, context)`. Check both versions return the same required facts for `cloud-01`. Reject unknown fixtures. Keep fault controls absent by default. Task 28 adds demo-only faults. Verify native AT-33 across both instances.
- [x] **Check AT-08–09 and AT-12–14.** Verify 100,000 local decisions with zero evaluation I/O, atomic reads during swaps, cold start, malformed responses, revocation, late completion after close and the 59,999/60,000 ms boundary. A valid 304 renews freshness. A failed fetch does not.

### Week 4 · First live rollout with manual recovery

- [x] Add `rollout/RolloutCommands.java`. Use the rollout table and single-live constraint created before the audit foreign key in task 09. Implement START, PAUSE, RESUME, ABORT and emergency DISABLE. A pause keeps serving the same users and suspends measurement. Resume begins a fresh measurement interval called an epoch.
- [ ] Add `distribution/RevisionWatcher.java` and `sdk/RevisionStream.java`. Serve GET `/stream` with reauthorization. Check committed heads every 500 ms on each replica. Treat SSE as a hint to refetch. Keep independent polling. Expose status, preview, rollout and audit through `scripts/flags` or documented HTTP calls. Require confirmation and a reason for disable.
- [ ] **Check AT-10–11, AT-15, AT-21–22, AT-33 and finish AT-02, AT-23.** Race 100 identical STARTs. Verify one release and receipt. Skip revisions 3 and 4, apply 5, ignore a late 3. Drop the stream, then all configuration traffic to one client. Verify manual OFF on the connected client and bounded fallback on the isolated client. Recheck terminal states against automatic ticks in week 6.

### Week 5 · Trustworthy measurements

- [ ] Add `reports/OutcomeReporter.java`, `observations/ObservationApi.java`, `rollout/GuardV1.java` and the §11 evidence tables. Time each handler, count a timeout once at 2,000 ms, offer to a bounded 1,024-item queue and track losses. Retry the same event at most twice in five seconds. Keep requests independent of telemetry delivery.
- [ ] POST `/observations` verifies scope, snapshot, epoch, arm and bucket. Deduplicate by rollout and event ID under the §12.2 locking protocol. Use database receipt time after locking. Ignore warm-up and obsolete events. Compare the first 30-second window over [5s, 35s) and subsequent adjacent windows.
- [ ] **Check AT-25–27 and the decision logic of AT-17–19.** Apply all six §10.5 fixtures. Require 50 outcomes per arm. Check baseline health first, then a five-percentage-point error rise or p95 latency at least 1.5 times control **and** at least 100 ms slower. Test broken streaks. Surface queue loss and pause the demo if the evidence is unreliable.

### Week 6 · Automated decisions and recovery

- [ ] Implement `rollout/RolloutController.java` and `rollout/HistoryApi.java`. Scan every second. Lock environment, rollout and flag in that order, recheck state, then aggregate in a new statement. Commit one decision per rollout, epoch and window. Expose GET `/rollouts/{id}` and `/rollouts/{id}/windows`.
- [ ] Two adjacent healthy windows advance 10% → 25% → 50% → ON. Two adjacent regressions publish OFF. Three inconclusive windows or a controller gap of at least 30 seconds past the oldest window's end pause the rollout. A hold records evidence without publishing. At 100% comparison ends and manual disable remains available.
- [ ] **Check AT-17–22, AT-28–30, AT-32.** Run two controllers against one due window. Kill one before and after commit. Hold an observation transaction across window close. Verify one decision, preservation of unrelated edits, no reactivation after manual disable and continued operation with monitoring down.
- [ ] Add `scripts/demo` with healthy, rollback and disconnected runs. Use a fresh rollout for each. Apply a v2-only 400 ms delay or fail every tenth candidate request. Keep the fault active while proving recovery. Allow at least 65 seconds for a fresh-stage regression and 195 seconds for a fully healthy run, plus scheduling and distribution.

### Week 7 · Evidence and release

- [ ] Finalize `scripts/dev-init`, `scripts/bootstrap`, CI and `README.md`. Check fresh migration, forward upgrade, restart and unchanged history. Test normal and demo profiles. Keep credentials out of fixtures, logs and recordings.
- [ ] Run §17.2 with `benchmarks/report-load.js` and JMH. Separate local latency, connected propagation, polling recovery, throughput, rollback and isolated fallback. Use 40 requests/s over 10,000 subjects for five minutes in the load run. Repeat end-to-end trials at least three times, record losses and preserve raw data including failures. Publish actuals beside targets.
- [ ] **Check AT-31, AT-33–36.** Finish traces, dashboard and `provider/DeliveryProvider.java` as capacity permits. Check both caller defaults and unsupported types for the adapter. Mark deferred tests explicitly. Verify telemetry redaction, default fault isolation and a clean checkout.
- [ ] Write `docs/runbook.md`, three decision notes per §20 and an incident timeline. Record the full failed release, then the 90-second §19.2 walkthrough with waiting periods marked. Show the OFF revision, disconnected client's fallback and audit trail.

## Release check from a clean checkout

These are future commands from §16.2. Run them inside the project, preserving the database volume.

```bash
./mvnw -B verify
./scripts/dev-init
docker compose up --build --wait
./scripts/bootstrap
./scripts/bootstrap
./scripts/flags --project research --environment staging status
./scripts/demo healthy
./scripts/demo rollback
./scripts/demo disconnected
docker compose down
```

**If the budget slips**, replace the custom CLI with documented HTTP scripts. Then defer dashboard polish, the OpenFeature adapter and richer traces. Keep the core release tests, access control, safe fallback, evidence integrity and repeatable demos. Report missing portfolio items. Leave workflow integration, Go SDK, AI analysis, Kafka, Redis and cloud deployment for separate decisions after the release.

## First two hours

The first 45 minutes were budgeted for project setup. Tasks 01–16 are complete. The following examples document the initial test cycle.

### Task 1 · Make the first assignment test pass · 45 min setup + 35 min coding

**Files:** Create `evaluator/src/main/java/dev/delivery/evaluator/Cohort.java` and `evaluator/src/test/java/dev/delivery/evaluator/CohortTest.java`.

**Interface:** Consume the six validated UTF-8 fields from §5.3. Produce `public static int Cohort.bucket(String tenant, String project, String environment, String flagKey, String salt, String targetingKey)`. The next evaluator task owns input validation.

- [x] Initialize the repository, set the Java release to 21 and add the Maven wrapper.
- [x] Configure [the parent build](pom.xml), [the evaluator](evaluator/pom.xml), [the Spring Boot application](control-plane/pom.xml) and [the CI workflow](.github/workflows/verify.yml).
- [ ] Run `./mvnw -B verify` from the repository root. Create the evaluator source directories.

```bash
mkdir -p evaluator/src/{main,test}/java/dev/delivery/evaluator
```

- [ ] Write `CohortTest.java` with four known outcomes. Predict what happens to user-003 as the threshold rises before calculating it.

```java
package dev.delivery.evaluator;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class CohortTest {
    private int staging(String user) {
        return Cohort.bucket("acme", "research", "staging",
                             "report-v2", "cohort-1", user);
    }

    @Test void stagingVectors() {
        assertEquals(8376, staging("user-001"));
        assertEquals(546, staging("user-002"));
        assertEquals(2180, staging("user-003"));
        assertEquals(6199, staging("user-004"));
    }
}
```

- [ ] Run `./mvnw -B -pl evaluator -Dtest=CohortTest test`. Expect test compilation to fail because `Cohort` is missing.
- [ ] Write `Cohort.java`. Use the exact six-field order and no trailing newline. Leave out percentage and revision so a change cannot reshuffle users.

```java
package dev.delivery.evaluator;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

public final class Cohort {
    private Cohort() {}

    public static int bucket(String tenant, String project, String environment,
                             String flagKey, String salt, String targetingKey) {
        String input = String.join("|", tenant, project, environment,
                                   flagKey, salt, targetingKey);
        CRC32 crc = new CRC32();
        crc.update(input.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 10_000L);
    }
}
```

- [ ] Run `./mvnw -B verify`. Expect one passing evaluator test with four matches, plus the control-plane smoke test. Inspect `git status --short` before committing.

```bash
git add evaluator/src
git commit -m "feat: reproduce staging cohort assignments in Java"
```

### Task 2 · Prove percentage boundaries · 40 min

**Files:** Modify `evaluator/src/main/java/dev/delivery/evaluator/Cohort.java` and `evaluator/src/test/java/dev/delivery/evaluator/CohortTest.java`.

**Interface:** Consume the integer returned by `Cohort.bucket`. Produce `public static boolean Cohort.selected(int bucket, int basisPoints)`.

- [ ] Add these methods inside `CohortTest`.

```java
@Test void thresholdIsExclusive() {
    assertFalse(Cohort.selected(0, 0));
    assertTrue(Cohort.selected(999, 1000));
    assertFalse(Cohort.selected(1000, 1000));
    assertTrue(Cohort.selected(9999, 10000));
    assertThrows(IllegalArgumentException.class, () -> Cohort.selected(-1, 0));
    assertThrows(IllegalArgumentException.class, () -> Cohort.selected(10000, 0));
    assertThrows(IllegalArgumentException.class, () -> Cohort.selected(0, -1));
    assertThrows(IllegalArgumentException.class, () -> Cohort.selected(0, 10001));
}

@Test void expandingTheReleaseKeepsExistingUsers() {
    assertFalse(Cohort.selected(staging("user-001"), 1000));
    assertTrue(Cohort.selected(staging("user-002"), 1000));
    assertFalse(Cohort.selected(staging("user-003"), 1000));
    assertTrue(Cohort.selected(staging("user-003"), 2500));
    for (int bucket = 0; bucket < 10000; bucket++) {
        if (Cohort.selected(bucket, 1000)) assertTrue(Cohort.selected(bucket, 2500));
        if (Cohort.selected(bucket, 2500)) assertTrue(Cohort.selected(bucket, 5000));
    }
}
```

- [ ] Run `./mvnw -B -pl evaluator -Dtest=CohortTest test`. Expect compilation failure on the missing `selected` method.
- [ ] Add this method inside `Cohort`.

```java
public static boolean selected(int bucket, int basisPoints) {
    if (bucket < 0 || bucket >= 10000 || basisPoints < 0 || basisPoints > 10000) {
        throw new IllegalArgumentException("Invalid bucket or threshold");
    }
    return bucket < basisPoints;
}
```

- [ ] Run `./mvnw -B verify`. Expect three passing evaluator tests, plus the control-plane smoke test. Explain why the first 1,000 buckets end at 999. This completes AT-06. The independent 10,000-subject cross-language comparison in week 1 is still required for AT-07.
- [ ] Commit the tested behavior.

```bash
git add evaluator/src/main/java/dev/delivery/evaluator/Cohort.java evaluator/src/test/java/dev/delivery/evaluator/CohortTest.java
git commit -m "feat: select stable rollout groups with an exclusive threshold"
```

**Next checkpoint:** Task 17 announces committed revisions over SSE.
