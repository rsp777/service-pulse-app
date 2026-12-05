package com.pawar.todo.amt.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded ICMP probes. Infrastructure failures never become confirmed outages. */
@Component
public class HostPingService {
    public enum Result { ONLINE, OFFLINE, INCONCLUSIVE }
    record Command(List<String> arguments, Map<String, String> environment) {}
    record Execution(int exitCode, String output, boolean timedOut) {}
    @FunctionalInterface interface Runner {
        Execution run(Command command, long deadlineMillis) throws IOException, InterruptedException;
    }

    // Fixed script; inventory values are environment data, never PowerShell source.
    private static final String WINDOWS_SCRIPT = """
            try {
                $probe = New-Object System.Net.NetworkInformation.Ping
                try {
                    $reply = $probe.Send($env:PULSE_PING_TARGET, [int]$env:PULSE_PING_TIMEOUT)
                    [Console]::Write([int]$reply.Status)
                } finally { $probe.Dispose() }
                exit 0
            } catch { exit 2 }
            """;
    private final Runner runner;
    private final String platform;
    private final int attempts;
    private final int timeoutMillis;

    @Autowired
    public HostPingService(@Value("${host-monitor.ping-attempts:2}") int attempts,
            @Value("${host-monitor.ping-timeout-millis:1000}") int timeoutMillis) {
        this(System.getProperty("os.name"), attempts, timeoutMillis, HostPingService::execute);
    }

    HostPingService(String platform, int attempts, int timeoutMillis, Runner runner) {
        if (attempts < 1 || attempts > 5 || timeoutMillis < 100 || timeoutMillis > 10000)
            throw new IllegalArgumentException("Ping attempts must be 1..5 and timeout must be 100..10000 ms");
        this.platform = platform.toLowerCase(Locale.ROOT);
        this.attempts = attempts;
        this.timeoutMillis = timeoutMillis;
        this.runner = runner;
    }

    public Result probe(String ipAddress, String hostname) {
        String target = ipAddress == null || ipAddress.isBlank() ? hostname : ipAddress;
        if (!validTarget(target)) return Result.INCONCLUSIVE;
        if (!platform.contains("windows") && !platform.contains("linux")) return Result.INCONCLUSIVE;
        boolean uncertain = false;
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                Command command = command(target);
                Execution execution = runner.run(command, ((timeoutMillis + 999) / 1000) * 1000L + 2000);
                Result result = classify(execution);
                if (result == Result.ONLINE) return result;
                uncertain |= result == Result.INCONCLUSIVE;
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return Result.INCONCLUSIVE;
            } catch (IOException | SecurityException exception) {
                return Result.INCONCLUSIVE;
            }
        }
        return uncertain ? Result.INCONCLUSIVE : Result.OFFLINE;
    }

    private static boolean validTarget(String target) {
        if (target == null || target.length() > 253 || target.isBlank()) return false;
        // Host labels, IPv4 or an IPv6 literal; no options, whitespace, shell syntax or zone arguments.
        if (target.contains(":")) return target.matches("[0-9a-fA-F:.]+") && target.contains("::")
                || target.matches("(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}");
        return target.matches("(?i)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*\\.?");
    }

    private Command command(String target) {
        if (platform.contains("windows")) {
            String encoded = Base64.getEncoder().encodeToString(WINDOWS_SCRIPT.getBytes(StandardCharsets.UTF_16LE));
            return new Command(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded),
                    Map.of("PULSE_PING_TARGET", target, "PULSE_PING_TIMEOUT", Integer.toString(timeoutMillis)));
        }
        String seconds = Integer.toString((timeoutMillis + 999) / 1000);
        return new Command(List.of("ping", "-n", "-c", "1", "-W", seconds, "-w", seconds, target), Map.of("LC_ALL", "C"));
    }

    private Result classify(Execution execution) {
        if (execution.timedOut()) return Result.INCONCLUSIVE; // Includes stuck DNS/process infrastructure.
        if (platform.contains("windows")) {
            if (execution.exitCode() != 0) return Result.INCONCLUSIVE;
            return switch (execution.output().trim()) {
                case "0" -> Result.ONLINE;
                case "11002", "11003", "11004", "11005", "11010", "11012", "11013", "11014", "11040", "11041" -> Result.OFFLINE;
                default -> Result.INCONCLUSIVE;
            };
        }
        return switch (execution.exitCode()) {
            case 0 -> Result.ONLINE;
            case 1 -> Result.OFFLINE;
            default -> execution.output().contains("Network is unreachable")
                    || execution.output().contains("No route to host") ? Result.OFFLINE : Result.INCONCLUSIVE;
        };
    }

    static Execution execute(Command command, long deadlineMillis) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command.arguments()).redirectErrorStream(true);
        builder.environment().putAll(command.environment());
        return await(builder.start(), deadlineMillis);
    }

    static Execution await(Process process, long deadlineMillis) throws IOException, InterruptedException {
        // Drain concurrently to keep output from blocking completion; retain at most 4 KiB.
        var output = new java.io.ByteArrayOutputStream();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (var input = process.getInputStream()) {
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) >= 0) {
                    int remaining = 4096 - output.size();
                    if (remaining > 0) output.write(buffer, 0, Math.min(remaining, count));
                }
            } catch (IOException ignored) { /* A terminated probe closes its stream. */ }
        });
        try {
            if (!process.waitFor(deadlineMillis, TimeUnit.MILLISECONDS)) return new Execution(-1, "", true);
            reader.join(500);
            if (reader.isAlive()) return new Execution(-1, "", true);
            return new Execution(process.exitValue(), output.toString(StandardCharsets.UTF_8), false);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            process.getInputStream().close();
            process.getOutputStream().close();
            process.getErrorStream().close();
        }
    }
}
