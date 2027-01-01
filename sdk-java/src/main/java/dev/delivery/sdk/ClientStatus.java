package dev.delivery.sdk;

/** Safe diagnostics. The timestamp uses the client's monotonic clock, not wall time. */
public record ClientStatus(Scope scope, State state, Long revision, Long lastVerifiedAtNanos, Failure lastError) {
    public enum State { NOT_READY, FRESH, DEGRADED, STALE, REVOKED, CLOSED }
    public enum Failure { TIMEOUT, TRANSPORT, HTTP, INVALID, REVOKED }
}
