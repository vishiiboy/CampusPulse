
package lk.ac.uom.campuspulse.udp;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

public class UdpReceiver {

    private static final int DEFAULT_PORT = 6001;
    private static final int BUFFER_SIZE = 1024;
    private static final int RECEIVE_TIMEOUT_MS = 5000;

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
        try (DatagramSocket socket = new DatagramSocket(port)) {
            socket.setSoTimeout(receiveTimeoutMs);

            System.out.println("CampusPulse UDP Receiver Started");
            System.out.println("Listening on port " + port);
            System.out.println("Receive timeout: " + receiveTimeoutMs + " ms");
            System.out.println("Waiting for sensor messages...\n");

            byte[] buffer = new byte[BUFFER_SIZE];

            while (!Thread.currentThread().isInterrupted()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    System.out.println("No sensor message received in the last "
                            + receiveTimeoutMs + " ms; still listening...");
                    continue;
                }

                String message = new String(
                        packet.getData(),
                        packet.getOffset(),
                        packet.getLength(),
                        StandardCharsets.UTF_8
                );

                String sender = packet.getAddress().getHostAddress()
                        + ":" + packet.getPort();

                System.out.println("\nReceived from " + sender + ": " + message);

                if (SensorMessageValidator.isValid(message)) {
                    processValidMessage(message, sender);
                    if (validMessageHandler != null) {
                        validMessageHandler.accept(message);
                    }
                } else {
                    System.out.println("Status: INVALID");
                    System.out.println("Sensor message rejected; receiver remains active.");
                }
            }

            System.out.println("UDP receiver stopped.");
        } catch (SocketException e) {
            System.err.println("Receiver could not open UDP port " + port + ": " + e.getMessage());
        } catch (Exception e) {
            System.err.println("Receiver error: " + e.getMessage());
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
