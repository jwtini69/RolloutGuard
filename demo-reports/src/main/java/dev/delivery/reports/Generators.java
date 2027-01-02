package dev.delivery.reports;

import java.io.IOException;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class Generators {
    record Charge(String service, long monthlyCostCents) {}
    record Report(int services, long monthlyCostCents) {}

    private final List<Charge> charges;

    Generators(JsonMapper mapper) throws IOException {
        try (var input = new ClassPathResource("cloud-01.json").getInputStream()) {
            charges = List.of(mapper.readValue(input, Charge[].class));
        }
    }

    Report v1() {
        long total = 0;
        for (var charge : charges) {
            total += charge.monthlyCostCents();
        }
        return new Report(charges.size(), total);
    }

    Report v2() {
        var costs = charges.stream().mapToLong(Charge::monthlyCostCents).summaryStatistics();
        return new Report(Math.toIntExact(costs.getCount()), costs.getSum());
    }
}
