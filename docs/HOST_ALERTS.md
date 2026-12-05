# Host alerts and notification refresh

Host checks run 15 seconds after startup and then every 60 seconds after the
previous scan finishes. Configure HOST_MONITOR_INITIAL_DELAY_MILLIS and
HOST_MONITOR_INTERVAL_MILLIS to change these intervals.

Checks use ICMP independently of SSH authentication. ONLINE means the host replied
to ping from the application machine. OFFLINE means all configured attempts timed
out or confirmed unreachability. ICMP blocked by a firewall also appears OFFLINE;
this describes network reachability, not proof that the server is powered off.
Missing ping infrastructure, permission failures, DNS/configuration errors, and
an unresponsive probe process are inconclusive: preserve the previous status and
last-check timestamp and skip alert evaluation for that sample. A warning with the
server ID identifies inconclusive probes. Host updates change scalar health fields
and evict the cached DTO without rewriting inventory associations.

HOST_PING_ATTEMPTS defaults to 2 (allowed 1..5). HOST_PING_TIMEOUT_MILLIS defaults
to 1000 (allowed 100..10000). Linux uses iputils ping with numeric output, one
packet per attempt, and a deadline rounded up to whole seconds. The application
account needs ping installed and ICMP socket permission (for example the standard
iputils package/capability). The Dockerfile supplies iputils ping and its runtime
libraries in the existing distroless/nonroot image. Rebuild that image for this fix.
The container's ping group range must allow its nonroot group to use ICMP datagram
sockets; restricted hosts may need an operator-managed permission configuration.
No extra Linux capabilities or privileged mode are enabled by this change.
Windows uses a fixed PowerShell/.NET Ping probe and
numeric IPStatus results, avoiding localized console parsing; PowerShell and .NET
ICMP permission must be available to the application account. Other platforms are
inconclusive. DNS/process startup gets a bounded two-second allowance per attempt;
a process exceeding its deadline is terminated and treated as inconclusive. Worst
case per-host probe time is attempts times (rounded timeout + 2000 ms), plus a bounded
500 ms output-drain grace per attempt. Scans run sequentially, so large inventories
need an appropriate interval. The configured IP is preferred; hostname is used
only when IP is absent. Inventory values cannot supply options or shell code.

The Dashboard and Server Inventory poll persisted health fields every 10 seconds
with an eight-second HTTP deadline. Polls retain the selected host, services, and
open form contents; outdated inventory responses and responses after page exit
are discarded. A full scan interval plus probe duration and browser refresh can
elapse before a status change is visible.

SSH commands, trust verification and metrics remain separate. An unavailable
Vault/certificate, SSH port or authentication does not turn a ping-reachable host
OFFLINE. Metrics continue to display their own unavailable state. SSH verification
has not been relaxed. Local property overrides mirror the environment variables
above without embedding credentials or host-specific destinations.

Server rules use SERVER_STATUS with ONLINE, OFFLINE or UNKNOWN (UP/DOWN aliases
are supported), or RESOURCE_USAGE with CPU:80, MEMORY:85 or DISK:90 thresholds.
Numeric comparisons support GREATER_THAN, LESS_THAN, EQUALS and NOT_EQUALS.
CPU uses a one-second sample; disk describes the root filesystem. Resource
samples are collected only for reachable hosts with enabled resource rules.
Missing telemetry leaves an existing resource alert open rather than claiming
recovery. Repeated matching samples reuse the active event; recovery resolves
it and creates an unread resolution notification.

Service samples evaluate only service rules. Legacy STATUS and RESPONSE_TIME
service rules remain supported. Server events have no service ID.

The persisted healthcheck.enabled flag disables host probes. The persisted
alert-management.enabled flag disables alert evaluation and resource collection,
while host reachability still updates. Environment/property defaults apply
when the corresponding persisted flag is absent.

The notification badge and dropdown refresh every 10 seconds on every page.
Periodic polls do not overlap, failed polls retain the last unread state, and
outdated responses cannot undo a newer read acknowledgment.

No schema migration is required. Issues 33 and 34 supply metrics and host alerts. Unit/MockMvc and deterministic Chromium tests cover
host isolation, recovery, thresholds, flags and browser polling. Live MySQL,
SSH, distributed concurrent evaluation and deployment require environment
validation; this change does not add a distributed scheduler lock.

Probe platform references: [Microsoft Ping API](https://learn.microsoft.com/en-us/dotnet/api/system.net.networkinformation.ping.send)
and [IPStatus](https://learn.microsoft.com/en-us/dotnet/api/system.net.networkinformation.ipstatus),
[Linux iputils ping](https://manpages.ubuntu.com/manpages/noble/en/man8/ping.8.html).
