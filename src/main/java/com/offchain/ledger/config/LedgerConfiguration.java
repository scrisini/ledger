package com.offchain.ledger.config;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.offchain.ledger.logging.LogEvent;
import com.offchain.ledger.persistence.LedgerState;
import lombok.extern.slf4j.Slf4j;
import net.openhft.chronicle.queue.ChronicleQueue;
import net.openhft.chronicle.queue.RollCycles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Infrastructure beans, declared with Spring annotations and wired by Micronaut's
 * compile-time DI via micronaut-spring.
 */
@Slf4j
@Configuration
public class LedgerConfiguration {

    @Bean(destroyMethod = "close")
    public ChronicleQueue eventQueue(LedgerProperties properties) {
        String path = properties.journal().path();
        LogEvent.JOURNAL_OPENED.at(log).with("journal_path", path).log();
        return ChronicleQueue.singleBuilder(path)
                .rollCycle(RollCycles.FAST_DAILY)
                .build();
    }

    @Bean(destroyMethod = "shutdown")
    public HazelcastInstance hazelcastInstance(LedgerProperties properties) {
        LedgerProperties.Hazelcast settings = properties.hazelcast();
        Config config = new Config();
        config.setClusterName(settings.clusterName());
        config.setProperty("hazelcast.logging.type", "slf4j");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.operation.call.timeout.millis", String.valueOf(settings.operationTimeout().toMillis()));
        // Hazelcast's own JVM hook would run alongside Micronaut's on SIGTERM and kill the member while
        // the processor is still draining the ring buffer. Micronaut stops it instead, after the drain.
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.graceful.shutdown.max.wait", String.valueOf(settings.shutdownTimeout().toSeconds()));
        config.getNetworkConfig().setPort(settings.port()).setPortAutoIncrement(true);

        // Members are internal peers on the same network, so they are never routed through the outbound proxy.
        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getMulticastConfig().setEnabled(false);
        join.getAutoDetectionConfig().setEnabled(false);
        if (!settings.members().isEmpty()) {
            join.getTcpIpConfig().setEnabled(true).setMembers(settings.members());
        }

        for (String map : new String[]{LedgerState.ACCOUNTS_MAP, LedgerState.TX_INDEX_MAP, LedgerState.META_MAP}) {
            config.addMapConfig(new MapConfig(map).setBackupCount(settings.backupCount()));
        }
        HazelcastInstance member = Hazelcast.newHazelcastInstance(config);
        LogEvent.HAZELCAST_STARTED.at(log)
                .with("cluster", settings.clusterName())
                .with("port", settings.port())
                .with("members", settings.members().isEmpty() ? "standalone" : String.join(",", settings.members()))
                .log();
        return member;
    }
}
