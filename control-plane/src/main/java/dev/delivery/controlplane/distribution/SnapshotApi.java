package dev.delivery.controlplane.distribution;

import dev.delivery.controlplane.control.PublishedSnapshots;
import dev.delivery.controlplane.control.Scope;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SnapshotApi {
    private final PublishedSnapshots publications;

    SnapshotApi(PublishedSnapshots publications) {
        this.publications = publications;
    }

    @GetMapping(Scope.PATH + "/snapshot")
    ResponseEntity<byte[]> snapshot(@RequestAttribute Scope scope) {
        var current = publications.current(scope);
        // MVC evaluates If-None-Match against the response ETag after the authorized read.
        return ResponseEntity.ok().eTag("\"cfg-" + current.revision() + "\"")
                .header("Cache-Control", "private, no-cache")
                .contentType(MediaType.APPLICATION_JSON)
                .body(current.payload().getBytes(StandardCharsets.UTF_8));
    }
}
