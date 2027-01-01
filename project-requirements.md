# Progressive Delivery and Feature Management Platform

**Project requirements and implementation specification · v1.0 · 25 December 2026**

| Item | Decision |
|---|---|
| Owner | Jatin Hati |
| Portfolio role | Java and Spring Boot flagship project, paired with the Go workflow engine |
| Build window | 1 March–18 April 2027, weeks 10–16 of the six-month plan |
| Effort limit | 7 weeks × 13 project hours = 91 hours |
| First customer | A Java report service that releases a second report generator to a controlled group of users |
| Core platform | Java 21+, Spring Boot, PostgreSQL, Flyway, HTTP, server-sent events (SSE) and a local Java evaluation library |
| Delivery environment | Docker Compose, GitHub Actions, synthetic traffic and a local failure simulator |
| Status | Proposed requirements. Examples, acceptance targets and benchmarks describe work to build and verify. |

> **The demonstration that matters.** Deploy two versions of the same feature in one application. Give the new version to a stable 10% cohort. Introduce a fault only in that version. Watch the controller detect the regression, publish a rollback, and return connected instances to the original behaviour without redeploying them. Disconnect one instance and show exactly when it becomes safe again.

This document replaces the proposed payment-ledger work **in the seven-week project slot**. The earlier [career roadmap](../Jatin_Hati_Backend_Engineering_Plan_2027.pdf) remains useful for interview preparation and job applications. The [workflow engine requirements](../Requirement.md) remain a separate specification.

