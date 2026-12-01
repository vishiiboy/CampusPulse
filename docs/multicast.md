# CampusPulse Multicast Alerts

**Network Programming – Assignment 02 | Member 3: IP Multicasting**
**Package:** `lk.ac.uom.campuspulse.multicast`
**Branch:** `feature/multicast`

## What this module does

One stored alert becomes one UDP datagram sent to the group `230.0.0.1:4446`. Every Java program that has joined that group receives the same datagram. A program that leaves the group does not receive the next one.

The publisher does not join the group. Hop limit (TTL) is 1, so the announcement stays on the local link. A lost datagram is not retried. The dashboard still shows the alert because HTTP reads the stored copy, not the multicast packet.

This module does not parse sensor packets, accept staff commands, or serve HTTP. Those call `AlertPublisher.publish` after they have stored the alert.

## Wire format

```text
ALERT|ALT-1001|CRITICAL|B201|UDP Sensor Rule|High temperature detected: 36.8C exceeds 35.0C
```

| Field | Rules |
|---|---|
| type | `ALERT` |
| alert id | one line, no `\|` |
| severity | `CRITICAL`, `WARNING`, or `INFO` |
| room | one line, no `\|` |
| source | one line, no `\|` |
| message | remainder of the line, so it may contain `\|` |

UTF-8, one alert per datagram, 512 bytes maximum. A receiver logs a malformed packet and keeps listening.

## Shared contract

`lk.ac.uom.campuspulse.core.Alert` is the object the other modules create. `AlertPublisher` is the interface this module implements. Publish once per new alert id, after the alert is in shared state.

`publish` is a short send. It may run on `ConcurrencyManager`. A receiver's `receive()` blocks until a packet arrives, so that loop stays on its own thread and is not submitted to the pool.

```java
Alert alert = new Alert(
        "ALT-1001",
        AlertSeverity.CRITICAL,
        "B201",
        "UDP Sensor Rule",
        "High temperature detected: 36.8C exceeds 35.0C",
        Instant.now());

// Store the alert first. Then:
concurrencyManager.submitTask(() -> {
    try {
        alertPublisher.publish(alert);
    } catch (IOException ex) {
        System.err.println("[multicast] publish failed: " + ex.getMessage());
    }
});
```

The temperature rule (35°C) and the occupancy rule (90%) belong to the shared hub. Until that hub exists, `PublisherMain` sends the B201 sample itself.

## Run the two-console demo

From the repository root, compile once:

```bash
mvn -q compile
```

Then use three terminals. The project `pom.xml` keeps Member 4's concurrency demo as the default `mvn exec:java` program, so start these classes with `java -cp`.

```bash
java -cp target/classes lk.ac.uom.campuspulse.multicast.ReceiverMain A
```

```bash
java -cp target/classes lk.ac.uom.campuspulse.multicast.ReceiverMain B
```

```bash
java -cp target/classes lk.ac.uom.campuspulse.multicast.PublisherMain
```

Both receivers print `id=ALT-1001` for room B201. Stop receiver B with Ctrl+C (it leaves the group), then send a second alert:

```bash
java -cp target/classes lk.ac.uom.campuspulse.multicast.PublisherMain ALT-1002 CRITICAL B201 Rule Second warning after B left
```

Only receiver A prints `ALT-1002`.

If the machine has more than one multicast interface, pass the same `--iface` name to every process, for example `--iface wlo1`. On this machine the chosen interface is `wlo1`.

## Tests

```bash
mvn test
```

`AlertDatagramTest` checks the wire format. `MulticastDeliveryTest` joins two sockets, checks that both receive one alert, checks that leave stops the second socket, and checks that a bad datagram does not end the receive loop.

## Presentation (about two minutes)

1. Show both receivers already joined to `230.0.0.1:4446`.
2. Send one alert. Point at the same id, room, and message on both consoles.
3. Leave the second receiver and send again. Only the joined console prints it.
4. Close with one sentence: in the full server this send runs after the 35°C rule stores the alert, and the dashboard reads that stored alert over HTTP.
