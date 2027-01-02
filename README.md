# Progressive Delivery

A Java feature management project for releasing a new report generator gradually. The goal is to deploy both generators together, route a stable group of users to v2, and switch back to v1 automatically if errors or latency rise.

**Current status — Tasks 01–16.** The evaluator supports OFF, ON, TARGETED and percentage rollouts. The control plane authenticates local bearer credentials and exposes HTTP endpoints for flag management and manual rollout commands. Successful edits publish a complete PostgreSQL snapshot, audit event and command receipt atomically. Operators can preview decisions and inspect audit history. The Java SDK polls for verified snapshots and evaluates flags locally. Two demo report instances can switch versions live. Outcome reporting and automatic progression are planned.

[Run locally](#run-locally) · [Manual rollout](#try-a-manual-rollout) · [Java SDK](#java-sdk) · [Architecture](#planned-architecture) · [Example rollout](#follow-one-rollout) · [Rollback policy](#how-the-controller-decides) · [Roadmap](#roadmap) · [Requirements](project-requirements.md) · [Implementation plan](implementation-plan.md)

## Run locally

Install JDK 21 or newer. The Maven wrapper downloads Maven and dependencies on first use. Run Docker for the full suite. Testcontainers starts isolated PostgreSQL 18 instances automatically. To run just the evaluator without Docker, use `./mvnw -B -pl evaluator test`.

From the repository root, verify the build and run the HTTP smoke test.

```sh
java -version
./mvnw -B verify
```

The evaluator tests export 10,000 synthetic assignments to `evaluator/target/cohorts.csv`. To compare every row with an independent Python 3 calculation, run the following after verification.

```sh
python3 scripts/check-cohorts.py evaluator/target/cohorts.csv
```

Expect 10,000 matches and selection counts of 1,007, 2,526 and 5,045 at 10%, 25% and 50%.

After verification, start PostgreSQL with Docker Compose and run the packaged control plane. The following Bash commands generate separate owner and application passwords in the ignored `.secrets/` directory. Keep both files for the lifetime of the database volume.

```bash
mkdir -p .secrets
if [ ! -f .secrets/postgres-password ]; then
  (umask 077 && openssl rand -hex 24 > .secrets/postgres-password)
fi
export POSTGRES_PASSWORD="$(cat .secrets/postgres-password)"
if [ ! -f .secrets/runtime-password ]; then
  (umask 077 && openssl rand -hex 24 > .secrets/runtime-password)
fi
export ROLLOUTGUARD_APP_PASSWORD="$(cat .secrets/runtime-password)"
export DELIVERY_CREDENTIALS="$PWD/.secrets/local-http.json"
if [ ! -e "$DELIVERY_CREDENTIALS" ]; then
  (umask 077 && cat > "$DELIVERY_CREDENTIALS" <<EOF
{
  "$(openssl rand -hex 24)": {"actor":"operator","tenant":"acme","grants":[{"project":"research","environment":"staging","role":"DEVELOPER"}]},
  "$(openssl rand -hex 24)": {"actor":"sdk","tenant":"acme","grants":[{"project":"research","environment":"staging","role":"SDK_READER"}]}
}
EOF
  )
fi
docker compose up -d --wait
./scripts/provision-runtime
java -jar control-plane/target/control-plane-0.1.0-SNAPSHOT.jar --delivery.bootstrap=true
```

**Upgrading an existing volume** — keep the existing owner password. Follow the setup above, including [provision-runtime](scripts/provision-runtime), before the first startup with V3. The script creates the local login only if absent and leaves existing passwords and data intact. A lost runtime password requires an owner-managed reset.

Flyway uses `rolloutguard` with `POSTGRES_PASSWORD`. The application pool uses `rolloutguard_app` with `ROLLOUTGUARD_APP_PASSWORD`. This role can read and append snapshots, audit events and command receipts, and update current configuration. Only fixture setup and cleanup use owner access in tests. For deployments outside local development, run migrations separately and start the application with Flyway disabled and no owner credential.

Flyway applies [V1](control-plane/src/main/resources/db/migration/V1__configuration.sql), [V2](control-plane/src/main/resources/db/migration/V2__rollouts_and_history.sql), [V2.1](control-plane/src/main/resources/db/migration/V2_1__snapshot_wire_payload.sql) and [V3](control-plane/src/main/resources/db/migration/V3__runtime_permissions.sql) on startup. The optional bootstrap flag seeds empty revision 0 for acme/research in staging and demo-prod, and orbit/research in staging. Rerunning it preserves existing data. PostgreSQL listens on loopback port 55432. Run `docker compose stop` in the same shell after stopping the app to retain the volume.

To trace a preview, read [ControlApiTest](control-plane/src/test/java/dev/delivery/controlplane/control/ControlApiTest.java). Both users initially receive v1. Targeting user-002 in Acme staging selects v2 for that user while Orbit stays on v1. [PreviewService](control-plane/src/main/java/dev/delivery/controlplane/control/PreviewService.java) loads the committed snapshot and calls [FlagEvaluator](evaluator/src/main/java/dev/delivery/evaluator/FlagEvaluator.java).

In another terminal, check the health endpoint.

```sh
curl -fsS http://127.0.0.1:8180/actuator/health
```

Expect HTTP 200 and a response containing `"status":"UP"`. Keep the app running for the examples below and stop it with Ctrl+C afterwards. On Windows, use `.\mvnw.cmd` in place of `./mvnw`.

The application binds to loopback on port 8180. The test starts its own server on a random loopback port, so it can run while the application is running. Both require permission to open local sockets.

### Review a configuration change

Use a second Bash terminal at the repository root with Python 3 and curl installed. The examples use the [HTTP contract](contracts/openapi.yaml) and assume a fresh staging environment at revision 0. On an existing database, inspect the current ETag and choose a new flag and command key for a new edit.

```bash
base=http://127.0.0.1:8180/v1/projects/research/environments/staging
token_for() {
  python3 -c 'import json,sys
with open(".secrets/local-http.json") as f:
    print(next(k for k,v in json.load(f).items() if v["actor"] == sys.argv[1]))' "$1"
}
operator="Authorization: Bearer $(token_for operator)"
reader="Authorization: Bearer $(token_for sdk)"
curl -i -H "$operator" "$base/control"
curl -i -X PATCH -H "$operator" -H 'Content-Type: application/json' \
  -H 'If-Match: "rev-0"' -H 'Idempotency-Key: create-report-001' \
  -d '{"op":"CREATE","flagKey":"report-v2","owner":"team","description":"Reports","salt":"cohort-1","reason":"Prepare staging"}' "$base/control"
curl -i -H "$operator" -H 'Content-Type: application/json' \
  -d '{"flagKey":"report-v2","targetingKey":"user-002","groups":[],"defaultValue":false}' "$base/preview"
curl -i -H "$operator" "$base/audit?flagKey=report-v2&limit=25"
curl -i -H "$reader" "$base/snapshot"
curl -i -H "$reader" -H 'If-None-Match: "cfg-1"' "$base/snapshot"
```

Expect an OFF decision with reason `STATIC`, one audit event, then a snapshot with ETag `"cfg-1"` and a bodyless 304. Use the control ETag `"rev-N"` to guard writes and the snapshot ETag `"cfg-N"` to revalidate cached configuration. Requests without authentication return 401. Out-of-scope credentials return 403. Health stays public on loopback.

Local authentication is closed by default. Set `DELIVERY_CREDENTIALS` to the path of a private JSON file under `.secrets/` to enable local credentials. The file maps an opaque token to an actor, tenant and list of project, environment and role grants. See the [synthetic test registry](control-plane/src/test/resources/grants.json) for the shape. Generate unique tokens locally and keep the test tokens out of any running deployment. Removing a credential revokes it on the next authentication.

Follow [CommandServiceTest](control-plane/src/test/java/dev/delivery/controlplane/control/CommandServiceTest.java) for a complete exercise without HTTP. Two different edits against revision 7 yield one revision 8 and one stale rejection. An exact retry by the same actor returns the original receipt even after another edit. An audit failure rolls back the entire transaction.

The [snapshot schema](contracts/snapshot.schema.json) and [staging fixture](contracts/staging.json) describe the UTF-8 output. The compiler sorts flags and targets, omits archived keys and operator metadata, and enforces 100 flags and 256 KiB. PostgreSQL stores the document as JSONB. V2.1 also preserves the exact compiler output for new publications. Older JSONB snapshots are serialized in canonical order when read.

## Try a manual rollout

Continue from the staging example above with the control plane running and `report-v2` OFF at revision 1. In the same Bash terminal that defines `token_for`, start two local instances of [demo-reports](demo-reports/src/main/java/dev/delivery/reports/ReportApi.java). Both read `acme/research/staging`.

```bash
export DELIVERY_READER_TOKEN="$(token_for sdk)"
reports_jar=demo-reports/target/demo-reports-0.1.0-SNAPSHOT.jar
java -jar "$reports_jar" --spring.profiles.active=demo --server.port=8181 &
first_pid=$!
java -jar "$reports_jar" --spring.profiles.active=demo --server.port=8182 &
second_pid=$!
```

Alternatively, on Linux with host networking, export the same reader token and `POSTGRES_PASSWORD="$(cat .secrets/postgres-password)"`, then run `docker compose --profile reports up -d reports-a reports-b`. Both methods use the JAR built by Maven. The SDK defaults to the control plane at `http://127.0.0.1:8180`. Override it with `DELIVERY_ENDPOINT`.

Once both instances have started, compare the same two synthetic users on each.

```bash
compare_reports() {
  for port in 8181 8182; do
    for subject in user-001 user-002; do
      printf '%s %s ' "$port" "$subject"
      curl -fsS -H 'Content-Type: application/json' \
        -d "{\"subject\":\"$subject\",\"fixtureId\":\"cloud-01\"}" \
        "http://127.0.0.1:$port/demo/reports"
      echo
    done
  done
}
compare_reports
```

Expect v1 for both users at revision 1. Both generators return three services and a monthly cost of 12,500 cents. The demo profile also shows the decision reason and revision. A request keeps its initial generator even if the configuration changes while the report runs.

Start the 10% rollout and capture the ID from the receipt. Use the same key and body for an exact retry. On HTTP 412, read `GET /control` and review the current state before issuing a new command.

```bash
rollout_patch() {
  curl -fsS -X PATCH -H "$operator" -H 'Content-Type: application/json' \
    -H "If-Match: \"rev-$1\"" -H "Idempotency-Key: $2" -d "$3" "$base/control"
}
receipt=$(rollout_patch 1 start-report-001 \
  '{"op":"START","flagKey":"report-v2","policy":"guard-v1","reason":"Compare generators"}')
rid=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["rolloutId"])' <<< "$receipt")
echo "$rid"
```

Run `compare_reports` again after the next SDK poll, normally within 16 seconds. At revision 2 both instances should give user-001 v1 and user-002 v2 with reason `SPLIT`. Inspect each transition below with `curl -i -H "$operator" "$base/control"`. Run the commands one at a time on this fresh example.

```bash
rollout_patch 2 pause-report-001 \
  "{\"op\":\"PAUSE\",\"flagKey\":\"report-v2\",\"rolloutId\":\"$rid\",\"reason\":\"Investigate\"}"
rollout_patch 3 resume-report-001 \
  "{\"op\":\"RESUME\",\"flagKey\":\"report-v2\",\"rolloutId\":\"$rid\",\"reason\":\"Checks passed\"}"
rollout_patch 4 abort-report-001 \
  "{\"op\":\"ABORT\",\"flagKey\":\"report-v2\",\"rolloutId\":\"$rid\",\"reason\":\"End trial\"}"
curl -fsS -H "$operator" "$base/audit?rolloutId=$rid"
```

- **PAUSE** retains the rollout slot and assignments. Decisions become ineligible for measurement.
- **RESUME** keeps the stage and starts a fresh measurement period (epoch 2 here). On-call responders can pause, abort or disable. Resuming requires a developer in staging or a release operator.
- **ABORT** ends this specific release and publishes OFF. After refresh both users get v1 at revision 5.
- **DISABLE** is the emergency alternative for any active flag. Send `{"op":"DISABLE","flagKey":"report-v2","reason":"Incident"}` with the current revision and a fresh command key. It needs no rollout ID. Clients apply OFF on refresh. Disconnected clients fall back to v1 at 60 seconds since the last verified request began.

Stop the local processes with `kill "$first_pid" "$second_pid"` or stop the Compose services with `docker compose --profile reports stop reports-a reports-b`.

## Java SDK

Use one [FlagClient](sdk-java/src/main/java/dev/delivery/sdk/FlagClient.java) per environment and share it across requests. The client accepts the base URL, the expected scope and a supplier of the raw SDK reader token. Use loopback for the local demo and HTTPS for remote endpoints.

Run the evaluator and SDK tests without Docker. The SDK tests use local HTTP sockets and JDK Flight Recorder.

```sh
./mvnw -B -pl sdk-java -am test
```

To use the SDK in a separate Maven project, run `./mvnw -B -pl sdk-java -am install` from this repository and add the dependency `dev.delivery:sdk-java:0.1.0-SNAPSHOT`. In the terminal with the local credentials above, run `export ROLLOUTGUARD_TOKEN="$(token_for sdk)"` before starting the consumer.

```java
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.sdk.FlagClient;
import dev.delivery.sdk.Scope;
import java.net.URI;
import java.time.Duration;
import java.util.List;

class Example {
    public static void main(String[] args) throws InterruptedException {
        var staging = new Scope("acme", "research", "staging");
        try (var client = new FlagClient(URI.create("http://127.0.0.1:8180"), staging,
                () -> System.getenv("ROLLOUTGUARD_TOKEN"))) {
            client.start();
            if (!client.awaitReady(Duration.ofSeconds(5))) {
                System.out.println(client.status());
            }
            var user = new EvaluationContext("user-002", List.of());
            var decision = client.booleanDetails("report-v2", false, user);
            System.out.println(decision.value() + " " + decision.reason());
        }
    }
}
```

With the OFF flag created above, expect `false STATIC`. In a long-running application, start once, optionally wait during startup, and close at shutdown. Call `booleanValue` for a Boolean or `booleanDetails` for the reason, revision, variation and optional bucket and rollout. Evaluation reads a single immutable in-memory configuration. No local disk cache survives a restart.

[SnapshotSync](sdk-java/src/main/java/dev/delivery/sdk/SnapshotSync.java) polls every 15 seconds with up to one second of jitter. A matching 304 renews verification from request start. Failed refreshes retry with jitter and a ten-second backoff cap. Streaming updates are planned for Task 18.

| Client status | Decision behavior |
| --- | --- |
| NOT_READY | Immediately use the supplied default until the first valid fetch. |
| FRESH | Evaluate the verified snapshot. |
| DEGRADED | Refresh failed. Continue evaluating the last verified snapshot while younger than 60 seconds. |
| STALE | Use the default at age 60 seconds or older. A successful refresh restores evaluation. |
| REVOKED | A 401 or 403 clears the snapshot. Start a new client with a valid credential. |
| CLOSED | Use the default. Calling close again is safe. |

Fallback decisions have no variation or measurement eligibility. Revision `-1` means no snapshot is retained. Status reports a monotonic verification timestamp in nanoseconds, meaningful only within the same process. See the [live integration test](control-plane/src/test/java/dev/delivery/controlplane/SdkIntegrationTest.java) for creation, targeting, revalidation and revocation.

### Where to start reading

| File | What it does today |
| --- | --- |
| [Parent POM](pom.xml) | Sets Java 21 and Spring Boot 4.2.1 and builds all five modules. |
| [ControlPlaneApplication.java](control-plane/src/main/java/dev/delivery/controlplane/ControlPlaneApplication.java) | Starts the Spring MVC application with Actuator. |
| [application.properties](control-plane/src/main/resources/application.properties) | Sets the address, port and exposed health endpoint. |
| [ControlPlaneApplicationTests.java](control-plane/src/test/java/dev/delivery/controlplane/ControlPlaneApplicationTests.java) | Sends a real HTTP request and checks the status code and response body. |
| [ConfigurationPublisher.java](control-plane/src/main/java/dev/delivery/controlplane/control/ConfigurationPublisher.java) | Locks the environment and publishes a single new revision with its audit event inside the command transaction. |
| [SnapshotDecoder.java](snapshot-wire/src/main/java/dev/delivery/wire/SnapshotDecoder.java) | Validates the same snapshot format for preview and SDK refresh. The evaluator rejects multiple running or paused rollouts in one environment. |
| [Evaluator POM](evaluator/pom.xml) | Configures a plain Java module with JUnit Jupiter. |
| [CI workflow](.github/workflows/verify.yml) | Runs Maven verification on Java 21 for pushes and pull requests. |

## Planned architecture

Everything below describes the target system. The full-stack commands in the [requirements](project-requirements.md) will become usable as the modules are implemented.

Deployment puts both generators in the report application. A release changes which users can reach v2. The operator can therefore change exposure without rebuilding the application.

```mermaid
flowchart LR
    Operator --> Management
    subgraph Control["Spring Boot control plane"]
        Management[Management API]
        Distribution[Snapshot and stream]
        Receiver[Observation receiver]
        Controller[Rollout controller]
    end
    Management -->|Commit changes| DB[(PostgreSQL)]
    DB -->|Committed revisions| Distribution
    subgraph App["Report application, two instances"]
        SDK[Java SDK and local evaluator]
        Handler[Report handler]
        Handler -->|Evaluate once| SDK
        SDK -->|Decision| Handler
    end
    Distribution -->|Background refresh| SDK
    User -->|POST /demo/reports| Handler
    Handler -->|Async outcome| Receiver
    Receiver -->|Eligible observations| DB
    DB -->|Closed windows| Controller
    Controller -->|Decision and revision| DB
```

- **Control plane** authenticates operators, validates changes, publishes configurations and records an audit trail. The controller runs inside this application.
- **PostgreSQL** stores flags, immutable configurations, command receipts, observations and rollout decisions. The plan uses JDBC and Flyway for persistence and migrations.
- **Java SDK** refreshes configuration in the background. Its plain Java evaluator makes each decision in memory without HTTP, SQL or disk access. Spring and JDBC stay out of both modules.
- **Report application** runs the chosen generator and records one outcome with its duration. A bounded queue keeps reporting off the request path. Dropped observations must be visible because selective loss can hide failures.

## Follow one rollout

### 1. Create a flag and start a release

An operator creates `report-v2` for tenant `acme`, project `research`, environment `staging`. These three identifiers define the **scope**. The same flag key in another environment or tenant has independent settings and permissions.

| Flag mode | Behavior with a fresh configuration |
| --- | --- |
| `OFF` | Use v1. This is the initial and rollback state. |
| `TARGETED` | Use v2 for matching subjects or groups. Staging only. |
| `ROLLOUT` | Use v2 for subjects below the current threshold. |
| `ON` | Use v2 for everyone. Direct enable is restricted to staging. |
| `ARCHIVED` | Omit the flag from future snapshots and reserve its key. Only OFF flags can be archived. |

The environment starts empty at revision 0. Creating the OFF flag publishes revision 1. Starting rollout `R1` from OFF publishes revision 2 at 10%. Only one rollout can be live in an environment, including a paused rollout.

### 2. Decide which generator handles a request

The demo accepts `POST /demo/reports` with a synthetic subject and fixture.

```json
{"subject":"user-002","fixtureId":"cloud-01"}
```

The SDK reads one immutable snapshot. For a percentage rollout, it joins six validated fields in this exact order and encodes them as UTF-8 without a trailing newline.

```text
tenant|project|environment|flagKey|salt|targetingKey
acme|research|staging|report-v2|cohort-1|user-002
```

The evaluator computes `CRC32(input) % 10000`. For this input the checksum is 3,507,038,376 and the bucket is **546**. At 10%, the threshold is 1,000. Since 546 is below 1,000, both application instances choose v2 given the same fresh configuration.

| Staging subject | Bucket | 10% | 25% | 50% | After OFF |
| --- | ---: | --- | --- | --- | --- |
| user-001 | 8,376 | v1 | v1 | v1 | v1 |
| user-002 | 546 | v2 | v2 | v2 | v1 |
| user-003 | 2,180 | v1 | v2 | v2 | v1 |
| user-004 | 6,199 | v1 | v1 | v1 | v1 |

The comparison is strict. Bucket 999 qualifies at 10% and bucket 1,000 does not. Changing the percentage moves the threshold while each subject keeps the same bucket. The percentage describes the share of buckets. Frequent users can skew the share of requests.

### 3. Keep the decision with the outcome

The application makes one decision at request entry. The selection logic looks like this.

```java
var decision = client.booleanDetails("report-v2", false, context);
var result = decision.value() ? reports.v2(input) : reports.v1(input);
```

Task 20 will time execution and report success, failure or timeout for an eligible rollout decision. If the configuration changes mid-request, the handler finishes with its original generator and labels the outcome with the original decision.

| Identifier | What it tracks | Example |
| --- | --- | --- |
| Revision | Complete environment configuration | An unrelated flag edit increases the revision. |
| Rollout ID | One release attempt | A fresh attempt after rollback gets a new ID. |
| Stage | Current exposure level | Stage 0 is 10%, stage 1 is 25%, stage 2 is 50%. |
| Epoch | Period of comparable measurements | Advancing or resuming starts a new epoch, even if the percentage stays the same on resume. |
| Window | One 30-second interval within an epoch | Window 0 follows the warm-up. |

A valid outcome from an earlier revision can still count if the rollout and epoch match. An outcome from before a pause cannot influence the resumed rollout. A fallback to v1 due to stale configuration never counts as a measured control decision.

## How the controller decides

The `guard-v1` policy compares v1 (**control**) with v2 (**candidate**) at 10%, 25% and 50%. Each epoch begins with five seconds of warm-up. PostgreSQL receipt time places eligible outcomes into consecutive 30-second windows. A receipt exactly at the end of one window belongs to the next.

The controller evaluates closed windows in order. The first two checks take precedence over regression checks.

| Check | Window classification |
| --- | --- |
| Either group has fewer than 50 requests | Inconclusive |
| Control error rate is at least 5% or control p95 is at least 1,000 ms | Inconclusive |
| Candidate error rate exceeds control by at least 5 percentage points | Regression |
| Candidate p95 is at least 1.5 times control p95 **and** at least 100 ms slower | Regression |
| No condition above applies | Healthy |

Error rate includes failures and timeouts. The 95th percentile (p95) uses all durations, including timeouts, sorted from fastest to slowest at one-based rank `ceil(0.95 × count)`.

| Consecutive windows in the same epoch | Action |
| --- | --- |
| Two healthy | Advance one stage. After 50%, publish ON and complete at 100%. |
| Two regressions | Publish a higher revision with the affected flag OFF. |
| Three inconclusive | Pause at the current percentage for investigation. |
| Shorter streak | Hold. Warn on the first regression. |

A different classification resets the streak. A pause holds exposure steady. Emergency disable switches the flag OFF.

**Example failure.** With 100 requests per group, one control failure and six candidate failures give a five-percentage-point increase. That meets the regression threshold exactly. A second consecutive regression triggers rollback. From the beginning of a faulty stage, the earliest normal rollback takes 65 seconds plus scheduling and propagation. A healthy rollout through all three stages takes at least 195 seconds.

At 100% there is no control group. Comparative monitoring ends, so operators must monitor overall application health and retain a manual disable path.

## Configuration and recovery

- **Missed updates.** Server-sent events (SSE) announce committed revisions. The SDK fetches a complete snapshot with a conditional HTTP request and revalidates every 15 seconds with up to one second of jitter. It can jump from revision 2 to 5 and ignore a late hint for revision 3.
- **Disconnected application.** A verified snapshot remains usable until its age reaches 60 seconds. A disconnected instance can therefore serve v2 for nearly a minute after rollback. At expiry the demo falls back to v1. Cold starts also use v1 until the first successful fetch. An explicit 401 or 403 revokes access immediately.
- **Concurrent operators.** Changes use an expected revision and an idempotency key. A stale edit receives HTTP 412. Retrying an identical accepted command returns its receipt.
- **Competing controllers.** Each replica locks and rechecks the environment and rollout in PostgreSQL. A unique key on rollout ID, epoch and window number permits one committed decision. The decision, configuration change and audit record commit together.
- **Delayed evidence.** Duplicate observation IDs cannot inflate counts. If the oldest undecided window is already 30 seconds past its end, the controller pauses for review.

## HTTP interface

The control plane uses the base path `/v1/projects/{project}/environments/{environment}`. Credentials determine the tenant. The SDK reader and outcome reporter use separate credentials. The report application owns `POST /demo/reports` independently.

| Method and relative path | Purpose |
| --- | --- |
| `GET /control` | Read flag settings, active rollout state and revision ETag. |
| `PATCH /control` | Submit CREATE, TARGET, ENABLE, DISABLE, ARCHIVE, START, PAUSE, RESUME or ABORT with a reason. |
| `POST /preview` | Check a subject's assignment without changing state. |
| `GET /snapshot` | Fetch or revalidate the SDK configuration. |
| `GET /stream` | **Planned.** Subscribe to revision hints. |
| `POST /observations` | **Planned.** Report one completed request. |
| `GET /rollouts/{id}` | **Planned.** Inspect a release attempt and its transitions. |
| `GET /rollouts/{id}/windows` | **Planned.** Review the evidence behind decisions. |
| `GET /audit` | Inspect operator and controller actions. |

See the [request contracts](project-requirements.md#8-management-api-and-request-contracts) and [access rules](project-requirements.md#13-access-control-and-operational-safety) for command fields, permissions and error handling.

## Roadmap

Start with the [step-by-step implementation checklist](docs/superpowers/plans/2027-01-01-rolloutguard.md). Each task has four review points covering the expected behavior, implementation, edge cases and verification.

The [implementation plan](implementation-plan.md#seven-weekly-milestones) budgets seven weeks at 13 hours per week. These are planned milestones.

| Week | Deliverable | How to demonstrate it |
| --- | --- | --- |
| 1 | Stable assignments and stored flags | Reproduce the same decisions after restart. |
| 2 | Safe operator changes | Race two edits and retry a lost response. |
| 3 | Java SDK and report application | Switch generators and demonstrate fallback during isolation. |
| 4 | Manual rollout | Verify two instances agree and recover from missed updates. |
| 5 | Outcome comparison | Replay measurements and explain each classification. |
| 6 | Automated rollout | Complete a healthy run and roll back a faulty run across a controller restart. |
| 7 | Release evidence | Reproduce the demos from a clean checkout and publish measurements. |

**P0 core work** is underway. Tasks 01–16 are complete. Task 17 adds server-sent notifications of committed revisions. The full demo will use local infrastructure and synthetic data.

**P1 portfolio work** includes the existing CI workflow. The OpenFeature adapter, two-replica demonstration, tracing, dashboard, load results, failure video and operator runbook remain pending. No benchmark results are available yet.

For the complete acceptance criteria, see [tests and benchmarks](project-requirements.md#17-acceptance-tests-and-benchmarks) and the [release checklist](project-requirements.md#19-release-checklist-and-demonstration).
