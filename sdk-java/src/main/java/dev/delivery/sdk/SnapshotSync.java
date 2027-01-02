package dev.delivery.sdk;

import dev.delivery.wire.SnapshotDecoder;
import dev.delivery.sdk.ClientStatus.Failure;
import dev.delivery.sdk.ClientStatus.State;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import tools.jackson.core.JacksonException;

final class SnapshotSync implements AutoCloseable {
    record Response(int status, String etag, String payload) {}

    interface Fetch extends AutoCloseable {
        Response get(String etag) throws IOException, InterruptedException;
        @Override default void close() {}
    }

    record View(State state, VerifiedSnapshot verified, Failure failure) {
        boolean terminal() {
            return state == State.CLOSED || state == State.REVOKED;
        }

        boolean ready() {
            return state == State.FRESH || state == State.DEGRADED;
        }
    }

    final Scope scope;
    private final LongSupplier clock;
    private final RefreshPolicy policy;
    private final Fetch fetch;
    private final AtomicReference<View> current = new AtomicReference<>(new View(State.NOT_READY, null, null));
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("rolloutguard-refresh").factory());

    // Scheduling is serialized under this monitor. Reads never take the lock or wait for HTTP.
    private ScheduledFuture<?> scheduled;
    private boolean started;
    private boolean fetching;
    private long pendingRevision = -1;
    private int failures;

    SnapshotSync(Scope scope, LongSupplier clock, RefreshPolicy policy, Fetch fetch) {
        this.scope = Objects.requireNonNull(scope);
        this.clock = Objects.requireNonNull(clock);
        this.policy = Objects.requireNonNull(policy);
        this.fetch = Objects.requireNonNull(fetch);
    }

    View read() {
        var view = current.get();
        if (view.verified() != null && view.verified().expired(clock.getAsLong())) {
            return new View(State.STALE, view.verified(), view.failure());
        }
        return view;
    }

    synchronized void start() {
        if (started || current.get().terminal()) return;
        started = true;
        schedule(0);
    }

    synchronized boolean awaitReady(Duration timeout) throws InterruptedException {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            var view = read();
            if (view.ready()) return true;
            long remaining = deadline - System.nanoTime();
            if (!started || view.terminal() || remaining <= 0) return false;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
    }

    private void schedule(long delay) {
        scheduled = worker.schedule(this::refresh, delay, TimeUnit.MILLISECONDS);
    }

    synchronized void hint(long revision) {
        var view = current.get();
        if (!started || view.terminal() || revision <= pendingRevision
                || (view.verified() != null && revision <= view.verified().snapshot().revision())) return;
        pendingRevision = revision;
        if (!fetching && failures == 0 && scheduled.cancel(false)) schedule(0);
    }

    void refresh() {
        VerifiedSnapshot previous;
        synchronized (this) {
            if (fetching || current.get().terminal()) return;
            fetching = true;
            pendingRevision = -1;
            previous = current.get().verified();
        }

        View result;
        try {
            long startedAt = clock.getAsLong();
            var response = fetch.get(previous == null ? null : previous.etag());
            result = accept(previous, response, startedAt);
        } catch (HttpTimeoutException ex) {
            result = failed(previous, Failure.TIMEOUT);
        } catch (IOException | InterruptedException ex) {
            result = failed(previous, Failure.TRANSPORT);
        } catch (RuntimeException ex) {
            // A credential supplier can fail. Never expose its exception or token in status.
            result = failed(previous, Failure.TRANSPORT);
        }

        synchronized (this) {
            fetching = false;
            if (current.get().terminal()) return;
            current.set(result);
            notifyAll();
            if (result.terminal()) {
                worker.shutdown();
                fetch.close();
            } else if (started) {
                failures = result.failure() == null ? 0 : Math.min(16, failures + 1);
                boolean missed = failures == 0 && pendingRevision > result.verified().snapshot().revision();
                schedule(missed ? 0 : policy.delayMillis(failures));
            }
        }
    }

    private View accept(VerifiedSnapshot old, Response response, long startedAt) {
        if (response.status() == 401 || response.status() == 403) {
            return new View(State.REVOKED, null, Failure.REVOKED);
        }
        if (response.status() == 304) {
            if (old == null || !old.etag().equals(response.etag())) return failed(old, Failure.INVALID);
            return new View(State.FRESH, old.renew(startedAt), null);
        }
        if (response.status() != 200) return failed(old, Failure.HTTP);
        try {
            var snapshot = SnapshotDecoder.decode(response.payload(), scope.tenant(), scope.project(), scope.environment());
            String expected = "\"cfg-" + snapshot.revision() + "\"";
            if (!expected.equals(response.etag())) return failed(old, Failure.INVALID);
            if (old != null && (snapshot.revision() < old.snapshot().revision()
                    || (snapshot.revision() == old.snapshot().revision() && !old.payload().equals(response.payload())))) {
                return failed(old, Failure.INVALID);
            }
            var verified = new VerifiedSnapshot(snapshot, expected, response.payload(), startedAt);
            return new View(State.FRESH, verified, null);
        } catch (JacksonException | IllegalArgumentException | ArithmeticException ex) {
            return failed(old, Failure.INVALID);
        }
    }

    private static View failed(VerifiedSnapshot old, Failure failure) {
        return new View(old == null ? State.NOT_READY : State.DEGRADED, old, failure);
    }

    @Override
    public synchronized void close() {
        var previous = current.getAndSet(new View(State.CLOSED, null, null));
        if (previous.terminal()) return;
        notifyAll();
        worker.shutdownNow();
        fetch.close();
    }
}
