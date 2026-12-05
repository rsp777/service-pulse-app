package com.pawar.todo.amt.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;

import com.pawar.todo.amt.cache.ServiceHealthStatusCache;
import com.pawar.todo.amt.constants.HealthCheckStatus;
import com.pawar.todo.amt.constants.ServerStatus;
import com.pawar.todo.amt.converter.HealthCheckStatusConverter;
import com.pawar.todo.amt.exceptions.ServiceHealthStatusOperationException;
import com.pawar.todo.amt.model.Server;
import com.pawar.todo.amt.model.Service;
import com.pawar.todo.amt.model.ServiceHealthStatus;
import com.pawar.todo.amt.respository.ServerRepository;
import com.pawar.todo.amt.respository.ServiceHealthStatusRepository;
import com.pawar.todo.amt.respository.ServiceRepository;

@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:lifecycle-health;MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE,KEY,USER",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.properties.jakarta.persistence.schema-generation.database.action=create",
        "spring.liquibase.enabled=false"
}, showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = LifecycleHealthPersistenceTest.PersistenceConfiguration.class)
class LifecycleHealthPersistenceTest {
    @Autowired private TestEntityManager entities;
    @Autowired private ServiceRepository services;
    @Autowired private ServiceHealthStatusRepository health;
    @Autowired private ServiceHealthStatusService recorder;
    @Autowired private ServiceHealthStatusCache cache;
    private Server hostA;
    private Server hostB;
    private Service service;

    @BeforeEach
    void setUp() {
        hostA = host("host-a");
        hostB = host("host-b");
        service = new Service();
        service.setServiceName("billing");
        entities.persistAndFlush(service);
    }

    @Test
    void updatingSharedServiceChangesOnlyTheRequestedHost() throws Exception {
        ServiceHealthStatus originalA = status(hostA, HealthCheckStatus.UP);
        ServiceHealthStatus originalB = status(hostB, HealthCheckStatus.UP);
        LocalDateTime created = originalB.getCreatedDttm();
        LocalDateTime hostATimestamp = originalA.getTimestamp();
        entities.clear();

        recorder.recordLifecycleStatus(hostB.getId(), service.getId(), HealthCheckStatus.DOWN, "stopServiceCheck");
        entities.flush();
        entities.clear();

        ServiceHealthStatus actualA = health.findByServiceIdAndServerId(service.getId(), hostA.getId()).orElseThrow();
        ServiceHealthStatus actualB = health.findByServiceIdAndServerId(service.getId(), hostB.getId()).orElseThrow();
        assertEquals(HealthCheckStatus.UP, actualA.getStatus());
        assertEquals(hostATimestamp, actualA.getTimestamp());
        assertEquals("seed", actualA.getLastUpdatedSource());
        assertEquals(HealthCheckStatus.DOWN, actualB.getStatus());
        assertEquals(originalB.getId(), actualB.getId());
        assertEquals(hostB.getId(), actualB.getServer().getId());
        assertEquals(created, actualB.getCreatedDttm());
        assertEquals("seed", actualB.getCreatedSource());
        assertEquals("stopServiceCheck", actualB.getLastUpdatedSource());
        assertNull(actualB.getResponseTime());
        assertNull(actualB.getErrorMessage());
        verify(cache).evict(originalB.getId());
        assertEquals(2, health.count());
    }

    @Test
    void missingHostServiceRowIsCreatedWithBothAssociations() throws Exception {
        ServiceHealthStatus originalA = status(hostA, HealthCheckStatus.DOWN);
        entities.clear();

        recorder.recordLifecycleStatus(hostB.getId(), service.getId(), HealthCheckStatus.UP, "startAllServices");
        entities.flush();
        entities.clear();

        ServiceHealthStatus created = health.findByServiceIdAndServerId(service.getId(), hostB.getId()).orElseThrow();
        assertEquals(hostB.getId(), created.getServer().getId());
        assertEquals(service.getId(), created.getService().getId());
        assertEquals(HealthCheckStatus.UP, created.getStatus());
        assertNotNull(created.getTimestamp());
        assertNotNull(created.getCreatedDttm());
        assertEquals("startAllServices", created.getCreatedSource());
        assertEquals(HealthCheckStatus.DOWN, health.findById(originalA.getId()).orElseThrow().getStatus());
        verify(cache).evict(created.getId());
        assertEquals(2, health.count());
    }

