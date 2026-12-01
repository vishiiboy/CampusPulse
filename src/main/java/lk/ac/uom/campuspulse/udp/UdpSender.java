
package lk.ac.uom.campuspulse.udp;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class UdpSender {

    private static final String DEFAULT_SERVER_HOST = "localhost";
    private static final int DEFAULT_SERVER_PORT = 6001;
    private static final long DEFAULT_INTERVAL_MS = 1000;

    private static final SensorReading[] DEMO_READINGS = {
            new SensorReading("B201", 36.8),
            new SensorReading("A102", 29.5),
            new SensorReading("C305", 32.1),
            new SensorReading("B201", 34.6),
            new SensorReading("A102", 35.2)
    };

    public static void main(String[] args) {
        String serverHost;
        int serverPort;
        long intervalMs;

        try {
            serverHost = args.length > 0 ? args[0] : DEFAULT_SERVER_HOST;
            serverPort = args.length > 1
                    ? Integer.parseInt(args[1])
                    : DEFAULT_SERVER_PORT;
            intervalMs = args.length > 2
                    ? Long.parseLong(args[2])
                    : DEFAULT_INTERVAL_MS;

            if (serverPort < 1 || serverPort > 65535) {
                throw new IllegalArgumentException("Port must be between 1 and 65535");
            }

            if (intervalMs < 1) {
                throw new IllegalArgumentException("Interval must be greater than 0 milliseconds");
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Sender error: " + e.getMessage());
            System.err.println("Usage: UdpSender [host] [port] [intervalMs]");
            return;
        }

        try (DatagramSocket socket = new DatagramSocket()) {
            InetAddress serverAddress = InetAddress.getByName(serverHost);

            System.out.println("CampusPulse UDP Sensor Sender Started");
            System.out.println("Sending to " + serverAddress.getHostAddress() + ":" + serverPort);
            System.out.println("Sending one reading every " + intervalMs + " ms");
            System.out.println("Press Ctrl+C to stop.\n");

            long sequence = 1;
            int readingIndex = 0;

            while (!Thread.currentThread().isInterrupted()) {
                SensorReading reading = DEMO_READINGS[readingIndex];
                String message = String.format(
                        Locale.ROOT,
                        "SENSOR|%s|TEMP|%.1f|%d",
                        reading.roomId(),
                        reading.temperature(),
                        sequence
                );

                sendMessage(socket, serverAddress, serverPort, message);

                sequence++;
                readingIndex = (readingIndex + 1) % DEMO_READINGS.length;
                Thread.sleep(intervalMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.out.println("UDP sender stopped.");
        } catch (SocketException e) {
            System.err.println("Sender could not open UDP socket: " + e.getMessage());
        } catch (Exception e) {
            System.err.println("Sender error: " + e.getMessage());
        }
    }

    private static void sendMessage(
            DatagramSocket socket,
            InetAddress serverAddress,
            int serverPort,
            String message) throws java.io.IOException {

        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        DatagramPacket packet = new DatagramPacket(
                data,
                data.length,
                serverAddress,
                serverPort
        );

        socket.send(packet);
        System.out.println("Sensor message sent: " + message);
    }

    private record SensorReading(String roomId, double temperature) {
    }
}
