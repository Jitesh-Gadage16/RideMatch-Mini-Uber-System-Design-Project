package com.ridematch.common;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Phase 0 smoke test: proves the core can reach Postgres, Redis and Kafka,
 * and that the four topics exist. GET http://localhost:8080/api/health
 */
@RestController
@CrossOrigin(origins = "http://localhost:5173") // dev only: the web app's status panel calls this
public class HealthController {

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final String kafkaBootstrap;

    public HealthController(JdbcTemplate jdbc,
                            StringRedisTemplate redis,
                            @Value("${spring.kafka.bootstrap-servers}") String kafkaBootstrap) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.kafkaBootstrap = kafkaBootstrap;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("postgres", check(() -> {
            Integer drivers = jdbc.queryForObject("SELECT count(*) FROM drivers", Integer.class);
            return "up (" + drivers + " seeded drivers)";
        }));
        result.put("redis", check(() -> "up (" + redis.execute(
                (RedisCallback<String>) connection -> connection.ping()) + ")"));
        result.put("kafka", check(this::kafkaStatus));
        return result;
    }

    private String kafkaStatus() throws Exception {
        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaBootstrap);
        props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 3000);
        try (AdminClient admin = AdminClient.create(props)) {
            Set<String> topics = admin.listTopics().names().get(3, TimeUnit.SECONDS);
            Set<String> expected = Set.of(Topics.DRIVER_LOCATION, Topics.RIDE_REQUESTS,
                    Topics.TRIP_EVENTS, Topics.SURGE_UPDATES);
            return topics.containsAll(expected)
                    ? "up (all 4 topics present)"
                    : "up but missing topics, found " + topics;
        }
    }

    private String check(ThrowingSupplier supplier) {
        try {
            return supplier.get();
        } catch (Exception e) {
            return "DOWN: " + e.getClass().getSimpleName() + " " + e.getMessage();
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier {
        String get() throws Exception;
    }
}
