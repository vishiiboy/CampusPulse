package lk.ac.uom.campuspulse.multicast;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.StandardSocketOptions;

import lk.ac.uom.campuspulse.core.Alert;
import lk.ac.uom.campuspulse.core.AlertPublisher;

/**
 * Sends one alert datagram to the CampusPulse multicast group.
 * <p>
 * Sending does not join the group. Hop limit defaults to 1 so the
 * announcement stays on the local link. A lost datagram is not retried:
 * multicast delivery is best-effort, and the dashboard still has the stored
 * alert.
 */
public final class MulticastAlertPublisher implements AlertPublisher {

    private final MulticastSettings settings;
    private final MulticastSocket socket;
    private boolean closed;

    public MulticastAlertPublisher(MulticastSettings settings) throws IOException {
        if (settings == null) {
            throw new IllegalArgumentException("settings are required");
        }
        this.settings = settings;
        this.socket = new MulticastSocket();
        socket.setOption(StandardSocketOptions.IP_MULTICAST_TTL, settings.ttl());
        socket.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
        try {
            socket.setNetworkInterface(settings.networkInterface());
        } catch (java.net.SocketException | UnsupportedOperationException ex) {
            String message = ex.getMessage();
            if (message == null
                    || (!message.contains("Invalid argument") && !message.contains("not supported"))) {
                socket.close();
                throw ex;
            }
            System.out.println("[multicast] OS rejected explicit publisher interface binding; "
                    + "using the default multicast interface");
        }
        System.out.printf("[multicast] publisher ready group=%s ttl=%d interface=%s%n",
                settings.endpoint(), settings.ttl(), settings.interfaceName());
    }

    @Override
    public void publish(Alert alert) throws IOException {
        if (alert == null) {
            throw new IllegalArgumentException("alert is required");
        }
        publish(AlertDatagram.from(alert));
    }

    public void publish(AlertDatagram datagram) throws IOException {
        if (datagram == null) {
            throw new IllegalArgumentException("datagram is required");
        }
        byte[] payload = datagram.toBytes();
        DatagramPacket packet = new DatagramPacket(
                payload,
                payload.length,
                new InetSocketAddress(settings.groupAddress(), settings.port())
        );
        synchronized (this) {
            ensureOpen();
            socket.send(packet);
        }
        System.out.printf("[multicast] sent id=%s severity=%s room=%s bytes=%d%n",
                datagram.alertId(), datagram.severity(), datagram.room(), payload.length);
    }

    void sendRaw(byte[] payload) throws IOException {
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException("payload is required");
        }
        DatagramPacket packet = new DatagramPacket(
                payload,
                payload.length,
                new InetSocketAddress(settings.groupAddress(), settings.port())
        );
        synchronized (this) {
            ensureOpen();
            socket.send(packet);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            socket.close();
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("multicast publisher is closed");
        }
    }
}
