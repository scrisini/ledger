package com.offchain.ledger;

import com.offchain.ledger.config.LedgerProperties;
import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Binds the way operators set things: lower-case enums, comma-separated lists, duration strings. */
@MicronautTest(environments = "test")
@Property(name = "ledger.disruptor.wait-strategy", value = "yielding")
@Property(name = "ledger.disruptor.ring-size", value = "1024")
@Property(name = "ledger.command-timeout", value = "750ms")
@Property(name = "ledger.instance", value = "binding-test")
class ConfigurationBindingTest {

    @Inject
    LedgerProperties properties;

    @Test
    void bindsAndDefaults() {
        assertThat(properties.instance()).isEqualTo("binding-test");
        assertThat(properties.commandTimeout()).isEqualTo(Duration.ofMillis(750));
        assertThat(properties.disruptor().waitStrategy()).isEqualTo(LedgerProperties.WaitStrategy.YIELDING);
        assertThat(properties.disruptor().ringSize()).isEqualTo(1024);
        assertThat(properties.hazelcast().members()).isEmpty();
        assertThat(properties.hazelcast().operationTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.hazelcast().shutdownTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.disruptor().drainTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.outboundProxy().enabled()).isFalse();
        assertThat(properties.outboundProxy().port()).isEqualTo(8888);
    }
}
