package com.pawar.todo.amt.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import com.pawar.app.healthcheck.dto.PathResponseDto;
import com.pawar.app.healthcheck.dto.ScriptResponseDto;
import com.pawar.app.healthcheck.dto.ServerResponseDto;
import com.pawar.sop.http.service.HttpService;
import com.pawar.todo.amt.constants.ScriptExtension;
import com.pawar.todo.amt.converter.ScriptExtensionConverter;
import com.pawar.todo.amt.model.ApplicationConfiguration;
import com.pawar.todo.amt.respository.ApplicationConfigurationRepository;
import com.pawar.todo.amt.ssh.SshCommandService;

class LifecycleManagementFlagTest {
    private static final String DISABLED = "Service management is disabled";
    private final SshCommandService ssh = mock(SshCommandService.class);
    private final ServerService servers = mock(ServerService.class);
    private final ServiceService services = mock(ServiceService.class);
    private final ServiceHealthStatusService health = mock(ServiceHealthStatusService.class);
    private final ApplicationConfigurationRepository configuration = mock(ApplicationConfigurationRepository.class);
    private final PathService paths = mock(PathService.class);
    private final ScriptService scripts = mock(ScriptService.class);
    private final ScriptExtensionConverter extensions = mock(ScriptExtensionConverter.class);
    private ManageServicesImpl management;

    enum Action { START, STOP, START_ALL, STOP_ALL, RESTART_ALL, STREAM_START, STREAM_STOP, STREAM_RESTART }

    @BeforeEach
    void setUp() {
        management = new ManageServicesImpl(ssh, extensions, mock(HttpService.class),
                mock(AlertConfigurationService.class));
        management.setServerService(servers);
        management.setServiceService(services);
        management.setServiceHealthStatusService(health);
        management.setPathService(paths);
        management.setScriptService(scripts);
        ReflectionTestUtils.setField(management, "applicationConfigurationRepository", configuration);
    }

    @ParameterizedTest
    @EnumSource(Action.class)
    void persistedDisabledBlocksEveryActionBeforeLookupOrDispatch(Action action) throws Exception {
        when(configuration.findById("service-management.enabled")).thenReturn(Optional.of(flag(false)));
        assertEquals(DISABLED, invoke(action));
        verifyNoInteractions(ssh, servers, services, health, paths, scripts);
    }

    @ParameterizedTest
    @EnumSource(Action.class)
    void disabledPropertyIsUsedWhenPersistedSettingIsMissing(Action action) throws Exception {
        ReflectionTestUtils.setField(management, "serviceManagementEnabled", false);
        when(configuration.findById("service-management.enabled")).thenReturn(Optional.empty());
        assertEquals(DISABLED, invoke(action));
        verifyNoInteractions(ssh, servers, services, health, paths, scripts);
    }

    @ParameterizedTest
    @EnumSource(Action.class)
    void disabledPropertyAlsoWorksWithoutConfigurationRepository(Action action) throws Exception {
        ReflectionTestUtils.setField(management, "applicationConfigurationRepository", null);
        ReflectionTestUtils.setField(management, "serviceManagementEnabled", false);
        assertEquals(DISABLED, invoke(action));
        verifyNoInteractions(ssh, servers, services, health, paths, scripts);
    }

    @Test
    void persistedEnabledOverridesDisabledPropertyAndAllowsStartAll() throws Exception {
        ReflectionTestUtils.setField(management, "serviceManagementEnabled", false);
        when(configuration.findById("service-management.enabled")).thenReturn(Optional.of(flag(true)));
        ServerResponseDto server = prepareBulk("startAll");
        when(ssh.execute(server, "/opt/scripts/startAll.sh")).thenReturn("started");

        assertEquals("started", management.startAllServices(1));
        verify(ssh).execute(server, "/opt/scripts/startAll.sh");
    }

    @Test
    void restartDoesNotStartAfterManagementIsDisabledDuringStop() throws Exception {
        AtomicBoolean enabled = new AtomicBoolean(true);
        when(configuration.findById("service-management.enabled"))
                .thenAnswer(invocation -> Optional.of(flag(enabled.get())));
        ServerResponseDto server = prepareBulk("stopAll");
        when(ssh.execute(server, "/opt/scripts/stopAll.sh")).thenAnswer(invocation -> {
            enabled.set(false);
            return "stopped";
        });

        assertEquals(DISABLED, management.restartAllServices(1));
        verify(ssh).execute(server, "/opt/scripts/stopAll.sh");
        verifyNoMoreInteractions(ssh);
    }

    @Test
    void streamingRestartRechecksSettingBeforeStartPhase() throws Exception {
        AtomicBoolean enabled = new AtomicBoolean(true);
        when(configuration.findById("service-management.enabled"))
                .thenAnswer(invocation -> Optional.of(flag(enabled.get())));
        ServerResponseDto server = prepareBulk("stopAll");
        doAnswer(invocation -> { enabled.set(false); return null; })
                .when(ssh).stream(eq(server), eq("/opt/scripts/stopAll.sh"), any(), any());
        List<String> output = new ArrayList<>();

        management.streamAllServices(1, "restart", output::add, new AtomicBoolean());

        assertEquals(List.of(DISABLED), output);
        verify(ssh).stream(eq(server), eq("/opt/scripts/stopAll.sh"), any(), any());
        verifyNoMoreInteractions(ssh);
    }

    private String invoke(Action action) throws Exception {
        return switch (action) {
            case START -> management.startService(1, 7);
            case STOP -> management.stopService(1, 7);
            case START_ALL -> management.startAllServices(1);
            case STOP_ALL -> management.stopAllServices(1);
            case RESTART_ALL -> management.restartAllServices(1);
            case STREAM_START, STREAM_STOP, STREAM_RESTART -> {
                List<String> output = new ArrayList<>();
                management.streamAllServices(1, action.name().substring(7).toLowerCase(),
                        output::add, new AtomicBoolean());
                yield String.join("\n", output);
            }
        };
    }

    private ServerResponseDto prepareBulk(String scriptName) throws Exception {
        ServerResponseDto server = new ServerResponseDto(1, "web-01", "10.0.0.1", "Linux", "ONLINE",
                null, null, null, null, null, "test", "test");
        when(servers.findServerById(1)).thenReturn(Optional.of(server));
        when(paths.findByPathName("SCRIPTS_HOME")).thenReturn(Optional.of(new PathResponseDto(
                2, "SCRIPTS_HOME", "/opt/scripts", null, null, null, null, "test", "test")));
        when(scripts.findScriptByScriptName(scriptName)).thenReturn(Optional.of(new ScriptResponseDto(
                3, scriptName, "SH", null, null, null, "test", "test")));
        when(extensions.toEnum("SH")).thenReturn(ScriptExtension.SH);
        return server;
    }

    private ApplicationConfiguration flag(boolean enabled) {
        ApplicationConfiguration setting = new ApplicationConfiguration();
        setting.setKey("service-management.enabled");
        setting.setValue(Boolean.toString(enabled));
        return setting;
    }
}
