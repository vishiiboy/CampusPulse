package lk.ac.uom.campuspulse.multicast;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import lk.ac.uom.campuspulse.core.Alert;
import lk.ac.uom.campuspulse.core.AlertSeverity;

/**
 * Sends one sample alert to the multicast group. With no arguments this is
 * the proposal's room B201 heat warning, so the demo runs before UDP exists.
 *
 * <pre>
 * mvn -q compile
 * java -cp target/classes lk.ac.uom.campuspulse.multicast.PublisherMain
 * </pre>
 */
public final class PublisherMain {

    static final Alert ROOM_B201_HEAT = new Alert(
            "ALT-1001",
            AlertSeverity.CRITICAL,
            "B201",
            "UDP Sensor Rule",
            "High temperature detected: 36.8C exceeds 35.0C",
            Instant.EPOCH
    );

    private PublisherMain() {
    }

    public static void main(String[] args) {
        CommandLine commandLine = parseArguments(args);
        if (commandLine.help()) {
            usage();
            return;
        }
        MulticastSettings settings = loadSettings(commandLine);
        try (MulticastAlertPublisher publisher = new MulticastAlertPublisher(settings)) {
            publisher.publish(alertFrom(commandLine.positionals()));
        } catch (IllegalArgumentException | IOException ex) {
            System.err.println("[multicast] publisher failed: " + ex.getMessage());
            System.exit(1);
        }
    }

    static Alert alertFrom(List<String> positionals) {
        if (positionals.isEmpty()) {
            return new Alert(
                    ROOM_B201_HEAT.id(),
                    ROOM_B201_HEAT.severity(),
                    ROOM_B201_HEAT.room(),
                    ROOM_B201_HEAT.source(),
                    ROOM_B201_HEAT.message(),
                    Instant.now()
            );
        }
        if (positionals.size() < 5) {
            throw new IllegalArgumentException(
                    "expected alertId severity room source message, or no arguments for the B201 sample");
        }
        AlertSeverity severity;
        try {
            severity = AlertSeverity.valueOf(positionals.get(1).trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("severity must be CRITICAL, WARNING, or INFO");
        }
        String message = String.join(" ", positionals.subList(4, positionals.size()));
        return new Alert(positionals.get(0), severity, positionals.get(2), positionals.get(3), message, Instant.now());
    }

    private static CommandLine parseArguments(String[] args) {
        try {
            return CommandLine.parse(args);
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            usage();
            System.exit(2);
            return CommandLine.parse(new String[0]);
        }
    }

    private static MulticastSettings loadSettings(CommandLine commandLine) {
        try {
            return MulticastSettings.from(commandLine);
        } catch (IllegalArgumentException | java.net.SocketException ex) {
            System.err.println(ex.getMessage());
            usage();
            System.exit(2);
            throw new IllegalStateException(ex);
        }
    }

    private static void usage() {
        System.err.println("""
                Usage: PublisherMain [--group 230.0.0.1] [--port 4446] [--ttl 1] [--iface name] [alertId severity room source message...]
                Example: PublisherMain
                         PublisherMain ALT-1002 WARNING C305 "UDP Sensor Rule" Datacenter temperature is elevated""");
    }
}
