package com.offchain.ledger.persistence;

import com.hazelcast.cluster.ClusterState;
import com.hazelcast.core.HazelcastInstance;
import io.micronaut.health.HealthStatus;
import io.micronaut.management.health.indicator.AbstractHealthIndicator;
import jakarta.inject.Singleton;

import java.util.LinkedHashMap;
import java.util.Map;

/** UP while this member is running and the cluster accepts writes. */
@Singleton
public class HazelcastHealthIndicator extends AbstractHealthIndicator<Map<String, Object>> {

    private final HazelcastInstance hazelcast;

    public HazelcastHealthIndicator(HazelcastInstance hazelcast) {
        this.hazelcast = hazelcast;
    }

    @Override
    protected Map<String, Object> getHealthInformation() {
        Map<String, Object> details = new LinkedHashMap<>();
        if (!hazelcast.getLifecycleService().isRunning()) {
            healthStatus = HealthStatus.DOWN;
            details.put("error", "member is not running");
            return details;
        }
        ClusterState state = hazelcast.getCluster().getClusterState();
        details.put("cluster", hazelcast.getConfig().getClusterName());
        details.put("clusterState", state.name());
        details.put("members", hazelcast.getCluster().getMembers().size());
        healthStatus = state == ClusterState.ACTIVE ? HealthStatus.UP : HealthStatus.DOWN;
        return details;
    }

    @Override
    protected String getName() {
        return "hazelcast";
    }
}
