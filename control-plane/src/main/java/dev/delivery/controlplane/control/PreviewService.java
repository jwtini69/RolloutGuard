package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Decision;
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.evaluator.FlagEvaluator;
import dev.delivery.evaluator.Snapshot;
import org.springframework.stereotype.Service;

@Service
public class PreviewService {
    private final PublishedSnapshots store;

    PreviewService(PublishedSnapshots store) {
        this.store = store;
    }

    public Decision evaluate(Scope scope, String key, boolean fallback, EvaluationContext context) {
        Snapshot.requireKey(key);
        return FlagEvaluator.evaluate(store.decode(scope, store.current(scope)), key, fallback, context);
    }
}
