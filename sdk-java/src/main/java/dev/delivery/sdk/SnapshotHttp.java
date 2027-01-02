package dev.delivery.sdk;

import dev.delivery.wire.SnapshotDecoder;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

final class SnapshotHttp implements SnapshotSync.Fetch {
    private static final Duration DEADLINE = Duration.ofSeconds(3);
    private final URI uri;
    private final Supplier<String> credential;
    private final HttpClient http;

    SnapshotHttp(URI endpoint, Scope scope, Supplier<String> credential) {
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
                || endpoint.getFragment() != null || !List.of("http", "https").contains(endpoint.getScheme())) {
            throw new IllegalArgumentException("Expected an HTTP(S) base URL without credentials, query or fragment");
        }
        String base = endpoint.toString();
        uri = URI.create(base + (base.endsWith("/") ? "" : "/") + "v1/projects/" + scope.project()
                + "/environments/" + scope.environment() + "/snapshot");
        this.credential = Objects.requireNonNull(credential);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public SnapshotSync.Response get(String etag) throws IOException, InterruptedException {
        var token = credential.get();
        if (token == null || token.isBlank()) throw new IOException("Missing SDK credential");
        var request = HttpRequest.newBuilder(uri).timeout(DEADLINE)
                .header("Authorization", "Bearer " + token).header("Accept", "application/json");
        if (etag != null) request.header("If-None-Match", etag);

        // Bound the whole exchange, including slow chunked bodies on Java 21.
        var future = http.sendAsync(request.build(), info -> new LimitedBody(info.statusCode() == 200));
        try {
            var response = future.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
            var tags = response.headers().allValues("ETag");
            String tag = tags.size() == 1 ? tags.getFirst() : null;
            return new SnapshotSync.Response(response.statusCode(), tag, response.body());
        } catch (TimeoutException ex) {
            throw new HttpTimeoutException("Snapshot deadline exceeded");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof HttpTimeoutException timeout) throw timeout;
            throw new IOException("Failed snapshot transfer", ex);
        } finally {
            future.cancel(true);
        }
    }

    @Override
    public void close() {
        http.shutdownNow();
    }

    /** Enforce the wire limit while receiving data, even without Content-Length. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<String> {
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private final ByteBuffer bytes;
        private Flow.Subscription subscription;

        LimitedBody(boolean readBody) {
            bytes = readBody ? ByteBuffer.allocate(SnapshotDecoder.MAX_BYTES) : null;
        }

        @Override public CompletableFuture<String> getBody() {
            return result;
        }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (bytes == null) {
                // Ignore error bodies, including a slow response after explicit revocation.
                result.complete("");
                subscription.cancel();
            } else {
                subscription.request(Long.MAX_VALUE);
            }
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > bytes.remaining()) {
                    result.complete("");
                    subscription.cancel();
                    return;
                }
                bytes.put(buffer);
            }
        }

        @Override public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override public void onComplete() {
            if (bytes == null) return;
            try {
                result.complete(StandardCharsets.UTF_8.newDecoder().decode(bytes.flip()).toString());
            } catch (java.nio.charset.CharacterCodingException invalid) {
                result.complete("");
            }
        }
    }
}
