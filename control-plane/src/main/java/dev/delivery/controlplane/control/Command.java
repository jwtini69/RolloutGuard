package dev.delivery.controlplane.control;

import dev.delivery.controlplane.security.ScopeGrants.Action;
import java.util.List;

public sealed interface Command {
    String flagKey();
    String reason();

    default Action op() {
        return switch (this) {
            case Create c -> Action.CREATE;
            case Target t -> Action.TARGET;
            case Enable e -> Action.ENABLE;
            case Disable d -> Action.DISABLE;
            case Archive a -> Action.ARCHIVE;
        };
    }

    record Create(String flagKey, String owner, String description, String salt, String reason) implements Command {}
    record Target(String flagKey, List<String> subjects, List<String> groups, String reason) implements Command {
        public Target {
            subjects = List.copyOf(subjects);
            groups = List.copyOf(groups);
        }
    }
    record Enable(String flagKey, String reason) implements Command {}
    record Disable(String flagKey, String reason) implements Command {}
    record Archive(String flagKey, String reason) implements Command {}
}
