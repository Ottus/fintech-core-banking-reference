package com.fintech.core;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestSupport.ContainersConfig.class)
public abstract class IntegrationTestSupport {

    @TestConfiguration(proxyBeanMethods = false)
    public static class ContainersConfig {

        public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
                .withDatabaseName("fintech_core")
                .withUsername("flyway_migrator")
                .withPassword("test_migrator_secret_123");

        public static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
                .withExposedPorts(6379)
                .withCommand("redis-server", "--maxmemory-policy", "noeviction", "--appendonly", "yes");

        public static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

        static {
            POSTGRES.start();
            REDIS.start();
            RABBITMQ.start();
        }

        @Bean(destroyMethod = "")
        @ServiceConnection
        public PostgreSQLContainer postgresContainer() {
            return POSTGRES;
        }

        @Bean(destroyMethod = "")
        @ServiceConnection(name = "redis")
        public GenericContainer<?> redisContainer() {
            return REDIS;
        }

        @Bean(destroyMethod = "")
        @ServiceConnection
        public RabbitMQContainer rabbitMqContainer() {
            return RABBITMQ;
        }
    }
}
