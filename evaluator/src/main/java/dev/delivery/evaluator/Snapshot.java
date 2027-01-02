package dev.delivery.evaluator;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public record Snapshot(String tenant, String project, String environment, long revision, List<Flag> flags) {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    public Snapshot {
        requireKey(tenant);
        requireKey(project);
        requireKey(environment);
        flags = List.copyOf(flags);
        if (flags.stream().filter(flag -> flag.rule() instanceof Rollout).count() > 1) {
            throw new IllegalArgumentException("Only one running or paused rollout per environment");
        }
        if (revision < 0 || flags.size() > 100 || flags.stream().map(Flag::key).distinct().count() != flags.size()) {
            throw new IllegalArgumentException("Invalid revision, flag count or duplicate key");
        }
    }

    public static void requireKey(String value) {
        if (value == null || !KEY.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid scope key, flag key or salt");
        }
    }

    public record Flag(String key, String salt, Rule rule) {
        public Flag {
            requireKey(key);
            requireKey(salt);
            Objects.requireNonNull(rule);
        }
    }

    public sealed interface Rule permits Static, Targeted, Rollout {}

    public enum Static implements Rule { OFF, ON }

    public record Targeted(List<String> subjects, List<String> groups) implements Rule {
        public Targeted {
            if (!EvaluationContext.validList(subjects, 50) || !EvaluationContext.validList(groups, 10)
                    || (subjects.isEmpty() && groups.isEmpty())) {
                throw new IllegalArgumentException("Invalid targeting lists");
            }
            subjects = subjects.stream().sorted().toList();
            groups = groups.stream().sorted().toList();
        }
    }

    public enum State { RUNNING, PAUSED }

    public record Rollout(UUID id, State state, int stage, long epoch, int basisPoints) implements Rule {
        public Rollout {
            Objects.requireNonNull(id);
            Objects.requireNonNull(state);
            if (epoch < 1 || basisPoints != threshold(stage)) {
                throw new IllegalArgumentException("Invalid epoch or stage threshold");
            }
        }

        public static int threshold(int stage) {
            return switch (stage) {
                case 0 -> 1000;
                case 1 -> 2500;
                case 2 -> 5000;
                default -> throw new IllegalArgumentException("Invalid rollout stage");
            };
        }
    }
}
