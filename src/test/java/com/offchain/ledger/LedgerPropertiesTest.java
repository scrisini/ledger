package com.offchain.ledger;

import com.offchain.ledger.config.LedgerProperties;
import com.offchain.ledger.config.LedgerProperties.Disruptor;
import com.offchain.ledger.config.LedgerProperties.Hazelcast;
import com.offchain.ledger.config.LedgerProperties.OutboundProxy;
import com.offchain.ledger.config.LedgerProperties.ProxyType;
import com.offchain.ledger.config.LedgerProperties.WaitStrategy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class LedgerPropertiesTest {

    private static final Duration DRAIN = Duration.ofSeconds(10);

    @Test
    void ringSizeMustBeAPowerOfTwo() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Disruptor(1000, WaitStrategy.SLEEPING, DRAIN))
                .withMessageContaining("ring-size");
        assertThatIllegalArgumentException().isThrownBy(() -> new Disruptor(0, WaitStrategy.SLEEPING, DRAIN));
        assertThat(new Disruptor(1024, WaitStrategy.BUSY_SPIN, DRAIN).ringSize()).isEqualTo(1024);
    }

    @Test
    void shutdownTimeoutsAreValidated() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Disruptor(1024, WaitStrategy.SLEEPING, Duration.ZERO))
                .withMessageContaining("drain-timeout");
        // Hazelcast's limit is in whole seconds, and 500ms would round down to 0.
        assertThatIllegalArgumentException().isThrownBy(() ->
                        new Hazelcast("c", 5701, List.of(), 1, Duration.ofSeconds(1), Duration.ofMillis(500)))
                .withMessageContaining("shutdown-timeout");
    }

    @Test
    void hazelcastSettingsAreValidatedAndMembersTrimmed() {
        Hazelcast hz = new Hazelcast("c", 5701, Arrays.asList(" 10.0.0.1:5701 ", "", "10.0.0.2"), 1, Duration.ofSeconds(1), Duration.ofSeconds(1));
        assertThat(hz.members()).containsExactly("10.0.0.1:5701", "10.0.0.2");
        assertThat(new Hazelcast("c", 5701, null, 0, Duration.ofSeconds(1), Duration.ofSeconds(1)).members()).isEmpty();

        assertThatIllegalArgumentException().isThrownBy(() -> new Hazelcast("c", 70_000, List.of(), 1, Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .withMessageContaining("ledger.hazelcast.port");
        assertThatIllegalArgumentException().isThrownBy(() -> new Hazelcast("c", 5701, List.of(), 7, Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .withMessageContaining("backup-count");
        assertThatIllegalArgumentException().isThrownBy(() -> new Hazelcast("c", 5701, List.of(), 1, Duration.ZERO, Duration.ofSeconds(1)))
                .withMessageContaining("operation-timeout");
    }

    @Test
    void outboundProxyIsDisabledWhenHostIsBlank() {
        assertThat(new OutboundProxy(ProxyType.HTTP, "  ", 8888).enabled()).isFalse();
        assertThat(new OutboundProxy(ProxyType.SOCKS, "proxy", 1080).enabled()).isTrue();
        assertThatIllegalArgumentException().isThrownBy(() -> new OutboundProxy(ProxyType.HTTP, "", 0));
    }

    @Test
    void topLevelSettingsAreValidated() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                        new LedgerProperties(" ", Duration.ofSeconds(1), null, null, null, null))
                .withMessageContaining("ledger.instance");
        assertThatIllegalArgumentException().isThrownBy(() ->
                        new LedgerProperties("x", Duration.ofSeconds(-1), null, null, null, null))
                .withMessageContaining("command-timeout");
    }
}
