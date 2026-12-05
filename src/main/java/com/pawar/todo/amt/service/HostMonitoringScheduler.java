package com.pawar.todo.amt.service;

import java.time.LocalDateTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.pawar.app.healthcheck.dto.ServerResponseDto;
import com.pawar.todo.amt.cache.ServerCache;
import com.pawar.todo.amt.constants.ServerStatus;
import com.pawar.todo.amt.respository.ApplicationConfigurationRepository;
import com.pawar.todo.amt.respository.ServerRepository;
import com.pawar.todo.amt.response.HostMetricsResponse;

// Issue #34: Host health is sampled independently of service health and UI activity.
@Component
public class HostMonitoringScheduler {
    private final ServerRepository servers;
    private final ServerCache cache;
    private final HostPingService ping;
    private final HostMetricsService metrics;
    private final AlertConfigurationService alerts;
    private final ApplicationConfigurationRepository configuration;
    @Value("${healthcheck.enabled:true}") private boolean healthEnabled = true;
    @Value("${alert-management.enabled:true}") private boolean alertsEnabled = true;

    public HostMonitoringScheduler(ServerRepository servers, ServerCache cache, HostPingService ping,
            HostMetricsService metrics, AlertConfigurationService alerts, ApplicationConfigurationRepository configuration) {
        this.servers = servers;
        this.cache = cache;
        this.ping = ping;
        this.metrics = metrics;
        this.alerts = alerts;
        this.configuration = configuration;
    }

    @Scheduled(fixedDelayString = "${host-monitor.interval-millis:60000}",
            initialDelayString = "${host-monitor.initial-delay-millis:15000}")
    public void checkHosts() {
        if (!enabled("healthcheck.enabled", healthEnabled)) return;
        for (var host : servers.findAll()) {
            try {
                var target = new ServerResponseDto(host.getId(), host.getHostname(), host.getIpAddress(),
                        host.getOsType(), host.getStatus() == null ? "UNKNOWN" : host.getStatus().name(),
                        host.getSshPort(), host.getSshUsername(), host.getSshKeyId());
                var result = ping.probe(host.getIpAddress(), host.getHostname());
                if (result == HostPingService.Result.INCONCLUSIVE) {
                    org.slf4j.LoggerFactory.getLogger(HostMonitoringScheduler.class)
                            .warn("Host ping inconclusive for serverId={}; preserving status", host.getId());
                    continue;
                }
                boolean reachable = result == HostPingService.Result.ONLINE;
                ServerStatus status = reachable ? ServerStatus.ONLINE : ServerStatus.OFFLINE;
                if (servers.recordHealth(host.getId(), status, LocalDateTime.now()) == 0) continue;
                cache.evict(host.getId());
                if (enabled("alert-management.enabled", alertsEnabled)) {
                    HostMetricsResponse sample = null;
                    if (reachable && alerts.hasResourceAlerts(host.getId())) {
                        try { sample = metrics.sample(target); }
                        catch (Exception exception) { sample = HostMetricsResponse.unavailable(host.getId()); }
                    }
                    alerts.evaluateHost(host.getId(), status.name(), sample);
                }
            } catch (Exception exception) {
                // One failed host/store must not skip remaining registered hosts.
                org.slf4j.LoggerFactory.getLogger(HostMonitoringScheduler.class)
                        .warn("Host health evaluation failed for serverId={}", host.getId());
            }
        }
    }

    private boolean enabled(String key, boolean fallback) {
        return configuration.findById(key).map(value -> Boolean.parseBoolean(value.getValue())).orElse(fallback);
    }
}
