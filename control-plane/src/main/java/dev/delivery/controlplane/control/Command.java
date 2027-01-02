package dev.delivery.controlplane.control;

import dev.delivery.controlplane.security.ScopeGrants.Action;
import java.util.List;
import java.util.UUID;

public sealed interface Command {
    String flagKey();
    String reason();

    default Action op() {
        return switch (this) {
            case Create c -> Action.CREATE;
            case Target t -> Action.TARGET;
            case Enable e -> Action.ENABLE;
            case Disable d -> Action.DISABLE;
            case Start s -> Action.START;
            case ChangeRollout c -> c.op;
            case Archive a -> Action.ARCHIVE;
        };
    }

    sealed interface FlagEdit extends Command {}

    record Start(String flagKey, String policy, String reason) implements Command {}
    record ChangeRollout(String flagKey, Action op, UUID rolloutId, String reason) implements Command {
        public ChangeRollout {
            if (rolloutId == null || (op != Action.PAUSE && op != Action.RESUME && op != Action.ABORT)) {
                throw new IllegalArgumentException("Invalid rollout operation");
            }
        }
    }

    record Create(String flagKey, String owner, String description, String salt, String reason) implements FlagEdit {}
    record Target(String flagKey, List<String> subjects, List<String> groups, String reason) implements FlagEdit {
        public Target {
            subjects = List.copyOf(subjects);
            groups = List.copyOf(groups);
        }
    }
    record Enable(String flagKey, String reason) implements FlagEdit {}
    record Disable(String flagKey, String reason) implements Command {}
    record Archive(String flagKey, String reason) implements FlagEdit {}
}