**How to use this file.** Start with the [first release scenario](#3-first-release-scenario) and the [seven-week plan](#18-seven-week-implementation-plan). During implementation, use the [acceptance suite](#17-acceptance-tests-and-benchmarks) as the backlog. Reference code, API responses and future repository commands are included to make the requirements testable.

## Contents

1. [Product and scope](#1-product-and-scope)
2. [People and functional requirements](#2-people-and-functional-requirements)
3. [First release scenario](#3-first-release-scenario)
4. [Architecture and component ownership](#4-architecture-and-component-ownership)
5. [Flag model and deterministic evaluation](#5-flag-model-and-deterministic-evaluation)
6. [Java SDK and offline behaviour](#6-java-sdk-and-offline-behaviour)
7. [Versioning and configuration distribution](#7-versioning-and-configuration-distribution)
8. [Management API and request contracts](#8-management-api-and-request-contracts)
9. [Progressive rollout state machine](#9-progressive-rollout-state-machine)
10. [Measurements and rollback policy](#10-measurements-and-rollback-policy)
11. [PostgreSQL reference schema](#11-postgresql-reference-schema)
12. [Transaction rules and concurrent controllers](#12-transaction-rules-and-concurrent-controllers)
13. [Access control and operational safety](#13-access-control-and-operational-safety)
14. [Observability and incident response](#14-observability-and-incident-response)
15. [Go workflow integration and optional AI analyst](#15-go-workflow-integration-and-optional-ai-analyst)
16. [Repository setup and delivery](#16-repository-setup-and-delivery)
17. [Acceptance tests and benchmarks](#17-acceptance-tests-and-benchmarks)
18. [Seven-week implementation plan](#18-seven-week-implementation-plan)
19. [Release checklist and demonstration](#19-release-checklist-and-demonstration)
20. [Design decisions and reading](#20-design-decisions-and-reading)

## 1. Product and scope

### 1.1 What problem should this solve?

A team releases a new report generator. It passes CI but occasionally times out under realistic load. Replacing the entire application image would also remove unrelated fixes. The team needs a way to control which requests use the new code, compare both versions under the same conditions and quickly return to the proven implementation.

Build a Java service that stores and publishes feature configuration. Applications download snapshots and evaluate flags inside their own processes. A rollout controller uses real request outcomes to advance, pause or revert a change. An engineer can recover the sequence of decisions after a restart.

A release changes which already-deployed code path runs. The system does not build images, deploy arbitrary code, change database schemas or reverse external side effects. A deployment rollback remains a separate operational procedure.

### 1.2 What counts as completion?

| Priority | Deliverables | Completion rule |
|---|---|---|
| P0 · core | Two isolated environments, Boolean flags, scoped credentials, deterministic targeting, immutable snapshots, Java SDK, SSE with polling recovery, manual disable, progressive rollout, guardrails, audit history and correctness tests | A clean checkout can demonstrate a healthy rollout and a failed rollout with no cloud or model account. |
| P1 · portfolio | Java OpenFeature provider adapter, distributed traces for the demo application, two coordinator replicas, metrics dashboard, CI, load evidence, failure video and operator runbook | The engineer can reproduce each claim, explain limitations and defend at least three design decisions. |
| P2 · extensions | Go provider, full workflow integration, Kafka fan-out, Redis, Terraform, Kubernetes, richer dashboard, AI investigation and multivariate flags | Add one only when core work, interview preparation and applications are on schedule. |

**Protect the deadline.** Use a Spring Boot modular monolith and a separate SDK library. One command-line client and a metrics dashboard are sufficient. The end-to-end demo takes priority over frontend polish.

### 1.3 Explicit limits

- Each project has named environments. One environment may have at most one live progressive rollout. Other environments continue independently.
- The first release supports Boolean values only. The old behaviour is `false`. A progressive release starts from OFF. All demo callers supply `false` as their safe fallback.
- The first release uses a fixed rollout policy. Custom expressions, arbitrary scripts, weighted multivariate experiments, automatic statistical significance claims and multi-region coordination are deferred.
- Server-side consumers are trusted applications. Do not put a server SDK credential or a full audience configuration in a browser or mobile client.
- A feature flag cannot grant an entitlement, bypass authorization or replace a compliance check. Use normal access checks before any protected operation.
- A disconnected SDK cannot instantly learn about a kill switch. Its maximum unverified operating period is explicitly bounded. Test this limitation.
- The platform controls **new evaluations**. A rollback cannot undo a completed report or change an operation already underway.

## 2. People and functional requirements

### 2.1 Primary actors

| Actor | Job to accomplish |
|---|---|
| Application developer | Add one local Boolean check and see how the SDK handles missing or stale configuration. |
| Release owner | Select the environment, preview a subject, start a gradual release and inspect the evidence behind each promotion. |
| On-call operator | Pause or disable a problem feature, then verify what each application instance is serving. |
| Reviewer | Inspect a timeline that explains who changed what, why, and on which evidence. |
| SDK maintainer | Preserve identical decisions across Java instances, restarts and a future Go implementation. |

### 2.2 Traceable requirements

| ID | Requirement | Evidence |
|---|---|---|
| FR-01 | Separate configuration, credentials and audit data by tenant, project and environment. | A staging writer cannot read or mutate a protected environment. |
| FR-02 | Create, target, enable, disable and archive a Boolean flag. | Legal transitions succeed. Invalid combinations fail before publication. |
| FR-03 | Evaluate a subject consistently across processes and restarts. | Java passes fixed assignment vectors and sticky-cohort tests. |
| FR-04 | Evaluate entirely in memory on the application request path. | A request test records zero evaluation-triggered network or database calls. |
| FR-05 | Distribute committed snapshots using SSE hints and conditional HTTP reads. | A dropped event, missed revision or coordinator restart eventually converges. |
| FR-06 | Bound stale behaviour and use safe defaults. | Cold start, expired cache, bad payload and revoked credential exercises pass. |
| FR-07 | Protect edits against stale revisions and repeated commands. | Concurrent writers produce one accepted revision and no silent overwrite. |
| FR-08 | Advance through 10%, 25%, 50% and 100% under the recorded policy. | Stable healthy windows advance one stage at a time. |
| FR-09 | Stop unsafe progression and restore OFF on a measured regression. | A deterministic fault causes rollback with the relevant measurements attached. |
| FR-10 | Support manual pause, resume, abort and emergency disable. | An operator can act even when metrics are unavailable. |
| FR-11 | Record immutable revisions, command receipts and audit events. | A reviewer reconstructs the before and after configuration and actor. |
| FR-12 | Accept scoped, deduplicated request outcomes. | Repeated, late, inconsistent or foreign evidence cannot falsely advance a release. |
| FR-13 | Recover safely after a controller crash or concurrent evaluation. | One final decision per window and at most one transition for each eligible stage. |
| FR-14 | Expose enough telemetry to diagnose propagation and rollback. | A dashboard, correlated traces and benchmark results can be reproduced. |
| FR-15 | Support a real Java application and a provider adapter. | An application toggles between two handlers with no redeploy and passes the adapter tests. |
| FR-16 | Package the project for a fresh local checkout and CI. | One documented startup path, repeatable tests and no external paid services. |

## 3. First release scenario

### 3.1 Fixture

Use synthetic data throughout. Provision scopes at startup from a local fixture command. Run the command twice to prove it does not reset an existing deployment.

| Field | Value |
|---|---|
| Tenant | `acme` |
| Project | `research` |
| Environments | `staging`, `demo-prod` |
| Second tenant for isolation tests | `orbit`, also with project `research` and environment `staging` |
| Flag | `report-v2` |
| Owner | `reporting-team` |
| Cohort salt | `cohort-1` |
| Control | Existing report generator, `false` |
| Candidate | Revised report generator, `true` |
| Subject | Stable synthetic user ID, for example `user-002` |
| Outcome | One terminal success, failure or timeout per request, plus elapsed milliseconds |

Use a small independent Spring Boot sample with `POST /demo/reports`. Accept a synthetic subject and a fixture ID. Evaluate the flag once at entry, then keep the decision for the entire request. Both versions must return a valid report under normal conditions. The test harness may make only the candidate slow or error-prone. A test-only fixture must never expose a general-purpose production fault endpoint.

The request body is `{"subject":"user-002","fixtureId":"cloud-01"}`. The fixture contains a small local dataset with a known answer. Return a generator identifier, fixture ID and the report. In the demo profile also include the decision reason and applied revision. Reject unknown fixture IDs. A successful comparison must demonstrate that both generators preserve the same required facts.

Use three deterministic demo settings. In healthy mode both versions return within the target latency range. In slow mode add 400 ms only to v2. In error mode return HTTP 503 for every tenth candidate request on each instance. For a stronger failure demonstration a separate timeout setting may exercise the 2,000 ms deadline. Keep the fault setting independent of the feature flag so rollback can be verified without removing the fault.

### 3.2 Walkthrough

1. Bootstrap each environment at revision 0 with no flags. Run two sample application instances against staging.
2. Create `report-v2` in OFF mode at revision 1. Both instances return the old generator for every fixture user.
3. Start rollout `R1`. Revision 2 contains stage 0, epoch 1 and a threshold of 1,000 basis points. The controller and SDK use the same immutable scope and salt.
4. Requests from `user-002` enter the candidate cohort. Requests from `user-001` remain on control. Calls to either sample instance must agree for the same configuration and subject.
5. Run a successful scenario through the intermediate stages. Separately return to OFF, start a fresh rollout ID and inject a candidate-only regression.
6. Compare the candidate and control across closed windows. If the rollback conditions are met, commit the decision and publish a new OFF revision in the same transaction.
7. A connected client applies the revision. A disconnected instance uses its last verified snapshot only up to its freshness limit. It falls back safely and later resynchronizes.
8. Inspect the original subject assignment, decision evidence, old and new revision numbers, observed propagation delay and final user-visible outcome.

### 3.3 Screens and developer experience

A CLI or small server-rendered application should support these four views. Keep the management API usable directly.

- **Environment view.** Always show tenant, project, environment, revision, active rollout and number of flags. Require explicit scope on every write.
- **Flag view.** Show owner, description, mode, last change, targeting rules and an ephemeral subject preview with reason. Do not store preview identifiers in audit logs.
- **Release view.** Show stage, candidate percentage, control and candidate counts, error rates, p95, window classifications and the next eligible action. Distinguish insufficient evidence from a healthy window.
- **History view.** Show actor, change reason, command, environment revision, rollout ID and recorded evidence. A disable operation requires an explicit reason and confirmation.

## 4. Architecture and component ownership

```mermaid
flowchart LR
    U[CLI or operator] -->|Authenticated commands| C[Spring Boot control API]
    C -->|One transaction| D[(PostgreSQL)]
    D -->|Committed revisions| P[Revision watcher on each replica]
    P -->|SSE hint| S[Java SDK background sync]
    S -->|Conditional snapshot request| C
    S -->|Atomic swap| L[Local immutable snapshot]
    A[Demo application] -->|Evaluate in memory| L
    A -->|Async request outcomes| I[Observation endpoint]
    I --> D
    R[Rollout controller] -->|Lock, evaluate and commit| D
    C -.-> M[OpenTelemetry and Prometheus]
    A -.-> M
    M --> G[Grafana]
```

| Component | Owns | Boundary |
|---|---|---|
| Management | Authentication, scoped roles, validation, command replay, revision checks and audit | Never executes application logic. |
| Configuration compiler | Canonical snapshot construction and deterministic ordering | A snapshot contains only the fields needed by the SDK. |
| Distribution | Reads committed revisions, emits change hints and serves snapshots with ETags | A lost notification cannot lose the configuration. |
| Java evaluator | A pure, deterministic function over an immutable snapshot and evaluation context | No HTTP, SQL, disk reads or synchronous metrics delivery while evaluating. |
| SDK synchronizer | Bootstrap, refresh, validation, time tracking and bounded reconnect | One refresh in flight per scope. No partially parsed snapshot becomes visible. |
| Outcome receiver | Deduplication, cohort eligibility and measurement storage | Receives application outcomes, never commands or user-supplied threshold changes. |
| Controller | Derives a decision from closed windows and persists any transition | Runs inside each coordinator replica. Database locks arbitrate writers. |
| Demo application | Calls the SDK, serves both code paths and reports one final observation | A platform outage must not stop it from serving the safe implementation. |
| Monitoring | Diagnostics, dashboard and traces | The v1 decision source is PostgreSQL. A dashboard outage cannot fabricate a healthy window. |

### 4.1 Engineering choices

**Control and evaluation paths.** A configuration change is a relatively rare write. Evaluation may occur on every request. Optimize the write path for traceability and the read path for predictable local work.

**Storage.** Keep an immutable complete snapshot per environment revision. A full snapshot is easy to inspect, validate and recover. Cap v1 at 100 unarchived flags and 256 KiB of serialized SDK configuration per environment. Archived keys remain reserved and do not consume an active slot. Return a validation error before a mutation exceeds either bound.

**Distribution.** With two control replicas, each instance polls the head revision for scopes with active subscribers. A shared in-memory event bus would miss a change written to the other replica. Durable revision comparison and periodic reconciliation solve that problem without a broker.

**Technology.** Use one Maven multi-module repository, a supported Java 21+ runtime, Spring Boot, Spring Security, Flyway, PostgreSQL and JDBC for explicit locking. Use the Java HTTP client in the SDK so application teams do not need Spring. Pin compatible dependency versions in the build and keep the SDK free of server modules.

## 5. Flag model and deterministic evaluation

### 5.1 Definition and modes

A flag is uniquely identified by `(tenant, project, environment, flag_key)`. Use lowercase letters, digits and hyphens for scope keys, flag keys and salts. Require a leading letter and a maximum length of 64 ASCII characters. Keys and cohort salts cannot change after creation. Archive instead of reusing a key, since stale applications may still reference it.

| Mode | Evaluation | Constraints |
|---|---|---|
| OFF | Always false | Initial, disabled and rollback state. |
| ON | Always true when fresh | A guarded completion may produce ON. Direct ON is restricted to staging. |
| TARGETED | True for a matching subject or allowed group, false otherwise | Local synthetic IDs only, maximum 50 subjects and 10 groups. No rollout in this mode. |
| ROLLOUT | Bucket below the current threshold receives true | Only the controller or an accepted release command may publish this mode. |
| ARCHIVED | Absent from subsequent SDK snapshots | Only an OFF flag can be archived. Its control record and history remain. |

For TARGETED mode, match exact, case-sensitive subject IDs or at least one case-sensitive group. Validate each group with the same character and length constraints as a subject. Limit each evaluation context to 10 distinct groups. Reject malformed lists and duplicates. A missing subject is invalid even when groups are present. Do not let rules override an explicit OFF state. Return to OFF before starting a gradual release. No flag can target a different environment.

### 5.2 Evaluation order

1. Read a single snapshot reference and its freshness metadata together. If it is unavailable, revoked, invalid or too old, return the caller’s default with a diagnostic reason. A fallback cannot enter the rollout’s evidence stream.
2. Find the key in that snapshot. Missing or archived keys use the caller’s default. The sample application always passes `false`.
3. For OFF or ON, return the fixed value. For TARGETED or ROLLOUT, require an opaque targeting key matching `[A-Za-z0-9._:-]{1,128}`. Do not silently substitute a random ID, request ID or IP address.
4. Evaluate the rule with no input/output. Return value, reason, variation, revision and rollout metadata from the **same** snapshot. Never read a newer snapshot to label an earlier decision.
5. Report the eventual outcome asynchronously only if the decision belonged to a running rollout. Measurement transport failure must leave the chosen code path unchanged.

### 5.3 Stable cohort assignment

Use basis points, where 10,000 represents 100%. For the first release use the standard CRC-32 provided by the JDK as a reproducible partition function. The purpose is stable assignment for a controlled demo. Do not use the result for authentication, entitlements or unpredictable draws.

Concatenate exactly six validated fields with the ASCII pipe character. Use UTF-8 with no whitespace or trailing newline. The separator is disallowed in every field. Do not include the percentage, configuration revision, request ID, process ID, rollout ID or current time.

```text
tenant|project|environment|flagKey|salt|targetingKey
acme|research|staging|report-v2|cohort-1|user-002
```

```java
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

public final class Cohort {
    private Cohort() {}

    // Call after validating all six fields.
    public static int bucket(String tenant, String project, String environment,
                             String flagKey, String salt, String targetingKey) {
        String input = String.join("|", tenant, project, environment,
                                   flagKey, salt, targetingKey);
        CRC32 crc = new CRC32();
        crc.update(input.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 10_000L);
    }

    public static boolean selected(int bucket, int basisPoints) {
        if (bucket < 0 || bucket >= 10_000 || basisPoints < 0 || basisPoints > 10_000) {
            throw new IllegalArgumentException("Invalid bucket or threshold");
        }
        return bucket < basisPoints;
    }
}
```

Use these golden vectors in every language. All five preceding fields are the staging fixture above.

| Subject | CRC-32 as unsigned decimal | Bucket | 10% | 25% | 50% |
|---|---:|---:|---|---|---|
| user-001 | 3507038376 | 8376 | Control | Control | Control |
| user-002 | 1207990546 | 546 | Candidate | Candidate | Candidate |
| user-003 | 1057442180 | 2180 | Control | Candidate | Candidate |
| user-004 | 2707676199 | 6199 | Control | Control | Control |

Boundary examples at 10% include bucket 999 and exclude bucket 1000. At 0% nobody is selected. At 100% every valid bucket is selected. Raising a threshold with fixed inputs preserves every previously selected subject. A ten-percent threshold does not guarantee exactly ten of every hundred users, or ten percent of requests when some subjects are more active than others.

**Cross-language test.** Implement the same function in a temporary second-language check or the future Go SDK using the IEEE CRC-32 variant. Compare all four vectors and 10,000 synthetic subjects. If assignment changes, treat the change as a versioned migration requiring an explicit reshuffle decision.


## 6. Java SDK and offline behaviour

### 6.1 Consumer contract

Publish a small plain Java module. Expose one long-lived client per environment. Its constructor accepts an endpoint, the expected scope, a credential supplier, a clock and the refresh policy. A builder may supply production defaults. Keep the evaluation function independently testable using a fixed in-memory snapshot and a fake monotonic clock.

```java
// Consumer example for the proposed SDK, inside the demo report handler.
var context = EvalContext.forSubject("user-002");
var decision = client.booleanDetails("report-v2", false, context);
var result = decision.value() ? reports.v2(input) : reports.v1(input);
```

The example shows selection only. Wrap the actual handler in a timer and a completion block to record failures and timeouts too. The decision object must be immutable.

| Public operation | Expected behaviour |
|---|---|
| `start()` | Idempotently start background refresh. Return without waiting for the network. |
| `awaitReady(timeout)` | Optionally wait during application startup. Return a bounded failure or timeout. Never use during a report request. |
| `booleanValue(key, defaultValue, context)` | Convenience method that returns the exact value chosen by the detailed method. |
| `booleanDetails(key, defaultValue, context)` | Return value, reason, variation, revision, optional bucket, optional rollout ID, epoch, stage and measurement eligibility. |
| `status()` | Return scope, freshness state, applied revision, last successful check and categorized error. Exclude credentials and targeting lists. |
| `close()` | Cancel refreshes, release owned threads and connections, stop retries and reject late responses. Further evaluations use the caller default. Safe to call twice. |

Reasons must distinguish `STATIC`, `TARGET_MATCH`, `TARGET_MISS`, `SPLIT`, `FLAG_NOT_FOUND`, `TARGETING_KEY_MISSING`, `INVALID_CONTEXT`, `NOT_READY`, `STALE`, `REVOKED` and `CLOSED`. Use variations `control` or `candidate` for valid decisions. Return no variation on fallback. A successful OFF is a real decision even though the sample fallback also returns false.

### 6.2 Freshness contract

Store a validated immutable snapshot and its verification time together in an `AtomicReference`. Readers load that reference once. Retain no disk copy in v1. A process restart during a network outage starts cold.

| Situation | Required response |
|---|---|
| No successful fetch yet | Immediately return the caller default with `NOT_READY`. |
| Valid 200 for the expected scope | Validate the entire payload, ETag, schema version, limits and nondecreasing revision before swapping. |
| 304 for the exact cached ETag | Keep the configuration and renew its verification time. A 304 without that cached representation is invalid. |
| Timeout, 5xx, malformed payload, wrong scope, regressing revision or same revision with changed content | Record a refresh error. Do not replace or renew the previous snapshot. Retry with backoff. |
| Age below 60 seconds after failed refresh | Keep evaluating the last verified snapshot. Expose degraded sync in status. |
| Age greater than or equal to 60 seconds | Return the supplied default with `STALE`. Keep trying to refresh. A valid response can restore service. |
| Explicit 401 or 403 from the configured service | Invalidate immediately, cancel pending requests, discard the reusable ETag and report `REVOKED`. Restart with a valid credential and a full fetch. |

Measure age from the **start** of the successful verification request using a monotonic clock. Do not renew on stream heartbeats, retry attempts or connection success. The configuration service must validate conditional reads against the authoritative committed head. A disconnected instance can still serve the candidate for nearly 60 seconds following a rollback. Alert on it. This bound assumes the documented false fallback, working clocks and correct authoritative reads.

Only one snapshot fetch may be in flight. Keep one pending refresh bit and the largest hinted revision. A late callback from an older client generation cannot restore state after close or revocation. Use a 2-second connection timeout and a 3-second total snapshot deadline. Cap reconnect delays at 10 seconds using exponential backoff and jitter. A stuck stream must not block polling.

### 6.3 OpenFeature adapter

After the core passes its tests, adapt the evaluator to the [OpenFeature provider interface](https://openfeature.dev/specification/sections/providers/). Pin the Java library version and write the tests against that version.

- Map the [evaluation context](https://openfeature.dev/specification/sections/evaluation-context/) targeting key and validated group attributes into the internal context. Do not silently invent a subject.
- Return the Boolean variation and map static, targeting, split and error reasons to the closest supported standard reasons. Preserve the exact internal reason and revision as provider metadata.
- Missing flags, invalid contexts, unsupported types and unavailable configuration must give the application the original supplied default with an appropriate diagnostic through the [evaluation API](https://openfeature.dev/specification/sections/flag-evaluation/). Test with both true and false defaults.
- Forward lifecycle events supported by the pinned SDK. Close the underlying client exactly once. Demonstrate the same decisions through the native API and the adapter. Document the Boolean-only scope.

## 7. Versioning and configuration distribution

### 7.1 Snapshot contract

The smallest publishable unit is a whole environment. Revision 0 contains an empty list. Each accepted configuration change produces exactly one new revision. Keep configuration revision separate from **epoch**, the measurement interval of a particular rollout stage. Editing a different flag advances revision without restarting that interval.

Example response for the first release in staging. `R1` in the walkthrough refers to the UUID below.

```json
{
  "schemaVersion": 1,
  "tenant": "acme",
  "project": "research",
  "environment": "staging",
  "revision": 2,
  "flags": [
    {
      "key": "report-v2",
      "mode": "ROLLOUT",
      "salt": "cohort-1",
      "assignment": "crc32-ieee-v1",
      "rollout": {
        "id": "9e623368-ce81-4cb5-86c9-783c15400001",
        "state": "RUNNING",
        "stage": 0,
        "epoch": 1,
        "basisPoints": 1000
      }
    }
  ]
}
```

Order flags by key and targeting lists by ASCII order. Serialize deterministically. For OFF and ON omit rollout and audience fields. For TARGETED supply `subjects` and `groups` arrays. For ROLLOUT require a valid stage, epoch, threshold, state and UUID. Reject duplicate flags, unsafe strings, unexpected types, unsupported assignment algorithms, unknown schema versions and inconsistent combinations. Never publish a partially compiled environment.

### 7.2 Fetch and stream protocol

1. Fetch `GET /v1/projects/research/environments/staging/snapshot` with a scope-bound SDK credential. The response carries `ETag: "cfg-2"` and `Cache-Control: private, no-cache`. Disable shared caching and transformations. A later `If-None-Match: "cfg-2"` receives 304 only while revision 2 is current.
2. Connect to `GET /v1/projects/research/environments/staging/stream`. Send the last applied revision as `Last-Event-ID` on reconnect. Subscribe before comparing with the head. If the head is newer, send the newest hint immediately. A first-time subscriber receives the head. A future or malformed cursor triggers resynchronization.
3. Each coordinator checks the committed head for subscribed scopes every 500 ms. Emit hints only after commit. An SSE frame is a hint to fetch configuration. It is never a configuration patch.
4. On a higher revision, schedule a conditional snapshot fetch. Coalesce hints and ignore old or repeated ones. Apply any newer, fully validated snapshot directly even when revisions were skipped. Recheck the pending hint after applying. Rate-limit retries if the authoritative head is behind the hint.
5. Revalidate independently every 15 seconds with up to 1 second of jitter, including while the stream is healthy. Send comment heartbeats every 10 seconds. Reconnect a stream silent for 30 seconds. Use a bounded single pending hint per subscriber and disconnect a persistently slow writer.

```text
id: 3
event: revision
data: {"revision":3}

```

Use UTF-8 `text/event-stream`, flush the final blank line, disable proxy buffering and use an HTTP client that supports authorization headers. Follow the [SSE framing and reconnection rules](https://html.spec.whatwg.org/multipage/server-sent-events.html). If a library tracks the last received event automatically, force a snapshot comparison after reconnect, since receipt of a hint does not prove application.

### 7.3 What to prove

Disconnect the stream after revision 2, publish three changes, and verify recovery directly to revision 5. Deliver a stale revision 3 hint after that and observe no downgrade. Restart the replica that accepted the write. A different replica must serve revision 5 from PostgreSQL. Test a rejected transaction and confirm no SDK sees an uncommitted revision.

## 8. Management API and request contracts

### 8.1 Routes

All paths below are relative to `/v1/projects/{project}/environments/{environment}`. Resolve the tenant from the authenticated principal. Never accept a tenant override from a request body. Use JSON, UTF-8, UUIDs for rollouts and observations, UTC timestamps and integer milliseconds for durations.

| Method and path | Purpose | Response |
|---|---|---|
| `GET /control` | Read configuration, flag metadata and active rollout identity, stage and state. | 200 with strong `"rev-N"` ETag. Exclude live counters and timestamps that change between revisions. |
| `PATCH /control` | Apply one named command against the revision read by the operator. | 200 with receipt containing applied revision, audit ID and applicable rollout ID. |
| `POST /preview` | Evaluate a subject and groups against the current committed snapshot without side effects. | 200 with decision, reason, bucket if relevant and revision. |
| `GET /snapshot` | Get the SDK representation. | 200 or 304 as in section 7. |
| `GET /stream` | Receive revision hints. | 200 event stream. |
| `POST /observations` | Submit one terminal application outcome. | 201 stored, 200 identical replay, or 202 explicitly ignored with a reason. |
| `GET /rollouts/{id}` | Inspect state, policy version, current epoch, stage, timestamps and prior transitions. | 200 or scoped 404. |
| `GET /rollouts/{id}/windows` | Read closed window evidence in epoch and window order. | 200 paginated results. |
| `GET /audit` | Inspect operator and controller events with optional flag and rollout filters. | 200 paginated events ordered by audit ID. |

Use an opaque cursor bound to scope, filters and order. Default page size 25, maximum 100. Reject malformed cursors. The CLI must use these APIs. It must never require a direct database connection.

### 8.2 Command vocabulary

Every command includes `op`, `flagKey` and a nonblank `reason` of at most 240 characters. Reject unknown fields, duplicate JSON keys and command bodies over 16 KiB. Apply one command at a time.

| Command | Additional fields | Preconditions and result |
|---|---|---|
| `CREATE` | `owner`, `description`, `salt` | New key, valid owner up to 64 characters and description up to 240. Create OFF. |
| `TARGET` | `subjects`, `groups` | Staging only. OFF or TARGETED and at least one valid target. Replace the complete list. |
| `ENABLE` | None | Staging only. OFF or TARGETED becomes ON. Clear old targeting rules. |
| `START` | `policy` equal to `guard-v1` | OFF, no live rollout in this environment. Server allocates the ID. |
| `PAUSE` | `rolloutId` | The specified running rollout on this flag pauses. |
| `RESUME` | `rolloutId` | A paused rollout starts a fresh epoch at the same stage. |
| `ABORT` | `rolloutId` | End the specified live release and switch the flag OFF. |
| `DISABLE` | None | From any active mode switch OFF, clear targeting and end a live release for this flag. |
| `ARCHIVE` | None | OFF only. Omit the flag from future SDK snapshots. Retain its key and history. |

The service must reject redundant state changes except for exact command replays. Require callers to read the latest revision when a precondition fails. The emergency command is independent of the rollout ID and telemetry. It still needs the current environment revision. The CLI displays the affected environment and prompts the operator to confirm a fresh decision if the state changed. The server also checks the environment's deployment policy. Only the seeded staging scopes allow direct ENABLE and TARGET. Treat any unrecognized environment policy as protected.

### 8.3 Example exchange

Read `GET /control` and use its ETag. The initial request for a new staging scope is shown below. Example credentials are placeholders.

```http
PATCH /v1/projects/research/environments/staging/control HTTP/1.1
Host: localhost:8180
Authorization: Bearer <staging-operator>
Content-Type: application/json
If-Match: "rev-0"
Idempotency-Key: create-report-v2-001

{"op":"CREATE","flagKey":"report-v2","owner":"reporting-team","description":"Release the revised report generator","salt":"cohort-1","reason":"Prepare staging comparison"}
```

Read the resulting control representation. At revision 1 send a second PATCH with `If-Match: "rev-1"` and a fresh command key.

```json
{
  "op": "START",
  "flagKey": "report-v2",
  "policy": "guard-v1",
  "reason": "Compare the new generator with the existing version"
}
```

Example command receipt. A receipt describes the original committed result. Fetch `/control` for the current state.

```json
{
  "op": "START",
  "appliedRevision": 2,
  "auditId": 17,
  "rolloutId": "9e623368-ce81-4cb5-86c9-783c15400001"
}
```

Example preview request body and expected decision at revision 2.

```json
{"flagKey":"report-v2","targetingKey":"user-002","groups":[],"defaultValue":false}
```

```json
{"value":true,"reason":"SPLIT","variation":"candidate","bucket":546,"revision":2,"epoch":1,"stage":0,"rolloutId":"9e623368-ce81-4cb5-86c9-783c15400001","measurementEligible":true}
```

In preview, eligibility describes what a real evaluation would return. Preview calls cannot submit outcomes.

### 8.4 Request identity and errors

Require one strong `If-Match` revision on PATCH. Reject wildcards, weak validators and lists for this API. Require a command key of 8–100 ASCII letters, digits, dots, underscores or hyphens. Understand [HTTP conditional request semantics](https://www.rfc-editor.org/rfc/rfc9110.html#name-if-match) before implementing the write path.

Authenticate and authorize every attempt, including replays. Inside the environment lock check for a receipt indexed by environment, principal and command key. Compare the validated command as a JSON object and the original expected revision. An exact retry after a lost response returns the original receipt without a second mutation, even if the head has advanced. Different input for the same key yields 409. For a new key, check the current revision before executing. Persist only committed receipts and keep them throughout the project.

| Status | Example stable codes | Client action |
|---|---|---|
| 400 / 413 / 415 | `INVALID_REQUEST`, `TOO_LARGE`, `UNSUPPORTED_MEDIA` | Correct the request first. |
| 401 / 403 | `UNAUTHENTICATED`, `FORBIDDEN` | Refresh credentials or obtain the correct role. |
| 404 | `NOT_FOUND` | Check the resource inside the authorized scope. |
| 409 | `COMMAND_KEY_REUSED`, `INVALID_TRANSITION`, `ROLLOUT_ACTIVE`, `EVENT_CONFLICT` | Examine the conflicting resource. |
| 412 / 428 | `STALE_REVISION`, `REVISION_REQUIRED` | Read the control representation, reconcile intent and use a new key for a changed command. |
| 422 | `INVALID_RULE`, `INVALID_POLICY`, `INVALID_ASSIGNMENT` | Correct a semantically invalid request. |
| 429 / 503 | `BUSY`, `STORE_UNAVAILABLE` | Bound retries, honour `Retry-After` and replay the same command key on uncertain outcomes. |

```json
{"code":"STALE_REVISION","message":"Read the current configuration before applying this change.","currentRevision":3,"requestId":"req-17"}
```

## 9. Progressive rollout state machine

### 9.1 Fixed release policy

| Stage index | Candidate threshold | Healthy progression | Regression action |
|---|---:|---|---|
| 0 | 1,000 bp · 10% | Advance to stage 1 | Roll back to OFF |
| 1 | 2,500 bp · 25% | Advance to stage 2 | Roll back to OFF |
| 2 | 5,000 bp · 50% | Complete at 100% and publish ON | Roll back to OFF |

Start with epoch 1 at stage 0. Every advance to another measured stage and every resume increments the epoch. A new rollout starts a new UUID. Completing stage 2 ends comparative monitoring. There is no control group at 100%. Retain a manual disable path and monitor absolute application health separately.

```mermaid
stateDiagram-v2
    [*] --> RUNNING : start from OFF
    RUNNING --> RUNNING : advance and reset epoch
    RUNNING --> PAUSED : operator, insufficient data or controller gap
    PAUSED --> RUNNING : resume with new epoch
    RUNNING --> AUTO_ROLLED_BACK : two consecutive regressions
    RUNNING --> COMPLETED : healthy at final measured stage
    RUNNING --> ABORTED : abort or disable
    PAUSED --> ABORTED : abort or disable
    COMPLETED --> [*]
    AUTO_ROLLED_BACK --> [*]
    ABORTED --> [*]
```

### 9.2 Safety invariants

- RUNNING and PAUSED both own the single live slot. PAUSED continues serving the same cohort. It freezes promotion, automatic rollback and new measurements. **Use DISABLE when exposure itself is unsafe.**
- A release starts only from OFF. ABORTED and AUTO_ROLLED_BACK return the flag to OFF. COMPLETED returns ON. A later disable of a completed flag leaves the historical rollout terminal.
- While a flag has a live release, block direct edits except pause, resume, abort and disable. Changes to other flags do not change its assignment, epoch or accumulated evidence. An unrelated disable must remain available.
- Each state or stage change publishes exactly one new environment snapshot and records one change audit event in the same transaction. Holding a stage records a window decision with no configuration revision increase.
- A rollback creates a new revision from the current configuration, changing only the affected flag. Never rewind the environment to a historical revision. That would lose unrelated intervening edits.
- Terminal rollouts never resume. A fresh rollout requires a new explicit command. Retain the old policy version and measurements for review.

## 10. Measurements and rollback policy

### 10.1 What counts as an observation?

Measure an actual request to the demo service. Use a monotonic timer around the selected handler. Emit one terminal event for success, failure or timeout. Count an application timeout as a failure even if a late callback subsequently succeeds. Reuse the same event ID and payload for every transport retry. Never count an SDK evaluation as a successful report.

```json
{
  "eventId": "fc20ba53-1a13-4c60-9117-27c1259b3001",
  "rolloutId": "9e623368-ce81-4cb5-86c9-783c15400001",
  "flagKey": "report-v2",
  "epoch": 1,
  "revision": 2,
  "bucket": 546,
  "arm": "candidate",
  "outcome": "success",
  "durationMs": 124
}
```

1. Authorize the reporter and validate the JSON. Limit a request to 2 KiB. Require a valid bucket, positive epoch, nonnegative revision, arm `candidate` or `control`, outcome `success`, `failure` or `timeout` and duration from 0 to 60,000 ms. Configure the demo handler deadline at 2,000 ms.
2. Resolve the release inside the authorized environment. An identical previously stored event returns the original acknowledgement. A duplicate ID with different fields returns 409. Concurrent inserts must resolve to a single stored observation.
3. Verify the referenced snapshot exists, belongs to this scope and shows this flag RUNNING for the exact rollout and epoch. Verify the reported arm against the recorded threshold and bucket. Reject invented revisions, impossible assignments and cross-scope references. The trusted reporter owns the original subject-to-bucket mapping.
4. For a new event, recheck the current release under the locking protocol in section 12. Return 202 with `OLD_EPOCH`, `NOT_RUNNING` or `WARMUP` for authentic but ineligible evidence. Never reuse it in a later epoch. A changed environment revision alone cannot disqualify a valid event from the current epoch.
5. Store eligible observations using database receipt time. Do not store a subject ID, request body or report text. The client treats 202 as final. Count ignored reasons separately. Retried deliveries of accepted events cannot move them into a later window.

Use a bounded 1,024-element in-memory queue in the demo. Application requests offer without waiting. On overflow, increment a drop counter. Retry transient transport errors at most twice within a five-second delivery budget. Dropped or delayed telemetry may bias the comparison. Make loss visible and pause the demonstration if material loss is detected. A minimum sample check alone cannot detect selective loss of candidate failures.

### 10.2 Windows, warm-up and clock

Use the same PostgreSQL clock for epoch start, receipt time and decisions. Capture `clock_timestamp()` after acquiring the required row locks. The initial five seconds of every epoch are a warm-up. With epoch start `T`, non-overlapping window number `n` starts at `T + 5s + n × 30s` and ends 30 seconds later. The first window is 0. Include the start and exclude the end.

Example for `T = 10:00:00 UTC`. The first eligible receipt is at 10:00:05. The first window closes at 10:00:35. A receipt at exactly 10:00:35 belongs to window 1. Client timestamps cannot backdate an event. Late deliveries in the same active epoch count in the window of receipt. Windows already decided remain immutable.

Run a controller scan about once a second. Evaluate only the oldest undecided closed window. If it is already at least 30 seconds past its end, record `CONTROLLER_GAP`, pause the rollout and require a manual resume. Never advance several stages from stale historical evidence. If the clock moves backwards, wait until the recorded deadline and alert on the clock discrepancy.

### 10.3 The guard-v1 comparison

Every threshold is a demo policy choice. Freeze the policy for the lifetime of a release. Treat guard-v1 as immutable in source control. Any threshold change requires a new version. Require **at least 50 requests in each arm in each window**. At a 10% cohort, 40 requests per second over 30 seconds gives roughly 120 candidate observations under uniform traffic. Verify actual counts.

- Error rate is `(failures + timeouts) / total`. Compare unrounded numbers. A rise from 1% to 6% is five **percentage points**.
- Use the nearest-rank p95 of all durations in each arm, including timeouts. Sort ascending and take the value at one-based index `ceil(0.95 × count)`.
- Classify in the exact priority order below. Persist the raw counts, failures, p95 values, threshold version, triggered checks and resulting action. Empty arms have undefined p95 and error rate. Never substitute zero.

| Order | Condition | Classification |
|---|---|---|
| 1 | Fewer than 50 requests in either arm | INCONCLUSIVE · insufficient traffic |
| 2 | Control error rate ≥ 5% or control p95 ≥ 1,000 ms | INCONCLUSIVE · unhealthy baseline |
| 3 | Candidate error rate minus control error rate ≥ 0.05 | REGRESSION · errors |
| 4 | Candidate p95 ≥ 1.5 × control p95 **and** candidate p95 minus control p95 ≥ 100 ms | REGRESSION · latency |
| 5 | None of the preceding conditions | HEALTHY |

If both regression tests fire, record both reasons. Use integer comparisons or exact decimals to handle equality correctly. A baseline of zero milliseconds still requires the additive latency gap.

### 10.4 Decision rules

Only adjacent completed windows in the same epoch count. A different classification resets the streak. A stage advance or resume discards all earlier streaks. Evaluate one transition at most per window.

| Current consecutive evidence | Action |
|---|---|
| One HEALTHY | HOLD |
| Two HEALTHY | ADVANCE by one stage or COMPLETE if already at stage 2 |
| One REGRESSION | HOLD and raise a warning |
| Two REGRESSION, even for different checks | ROLLBACK immediately to OFF |
| One or two INCONCLUSIVE | HOLD and expose the reason |
| Three INCONCLUSIVE | PAUSE and ask the operator to inspect traffic and instrumentation |
| Controller gap as defined above | PAUSE without treating old observations as current proof |

**Timing.** For a fault active from the beginning of a fresh stage, the earliest normal automated rollback is after 5 seconds of warm-up and two 30-second windows, plus scheduling and propagation. A fully healthy rollout needs at least 195 seconds across three measured stages. A fault introduced halfway through a window can take longer. Manual disable remains the immediate operator response.

### 10.5 Numerical acceptance fixtures

For the first five rows, assume 100 outcomes in each arm. Each p95 pair is control then candidate in milliseconds.

| Control errors | Candidate errors | p95 pair | Expected single-window result |
|---:|---:|---|---|
| 1 | 2 | 180 / 210 | HEALTHY |
| 1 | 6 | 180 / 210 | REGRESSION at the inclusive error boundary |
| 0 | 0 | 200 / 300 | REGRESSION at both inclusive latency boundaries |
| 0 | 0 | 80 / 140 | HEALTHY because the latency gap is only 60 ms |
| 5 | 20 | 200 / 500 | INCONCLUSIVE because control is unhealthy |
| 0 of 100 | 0 of 49 | 180 / 180 | INCONCLUSIVE because 49 is below the minimum |

Also test HEALTHY → INCONCLUSIVE → HEALTHY, which must hold, and REGRESSION → HEALTHY → REGRESSION, which must hold. A rollout cannot be promoted by alternating classifications.

These rules are a reproducible safety heuristic for synthetic traffic. Correlated requests, uneven user activity, instrumentation loss and low power limit their use for production experiments. For background on comparison groups and exposure, see the [Google SRE canarying chapter](https://sre.google/workbook/canarying-releases/) and [guarded rollout documentation](https://launchdarkly.com/docs/home/releases/guarded-rollouts).

## 11. PostgreSQL reference schema

Create a Flyway migration from this starting point. Generate UUIDs in the application. Use the database for structural invariants and an application validator for snapshot shape, legal transitions and comparisons. The local credential registry is provisioned separately from product tables.

```sql
CREATE TABLE environments (
    id uuid PRIMARY KEY,
    tenant_key text NOT NULL,
    project_key text NOT NULL,
    env_key text NOT NULL,
    revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
    UNIQUE (tenant_key, project_key, env_key)
);

CREATE TABLE flags (
    env_id uuid NOT NULL REFERENCES environments(id),
    flag_key text NOT NULL CHECK (flag_key ~ '^[a-z][a-z0-9-]{0,63}$'),
    owner_key text NOT NULL,
    description text NOT NULL CHECK (length(description) <= 240),
    salt text NOT NULL CHECK (salt ~ '^[a-z][a-z0-9-]{0,63}$'),
    mode text NOT NULL CHECK (mode IN ('OFF','ON','TARGETED','ROLLOUT','ARCHIVED')),
    audience jsonb NOT NULL DEFAULT '{}'::jsonb,
    changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (env_id, flag_key),
    CHECK (jsonb_typeof(audience) = 'object'),
    CHECK (mode = 'TARGETED' OR audience = '{}'::jsonb)
);

CREATE TABLE snapshots (
    env_id uuid NOT NULL REFERENCES environments(id),
    revision bigint NOT NULL CHECK (revision >= 0),
    payload jsonb NOT NULL,
    published_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (env_id, revision),
    CHECK (jsonb_typeof(payload) = 'object'),
    CHECK (payload ? 'revision' AND
           (payload->>'revision')::bigint IS NOT DISTINCT FROM revision)
);

CREATE TABLE rollouts (
    id uuid PRIMARY KEY,
    env_id uuid NOT NULL,
    flag_key text NOT NULL,
    policy_version text NOT NULL CHECK (policy_version = 'guard-v1'),
    state text NOT NULL CHECK (state IN
        ('RUNNING','PAUSED','COMPLETED','AUTO_ROLLED_BACK','ABORTED')),
    stage smallint NOT NULL CHECK (stage BETWEEN 0 AND 2),
    epoch integer NOT NULL CHECK (epoch >= 1),
    epoch_started_at timestamptz NOT NULL,
    next_window integer NOT NULL DEFAULT 0 CHECK (next_window >= 0),
    started_by text NOT NULL,
    started_at timestamptz NOT NULL,
    closed_at timestamptz,
    FOREIGN KEY (env_id, flag_key) REFERENCES flags(env_id, flag_key),
    UNIQUE (env_id, id),
    CHECK ((state IN ('RUNNING','PAUSED')) = (closed_at IS NULL))
);

CREATE UNIQUE INDEX one_live_rollout_per_environment
    ON rollouts (env_id) WHERE state IN ('RUNNING','PAUSED');

CREATE TABLE observations (
    env_id uuid NOT NULL,
    rollout_id uuid NOT NULL,
    event_id uuid NOT NULL,
    epoch integer NOT NULL CHECK (epoch >= 1),
    revision bigint NOT NULL,
    bucket integer NOT NULL CHECK (bucket BETWEEN 0 AND 9999),
    arm text NOT NULL CHECK (arm IN ('control','candidate')),
    outcome text NOT NULL CHECK (outcome IN ('success','failure','timeout')),
    duration_ms integer NOT NULL CHECK (duration_ms BETWEEN 0 AND 60000),
    received_at timestamptz NOT NULL,
    PRIMARY KEY (rollout_id, event_id),
    FOREIGN KEY (env_id, rollout_id) REFERENCES rollouts(env_id, id),
    FOREIGN KEY (env_id, revision) REFERENCES snapshots(env_id, revision)
);

CREATE INDEX observations_by_window
    ON observations (rollout_id, epoch, received_at);

CREATE TABLE window_decisions (
    rollout_id uuid NOT NULL REFERENCES rollouts(id),
    epoch integer NOT NULL CHECK (epoch >= 1),
    window_no integer NOT NULL CHECK (window_no >= 0),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    classification text NOT NULL CHECK (classification IN
        ('HEALTHY','REGRESSION','INCONCLUSIVE','CONTROLLER_GAP')),
    action text NOT NULL CHECK (action IN
        ('HOLD','ADVANCE','COMPLETE','PAUSE','ROLLBACK')),
    evidence jsonb NOT NULL CHECK (jsonb_typeof(evidence) = 'object'),
    decided_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (rollout_id, epoch, window_no),
    CHECK (ends_at > starts_at)
);

CREATE TABLE audit_events (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    env_id uuid NOT NULL,
    before_rev bigint NOT NULL,
    after_rev bigint NOT NULL,
    actor text NOT NULL,
    operation text NOT NULL,
    flag_key text NOT NULL,
    rollout_id uuid,
    reason text NOT NULL CHECK (length(reason) BETWEEN 1 AND 240),
    details jsonb NOT NULL DEFAULT '{}'::jsonb,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (env_id, before_rev) REFERENCES snapshots(env_id, revision),
    FOREIGN KEY (env_id, after_rev) REFERENCES snapshots(env_id, revision),
    FOREIGN KEY (env_id, flag_key) REFERENCES flags(env_id, flag_key),
    FOREIGN KEY (env_id, rollout_id) REFERENCES rollouts(env_id, id),
    CHECK (after_rev = before_rev OR after_rev = before_rev + 1)
);

CREATE INDEX audit_timeline ON audit_events (env_id, id DESC);
CREATE UNIQUE INDEX one_change_per_revision ON audit_events (env_id, after_rev)
    WHERE after_rev > before_rev;

CREATE TABLE command_receipts (
    env_id uuid NOT NULL REFERENCES environments(id),
    actor text NOT NULL,
    command_key text NOT NULL,
    expected_rev bigint NOT NULL,
    command_body jsonb NOT NULL,
    response_body jsonb NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (env_id, actor, command_key),
    FOREIGN KEY (env_id, expected_rev) REFERENCES snapshots(env_id, revision)
);
```

### 11.1 Data ownership

- Bootstrap an environment and its empty revision 0 snapshot within the same transaction. A second bootstrap must preserve any existing head and history.
- A rollout row keeps the last measured stage even after completion. The flag mode expresses final exposure. Derive the live threshold from the versioned stage table in section 9.
- The snapshot is the canonical SDK history. Keep owner, description, reason and actor in control data and audit details. Include a minimal before and after metadata change in audit where snapshots omit it. Avoid duplicating audience lists in the timeline.
- Record HOLD with equal before and after revisions, plus a reference to the exact decision key in `details`. Record controller transitions with the same decision reference and one new revision. Use an application role without update or delete privileges on history, receipts, observations and snapshots.
- Retain all history for the demo. For extended usage, define retention, replay lifetime and storage capacity before enabling cleanup. In particular, deleting observations shortens the deduplication guarantee. The simple per-request insert path has a deliberate scale ceiling.

### 11.2 Closed-window query

This prepared statement illustrates the aggregation. Bind the same four values from the locked rollout record. In JDBC use positional parameters. Explicitly create an empty summary for a missing arm.

```sql
PREPARE read_window (uuid, integer, timestamptz, timestamptz) AS
SELECT arm,
       count(*) AS requests,
       count(*) FILTER (WHERE outcome IN ('failure','timeout')) AS errors,
       percentile_disc(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95_ms
FROM observations
WHERE rollout_id = $1 AND epoch = $2
  AND received_at >= $3 AND received_at < $4
GROUP BY arm
ORDER BY arm;
```

Use `EXPLAIN (ANALYZE, BUFFERS)` against seeded observations to evaluate the index. Save plans from both small and larger fixtures. Keep exact window percentiles separate from dashboard histogram estimates.

## 12. Transaction rules and concurrent controllers

Use short transactions at PostgreSQL READ COMMITTED with explicit row locks. Follow a single lock order for mutations. Lock the environment, then the affected live rollout if one exists, then the flag. Lock multiple flags in sorted key order if a future command needs them. A read-only preview or snapshot read should use a single join between head and immutable payload. Read the multi-table control view using one consistent query or a repeatable-read transaction.

### 12.1 Operator mutation

```text
authorize caller and validate command structure
begin
  lock authorized environment FOR UPDATE
  inspect receipt by environment, actor and key
  if found, compare expected revision and command, then replay or conflict
  check expected revision against locked head
  lock affected rollout and flag, then recheck transition and policy
  write new control state and calculate new revision = old revision + 1
  compile snapshot from this transaction's state, validate and enforce size limit
  insert immutable snapshot and update environment head
  insert audit event and command receipt
commit
return committed receipt
```

If snapshot compilation, insertion or audit fails, roll back all effects. If the connection closes after commit but before the response, the original command key recovers the receipt. Do not send SSE, call the demo service or perform other remote work inside a database transaction.

### 12.2 Observation receiver

Acquire a shared row lock on the scoped rollout using `SELECT ... FOR SHARE`. This transaction never needs an exclusive environment lock. Validate the submitted revision against immutable snapshots. Check replay before deciding whether an otherwise authentic event is too old. Capture receipt time under the lock and insert using `ON CONFLICT (rollout_id, event_id) DO NOTHING RETURNING event_id`. If nothing was inserted, perform a new SELECT and compare the accepted fields with the stored event. Compare event content without server receipt time.

The controller requires an exclusive rollout lock. A writer that already assigned an earlier receipt time must commit or roll back before the controller can aggregate. A new writer waiting on the controller obtains its timestamp after acquiring the lock. This closes the race where an event could join an already-finalized window.

### 12.3 Controller tick on each replica

1. Find a short list of potentially due RUNNING releases without taking ownership. Derive due time from epoch start and next window number. Distribute scanning across environments.
2. For each candidate, start a new transaction. Attempt to lock that environment with `FOR UPDATE SKIP LOCKED`. If busy, skip it and try again on a later tick. Never use the earlier scan as authorization to act.
3. Lock the rollout with `FOR UPDATE`. Recheck scope, identity, state, epoch and next window. Lock its flag. If the release changed under the scanner, stop this attempt.
4. Capture the database time. Recompute the deadline. Skip an open window. Apply the controller gap rule if required. Otherwise aggregate the closed window in a **new statement after locking** and load at most the two preceding decisions in the same epoch.
5. Insert one decision using the unique key `(rollout_id, epoch, window_no)`. On HOLD increment `next_window`. On ADVANCE increment stage and epoch, reset `next_window` to zero and start a fresh warm-up. On PAUSE hold the current percentage and stop scheduling. A subsequent RESUME resets window number, epoch start and streaks and increments epoch.
6. For manual PAUSE, discard the incomplete window. When RESUME starts a new epoch, earlier undecided observations remain historical only. For a terminal result populate `closed_at`, update the flag and release the live slot. Publish any configuration change and insert its audit event as in section 12.1. Record HOLD evidence and audit without publishing.
7. Commit before reporting success. If the process dies at any earlier instruction, all changes in the transaction disappear. A successor must re-read the durable state. Treat a duplicate decision as a signal to abandon the entire attempt and reread.

Set short lock and statement deadlines. Retry transient deadlocks or lock timeouts with bounded jitter, at most three attempts per operation. Expose exhaustion as a retryable error. Under high write pressure, measure lock wait and observation queue loss. Review [PostgreSQL row lock conflicts](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-ROWS) alongside the concurrency tests.

### 12.4 Races to demonstrate

| Situation | Required result |
|---|---|
| Two operators write from revision 7 | One wins revision 8. The other's distinct command receives 412. |
| Two controllers see the same eligible window | One committed decision. A second scan sees a new cursor, epoch or terminal state. |
| A controller and an operator both try to stop a release | The first commit determines the terminal state. The loser rechecks the head and cannot undo it. |
| A controller advances before an operator's disable | A stale operator request receives 412. Show the new state and require an explicit fresh disable. |
| A stale worker posts an outcome after resume | Older epoch cannot contribute to the new comparison, even at the same threshold. |
| Another flag is disabled between two healthy windows | Preserve that change and retain valid evidence for the original rollout. |

## 13. Access control and operational safety

### 13.1 Minimum roles

Map each credential to an immutable actor ID and one or more explicit grants for the tuple of tenant, project and environment. Authenticate before resolving resources, then enforce resource scope on every database lookup. Local provisioning can load an ignored credential file mounted read-only. Keep application roles distinct from database roles.

| Grant | Read control, audit, windows and preview | Edit staging flags | Start or operate a rollout | Emergency disable | Snapshot and stream | Submit outcomes |
|---|---|---|---|---|---|---|
| Viewer | Yes | No | No | No | No | No |
| Developer | Yes | Yes | Staging only | Staging only | No | No |
| Release operator | Yes | Yes | Yes | Yes | No | No |
| On-call | Yes | No | Pause or abort only | Yes | No | No |
| SDK reader | No | No | No | No | Yes | No |
| Reporter | No | No | No | No | No | Yes |

A release operator may also create OFF flags and archive OFF flags in `demo-prod`. Never allow direct ENABLE or TARGET there. The controller uses internal service authority with its own audit identity. A user cannot set that identity in a body or header. A single demo process uses separate SDK and reporting credentials.

### 13.2 Boundaries and limits

- Generate local credentials at setup and keep them outside version control. Include names and placeholders only in `.env.example`. Redact authorization headers, command bodies and targeting data in logs and tracing. Never pass credentials in stream URLs.
- Bind demo ports to loopback. Any nonlocal deployment requires TLS, managed secret injection, limited database permissions and an authenticated monitoring surface. Use the [OWASP REST guidance](https://cheatsheetseries.owasp.org/cheatsheets/REST_Security_Cheat_Sheet.html) for the deployment review.
- Enforce grants on stream creation and periodic reauthorization. Terminate revoked subscriptions and reject the next snapshot read. A disconnected process cannot observe revocation until it reconnects or its configuration expires.
- Reject malformed and oversized bodies before expensive work. Bound pending writes, open streams per actor and evidence ingestion. Keep an independent capacity limit for operator traffic so a telemetry surge cannot consume every request slot.
- Use synthetic identifiers for TARGETED flags. The full snapshot exposes the list to trusted readers. Do not enter names, email addresses, production customer identifiers, credentials or secrets in descriptions, reasons or attributes.
- Access flags after application authorization. Treat a fallback as an application decision chosen by the caller. Never interpret a missing or true flag as proof of identity or permission.
- Disable fault injection outside the demo profile. Include a test that the fault endpoint is absent in the default configuration.

**Known limitation.** A trusted reporter could misstate its outcome or bucket. The server checks coherence with a known snapshot. It cannot verify application truth without independent instrumentation. Keep reporting credentials separate, compare reported totals with request metrics and document the trust boundary.

## 14. Observability and incident response

### 14.1 Instrument what an operator needs

The configuration service and sample application expose liveness, readiness and private metrics separately. Liveness checks the process loop. Configuration readiness requires a reachable database and compatible schema. The sample remains able to serve the original report when the SDK is cold or stale. Surface degraded flag status independently from application health.

| Metric | Type and bounded dimensions | What it answers |
|---|---|---|
| `flag_evaluations_total` | Counter by reason and variation | How often do clients use fallbacks? |
| `flag_snapshot_age_seconds` | Gauge per instance and configured environment | Which client is close to its freshness deadline? |
| `flag_applied_revision` and `flag_head_revision` | Gauges per instance and configured environment | Is anyone behind the committed head? |
| `flag_sync_total` | Counter by result and trigger | How often does polling repair missed notifications? |
| `flag_stream_connections` | Gauge per coordinator | Have clients disconnected? |
| `rollout_observations_total` | Counter by accepted, duplicate, ignored or invalid result | Is usable evidence reaching the controller? |
| `report_outcome_dropped_total` | Counter by queue or delivery failure | Is the comparison potentially biased? |
| `rollout_decisions_total` | Counter by classification and action | Why is promotion stalled? |
| `rollout_decision_delay_seconds` | Histogram from window close to commit | Is the controller keeping up? |
| `report_duration_seconds` | Histogram by control, candidate or fallback and outcome | Which implementation has a latency or reliability problem? |

Measure SDK evaluation time with a local benchmark and optional sampled instrumentation. Keep arbitrary flag keys, event IDs, subject IDs, raw URLs, revisions and rollout UUIDs out of metric labels. Use structured, access-controlled logs for correlation. Follow the [Prometheus histogram guidance](https://prometheus.io/docs/practices/histograms/) when picking buckets around the chosen latency thresholds.

Use [OpenTelemetry context propagation](https://opentelemetry.io/docs/concepts/context-propagation/) for the operator request, database write, demo report and asynchronous reporting. Record revision and rollout ID in appropriate spans. Correlate asynchronous work with trace links or durable identifiers. A controller decision over hundreds of requests should not appear as a synchronous child of one report.

### 14.2 Dashboard and response guide

Build one Grafana dashboard with four rows. Show rollout stage and last action, comparative request outcomes, per-instance head and age, then delivery loss and controller delay. Keep window counts and formal decisions available from the release API even when Prometheus is unavailable.

| Symptom | First check | Immediate action | Confirm recovery |
|---|---|---|---|
| New code causes failures | Compare arms, counts, revision and age | DISABLE with a reason if exposure is unsafe | Verify OFF head, each applied revision and fresh report responses |
| Dashboard shows no traffic | Check raw report counters, reporter errors and decision API | Pause if evidence is unreliable. Disable if users are affected. | Check queue loss, warm-up and a fresh epoch after resume |
| One instance is stale | Check conditional reads, stream status and credentials | Keep false fallback. Remove the instance from the demo if necessary. | Restore access and verify the latest committed snapshot |
| Controller misses a window | Inspect database locks, process restart and due time | Leave automatic pause in place while investigating | Resume with a new epoch and inspect two fresh windows |
| Database unavailable | Check readiness and last verified client ages | Stop release writes. If necessary route traffic to the known safe application build. | Confirm authoritative head, reconcile every instance and examine gaps before resuming |
| Release already at 100% | Inspect absolute errors and the report version | Manually disable or invoke the application deployment rollback plan | Confirm new requests return to the old version |

**Incident record.** Save symptom, first affected revision, detection time, exposure, first intervention, committed OFF time, final connected client convergence time, stale-client behaviour and one corrective action. Use the same monotonic test observer for elapsed durations, or explicitly account for clock differences.

## 15. Go workflow integration and optional AI analyst

### 15.1 Useful integration with the workflow engine

The [existing research workflow](../Requirement.md#3-reference-workflow-and-data-contracts) extracts sources, composes a report, waits for human approval and exports it. Use `report-v2` to choose between two implementations of `report.compose.v1` with the same input and output contract. Keep the rollout demo independent so both projects remain runnable separately.

**First integration path.** Build a small adapter in the Java report worker. At the first composition attempt for a run, use a stable opaque assignment key, such as the immutable run UUID. This gives a per-run rollout. If the desired unit is a customer, first make a trusted stable customer key available to the worker. A per-run key does not guarantee a consistent experience across runs for one customer.

1. Look up a durable assignment by tenant, run ID, logical report step and activity version. When missing, evaluate once and attempt an insert under a unique key. Persist variation, revision if available, rollout ID, epoch, reason and implementation version. A fallback pins the old implementation.
2. If two attempts race, reread the winning assignment. Both must use that stored value before executing any generator. If the assignment store is unavailable, retry the step through the workflow protocol. Never choose a fresh version halfway through a retry.
3. Reuse the chosen version on retry, lease expiry, process restart and report inspection. Keep both implementations available while pinned runs are unfinished. Existing approvals remain tied to the exact stored report.
4. A rollback changes **new assignments**. If an existing pinned implementation becomes dangerous, pause or cancel the affected work through the workflow engine's documented controls. A flag change alone cannot amend a report or undo an export.
5. Keep assignment storage private to the adapter. Leave the existing four-field `POST /v1/runs` body, submission idempotency checks and export keys unchanged. Any future wire change needs its own versioned contract.

Use this integration for a correctness demonstration. The v1 promotion signal comes from the short-lived report service. Long-running workflow completions may arrive outside their original epoch. Do not mix them into that comparison.

**Acceptance scenario.** Assign a run to v2, simulate a retry after a worker crash, disable the flag and retry the same run. It still uses its pinned v2. A new run uses v1. Confirm that neither run can export without its own approval. An optional Go provider can later reuse the assignment vectors and the snapshot protocol.

### 15.2 Read-only AI release analyst

Build this only after the deterministic controller is complete. Provide one command that summarizes a selected rollout using its structured timeline. Include a deterministic template so the demo works offline.

| Input | Allowed output | Disallowed behaviour |
|---|---|---|
| Sanitized decision rows, counts, error rates, p95, revision changes and a small trusted runbook | Short incident summary, affected cohort, evidence references and suggested diagnostic checks | Changing flags, approving a release, calling administrative tools, disclosing targeting data or inventing causes |

Recompute numbers from source rows outside the model. Validate every cited rollout, epoch and window. If evidence is missing, return an explicit uncertainty statement or a deterministic summary. Keep the analyst credential read-only. Avoid sending raw event payloads or untrusted free-text reasons into a model.

Prepare 12 synthetic evaluation cases covering success, errors, latency, missing data, an unhealthy baseline, pause, controller failure, repeated windows, terminal completion, mixed evidence, unsupported causal claims and irrelevant text. Require zero invented metrics, zero invalid citations and zero administrative effects. Report actual pass counts with the model or template version. An AI summary cannot influence a controller decision.

## 16. Repository setup and delivery

### 16.1 Proposed layout

```text
progressive-delivery/
├── pom.xml
├── mvnw
├── compose.yaml
├── .env.example
├── .github/workflows/verify.yml
├── contracts/             OpenAPI, snapshot schema and shared JSON fixtures
├── evaluator/             Pure Java rules, immutable records and cohort tests
├── sdk-java/              Background HTTP sync, cache, lifecycle and diagnostics
├── provider-openfeature/  Optional adapter over the Java SDK
├── control-plane/         Spring application, JDBC, controller and Flyway migrations
├── demo-reports/          Original and candidate report handlers
├── operations/            Prometheus, Grafana and local-only failure fixtures
├── scripts/               CLI, bootstrap, demo and recovery checks
├── benchmarks/            JMH, k6 and timestamped raw results
└── docs/                  Architecture, decisions, runbook and incident report
```

The evaluator is a shared dependency of preview and the SDK. The SDK and evaluator must build without a JDBC driver or Spring server dependencies. Package the Java library for local Maven consumption and include an example in a separate module. The coordinator must start independently of the demo.

### 16.2 Local contract

These are commands for the **future repository**. Implement and document them as part of delivery. Recommend a compatible JDK, Maven Wrapper, Docker with Compose, curl and a shell. Put optional benchmarking dependencies in a separate profile.

```bash
./mvnw -B verify
./scripts/dev-init
docker compose up --build --wait
./scripts/bootstrap
./scripts/flags --project research --environment staging status
./scripts/demo healthy
./scripts/demo rollback
./scripts/demo disconnected
docker compose down
```

`dev-init` creates local-only development credentials if absent. `bootstrap` seeds missing scopes without rewriting a current flag. Each demo must check for unrelated live releases, fail safely on conflicting state and leave a documented end state. Use unique command keys for each fresh action and a fresh rollout for each scenario. Do not remove persistent volumes in the normal shutdown path.

| Setting | Local value | Purpose |
|---|---|---|
| `CONTROL_URL` | `http://127.0.0.1:8180` | First coordinator |
| `SECOND_CONTROL_URL` | `http://127.0.0.1:8183` | Second coordinator for race and restart tests |
| `DEMO_URLS` | `http://127.0.0.1:8181,http://127.0.0.1:8182` | Two consumers of one environment |
| `DATABASE_URL` | `jdbc:postgresql://db:5432/delivery` | Private Compose service, credentials supplied separately |
| `SDK_POLL_SECONDS` / `SDK_MAX_AGE_SECONDS` | 15 / 60 | Background check and fallback deadline |
| `CONTROLLER_TICK_MS` / `HEAD_SCAN_MS` | 1000 / 500 | Schedulers with bounded work |
| `DEMO_FAULTS_ENABLED` | false | Enable only inside a deliberate local demo profile |

Use separate Compose networks or projects for the workflow and release systems. Map only required host ports. A container must reach another container by service name. Keep database storage on a named volume. Test an upgrade by seeding revision history, applying a forward migration and verifying all earlier snapshots still deserialize.

### 16.3 CI and cloud operations

- **Pull requests.** Compile and run unit, contract and [PostgreSQL integration tests with Testcontainers](https://docs.spring.io/spring-boot/reference/testing/testcontainers.html). Exercise a fresh migration and the previous schema upgrade when available. Use a fake clock for fast policy tests.
- **Main branch.** Build tagged container images, start the [Compose](https://docs.docker.com/compose/) stack, wait for readiness and run a real request through each report version. Capture diagnostic logs on failure and redact credentials.
- **Manual benchmark job.** Use an isolated target. Record the exact source revision, JVM, host resources, database version, active profiles and dataset. Publish raw measurements alongside a summary. Never gate ordinary CI on noisy laptop latency.
- **Optional cloud exercise.** Deploy one private test environment, with a managed database or persistent local test volume, restricted ingress, health checks and an explicit resource cleanup procedure. Use short-lived identity such as [GitHub Actions OIDC](https://docs.github.com/en/actions/concepts/security/openid-connect) if supported by the selected platform. Document expected running cost before provisioning. A paid environment is outside the minimum release.

## 17. Acceptance tests and benchmarks

### 17.1 Minimum automated acceptance suite

Use pure unit tests for deterministic rules, a fake clock and HTTP fixture for SDK behaviour, and real PostgreSQL connections for transaction races. A test must assert the externally visible result and relevant persisted change. Synchronize concurrency tests with barriers. Avoid using arbitrary sleeps to simulate ordering.

| Test | Requirement | Experiment and pass condition |
|---|---|---|
| AT-01 | FR-01 | Seed `acme` and `orbit` with the same project and flag keys. Scope every response and history page to the authenticated tenant. |
| AT-02 | FR-01 | A staging credential cannot fetch, subscribe to, preview or mutate `demo-prod`. A reporter cannot update a flag. |
| AT-03 | FR-02 | Create OFF, target by subject and group, enable, disable and archive. Archived key reuse is rejected. |
| AT-04 | FR-02 | Reject a separator in a key, malformed groups, duplicate targets, unknown mode and a 101st unarchived flag. Preserve the prior head on every failure. |
| AT-05 | FR-02 | Reject direct targeting or enabling in `demo-prod` and an oversized compiled snapshot. |
| AT-06 | FR-03 | Check all four golden vectors, thresholds at 999 and 1,000, and extreme thresholds 0 and 10,000. |
| AT-07 | FR-03 | Compare 10,000 synthetic IDs across restarts and two implementations. Verify every 10% user remains selected at 25% and 50%. |
| AT-08 | FR-04 | With background sync suspended, run 100,000 evaluations. Instrument HTTP, disk and SQL boundaries and assert zero evaluation-triggered calls. |
| AT-09 | FR-04 | Concurrently swap two distinct snapshots while reading. Every returned value, revision, epoch and bucket must correspond to one complete snapshot. |
| AT-10 | FR-05 | Subscribe between a GET and a write. Deliver duplicate and reversed hints. Reconnect after three missed revisions and converge to the latest snapshot. |
| AT-11 | FR-05 | Drop all SSE data while leaving HTTP available. Polling repairs the gap. Write on one replica and read on another. |
| AT-12 | FR-06 | Cold start offline returns a default immediately. A last verified snapshot works at 59,999 ms and expires at 60,000 ms. A verified 304 renews it. |
| AT-13 | FR-06 | Wrong scope, unsupported schema, malformed JSON and a regressing revision never replace or renew the cache. A 403 invalidates it immediately. |
| AT-14 | FR-06 | Close during refresh and deliver a delayed success. The client remains closed. Repeated close leaves no refresh tasks running. |
| AT-15 | FR-07 | Send 100 concurrent identical START calls using one command key. Observe one live rollout, one new revision, one change event and identical receipts. |
| AT-16 | FR-07 | Race different writes from one head. Check one success and one 412. Change a previously used key's payload and obtain 409. |
| AT-17 | FR-08 | Six consecutive healthy windows across three epochs produce 10% → 25% → 50% → ON. Verify no comparative window is created after completion. |
| AT-18 | FR-08 | One healthy window followed by insufficient data breaks the streak. Three consecutive inconclusive windows pause. |
| AT-19 | FR-09 | Run each numerical fixture in section 10.5. After two regressions verify OFF, terminal state and linked decision evidence. |
| AT-20 | FR-09 | Regress after a successful promotion and an unrelated flag edit. Rollback preserves that edit at a strictly greater revision. |
| AT-21 | FR-10 | Pause keeps assignments stable, disables measurement and blocks a second live release. Resume starts a new epoch at the same stage. |
| AT-22 | FR-10 | With no telemetry, abort a paused rollout and disable a running one. Both publish OFF. No later controller tick can promote either. |
| AT-23 | FR-11 | Force failure after compiling the snapshot but before audit insertion. Confirm no partial head update, receipt, event or SSE hint. |
| AT-24 | FR-11 | Replay after a committed response is lost and a later edit has occurred. Return the old receipt and leave the new head intact. |
| AT-25 | FR-12 | Repeat an event concurrently. Accept one row. Reject a conflicting duplicate and an arm inconsistent with the supplied bucket. |
| AT-26 | FR-12 | Check warm-up, exact left and right boundaries, stale epochs, unrelated revisions, unknown rollout and missing arm. Each event affects at most one window. |
| AT-27 | FR-12 | Block the reporter, fill the queue and trigger drops. Report requests continue. Missing evidence cannot advance a release. |
| AT-28 | FR-13 | Race two controller replicas on one due window. Assert one decision and at most one publication. |
| AT-29 | FR-13 | Stop a controller before commit and again just after commit. Restart and verify one durable outcome. A full extra window of downtime forces PAUSED. |
| AT-30 | FR-13 | Hold an observation transaction open across window close. The controller waits or retries and counts the committed event exactly once. |
| AT-31 | FR-14 | Trace a configuration change through publication and application. Verify no credentials or subject IDs appear in exported telemetry. |
| AT-32 | FR-14 | Disable the monitoring stack. Decisions still use stored observations and are visible via the management API. |
| AT-33 | FR-15 | Send the same subject to both report instances. Switch the handler without redeploying. Repeat through the OpenFeature adapter when present. |
| AT-34 | FR-15 | Test unsupported adapter types, missing context and stale configuration with both caller defaults. Check reported diagnostics. |
| AT-35 | FR-16 | From a clean checkout, run verification, initialize, bootstrap twice, exercise a rollback, restart and read the same history. |
| AT-36 | FR-16 | Verify the default profile has no fault endpoint and a scan of committed fixtures and CI output finds no live credentials. |

### 17.2 Benchmarks to publish after implementation

Treat these numbers as **proposed acceptance targets**. Report a missed target and its cause honestly. Keep functional correctness separate from machine-dependent performance.

| Question | Workload and measurement | Initial target |
|---|---|---|
| How expensive is a local decision? | JMH sample-time mode, 100 cached flags, rotating valid contexts, 1 and 8 threads. Use at least 2 forks, 5 warm-up iterations and 10 measured iterations per fork. Consume the returned decision. | p99 below 1 ms on the documented machine. Zero request-path network calls is a hard requirement. |
| How fast do connected clients apply a change? | Issue 100 sequential staging toggles, waiting for both instances each time. Measure from before PATCH until the last target acknowledges the revision. Report p50, p95 and maximum. | p95 under 2 seconds with healthy SSE and no induced faults. |
| How long does recovery take with no stream? | Suppress hints and keep the snapshot endpoint healthy. Randomize change time relative to polling and repeat 20 times. | Both instances converge within 20 seconds per trial under healthy local HTTP. |
| Can the demo handle comparison traffic? | Use [k6](https://grafana.com/docs/k6/latest/testing-guides/api-load-testing/) at 40 requests/second across 10,000 uniformly sampled subjects for 5 minutes. Include both application replicas. | No unexpected application errors, dropped test iterations or dropped outcomes in the healthy run. |
| How long does an automatic rollback take? | Enable a deterministic candidate fault before a new 10% stage and sustain the preceding load. Record stage start, each closed window, OFF commit and last connected consumer update. | Under 70 seconds from stage start under sufficient traffic, then verify 100 new requests use control. |
| Does isolation work when the service disappears? | Disable one client's network after verification. Roll back elsewhere, keep serving and track that client's last candidate decision. | No candidate decision at or beyond 60 seconds from its last verification when the caller default is false. |

Never equate propagation time with per-request evaluation latency. Report request count, distinct subjects, sample loss, CPU, memory, database connections and test duration with the percentiles. Include a baseline without flag checks. Repeat end-to-end runs at least three times and preserve results from unsuccessful trials.

### 17.3 Reference checks completed for this specification

The Java cohort example was compiled with `--release 21` and compared with Go IEEE CRC-32 and Python over `user-001` through `user-10000` using minimum three-digit padding. All 10,000 assignments agreed. The observed candidate counts were 1,007 at 10%, 2,526 at 25% and 5,045 at 50% in the staging fixture. These numbers apply only to those inputs.

The reference DDL and prepared aggregation query were exercised on an isolated PostgreSQL 16.2 instance. The fixture checked the live-slot constraint for running and paused releases, row-lock contention, duplicate event and decision keys, transaction rollback and the exclusive right boundary of the query. It returned 100 control and 100 candidate observations with 1 and 6 failures respectively. These checks cover specification examples. Application tests and performance measurements remain future deliverables.

## 18. Seven-week implementation plan

Reserve 13 of the available 27 hours per week for this project. Keep the remaining 14 hours for the existing interview, study and application routine. The table assigns eight hours to building, four to testing and operations, and one to reviewing evidence or learning a relevant concept. Total project effort is 56 + 28 + 7 = **91 hours**.

| Roadmap week | Build · 8 h | Test and operate · 4 h | Review · 1 h | Exit evidence |
|---|---|---|---|---|
| 10 · Mar 1–7 | Set up the Maven modules, fixture, migration and pure evaluator. Implement creation, OFF and staging targeting. | Boot PostgreSQL and CI. Test validation, vectors and cross-tenant isolation. | Explain stable allocation and why changing the salt reshuffles users. | A repeatable test shows identical decisions for the same subject. |
| 11 · Mar 8–14 | Finish management commands for direct modes, role checks, immutable snapshots, receipts, preview and audit. | Race concurrent writes and simulate a lost response. Include a database rollback test. | Draw the transaction boundary from memory. | Two writers cannot silently overwrite one another. |
| 12 · Mar 15–21 | Build the Java client, atomic cache, HTTP revalidation and two report handlers. | Test missing configuration, 304, malformed data, revocation and the 60-second cutoff. | Explain why fallback is a caller responsibility. | Disconnect the control service and keep serving reports. |
| 13 · Mar 22–28 | Add SSE, revision watcher, START, PAUSE, RESUME, ABORT and DISABLE. | Run two consumers. Drop hints, re-establish a connection and exercise emergency disable. | Explain the difference between deployment and release. | **March checkpoint** shows sticky 10% assignment, recovery and manual rollback. |
| 14 · Mar 29–Apr 4 | Implement outcome queue, observation deduplication, window aggregation and the pure decision function. | Validate receipt timing, transaction locks and numerical fixtures with PostgreSQL. | Practise explaining error percentage points and nearest-rank p95. | A test can reproduce every decision from stored evidence. |
| 15 · Apr 5–11 | Wire the controller, automatic progression, pause, rollback and history read API. | Race replicas and inject real failures. Measure controller lag, connected convergence and fallback. | Review one incident timeline and identify a blind spot. | Both successful and regressed releases run from scripts without operator edits. |
| 16 · Apr 12–18 | Finish operational scripts, API examples, metrics and the Java provider adapter if time permits. | Run a clean checkout, benchmarks and the failure video. Check CI and document limitations. | Rehearse the five-minute interview walkthrough. | A tagged demo with a README, measured results, runbook and honest scope statement. |

### First Saturday session · six hours

1. **45 minutes.** Generate the repository, pin the Java release and run a minimal CI build.
2. **75 minutes.** Implement the pure bucket function, golden vectors and threshold boundaries.
3. **60 minutes.** Implement the Boolean evaluator and caller defaults. Test missing context.
4. **90 minutes.** Start PostgreSQL and load the environment, flag and snapshot migration.
5. **60 minutes.** Seed one staging flag and show a preview for `user-001` and `user-002`.
6. **30 minutes.** Record what is working, what failed and the next failing integration test.

This session counts toward week 10. If the schedule slips, remove the custom CLI in favour of documented HTTP scripts, then defer the dashboard, adapter and richer traces. Keep deterministic evaluation, scoped writes, fallback, evidence integrity, automatic rollback, tests and the repeatable demo. Skip all P2 work until the release checklist is complete.

## 19. Release checklist and demonstration

### 19.1 Release candidate

- [ ] A new developer can run the demo from a clean checkout with local credentials and no paid services.
- [ ] A flag can be created, previewed, targeted, progressively released, paused, resumed, disabled and archived through the documented API.
- [ ] Two Java consumers agree on the same snapshot. Evaluation remains local and uses the documented fallback during isolation.
- [ ] Stale writes, replayed commands, duplicate observations, cross-tenant access and invalid transitions are covered by automated tests.
- [ ] At 10%, 25% and 50%, the controller compares actual report results and can perform a measured rollback. Confirm the manual recovery path at 100%.
- [ ] The same healthy, failed and disconnected scenarios are repeatable without removing database history.
- [ ] A controller restart leaves one committed action per decided window. A competing replica cannot publish a duplicate revision.
- [ ] Audit events, control revisions and stored evidence explain a failed release from beginning to end.
- [ ] The README identifies delivered P0 and P1 items, pending work and known limitations. Attach raw benchmark data and reproduction commands.
- [ ] Live credentials, real customer identifiers and private configuration are absent from shared recordings, screenshots, commits and benchmark logs.

### 19.2 Ninety-second demonstration

Record full runs first. For the disconnected segment, cut only the second instance's configuration connection just after the first regression window. Keep the first instance connected throughout and sustain enough traffic for both arms. Verify the disconnected client's last successful check against its monotonic freshness clock. Edit for time with visible timestamps and clearly identify any skipped waiting periods. Keep an uncut run or raw event timeline alongside the short video.

| Video time | What to show | What to explain |
|---|---|---|
| 0–12 s | Two instances, the same running application build and a fresh OFF flag | The old behaviour is the fallback. |
| 12–25 s | Start the 10% stage and send `user-001` and `user-002` to both replicas | Assignment is local and stable. The same users see the same code. |
| 25–40 s | Introduce candidate-only timeouts while control stays healthy | Show application outcomes and the number of requests in each arm. |
| 40–57 s | Display two real closed windows, their error rates and the rollback decision | One noisy window is insufficient. Highlight the measured reason for rollback. |
| 57–70 s | Show a higher OFF revision on the control service and the connected client | New reports use the original generator without a redeploy. |
| 70–82 s | Show the pre-isolated client crossing its freshness limit, followed by a reconnect | A missed kill switch is possible. The documented fallback limits exposure. |
| 82–90 s | Show the decision history and link to raw results | A reviewer can reproduce the action and inspect the limitations. |

### 19.3 Interview preparation

Be ready to draw the complete evaluation and write paths without an IDE. Choose one failed test and explain what made the original implementation unsafe.

| Likely question | A strong answer should cover |
|---|---|
| Why keep an SDK instead of calling the service for each request? | Request-path latency, a local immutable reference, update delay, bounded staleness and the cost of maintaining client libraries. |
| What happens when the same flag changes twice during a reconnect? | A revision hint only triggers a read. The newest complete snapshot wins. |
| Why have both revision and epoch? | An unrelated change can advance revision without invalidating the current comparison. Resume must discard an old streak at the same percentage. |
| Why can a paused flag still cause an incident? | Pausing freezes the current exposure. Disable to stop new assignments after propagation. |
| How do you prevent a missed acknowledgement from creating a second rollout? | Scope the command key, compare validated intent, persist receipt and revision atomically and authorize every replay. |
| Can the measurements prove the new code caused the incident? | Explain the concurrent control, baseline guard, uneven traffic, partial delivery, limited sample size and absence of causal proof. |
| Where would this design break at much higher volume? | Identify a measured bottleneck in outcome inserts, row contention, polling, snapshot bandwidth or retention before introducing another system. |

### 19.4 Portfolio language after delivery

Use these examples only for work that has actually passed the corresponding checks. Replace every bracketed value from saved results. Leave out a claim if there is no supporting artifact.

- Built a Java and Spring Boot feature management service with a local evaluation SDK, deterministic percentage rollouts and versioned configuration distributed to **[measured instance count]** consumers.
- Implemented automated rollback using concurrent control and candidate outcomes. Detected **[specific injected regression]** and restored the original behaviour on connected clients in **[measured elapsed time]** under **[measured request rate]**.
- Verified command idempotency and controller recovery with **[actual concurrency]** concurrent requests, real PostgreSQL transactions and process-restart tests.

Link to the repository, one architecture diagram and the demonstration. Distinguish a reproducible local benchmark from production usage.

## 20. Design decisions and reading

### 20.1 Decisions worth recording in the repository

| Decision | Why it fits the first release | Evidence that would justify revisiting it |
|---|---|---|
| One Spring Boot service with explicit modules | A single database transaction can publish state and its history together. | Independent scaling pressure or consistently different operational needs across modules. |
| Full environment snapshots | Missing multiple changes is easy to recover from. | Measured snapshot size or bandwidth exceeds the agreed limit. |
| SSE plus conditional polling | Fast change hints and a second recovery path share one HTTP surface. | Persistent stream instability, too many idle connections or costly head scans. |
| PostgreSQL observations and a scheduled controller | The evidence and decision remain inspectable during restarts. | Measurable ingest contention, excessive window query cost or retention pressure. |
| One live rollout per environment | Simplifies interaction between simultaneous releases and improves the demo's interpretability. | An application needs independent concurrent experiments and has an explicit interference policy. |
| Fixed, conservative fallback | Report generation has a known working implementation. | A different domain needs per-feature expiry or a stronger emergency control mechanism. |
| Read-only AI extension | The release decision stays deterministic and reproducible. | Demonstrated need for better explanations, with a measured improvement over the template. |

### 20.2 Extension order

1. Complete the OpenFeature adapter and SDK compatibility suite if deferred. Publish a local Java dependency and integrate it into a second application.
2. Pin generator selection in the workflow engine's Java report worker. Show a retry after a flag change and the independent approval boundary.
3. Add a Go evaluator and run the shared assignment and snapshot fixtures in both languages.
4. If measurements justify it, prototype durable event fan-out through Kafka or a cache for configuration reads. Preserve the database commit boundary, deduplication and snapshot recovery tests. Compare resource use before and after.
5. Add a single reproducible cloud deployment with Terraform and, when there is a concrete orchestration exercise, Kubernetes. Test restart, scaling, shutdown and teardown. Keep a flag rollback separate from a container image rollback.
6. Evaluate the read-only AI analyst against the template and the 12-case set. Retain the smallest implementation that improves incident review.

### 20.3 Reading tied to implementation

| When | Reading and exercise |
|---|---|
| Before designing the SDK | Read the [OpenFeature evaluation API](https://openfeature.dev/specification/sections/flag-evaluation/) and [provider contract](https://openfeature.dev/specification/sections/providers/). List the minimum information needed to distinguish a valid false from fallback. |
| Before implementing distribution | Read the [conditional request rules](https://www.rfc-editor.org/rfc/rfc9110.html#name-conditional-requests) and [server-sent events specification](https://html.spec.whatwg.org/multipage/server-sent-events.html). Sketch recovery after receiving a hint and losing the subsequent HTTP response. |
| Before writing concurrent operations | Read [PostgreSQL explicit locking](https://www.postgresql.org/docs/current/explicit-locking.html) and [transaction isolation](https://www.postgresql.org/docs/current/transaction-iso.html). Recreate an observation writer and a controller sharing one rollout. |
| Before enabling automation | Read [Canarying Releases](https://sre.google/workbook/canarying-releases/). Explain which failures affect both arms and how the baseline guard reacts. |
| Before sharing measurements | Review [Prometheus histograms](https://prometheus.io/docs/practices/histograms/) and [k6 API testing](https://grafana.com/docs/k6/latest/testing-guides/api-load-testing/). Distinguish the dashboard estimate, the exact observed percentile and the end-to-end recovery interval. |

**Start with one small proof.** Given the same staging snapshot and `user-002`, a pure Java test should always select the candidate at 10%. Given `user-001`, it should always return control. Build the service around that reproducible decision.
