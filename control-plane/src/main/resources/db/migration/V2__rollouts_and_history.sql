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
