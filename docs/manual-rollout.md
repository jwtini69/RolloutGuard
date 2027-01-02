# Manual rollout with curl

Start the control plane using [Run locally](../README.md#run-locally). Use this walkthrough as an alternative to Bruno. If your shell is Fish, enter `bash` in a new terminal before pasting these examples.

## Inspect staging and create a flag

Use a Bash terminal at the repository root with Python 3 and curl installed. The examples use the [HTTP contract](../contracts/openapi.yaml) and assume a fresh staging environment at revision 0. On an existing database, inspect the current ETag and choose a new flag and command key for a new edit.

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

Local authentication is closed by default. Set `DELIVERY_CREDENTIALS` to the path of a private JSON file under `.secrets/` to enable local credentials. The file maps an opaque token to an actor, tenant and list of project, environment and role grants. See the [synthetic test registry](../control-plane/src/test/resources/grants.json) for the shape. Generate unique tokens locally and keep the test tokens out of any running deployment. Removing a credential revokes it on the next authentication.

Follow [CommandServiceTest](../control-plane/src/test/java/dev/delivery/controlplane/control/CommandServiceTest.java) for a complete exercise without HTTP. Two different edits against revision 7 yield one revision 8 and one stale rejection. An exact retry by the same actor returns the original receipt even after another edit. An audit failure rolls back the entire transaction.

The [snapshot schema](../contracts/snapshot.schema.json) and [staging fixture](../contracts/staging.json) describe the UTF-8 output. The compiler sorts flags and targets, omits archived keys and operator metadata, and enforces 100 flags and 256 KiB. PostgreSQL stores the document as JSONB. V2.1 also preserves the exact compiler output for new publications. Older JSONB snapshots are serialized in canonical order when read.

## Start the report instances

Continue from the staging example above with the control plane running and `report-v2` OFF at revision 1. In the same Bash terminal that defines `token_for`, start two local instances of [demo-reports](../demo-reports/src/main/java/dev/delivery/reports/ReportApi.java). Both read `acme/research/staging`.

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

## Start a release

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
