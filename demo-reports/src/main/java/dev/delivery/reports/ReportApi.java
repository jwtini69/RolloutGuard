package dev.delivery.reports;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.delivery.evaluator.Decision;
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.sdk.FlagClient;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ReportApi {
    record Input(String subject, String fixtureId) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Result(String generator, String fixtureId, Generators.Report report, Decision.Reason reason, Long revision) {}

    private final FlagClient flags;
    private final Generators generators;
    private final boolean demo;

    ReportApi(FlagClient flags, Generators generators, Environment environment) {
        this.demo = environment.matchesProfiles("demo");
        this.flags = flags;
        this.generators = generators;
    }

    @PostMapping("/demo/reports")
    Result create(@RequestBody Input input) {
        if (!"cloud-01".equals(input.fixtureId()) || input.subject() == null || input.subject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var context = new EvaluationContext(input.subject(), List.of());
        var decision = flags.booleanDetails("report-v2", false, context);
        var report = decision.value() ? generators.v2() : generators.v1();
        return new Result(decision.value() ? "v2" : "v1", input.fixtureId(), report,
                demo ? decision.reason() : null, demo ? decision.revision() : null);
    }
}
