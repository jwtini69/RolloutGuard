package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;

public record Scope(String tenant, String project, String environment) {
    public Scope {
        Snapshot.requireKey(tenant);
        Snapshot.requireKey(project);
        Snapshot.requireKey(environment);
    }
}
