package lk.ac.uom.campuspulse.multicast;

import java.io.IOException;
import java.net.SocketException;
import java.util.List;

/**
 * One subscribed alert console. Start at least two of these, then run
 * {@link PublisherMain}.
 *
 * <pre>
 * mvn -q compile
 * java -cp target/classes lk.ac.uom.campuspulse.multicast.ReceiverMain A
 * </pre>
 */
public final class ReceiverMain {

    private ReceiverMain() {
    }

    public static void main(String[] args) {
        CommandLine commandLine = parseArguments(args);
        if (commandLine.help()) {
            usage();
            return;
        }
        String name;
        try {
            name = receiverName(commandLine.positionals());
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            usage();
            System.exit(2);
            return;
        }
        MulticastSettings settings = loadSettings(commandLine);

        try (MulticastAlertReceiver receiver = new MulticastAlertReceiver(name, settings)) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> closeQuietly(receiver), "multicast-receiver-shutdown"));
            receiver.join();
            System.out.printf("[multicast] receiver %s waiting for alerts. Ctrl+C leaves the group.%n", name);
            listen(receiver);
        } catch (IOException ex) {
            System.err.println("[multicast] receiver failed: " + ex.getMessage());
            System.exit(1);
        }
    }

    private static void listen(MulticastAlertReceiver receiver) throws IOException {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                receiver.receive();
            } catch (MalformedAlertException ignored) {
                // The receiver already logged the bad packet and stayed joined.
            } catch (SocketException ex) {
                return;
            }
        }
    }

    private static String receiverName(List<String> positionals) {
        if (positionals.isEmpty()) {
            return "receiver";
        }
        if (positionals.size() > 1) {
            throw new IllegalArgumentException("pass a single receiver name");
        }
        return positionals.get(0);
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

    private static void closeQuietly(MulticastAlertReceiver receiver) {
        try {
            receiver.close();
        } catch (IOException ex) {
            System.err.println("[multicast] receiver shutdown failed: " + ex.getMessage());
        }
    }

    private static void usage() {
        System.err.println("""
                Usage: ReceiverMain [name] [--group 230.0.0.1] [--port 4446] [--iface name]
                Example: ReceiverMain A
                         ReceiverMain B --iface wlo1""");
    }
}
