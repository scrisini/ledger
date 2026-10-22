package com.offchain.ledger.config;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.offchain.ledger.state.LedgerState;
import net.openhft.chronicle.queue.ChronicleQueue;
import net.openhft.chronicle.queue.RollCycles;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;

/**
 * Infrastructure beans, declared with Spring annotations and wired by Micronaut's
 * compile-time DI via micronaut-spring.
 */
@Configuration
public class LedgerConfiguration {

    @Bean(destroyMethod = "close")
    public ChronicleQueue eventQueue(@Value("${ledger.journal.path:data/journal}") String path) {
        return ChronicleQueue.singleBuilder(path)
                .rollCycle(RollCycles.FAST_DAILY)
                .build();
    }

    @Bean(destroyMethod = "shutdown")
    public HazelcastInstance hazelcastInstance(
            @Value("${ledger.hazelcast.cluster-name:offchain-ledger}") String clusterName,
            @Value("${ledger.hazelcast.port:5701}") int port,
            @Value("${ledger.hazelcast.members:}") String members,
            @Value("${ledger.hazelcast.backup-count:1}") int backupCount) {
        Config config = new Config();
        config.setClusterName(clusterName);
        config.setProperty("hazelcast.logging.type", "slf4j");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.getNetworkConfig().setPort(port).setPortAutoIncrement(true);

        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getMulticastConfig().setEnabled(false);
        join.getAutoDetectionConfig().setEnabled(false);
        if (!members.isBlank()) {
            join.getTcpIpConfig().setEnabled(true);
            Arrays.stream(members.split(",")).map(String::trim).forEach(join.getTcpIpConfig()::addMember);
        }

        for (String map : new String[]{LedgerState.ACCOUNTS_MAP, LedgerState.TX_INDEX_MAP, LedgerState.META_MAP}) {
            config.addMapConfig(new MapConfig(map).setBackupCount(backupCount));
        }
        return Hazelcast.newHazelcastInstance(config);
    }
}
