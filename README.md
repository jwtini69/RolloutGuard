![RolloutGuard — Feature flags for Java applications](docs/images/rolloutguard.svg)

[![Verify](https://github.com/jwtini69/RolloutGuard/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/jwtini69/RolloutGuard/actions/workflows/verify.yml)
[![Java 21+](https://img.shields.io/badge/Java-21%2B-235473)](pom.xml)
[![Spring Boot 4.2.1](https://img.shields.io/badge/Spring_Boot-4.2.1-28734a)](control-plane/pom.xml)
[![PostgreSQL 18](https://img.shields.io/badge/PostgreSQL-18-315981)](compose.yaml)
[![Bruno collection](https://img.shields.io/badge/Bruno-22_requests-b45309)](Bruno/README.md)

# RolloutGuard

Release a feature to a stable group of users, check exactly who receives it, and turn it off without redeploying. RolloutGuard combines a Spring Boot control plane, PostgreSQL and a Java SDK that evaluates Boolean flags in memory.

The included demo runs two copies of a report application. Start a 10% rollout and both copies select **v2 for `user-002`** and **v1 for `user-001`** once they have the same revision. Disable the flag and both return to v1 on their next refresh.

**Available today** · Scoped flag management, manual rollouts, local evaluation, preview and audit history. Operators control releases. Automatic promotion, regression detection and rollback are [planned](#roadmap).

[Quickstart](#run-locally) · [Bruno demo](#try-a-manual-rollout) · [Architecture](#architecture) · [Repository map](#repository-structure) · [HTTP](#http-reference) · [Java SDK](#java-sdk) · [Troubleshooting](#troubleshooting)

## Run locally

Use a JDK **21 or newer**, Docker with Compose v2 or newer, Bash, OpenSSL, Python 3 and curl. The Maven Wrapper downloads Maven. The commands below work from **Fish or Bash** on Linux. Start Docker before building.

### 1. Build and start the control plane

```sh
git clone https://github.com/jwtini69/RolloutGuard.git
cd RolloutGuard
./mvnw -B verify
./scripts/run-local
```

Already cloned? Run the last two commands from the repository root. Leave this terminal open. The [launcher](scripts/run-local) generates missing local credentials, starts PostgreSQL, provisions the application login and starts the packaged JAR. Flyway applies migrations and bootstrap seeds missing scopes without resetting existing flags.

In a second terminal at the repository root, check [health](http://127.0.0.1:8180/actuator/health) and prepare Bruno.

```sh
curl -fsS http://127.0.0.1:8180/actuator/health
./scripts/setup-bruno
```

Look for `"status":"UP"`. For a terminal-only demonstration, follow the [curl walkthrough](docs/manual-rollout.md) instead of the Bruno steps below.

### 2. Start the report applications

Run each command in a separate terminal at the repository root. Both processes use the same staging reader credential.

| Process | Command | Local address |
| --- | --- | --- |
| Report A | `./scripts/run-local reports 8181` | `http://127.0.0.1:8181` |
| Report B | `./scripts/run-local reports 8182` | `http://127.0.0.1:8182` |

The control plane listens on `127.0.0.1:8180` and PostgreSQL on `127.0.0.1:55432`. Linux users can also run [both report instances through Compose](Bruno/README.md#setup).

### 3. Request a report

```sh
curl -fsS http://127.0.0.1:8181/demo/reports \
  -H 'Content-Type: application/json' \
  -d '{"subject":"user-002","fixtureId":"cloud-01"}'
```

On a fresh database after the first SDK refresh, the flag is absent. The demo uses its safe default and returns this response.

```json
{
  "generator": "v1",
  "fixtureId": "cloud-01",
  "report": { "services": 3, "monthlyCostCents": 12500 },
  "reason": "FLAG_NOT_FOUND",
  "revision": 0
}
```

An explicit OFF decision also gives v1, with reason `STATIC`. Both generators preserve the same report facts. The demo profile includes the reason and revision so you can tell which decision produced the report.

## Try a manual rollout

In Bruno, choose **Open Collection**, select the [`Bruno/` folder](Bruno/) and choose **Local**. Send the requests individually. Running the entire collection would change your staging configuration and archive a disposable flag.

| Step | Request | What to check |
| --- | --- | --- |
| 1 | **Inspect → Read control** | Saves the environment revision and any matching live rollout ID. |
| 2 | **Flag setup → Create flag** | Only if `report-v2` is missing. Skip this if it is already OFF. Review any active release before changing it. |
| 3 | **Inspect → Fetch snapshot**, then **Revalidate snapshot** | The flag is OFF. An unchanged revision returns HTTP 304 with no body. |
| 4 | **Manual rollout → Start at 10 percent** | From OFF, the control plane creates a running rollout at stage 0, epoch 1. |
| 5 | **Inspect → Preview user-001** and **Preview user-002** | The current published configuration returns `false` and `true` respectively. |
| 6 | **Reports → Instance A / B** | Allow up to 16 seconds for a normal poll. Compare both users on both instances at the same revision. |
| 7 | **Manual rollout → Pause**, then **Resume** | The selected users stay the same. Resume starts a fresh measurement period, called an epoch. |
| 8 | **Manual rollout → Abort**, then **Inspect → Audit history** | The flag returns to OFF. Verify both instances return v1 after refresh. |

> [!IMPORTANT]
> **Pause keeps the current users on v2.** To stop exposure, abort the specific rollout or use **Emergency disable** on an active flag. Disable requires the latest revision and works without a rollout ID. Clients apply the change on refresh.

The [Bruno guide](Bruno/README.md) explains all 22 requests, authentication, optional history filters and retries. To shut down, press Ctrl+C in each Java terminal, then run `./scripts/run-local stop`. The database volume and credentials remain available for your next session.

## Architecture

![An operator submits a change to Spring Boot. PostgreSQL stores the revision. Two report instances refresh their SDK caches and make consistent local decisions.](docs/images/architecture.svg)

1. **Write once.** [CommandService](control-plane/src/main/java/dev/delivery/controlplane/control/CommandService.java) authorizes the actor, locks the environment and checks for an exact retry before checking the expected revision.
2. **Publish atomically.** [ConfigurationPublisher](control-plane/src/main/java/dev/delivery/controlplane/control/ConfigurationPublisher.java) builds the new revision once. The flag change, snapshot, environment head, audit event and command receipt commit together.
3. **Refresh in the background.** The SDK polls every 15 seconds with up to one second of jitter. A snapshot is the complete configuration for one tenant, project, environment and revision. Preview and the SDK share [strict decoding](snapshot-wire/src/main/java/dev/delivery/wire/SnapshotDecoder.java).
4. **Decide locally.** [ReportApi](demo-reports/src/main/java/dev/delivery/reports/ReportApi.java) reads one decision at request entry. The chosen generator finishes even if a new snapshot arrives mid-request. Evaluation performs no HTTP, SQL or disk I/O.

### How users are selected

The [evaluator](evaluator/src/main/java/dev/delivery/evaluator/Cohort.java) computes `CRC32(UTF-8 input) % 10000`. The input contains six fields in order, separated by pipes with no trailing newline.

```text
tenant|project|environment|flagKey|salt|targetingKey
acme|research|staging|report-v2|cohort-1|user-002
```

A 10% release selects buckets **0 through 999**. The percentage describes the share of buckets. Actual traffic depends on which users make requests.

| Staging subject | Bucket | OFF | Running at 10% | Paused at 10% | After disable |
| --- | ---: | --- | --- | --- | --- |
| `user-001` | 8,376 | v1 | v1 | v1 | v1 |
| `user-002` | 546 | v1 | **v2** | **v2** | v1 |
| `user-003` | 2,180 | v1 | v1 | v1 | v1 |

Each environment allows one running or paused rollout, up to 100 unarchived flags and a 256 KiB snapshot. The same flag key in another environment has independent state. See the [snapshot schema](contracts/snapshot.schema.json) and [example rollout snapshot](contracts/staging.json).

## Repository structure

[![Repository tree showing the five Maven modules, Bruno collection, contracts, scripts, docs, CI and build files](docs/images/repository-tree.svg)](docs/images/repository-tree.svg)

| Module | Start reading here |
| --- | --- |
| [control-plane](control-plane/) | [RolloutCommands](control-plane/src/main/java/dev/delivery/controlplane/rollout/RolloutCommands.java) handles state changes. [Migrations](control-plane/src/main/resources/db/migration/) define the database rules. |
| [demo-reports](demo-reports/) | [Generators](demo-reports/src/main/java/dev/delivery/reports/Generators.java) implements both versions against the same [synthetic dataset](demo-reports/src/main/resources/cloud-01.json). |
| [sdk-java](sdk-java/) | [FlagClient](sdk-java/src/main/java/dev/delivery/sdk/FlagClient.java) exposes decisions. [SnapshotSync](sdk-java/src/main/java/dev/delivery/sdk/SnapshotSync.java) handles freshness and recovery. |
| [snapshot-wire](snapshot-wire/) | [SnapshotDecoder](snapshot-wire/src/main/java/dev/delivery/wire/SnapshotDecoder.java) checks scope, shape, order and limits before accepting JSON. |
| [evaluator](evaluator/) | [FlagEvaluator](evaluator/src/main/java/dev/delivery/evaluator/FlagEvaluator.java) implements Boolean decisions in plain Java. |

## HTTP reference

The local control prefix is `http://127.0.0.1:8180/v1/projects/research/environments/staging`. The bearer credential determines the tenant. The default local registry grants access to `acme/research/staging`.

| Method | Path | Credential | Purpose |
| --- | --- | --- | --- |
| GET | `/control` | Operator | Read flags, live rollout and the current control ETag. |
| PATCH | `/control` | Operator | Submit one command with a reason and expected revision. |
| POST | `/preview` | Operator | Evaluate a subject without changing state. |
| GET | `/audit` | Operator | Read history with optional flag, rollout and cursor filters. |
| GET | `/snapshot` | SDK reader | Fetch or revalidate a complete snapshot. |
| GET | `/actuator/health` | Public | Check health at the root of port 8180. |
| POST | `/demo/reports` | Public demo | Request a report at the root of port 8181 or 8182. |

Use `If-Match: "rev-N"` and a new `Idempotency-Key` for each new command. If a response is lost, retry the original body, key and expected revision. The server returns the original receipt. For snapshot reads, use `If-None-Match: "cfg-N"` instead.

<details>
<summary>All nine control commands and their preconditions</summary>

Every command includes `op`, `flagKey` and `reason`.

| Command | Extra fields | Effect |
| --- | --- | --- |
| `CREATE` | `owner`, `description`, `salt` | Reserve a new key in OFF mode. |
| `TARGET` | `subjects`, `groups` | Select staging users or groups from OFF or TARGETED. |
| `ENABLE` | None | Turn ON for all staging users from OFF or TARGETED. |
| `START` | `policy` set to `guard-v1` | Begin at 10% from OFF if the environment has no live release. |
| `PAUSE` | `rolloutId` | Keep assignments and suspend measurement eligibility. |
| `RESUME` | `rolloutId` | Resume at the same stage with a fresh epoch. |
| `ABORT` | `rolloutId` | End a running or paused release and publish OFF. |
| `DISABLE` | None | Turn an active flag OFF and end its live release, if any. |
| `ARCHIVE` | None | Remove an OFF flag from future snapshots. Its key remains reserved. |

</details>

[OpenAPI contract](contracts/openapi.yaml) · [Bruno endpoints](Bruno/README.md#local-endpoints) · [curl examples](docs/manual-rollout.md)

## Java SDK

Install the SDK and its dependencies locally with `./mvnw -B -pl sdk-java -am install`. Add the dependency to your application's Maven build.

```xml
<dependency>
    <groupId>dev.delivery</groupId>
    <artifactId>sdk-java</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Provide the raw SDK reader credential as `DELIVERY_READER_TOKEN`. The [reports launcher](scripts/run-local) loads it automatically for the demo. In a long-running application, share one client per environment, start it at application startup and close it on shutdown.

```java
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.sdk.FlagClient;
import dev.delivery.sdk.Scope;
import java.net.URI;
import java.time.Duration;
import java.util.List;

class Example {
    public static void main(String[] args) throws InterruptedException {
        var scope = new Scope("acme", "research", "staging");
        try (var client = new FlagClient(URI.create("http://127.0.0.1:8180"), scope,
                () -> System.getenv("DELIVERY_READER_TOKEN"))) {
            client.start();
            client.awaitReady(Duration.ofSeconds(5));
            var user = new EvaluationContext("user-002", List.of());
            var decision = client.booleanDetails("report-v2", false, user);
            System.out.println(decision.value() + " " + decision.reason());
        }
    }
}
```

Use `booleanValue` when you only need the result. Use `booleanDetails` to distinguish a real OFF decision from a fallback, inspect the bucket, or trace a request to its revision.

### When the control plane is unreachable

The SDK measures freshness from the start of the last successful verification. A valid 200 response or a 304 matching the cached ETag renews freshness. Failed retries never extend it. The client keeps no disk cache.

| Client status | Decision behavior |
| --- | --- |
| NOT_READY | Immediately use the supplied default until the first valid fetch. |
| FRESH | Evaluate the verified snapshot. |
| DEGRADED | Refresh failed. Continue evaluating the last verified snapshot while younger than 60 seconds. |
| STALE | Use the default at age 60 seconds or older. A successful refresh restores evaluation. |
| REVOKED | A 401 or 403 clears the snapshot. Start a new client with a valid credential. |
| CLOSED | Use the default. Calling close again is safe. |

Fallback decisions have no variation or measurement eligibility. Revision `-1` means no snapshot is retained. Status reports a monotonic verification timestamp in nanoseconds, meaningful only within the same process. See the [live integration test](control-plane/src/test/java/dev/delivery/controlplane/SdkIntegrationTest.java) for creation, targeting, revalidation and revocation.

A disconnected instance may continue serving a previously selected user v2 for almost 60 seconds after a disable. The demo passes `false` as its fallback, so a stale client chooses v1. In-flight requests keep their original decision.

## Verification

[GitHub Actions](.github/workflows/verify.yml) runs the Maven verification suite on Java 21 for pushes and pull requests. Testcontainers starts disposable PostgreSQL 18 databases. The tests do not require a running demo.

| Check | Command |
| --- | --- |
| Evaluator only, without Docker | `./mvnw -B -pl evaluator test` |
| SDK and dependencies, without Docker | `./mvnw -B -pl sdk-java -am test` |
| Full build and integration tests | `./mvnw -B verify` |
| Independent Python check after verification | `python3 scripts/check-cohorts.py evaluator/target/cohorts.csv` |

The parity check compares 10,000 synthetic users. Expected counts are 1,007 at 10%, 2,526 at 25% and 5,045 at 50%. The latter thresholds exercise the evaluator independently of the manual demo.

Three tests worth reading are the [100 concurrent starts](control-plane/src/test/java/dev/delivery/controlplane/rollout/RolloutCommandsTest.java), [manual recovery and permissions](control-plane/src/test/java/dev/delivery/controlplane/rollout/RolloutLifecycleTest.java) and [two instances switching versions](demo-reports/src/test/java/dev/delivery/reports/ReportApiTest.java).

## Local configuration

| Setting | Used by | Purpose |
| --- | --- | --- |
| `POSTGRES_PASSWORD` | Compose and Flyway | Database owner credential for local setup and migrations. |
| `ROLLOUTGUARD_APP_PASSWORD` | Control plane | Restricted runtime login for normal queries and writes. |
| `DELIVERY_CREDENTIALS` | Control plane | Path to the local actor and grant registry. |
| `DELIVERY_READER_TOKEN` | Report application | SDK access to staging snapshots. |
| `DELIVERY_ENDPOINT` | Report application | Control plane URL, defaulting to `http://127.0.0.1:8180`. |

The launcher reads or creates files under `.secrets/`. Keep both password files for the lifetime of the database volume. [Bruno setup](scripts/setup-bruno) writes only the local operator and reader tokens to `Bruno/.env`. Git ignores both locations. Keep credentials out of shared exports, logs and screenshots.

**Existing databases** — keep the original owner password. The launcher runs [role provisioning](scripts/provision-runtime) before Flyway applies [V3](control-plane/src/main/resources/db/migration/V3__runtime_permissions.sql). Repeating setup preserves existing passwords. The runtime role can read and append history but cannot update, delete or truncate it.

**Scope and access** — bootstrap creates `acme/research/staging`, `acme/research/demo-prod` and `orbit/research/staging`. The local operator and reader credentials cover only the first scope. Direct targeting and enablement are staging-only. Use synthetic IDs because trusted SDK readers receive the full targeting lists.

This setup is for local evaluation. Before a nonlocal deployment, separate migrations from the running application, use managed credentials and TLS, and review the [access and operational requirements](project-requirements.md#13-access-control-and-operational-safety).

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Missing JAR or stale code | Run `./mvnw -B verify` from the repository root and restart the affected Java process. |
| Docker or Testcontainers cannot connect | Start the Docker daemon and confirm `docker info` works for your user. |
| `ROLLOUTGUARD_APP_PASSWORD` is unset | Use `./scripts/run-local` to load credentials and provision the role in the same process. |
| Database password rejected | Restore the original password files for this volume. Provisioning does not reset existing passwords. |
| Bruno returns 401 or 403 | Select Local, check the credential and scope, run `./scripts/setup-bruno` after rotation, then reopen the collection. |
| HTTP 409 or 412 | Read control again. Check the current mode, live rollout ID, command key and revision before deciding whether to retry. |
| Preview and report disagree | Compare revisions. Preview reads the committed head while each SDK refreshes independently. Check the report reason after a polling cycle. |
| Port already in use | Reuse the running instance or stop it before launching another. For a different report port, update the corresponding Bruno environment URL. |

## Roadmap

| Stage | Scope |
| --- | --- |
| Complete · 01–16 | Deterministic evaluation, scoped commands, snapshot distribution, Java SDK, demo reports and manual recovery. |
| Next · 17–19 | Server-sent revision hints, recovery after missed updates and operator tooling. |
| Planned · 20–28 | Request outcomes, comparison windows, automatic promotion and rollback, controller recovery and reproducible demonstrations. |
| Planned · 29–33 | Release verification, tracing, benchmarks, an optional OpenFeature adapter and release documentation. |

See the [task checklist](docs/superpowers/plans/2027-01-01-rolloutguard.md), [implementation plan](implementation-plan.md) and [acceptance criteria](project-requirements.md#17-acceptance-tests-and-benchmarks). For changes, include a regression test, run the relevant verification commands and keep the contracts and Bruno examples aligned with the implementation.
