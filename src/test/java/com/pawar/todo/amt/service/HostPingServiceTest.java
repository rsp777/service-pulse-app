package com.pawar.todo.amt.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.pawar.todo.amt.service.HostPingService.Result.*;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostPingServiceTest {
    final HostPingService.Runner runner = mock(HostPingService.Runner.class);
    final HostPingService linux = new HostPingService("Linux", 2, 1200, runner);
    HostPingService.Execution execution(int exit, String output) { return new HostPingService.Execution(exit, output, false); }
    @AfterEach void clearInterrupt() { Thread.interrupted(); }

    @Test void linuxSuccessUsesIpSafelyWithRoundedTimeoutAndStopsEarly() throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(0, "reply"));
        assertEquals(ONLINE, linux.probe("192.0.2.7", "ignored"));
        verify(runner).run(argThat(command -> command.arguments().equals(java.util.List.of(
                "ping", "-n", "-c", "1", "-W", "2", "-w", "2", "192.0.2.7"))
                && command.environment().get("LC_ALL").equals("C")), eq(4000L));
    }

    @Test void retriesUnansweredEchoAndUsesHostnameWhenNoIpExists() throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(1, "100% packet loss"));
        assertEquals(OFFLINE, linux.probe(" ", "node.example"));
        verify(runner, times(2)).run(argThat(c -> c.arguments().getLast().equals("node.example")), anyLong());
    }

    @Test void aLaterReplyMeansOnline() throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(1, ""), execution(0, "reply"));
        assertEquals(ONLINE, linux.probe("192.0.2.7", null));
    }

    @ParameterizedTest @ValueSource(strings = {"Operation not permitted", "Permission denied", "invalid option", "Name or service not known"})
    void infrastructureErrorsRemainInconclusive(String output) throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(2, output));
        assertEquals(INCONCLUSIVE, linux.probe("192.0.2.7", null));
    }

    @Test void confirmedMissingRouteIsOffline() throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(2, "ping: connect: Network is unreachable"));
        assertEquals(OFFLINE, linux.probe("192.0.2.7", null));
    }

    @Test void missingUtilityDoesNotReportOutage() throws Exception {
        when(runner.run(any(), anyLong())).thenThrow(new IOException("utility missing"));
        assertEquals(INCONCLUSIVE, linux.probe("192.0.2.7", null));
        verify(runner).run(any(), anyLong());
    }

    @Test void stuckProcessOrDnsAndMixedUncertaintyDoNotReportOutage() throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(new HostPingService.Execution(-1, "", true), execution(1, ""));
        assertEquals(INCONCLUSIVE, linux.probe("192.0.2.7", null));
    }

    @Test void interruptionIsPreservedAndStopsRetries() throws Exception {
        when(runner.run(any(), anyLong())).thenThrow(new InterruptedException());
        assertEquals(INCONCLUSIVE, linux.probe("192.0.2.7", null));
        assertTrue(Thread.currentThread().isInterrupted());
        verify(runner).run(any(), anyLong());
    }

    @ParameterizedTest @ValueSource(strings = {"", "-t", "/?", "host;echo bad", "host bad", "$(whoami)", "host\nother", "../ping"})
    void rejectsClientOptionsOrShellInputBeforeStartingProcess(String target) {
        assertEquals(INCONCLUSIVE, linux.probe(target, null));
        verifyNoInteractions(runner);
    }

    @Test void windowsUsesInvariantStatusAndPassesHostOnlyAsEnvironmentData() throws Exception {
        var windows = new HostPingService("Windows 11", 1, 500, runner);
        when(runner.run(any(), anyLong())).thenReturn(execution(0, "0"));
        assertEquals(ONLINE, windows.probe(null, "node.example"));
        verify(runner).run(argThat(c -> c.arguments().getFirst().equals("powershell.exe")
                && !c.arguments().contains("node.example") && c.environment().get("PULSE_PING_TARGET").equals("node.example")
                && c.environment().get("PULSE_PING_TIMEOUT").equals("500")), eq(3000L));
    }

    @ParameterizedTest @ValueSource(strings = {"11002", "11003", "11010"})
    void windowsTimeoutAndUnreachableAreOffline(String status) throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(0, status));
        assertEquals(OFFLINE, new HostPingService("Windows 11", 1, 500, runner).probe("::1", null));
    }

    @Test void windowsGeneralFailureOrUnknownOutputIsInconclusive() throws Exception {
        when(runner.run(any(), anyLong())).thenReturn(execution(0, "11050"), execution(2, ""));
        assertEquals(INCONCLUSIVE, new HostPingService("Windows 11", 2, 500, runner).probe("::1", null));
    }

    @Test void processDeadlineTerminatesProbeAndReturnsInconclusiveExecution() throws Exception {
        var process = mock(Process.class);
        when(process.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        when(process.getErrorStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        when(process.getOutputStream()).thenReturn(new java.io.ByteArrayOutputStream());
        when(process.isAlive()).thenReturn(true);
        var result = HostPingService.await(process, 1234);
        assertTrue(result.timedOut());
        verify(process).waitFor(1234, java.util.concurrent.TimeUnit.MILLISECONDS);
        verify(process).destroyForcibly();
    }

    @Test void drainsLargeOutputButRetainsOnlyFourKiB() throws Exception {
        var process = mock(Process.class);
        when(process.getInputStream()).thenReturn(new java.io.ByteArrayInputStream("x".repeat(20000).getBytes()));
        when(process.getErrorStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        when(process.getOutputStream()).thenReturn(new java.io.ByteArrayOutputStream());
        when(process.waitFor(anyLong(), any())).thenReturn(true);
        when(process.exitValue()).thenReturn(1);
        var result = HostPingService.await(process, 1000);
        assertFalse(result.timedOut());
        assertEquals(4096, result.output().length());
        assertEquals(1, result.exitCode());
    }

    @Test void rejectsUnboundedSettingsAndUnsupportedOperatingSystem() {
        assertThrows(IllegalArgumentException.class, () -> new HostPingService("Linux", 0, 500, runner));
        assertThrows(IllegalArgumentException.class, () -> new HostPingService("Linux", 6, 500, runner));
        assertThrows(IllegalArgumentException.class, () -> new HostPingService("Linux", 1, 99, runner));
        assertThrows(IllegalArgumentException.class, () -> new HostPingService("Linux", 1, 10001, runner));
        assertEquals(INCONCLUSIVE, new HostPingService("Other", 1, 500, runner).probe("node", null));
        verifyNoInteractions(runner);
    }
}
