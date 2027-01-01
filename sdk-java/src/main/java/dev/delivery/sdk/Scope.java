package dev.delivery.sdk;

import dev.delivery.evaluator.Snapshot;

/** The only environment this client accepts, including the tenant identified by the credential. */
public record Scope(String tenant, String project, String environment) {
    public Scope {
        Snapshot.requireKey(tenant);
        Snapshot.requireKey(project);
        Snapshot.requireKey(environment);
    }
}
