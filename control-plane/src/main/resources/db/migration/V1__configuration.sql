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
