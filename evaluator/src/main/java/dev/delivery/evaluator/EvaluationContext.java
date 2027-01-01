package dev.delivery.evaluator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

public record EvaluationContext(String targetingKey, List<String> groups) {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    public EvaluationContext {
        // Preserve malformed entries so evaluation can return the caller's fallback.
        if (groups != null) {
            groups = Collections.unmodifiableList(new ArrayList<>(groups));
        }
    }

    boolean valid() {
        return validId(targetingKey) && validList(groups, 10);
    }

    static boolean validList(List<String> values, int limit) {
        return values != null && values.size() <= limit
                && values.stream().allMatch(EvaluationContext::validId)
                && new HashSet<>(values).size() == values.size();
    }

    private static boolean validId(String value) {
        return value != null && ID.matcher(value).matches();
    }
}
