package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static dev.delivery.controlplane.control.ApiErrors.InvalidRequest;

@RestController
class AuditApi {
    private final JdbcTemplate db;
    private final JsonMapper json;

    AuditApi(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    record Event(long auditId, long beforeRevision, long afterRevision, String actor, String operation,
                 String flagKey, UUID rolloutId, String reason, JsonNode details, Instant recordedAt) {}
    record Page(List<Event> events, String nextCursor) {}

    @GetMapping(Scope.PATH + "/audit")
    Page audit(@RequestAttribute Scope scope, @RequestParam(required = false) String flagKey,
               @RequestParam(required = false) UUID rolloutId, @RequestParam(defaultValue = "25") int limit,
               @RequestParam(required = false) String cursor) {
        if (limit < 1 || limit > 100) throw new InvalidRequest();
        if (flagKey != null) Snapshot.requireKey(flagKey);
        // Derive scope and filters from the authorized request, never from the cursor.
        UUID env = db.queryForObject("""
                SELECT id FROM environments WHERE tenant_key=? AND project_key=? AND env_key=?
                """, UUID.class, scope.tenant(), scope.project(), scope.environment());
        var page = new Filter(env, flagKey, rolloutId);
        long before = cursor == null ? Long.MAX_VALUE : page.before(cursor);
        var events = db.query("""
                SELECT id, before_rev, after_rev, actor, operation, flag_key, rollout_id, reason, details, recorded_at
                FROM audit_events WHERE env_id=? AND id<?
                    AND (?::text IS NULL OR flag_key=?) AND (?::uuid IS NULL OR rollout_id=?)
                ORDER BY id DESC LIMIT ?
                """, (rs, row) -> new Event(rs.getLong("id"), rs.getLong("before_rev"), rs.getLong("after_rev"),
                        rs.getString("actor"), rs.getString("operation"), rs.getString("flag_key"),
                        rs.getObject("rollout_id", UUID.class), rs.getString("reason"),
                        json.readTree(rs.getString("details")), rs.getTimestamp("recorded_at").toInstant()),
                env, before, flagKey, flagKey, rolloutId, rolloutId, limit + 1);
        if (events.size() <= limit) return new Page(events, null);
        return new Page(events.subList(0, limit), page.encode(events.get(limit - 1).auditId()));
    }

    private record Filter(UUID environment, String flag, UUID rollout) {
        String encode(long id) {
            String value = "desc|" + environment + "|" + (flag == null ? "" : flag)
                    + "|" + (rollout == null ? "" : rollout) + "|" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        long before(String cursor) {
            if (cursor.length() > 256) throw new InvalidRequest();
            try {
                var value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                long id = Long.parseLong(value.substring(value.lastIndexOf('|') + 1));
                if (id < 1 || !encode(id).equals(cursor)) throw new InvalidRequest();
                return id;
            } catch (IllegalArgumentException ex) {
                throw new InvalidRequest();
            }
        }
    }
}
