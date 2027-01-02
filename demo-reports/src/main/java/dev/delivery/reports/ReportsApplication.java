package dev.delivery.reports;

import dev.delivery.sdk.FlagClient;
import dev.delivery.sdk.RefreshPolicy;
import dev.delivery.sdk.Scope;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class ReportsApplication {
    public static void main(String[] args) {
        SpringApplication.run(ReportsApplication.class, args);
    }

    @Bean
    RefreshPolicy refreshPolicy() {
        return RefreshPolicy.DEFAULT;
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    FlagClient flagClient(@Value("${delivery.endpoint}") URI endpoint,
                          @Value("${delivery.reader-token}") String token, RefreshPolicy policy) {
        var scope = new Scope("acme", "research", "staging");
        return new FlagClient(endpoint, scope, () -> token, System::nanoTime, policy);
    }
}
