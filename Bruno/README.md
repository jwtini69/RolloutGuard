# RolloutGuard in Bruno

Use **Open Collection** and select the `Bruno` directory containing `bruno.json`. Choose **Local** in the environment picker. Send requests individually. Running the whole collection would change staging and archive the disposable flag.

## Setup

Start the control plane using the [local setup](../README.md#run-locally). From the repository root, run `./scripts/setup-bruno` once and again after rotating credentials. Reopen the collection if it was already open. This works from Fish or Bash.

The script reads `.secrets/local-http.json` and writes only the local operator and SDK tokens to the ignored `Bruno/.env` with owner-only permissions. Keep that file private. Local uses the staging project at port 8180. The report requests use ports 8181 and 8182 and require both demo processes. To launch them in Fish after building the JARs and starting PostgreSQL, run from the repository root:

```fish
set -gx POSTGRES_PASSWORD (cat .secrets/postgres-password)
set -gx DELIVERY_READER_TOKEN (python3 -c 'import json; print(next(k for k,v in json.load(open(".secrets/local-http.json")).items() if v["actor"]=="sdk"))')
docker compose --profile reports up -d reports-a reports-b
```

## Walkthrough

1. In **01 Inspect**, send **Health** and **Read control**. Check the flag mode and any active rollout. This folder is read-only and can be run as a group.
2. If `report-v2` is absent on a fresh database, send **04 Flag setup → Create flag**. If already OFF, skip creation. If it is active, inspect it before making changes.
3. Send **Fetch snapshot**, then **Revalidate snapshot**. Expect 304 and an empty body if no changes occurred.
4. From OFF, send **03 Manual rollout → Start at 10 percent**. The two **Preview** requests should show false for user-001 and true for user-002 with the default staging salt.
5. After both SDKs refresh (normally within 16 seconds), run **02 Reports**. Check that both instances serve v1 to user-001 and v2 to user-002 at the same revision.
6. **Pause** keeps assignments and turns off measurement eligibility. **Resume** starts a fresh epoch. **Abort** ends that rollout. **Emergency disable** is an alternative for an active flag, even without a rollout ID.
7. Send **Read control** again and inspect **Audit history**. Optional filters and cursor pagination are under Params.

For direct staging tests, use **Target user-002 → Enable for everyone → Disable flag** starting from OFF. **05 Archive example** uses a separate key. Archiving permanently reserves that key. Pick a fresh `archiveKey` before repeating.

## Request state

**Read control** saves the revision and matching live rollout ID in the selected environment. Successful writes update the revision. **Start** also saves the new rollout ID. Snapshot requests track their own revision. Send **Read control** after reopening Bruno or changing environments.

- **401/403** — Check that Local is selected, refresh credentials and reopen Bruno.
- **409** — Check the current flag and rollout state. A command key also cannot be reused for different input.
- **412** — Another edit changed the revision. Read control and review before retrying.
- **Connection refused** — Check which process owns the requested port.

Each write uses a repeatable key based on operation, flag and expected revision. After an uncertain response, retry the same body and headers. For a different command, review the current revision first.

## Local endpoints

Select **Local** and send **Read control** before making changes. Use individual requests for writes.

| Method | URL | Authentication |
| --- | --- | --- |
| GET | `http://127.0.0.1:8180/actuator/health` | None |
| GET | `http://127.0.0.1:8180/v1/projects/research/environments/staging/control` | Operator |
| POST | `http://127.0.0.1:8180/v1/projects/research/environments/staging/preview` | Operator |
| GET | `http://127.0.0.1:8180/v1/projects/research/environments/staging/audit` | Operator |
| GET | `http://127.0.0.1:8180/v1/projects/research/environments/staging/snapshot` | SDK reader |
| POST | `http://127.0.0.1:8181/demo/reports` | None |
| POST | `http://127.0.0.1:8182/demo/reports` | None |
| PATCH | `http://127.0.0.1:8180/v1/projects/research/environments/staging/control` | Operator |

### Commands

All nine commands use PATCH on the same control URL. The request body selects the operation.

| Folder | Operations |
| --- | --- |
| Manual rollout | START, PAUSE, RESUME, ABORT, DISABLE |
| Flag setup | CREATE, TARGET, ENABLE, DISABLE |
| Archive example | CREATE and ARCHIVE on a disposable key |

Read control saves the revision for If-Match. Start saves the rollout ID. Fetch snapshot saves the separate snapshot revision for If-None-Match. Revalidate snapshot returns 304 if unchanged.

Audit history accepts limit, flagKey, rolloutId and cursor in Params. Both report instances accept the same synthetic subject and fixtureId.
