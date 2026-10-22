package com.offchain.ledger;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest(environments = "test")
class HealthTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    @SuppressWarnings("unchecked")
    void reportsEachDependency() {
        Map<String, Object> health = client.toBlocking().retrieve(HttpRequest.GET("/health"), Map.class);
        Map<String, Object> details = (Map<String, Object>) health.get("details");

        assertThat(health).containsEntry("status", "UP");
        assertThat((Map<String, Object>) details.get("hazelcast")).containsEntry("status", "UP");
        assertThat((Map<String, Object>) details.get("journal")).containsEntry("status", "UP");
        assertThat((Map<String, Object>) ((Map<String, Object>) details.get("journal")).get("details"))
                .containsKeys("lastSeq", "lastAppliedSeq");
    }
}
