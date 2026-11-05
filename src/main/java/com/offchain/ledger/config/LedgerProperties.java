package com.offchain.ledger.config;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

import java.time.Duration;
import java.util.List;

/**
 * Every {@code ledger.*} setting, bound once at startup and validated so bad configuration fails
 * fast instead of surfacing under load. Documented in application.yml and the README.
 *
 * @param instance       free-form marker for this process, e.g. {@code agent}; lets a specific copy
 *                       be found with {@code pgrep}/{@code pkill} without matching others
 * @param commandTimeout how long a request waits for its command to be journaled and applied
 */
@ConfigurationProperties("ledger")
public record LedgerProperties(
        @Bindable(defaultValue = "default") String instance,
        @Bindable(defaultValue = "5s") Duration commandTimeout,
        Journal journal,
        Disruptor disruptor,
        Hazelcast hazelcast,
        OutboundProxy outboundProxy) {

    public LedgerProperties {
        require(instance != null && !instance.isBlank(), "ledger.instance must not be blank");
        requirePositive(commandTimeout, "ledger.command-timeout");
    }

    /** @param path Chronicle Queue directory; one memory-mapped file per day */
    @ConfigurationProperties("journal")
    public record Journal(@Bindable(defaultValue = "data/journal") String path) {
        public Journal {
            require(path != null && !path.isBlank(), "ledger.journal.path must not be blank");
        }
    }

    /**
     * @param ringSize     ring buffer slots; a power of two
     * @param waitStrategy how the processor thread waits for work
     * @param drainTimeout how long shutdown waits for queued commands before abandoning them
     */
    @ConfigurationProperties("disruptor")
    public record Disruptor(
            @Bindable(defaultValue = "65536") int ringSize,
            @Bindable(defaultValue = "SLEEPING") WaitStrategy waitStrategy,
            @Bindable(defaultValue = "10s") Duration drainTimeout) {
        public Disruptor {
            require(ringSize > 0 && Integer.bitCount(ringSize) == 1,
                    "ledger.disruptor.ring-size must be a positive power of two, was " + ringSize);
            require(waitStrategy != null, "ledger.disruptor.wait-strategy is required");
            requirePositive(drainTimeout, "ledger.disruptor.drain-timeout");
        }
    }

    /** Lowest latency first; BUSY_SPIN and YIELDING need a dedicated core. */
    public enum WaitStrategy { BUSY_SPIN, YIELDING, SLEEPING, BLOCKING }

    /**
     * @param members          host[:port] of other members to join; empty runs standalone
     * @param operationTimeout bound on every map operation, so a stalled member fails the call
     * @param shutdownTimeout  how long a stopping member waits to hand its partitions to others;
     *                         Hazelcast takes whole seconds, so at least one
     */
    @ConfigurationProperties("hazelcast")
    public record Hazelcast(
            @Bindable(defaultValue = "offchain-ledger") String clusterName,
            @Bindable(defaultValue = "5701") int port,
            List<String> members,
            @Bindable(defaultValue = "1") int backupCount,
            @Bindable(defaultValue = "10s") Duration operationTimeout,
            @Bindable(defaultValue = "10s") Duration shutdownTimeout) {
        public Hazelcast {
            require(clusterName != null && !clusterName.isBlank(), "ledger.hazelcast.cluster-name must not be blank");
            requirePort(port, "ledger.hazelcast.port");
            members = members == null ? List.of() : members.stream().map(String::trim).filter(m -> !m.isEmpty()).toList();
            require(backupCount >= 0 && backupCount <= 6, "ledger.hazelcast.backup-count must be 0..6, was " + backupCount);
            requirePositive(operationTimeout, "ledger.hazelcast.operation-timeout");
            require(shutdownTimeout != null && shutdownTimeout.toSeconds() >= 1,
                    "ledger.hazelcast.shutdown-timeout must be at least 1s");
        }
    }

    /**
     * Proxy for connections to external hosts. The ledger currently makes none (Hazelcast members
     * and the journal are internal), so nothing uses it yet; any external client added later must
     * honour it and fail closed.
     */
    @ConfigurationProperties("outbound-proxy")
    public record OutboundProxy(
            @Bindable(defaultValue = "HTTP") ProxyType type,
            @Bindable(defaultValue = "") String host,
            @Bindable(defaultValue = "8888") int port) {
        public OutboundProxy {
            require(type != null, "ledger.outbound-proxy.type is required");
            host = host == null ? "" : host.trim();
            requirePort(port, "ledger.outbound-proxy.port");
        }

        public boolean enabled() {
            return !host.isEmpty();
        }
    }

    public enum ProxyType { HTTP, SOCKS }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requirePositive(Duration duration, String name) {
        require(duration != null && duration.isPositive(), name + " must be a positive duration");
    }

    private static void requirePort(int port, String name) {
        require(port > 0 && port <= 65_535, name + " must be 1..65535, was " + port);
    }
}
