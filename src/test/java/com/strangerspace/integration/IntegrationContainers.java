package com.strangerspace.integration;

import com.strangerspace.admin.AdminCliAccess;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Map;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

final class IntegrationContainers {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    private IntegrationContainers() {
    }

    /** Creates the operator/local-admin-pass account through the admin command, once per database. */
    static synchronized void ensureOperator() throws Exception {
        if (operatorCreated) {
            return;
        }
        Map<String, String> env = Map.of(
                "DATABASE_URL", POSTGRES.getJdbcUrl(),
                "DATABASE_USERNAME", POSTGRES.getUsername(),
                "DATABASE_PASSWORD", POSTGRES.getPassword(),
                "ADMIN_NEW_PASSWORD", "local-admin-pass");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new AdminCliAccess(env, new PrintStream(out)).create("operator");
        operatorCreated = true;
    }

    private static boolean operatorCreated;

    static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("app.subject-pepper", () -> "integration-pepper-value");
        registry.add("app.maintenance.tick-ms", () -> "600000");
        registry.add("app.rate-limit.network-guest-create-per-10m", () -> "1000");
    }
}