    @Test
    void repeatedUpdatesReuseTheSameHostServiceRow() throws Exception {
        recorder.recordLifecycleStatus(hostB.getId(), service.getId(), HealthCheckStatus.DOWN, "stopAllServices");
        Integer id = health.findByServiceIdAndServerId(service.getId(), hostB.getId()).orElseThrow().getId();
        recorder.recordLifecycleStatus(hostB.getId(), service.getId(), HealthCheckStatus.UP, "startAllServices");
        entities.flush();
        entities.clear();

        ServiceHealthStatus result = health.findByServiceIdAndServerId(service.getId(), hostB.getId()).orElseThrow();
        assertEquals(id, result.getId());
        assertEquals(HealthCheckStatus.UP, result.getStatus());
        assertEquals("stopAllServices", result.getCreatedSource());
        assertEquals("startAllServices", result.getLastUpdatedSource());
        assertEquals(1, health.count());
    }

    @Test
    void missingServerIsRejectedRatherThanCreatingHostlessHealth() {
        assertThrows(ServiceHealthStatusOperationException.class, () -> recorder.recordLifecycleStatus(
                Integer.MAX_VALUE, service.getId(), HealthCheckStatus.UP, "startService"));
        assertEquals(0, health.count());
    }

    @Test
    void missingServiceIsRejectedRatherThanCreatingInvalidHealth() {
        assertThrows(ServiceHealthStatusOperationException.class, () -> recorder.recordLifecycleStatus(
                hostB.getId(), Integer.MAX_VALUE, HealthCheckStatus.UP, "startService"));
        assertEquals(0, health.count());
    }

    @Test
    void alertTargetQueryUsesTheActualHostServiceAssociation() {
        hostA.setServices(new java.util.HashSet<>(java.util.Set.of(service)));
        entities.flush();
        entities.clear();
        org.junit.jupiter.api.Assertions.assertTrue(services.existsByIdAndServersId(service.getId(), hostA.getId()));
        org.junit.jupiter.api.Assertions.assertFalse(services.existsByIdAndServersId(service.getId(), hostB.getId()));
        org.junit.jupiter.api.Assertions.assertFalse(services.existsByIdAndServersId(Integer.MAX_VALUE, hostA.getId()));
    }

    private Server host(String hostname) {
        Server server = new Server();
        server.setHostname(hostname);
        server.setStatus(ServerStatus.ONLINE);
        return entities.persistAndFlush(server);
    }

    private ServiceHealthStatus status(Server host, HealthCheckStatus state) {
        ServiceHealthStatus result = new ServiceHealthStatus();
        result.setServer(host);
        result.setService(service);
        result.setStatus(state);
        result.setTimestamp(LocalDateTime.now());
        result.setCreatedSource("seed");
        result.setLastUpdatedSource("seed");
        result.setResponseTime(100L);
        result.setErrorMessage("previous observation");
        entities.persistAndFlush(result);
        entities.refresh(result);
        return result;
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = ServiceHealthStatus.class)
    @EnableJpaRepositories(basePackageClasses = ServiceHealthStatusRepository.class)
    static class PersistenceConfiguration {
        @Bean
        ServiceHealthStatusCache healthCache() { return mock(ServiceHealthStatusCache.class); }

        @Bean
        ServiceHealthStatusService recorder(ServiceRepository services, ServiceHealthStatusRepository statuses,
                ServerRepository servers, ServiceHealthStatusCache cache) {
            return new ServiceHealthStatusServiceImpl(services, statuses, null, null, null, null, null,
                    null, null, null, null, cache, new HealthCheckStatusConverter(), servers);
        }
    }
}
