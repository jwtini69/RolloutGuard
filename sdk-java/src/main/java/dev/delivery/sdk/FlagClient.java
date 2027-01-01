package dev.delivery.sdk;

import dev.delivery.evaluator.Decision;
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.evaluator.FlagEvaluator;
import java.net.URI;
import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One thread-safe, long-lived client per environment. Only background refresh performs I/O. */
public final class FlagClient implements AutoCloseable {
    private final SnapshotSync sync;

    public FlagClient(URI endpoint, Scope scope, Supplier<String> credential) {
        this(endpoint, scope, credential, System::nanoTime, RefreshPolicy.DEFAULT);
    }

    /** Supply the control-plane base URL, a raw bearer token supplier and a monotonic nanosecond clock. */
    public FlagClient(URI endpoint, Scope scope, Supplier<String> credential,
                      LongSupplier clock, RefreshPolicy policy) {
        this(new SnapshotSync(scope, clock, policy, new SnapshotHttp(endpoint, scope, credential)));
    }

    FlagClient(SnapshotSync sync) {
        this.sync = sync;
    }

    public void start() {
        sync.start();
    }

    /** Optional startup wait. Returns false on timeout, revocation or shutdown. */
    public boolean awaitReady(Duration timeout) throws InterruptedException {
        return sync.awaitReady(timeout);
    }

    public boolean booleanValue(String key, boolean fallback, EvaluationContext context) {
        return booleanDetails(key, fallback, context).value();
    }

    /** A fallback has no variation or rollout. Revision -1 means no retained snapshot. */
    public Decision booleanDetails(String key, boolean fallback, EvaluationContext context) {
        var view = sync.read();
        if (view.ready()) {
            return FlagEvaluator.evaluate(view.verified().snapshot(), key, fallback, context);
        }
        var reason = switch (view.state()) {
            case NOT_READY -> Decision.Reason.NOT_READY;
            case STALE -> Decision.Reason.STALE;
            case REVOKED -> Decision.Reason.REVOKED;
            case CLOSED -> Decision.Reason.CLOSED;
            default -> throw new IllegalStateException("Unexpected synchronization state");
        };
        long revision = view.verified() == null ? -1 : view.verified().snapshot().revision();
        return new Decision(fallback, reason, null, revision, null, null);
    }

    public ClientStatus status() {
        var view = sync.read();
        var verified = view.verified();
        return new ClientStatus(sync.scope, view.state(), verified == null ? null : verified.snapshot().revision(),
                verified == null ? null : verified.verifiedAtNanos(), view.failure());
    }

    @Override
    public void close() {
        sync.close();
    }
}
