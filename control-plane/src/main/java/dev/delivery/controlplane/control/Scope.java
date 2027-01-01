package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;

public record Scope(String tenant, String project, String environment) {
    public static final String PATH = "/v1/projects/{project}/environments/{environment}";

    public Scope {
        Snapshot.requireKey(tenant);
        Snapshot.requireKey(project);
        Snapshot.requireKey(environment);
    }

    public boolean isStaging() {
        return project.equals("research") && environment.equals("staging")
                && (tenant.equals("acme") || tenant.equals("orbit"));
    }
}
