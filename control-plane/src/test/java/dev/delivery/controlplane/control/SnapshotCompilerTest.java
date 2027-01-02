package dev.delivery.controlplane.control;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.delivery.evaluator.Snapshot.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;

class SnapshotCompilerTest {
    private static final Scope STAGE = new Scope("acme", "research", "staging");
    private final JsonMapper json = JsonMapper.builder().build();
    private final SnapshotCompiler compiler = new SnapshotCompiler(json);

    @Test
    void schemaAndStagingVector() throws Exception {
        var contract = Path.of("../contracts");
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(contract.resolve("snapshot.schema.json")), InputFormat.JSON);
        var rollout = new Rollout(UUID.fromString("9e623368-ce81-4cb5-86c9-783c15400001"), State.RUNNING, 0, 1, 1000);
        var result = compiler.compile(STAGE, 2, List.of(new Flag("report-v2", "cohort-1", rollout)));
        assertThat(json.readTree(result)).isEqualTo(json.readTree(Files.readString(contract.resolve("staging.json"))));
        assertThat(schema.validate(result, InputFormat.JSON)).isEmpty();
        var twoLive = (tools.jackson.databind.node.ObjectNode) json.readTree(result);
        var flags = twoLive.withArray("flags");
        var second = (tools.jackson.databind.node.ObjectNode) flags.get(0).deepCopy();
        second.put("key", "report-v3");
        second.withObject("rollout").put("state", "PAUSED").put("id", UUID.randomUUID().toString());
        flags.add(second);
        assertThat(schema.validate(json.writeValueAsString(twoLive), InputFormat.JSON)).isNotEmpty();
        assertThat(schema.validate(result.replace("crc32-ieee-v1", "unknown"), InputFormat.JSON)).isNotEmpty();
        assertThat(schema.validate(compiler.compile(STAGE, 0, List.of()), InputFormat.JSON)).isEmpty();
    }

    @Test
    void pausedAndRunningCannotShareAnEnvironment() {
        var running = new Rollout(UUID.randomUUID(), State.RUNNING, 0, 1, 1000);
        var paused = new Rollout(UUID.randomUUID(), State.PAUSED, 0, 1, 1000);
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(STAGE, 2,
                List.of(new Flag("a", "salt", running), new Flag("b", "salt", paused))));
    }

    @Test
    void orderDoesNotChangeBytes() {
        var first = new Flag("x", "salt", Static.OFF);
        var second = new Flag("y", "salt", new Targeted(List.of("b", "a"), List.of("qa")));
        var sorted = new Flag("y", "salt", new Targeted(List.of("a", "b"), List.of("qa")));
        assertThat(compiler.compile(STAGE, 1, List.of(second, first)))
                .isEqualTo(compiler.compile(STAGE, 1, List.of(first, sorted)));
    }

    @Test
    void countAndByteLimitsAreInclusive() {
        var flags = IntStream.range(0, 101).mapToObj(i -> new Flag("f" + i, "salt", Static.OFF)).toList();
        compiler.compile(STAGE, 1, flags.subList(0, 100));
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(STAGE, 1, flags));
        // All identifiers are ASCII. Fill one final flag to the exact UTF-8 limit.
        var large = new java.util.ArrayList<Flag>();
        for (int i = 0; i < 39; i++) {
            large.add(new Flag("f" + i, "salt", audience(50 * 128)));
        }
        large.add(new Flag("last", "salt", audience(100)));
        int remaining = 256 * 1024 - compiler.compile(STAGE, 1, large).length();
        large.set(39, new Flag("last", "salt", audience(100 + remaining)));
        assertThat(compiler.compile(STAGE, 1, large)).hasSize(256 * 1024);
        large.set(39, new Flag("last", "salt", audience(101 + remaining)));
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(STAGE, 1, large));
    }

    private Targeted audience(int characters) {
        return new Targeted(IntStream.range(0, 50).mapToObj(i -> {
            int width = characters / 50 + (i < characters % 50 ? 1 : 0);
            return "x".repeat(width - 2) + (10 + i);
        }).toList(), List.of());
    }
}
