package com.offchain.ledger.config;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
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
        log.info("Opening event journal at {}", path);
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
        log.info("Starting Hazelcast member: cluster {}, port {}, members {}", settings.clusterName(), settings.port(),
                settings.members().isEmpty() ? "standalone" : settings.members());
        return Hazelcast.newHazelcastInstance(config);
    }
}
