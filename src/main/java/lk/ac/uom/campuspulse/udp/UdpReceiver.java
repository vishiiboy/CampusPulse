
package lk.ac.uom.campuspulse.udp;

import lk.ac.uom.campuspulse.concurrency.ConcurrencyManager;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public class UdpReceiver {

    private static final int DEFAULT_PORT = 6001;
    private static final int BUFFER_SIZE = 1024;
    private static final int RECEIVE_TIMEOUT_MS = 5000;

    /** Default worker pool size when UdpReceiver manages its own UDP concurrency pool. */
    public static final int DEFAULT_UDP_POOL_SIZE = 4;

    /** Default bounded backlog queue capacity for incoming UDP packets. */
    public static final int DEFAULT_UDP_QUEUE_CAPACITY = 256;

    public static void main(String[] args) {
        int port;

        try {
            port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;

            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Port must be between 1 and 65535");
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Receiver error: " + e.getMessage());
            System.err.println("Usage: UdpReceiver [port]");
            return;
        }

        run(port, RECEIVE_TIMEOUT_MS, null);
    }

    static void run(int port, int receiveTimeoutMs, Consumer<String> validMessageHandler) {
        run(port, receiveTimeoutMs, validMessageHandler, null, null);
    }

    /**
     * Starts the UDP receiver using an optional externally managed {@link ConcurrencyManager}.
     * <p>
     * <b>Pool ownership:</b> If {@code concurrencyManager} is {@code null}, this method creates
     * a dedicated bounded UDP pool and shuts it down gracefully when the receiver exits.
     * If a non-null {@code concurrencyManager} is injected, the caller retains ownership and is
     * responsible for its shutdown.
     * <p>
     * <b>Concurrency &amp; ordering note:</b> {@code validMessageHandler} executes concurrently on
     * worker threads ({@code cp-worker-*}) and must be thread-safe. UDP does not guarantee
     * packet delivery or processing order across workers.
     *
     * @param port                UDP port to bind (0 allocates an ephemeral port)
     * @param receiveTimeoutMs    socket receive timeout in milliseconds
     * @param validMessageHandler optional thread-safe callback invoked for each valid sensor message
     * @param concurrencyManager  optional dedicated UDP pool; if null, an internal pool is created
     */
    public static void run(
            int port,
            int receiveTimeoutMs,
            Consumer<String> validMessageHandler,
            ConcurrencyManager concurrencyManager) {
        run(port, receiveTimeoutMs, validMessageHandler, concurrencyManager, null);
    }

    /**
     * Starts the UDP receiver with optional {@link ConcurrencyManager} injection and a
     * readiness callback receiving the actual bound UDP port.
     *
     * @param port                UDP port to bind (0 allocates an ephemeral port)
     * @param receiveTimeoutMs    socket receive timeout in milliseconds
     * @param validMessageHandler optional thread-safe callback invoked for each valid sensor message
     * @param concurrencyManager  optional dedicated UDP pool; if null, an internal pool is created
     * @param onBoundPort         optional callback invoked once the socket is bound and listening
     */
    public static void run(
            int port,
            int receiveTimeoutMs,
            Consumer<String> validMessageHandler,
            ConcurrencyManager concurrencyManager,
            IntConsumer onBoundPort) {

        runInternal(port, receiveTimeoutMs, validMessageHandler, null,
                concurrencyManager, onBoundPort);
    }

    /** Variant that also exposes the sender endpoint to an integration layer. */
    public static void run(
            int port,
            int receiveTimeoutMs,
            Consumer<String> validMessageHandler,
            BiConsumer<String, String> validMessageWithSenderHandler,
            ConcurrencyManager concurrencyManager,
            IntConsumer onBoundPort) {

        runInternal(port, receiveTimeoutMs, validMessageHandler,
                validMessageWithSenderHandler, concurrencyManager, onBoundPort);
    }

    private static void runInternal(
            int port,
            int receiveTimeoutMs,
            Consumer<String> validMessageHandler,
            BiConsumer<String, String> validMessageWithSenderHandler,
            ConcurrencyManager concurrencyManager,
            IntConsumer onBoundPort) {

        boolean ownsPool = (concurrencyManager == null);
        ConcurrencyManager pool = ownsPool
                ? new ConcurrencyManager(DEFAULT_UDP_POOL_SIZE, DEFAULT_UDP_QUEUE_CAPACITY)
                : concurrencyManager;

        try (DatagramSocket socket = new DatagramSocket(port)) {
            socket.setSoTimeout(receiveTimeoutMs);
            int boundPort = socket.getLocalPort();

            System.out.println("CampusPulse UDP Receiver Started");
            System.out.println("Listening on port " + boundPort);
            System.out.println("Receive timeout: " + receiveTimeoutMs + " ms");
            System.out.println("UDP worker pool size: " + pool.getPoolSize());
            System.out.println("Waiting for sensor messages...\n");

            if (onBoundPort != null) {
                onBoundPort.accept(boundPort);
            }

            byte[] buffer = new byte[BUFFER_SIZE];

            while (!Thread.currentThread().isInterrupted()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    if (Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    System.out.println("No sensor message received in the last "
                            + receiveTimeoutMs + " ms; still listening...");
                    continue;
                }

                // Capture an independent, immutable snapshot before buffer is reused by receive()
                byte[] payloadCopy = Arrays.copyOfRange(
                        packet.getData(),
                        packet.getOffset(),
                        packet.getOffset() + packet.getLength()
                );
                String sender = packet.getAddress().getHostAddress()
                        + ":" + packet.getPort();

                try {
                    pool.submitTask(() -> handlePacket(
                            payloadCopy, sender, validMessageHandler, validMessageWithSenderHandler));
                } catch (RejectedExecutionException rex) {
                    System.err.println("UDP packet rejected from " + sender
                            + " (worker pool busy or shutting down): " + rex.getMessage());
                }
            }

            System.out.println("UDP receiver stopped.");
        } catch (SocketException e) {
            System.err.println("Receiver could not open UDP port " + port + ": " + e.getMessage());
        } catch (Exception e) {
            System.err.println("Receiver error: " + e.getMessage());
        } finally {
            if (ownsPool) {
                // Temporarily clear interrupt status so graceful awaitTermination can drain queued packets,
                // then restore interruption status for the caller.
                boolean wasInterrupted = Thread.interrupted();
                try {
                    pool.shutdown(5, TimeUnit.SECONDS);
                    if (Thread.interrupted()) {
                        wasInterrupted = true;
                    }
                } finally {
                    if (wasInterrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
    }

    private static void handlePacket(
            byte[] payloadCopy,
            String sender,
            Consumer<String> validMessageHandler,
            BiConsumer<String, String> validMessageWithSenderHandler) {

        String message = new String(payloadCopy, StandardCharsets.UTF_8);
        System.out.println("\nReceived from " + sender + ": " + message);

        if (SensorMessageValidator.isValid(message)) {
            processValidMessage(message, sender);
            if (validMessageHandler != null) {
                try {
                    validMessageHandler.accept(message);
                } catch (RuntimeException callbackError) {
                    System.err.println("UDP message callback failed for " + sender
                            + ": " + callbackError.getMessage());
                    throw callbackError;
                }
            }
            if (validMessageWithSenderHandler != null) {
                try {
                    validMessageWithSenderHandler.accept(message, sender);
                } catch (RuntimeException callbackError) {
                    System.err.println("UDP metadata callback failed for " + sender
                            + ": " + callbackError.getMessage());
                    throw callbackError;
                }
            }
        } else {
            System.out.println("Status: INVALID");
            System.out.println("Sensor message rejected; receiver remains active.");
        }
    }

    private static void processValidMessage(String message, String sender) {
        String[] fields = message.split("\\|", -1);
        String roomId = fields[1];
        double temperature = Double.parseDouble(fields[3]);
        long timestampOrSequence = Long.parseLong(fields[4]);

        System.out.println("Status: VALID");
        System.out.println("Sensor message accepted from " + sender);
        System.out.println("Room: " + roomId
                + ", temperature: " + temperature + "°C"
                + ", timestamp/sequence: " + timestampOrSequence);

        if (TemperatureRule.isHighTemperature(temperature)) {
            System.out.println("ALERT: High temperature detected in room "
                    + roomId + " (" + temperature + "°C)");
        } else {
            System.out.println("Temperature is normal in room " + roomId);
        }
    }
}
