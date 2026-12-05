package com.pawar.todo.amt.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;

import com.pawar.app.healthcheck.dto.PathResponseDto;
import com.pawar.app.healthcheck.dto.ScriptResponseDto;
import com.pawar.app.healthcheck.dto.ServerResponseDto;
import com.pawar.app.healthcheck.dto.ServiceResponseDto;
import com.pawar.sop.http.service.HttpService;
import com.pawar.todo.amt.constants.HealthCheckStatus;
import com.pawar.todo.amt.constants.ScriptExtension;
import com.pawar.todo.amt.converter.ScriptExtensionConverter;
import com.pawar.todo.amt.ssh.SshCommandService;

class LifecycleHostStatusTest {
    private final SshCommandService ssh = mock(SshCommandService.class);
    private final ServerService servers = mock(ServerService.class);
    private final ServiceService services = mock(ServiceService.class);
    private final ServiceHealthStatusService health = mock(ServiceHealthStatusService.class);
    private final PathService paths = mock(PathService.class);
    private final ScriptService scripts = mock(ScriptService.class);
    private final ScriptExtensionConverter extensions = mock(ScriptExtensionConverter.class);
    private ManageServicesImpl management;
    private ServerResponseDto target;

    enum Action { START, STOP, START_ALL, STOP_ALL, RESTART_ALL, STREAM_START, STREAM_STOP, STREAM_RESTART }

    @BeforeEach
    void setUp() throws Exception {
        management = new ManageServicesImpl(ssh, extensions, mock(HttpService.class),
                mock(AlertConfigurationService.class));
        management.setServerService(servers);
        management.setServiceService(services);
        management.setServiceHealthStatusService(health);
        management.setPathService(paths);
        management.setScriptService(scripts);
        ServiceResponseDto service = new ServiceResponseDto(7, null, "billing", null, null, "test", "test");
        target = new ServerResponseDto(2, "host-b", "10.0.0.2", "Linux", "ONLINE",
                null, null, Set.of(service), null, null, "test", "test");
        when(servers.findServerById(2)).thenReturn(Optional.of(target));
        when(services.findServiceById(7)).thenReturn(Optional.of(service));
        when(paths.findByPathName("SCRIPTS_HOME")).thenReturn(Optional.of(new PathResponseDto(
                1, "SCRIPTS_HOME", "/opt/scripts", null, null, null, null, "test", "test")));
        when(scripts.findScriptByScriptName(anyString())).thenAnswer(invocation -> Optional.of(
                new ScriptResponseDto(1, invocation.getArgument(0), "SH", null, null, null, "test", "test")));
        when(extensions.toEnum("SH")).thenReturn(ScriptExtension.SH);
        when(ssh.execute(eq(target), anyString())).thenReturn("inactive");
    }

    @ParameterizedTest
    @EnumSource(Action.class)
    void everyLifecycleActionRecordsTheRequestedHostAndService(Action action) throws Exception {
        switch (action) {
            case START -> {
                when(ssh.execute(eq(target), anyString())).thenReturn("inactive", "started", "active");
                management.startService(2, 7);
            }
            case STOP -> management.stopService(2, 7);
            case START_ALL -> management.startAllServices(2);
            case STOP_ALL -> management.stopAllServices(2);
            case RESTART_ALL -> management.restartAllServices(2);
            case STREAM_START, STREAM_STOP, STREAM_RESTART -> management.streamAllServices(2,
                    action.name().substring(7).toLowerCase(), line -> {}, new AtomicBoolean());
        }
        InOrder writes = inOrder(health);
        switch (action) {
            case START -> writes.verify(health).recordLifecycleStatus(2, 7, HealthCheckStatus.UP, "startService");
            case STOP -> writes.verify(health).recordLifecycleStatus(2, 7, HealthCheckStatus.DOWN, "stopServiceCheck");
            case START_ALL, STREAM_START -> writes.verify(health).recordLifecycleStatus(2, 7,
                    HealthCheckStatus.UP, "startAllServices");
            case STOP_ALL, STREAM_STOP -> writes.verify(health).recordLifecycleStatus(2, 7,
                    HealthCheckStatus.DOWN, "stopAllServices");
            case RESTART_ALL, STREAM_RESTART -> {
                writes.verify(health).recordLifecycleStatus(2, 7, HealthCheckStatus.DOWN, "stopAllServices");
                writes.verify(health).recordLifecycleStatus(2, 7, HealthCheckStatus.UP, "startAllServices");
            }
        }
        writes.verifyNoMoreInteractions();
        verify(health, never()).findServiceHealthStatusByServiceId(anyInt());
    }

    @Test
    void offlineHostDoesNotCreateOrUpdateHealth() throws Exception {
        ServerResponseDto offline = new ServerResponseDto(2, "host-b", "10.0.0.2", "Linux", "OFFLINE",
                null, null, null, null, null, "test", "test");
        when(servers.findServerById(2)).thenReturn(Optional.of(offline));
        management.startService(2, 7);
        management.stopService(2, 7);
        verifyNoInteractions(ssh, health);
    }
}
