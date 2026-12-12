package lk.ac.uom.campuspulse.multicast;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.StandardSocketOptions;
import java.time.Duration;
import java.util.Optional;

/**
 * Joins the CampusPulse alert group, receives announcements, and leaves.
 * <p>
 * Two receivers bind the same port. {@code SO_REUSEADDR} and
 * {@code SO_REUSEPORT} are set before bind so a second subscriber can join
 * on Linux. {@link #receive()} blocks, so a receiver loop belongs on its own
 * thread and not on the shared {@code ConcurrencyManager} pool.
 */
public final class MulticastAlertReceiver implements AutoCloseable {

    private final String name;
    private final MulticastSettings settings;
    private final MulticastSocket socket;
    private final Object lifecycle = new Object();
    private volatile boolean joined;
    private volatile boolean closed;

    public MulticastAlertReceiver(String name, MulticastSettings settings) throws IOException {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("receiver name is required");
        }
        if (settings == null) {
            throw new IllegalArgumentException("settings are required");
        }
        this.name = name.trim();
        this.settings = settings;
        this.socket = openSharedSocket(settings);
    }

    /**
     * Joins the alert group on the configured interface. A second call after
     * {@link #leave()} joins again.
     */
    public void join() throws IOException {
        synchronized (lifecycle) {
            if (closed) {
                throw new IllegalStateException("receiver " + name + " is closed");
            }
            if (joined) {
                return;
            }
            socket.joinGroup(groupAddress(), settings.networkInterface());
            joined = true;
        }
        System.out.printf("[multicast] receiver %s joined %s interface=%s%n",
                name, settings.endpoint(), settings.interfaceName());
    }

    /**
     * Drops group membership. The socket stays open so a later {@link #join()}
     * can subscribe again. Group datagrams that arrive while left are not
     * delivered to this socket.
     */
    public void leave() throws IOException {
        synchronized (lifecycle) {
            if (!joined || socket.isClosed()) {
                return;
            }
            joined = false;
            socket.leaveGroup(groupAddress(), settings.networkInterface());
        }
        System.out.printf("[multicast] receiver %s left %s%n", name, settings.endpoint());
    }

    /**
     * Blocks until one valid alert arrives.
     *
     * @return the decoded alert
     * @throws MalformedAlertException if the packet is not a CampusPulse alert;
     *                                  the socket stays joined
     * @throws SocketException if the socket is closed while waiting
     */
    public AlertDatagram receive() throws IOException {
        AlertDatagram alert = read(0);
        if (alert == null) {
            throw new IllegalStateException("blocking receive returned no datagram");
        }
        logReceived(alert);
        return alert;
    }

    /**
     * Waits up to {@code timeout} for one valid alert.
     *
     * @return the alert, or empty when the wait expires
     * @throws MalformedAlertException if a packet arrives and is not a valid alert
     */
    public Optional<AlertDatagram> poll(Duration timeout) throws IOException {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        long millis = timeout.toMillis();
        if (millis < 1 || millis > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("timeout is out of range: " + timeout);
        }
        AlertDatagram alert = read((int) millis);
        if (alert != null) {
            logReceived(alert);
        }
        return Optional.ofNullable(alert);
    }

    public String name() {
        return name;
    }

    public boolean hasJoined() {
        return joined;
    }

    @Override
    public void close() throws IOException {
        synchronized (lifecycle) {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (joined && !socket.isClosed()) {
                    joined = false;
                    socket.leaveGroup(groupAddress(), settings.networkInterface());
                    System.out.printf("[multicast] receiver %s left %s%n", name, settings.endpoint());
                }
            } finally {
                socket.close();
            }
        }
    }

    private AlertDatagram read(int timeoutMillis) throws IOException {
        if (closed) {
            throw new SocketException("receiver " + name + " is closed");
        }
        int previousTimeout = socket.getSoTimeout();
        socket.setSoTimeout(timeoutMillis);
        byte[] buffer = new byte[2048];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
            socket.receive(packet);
        } catch (SocketTimeoutException timeout) {
            return null;
        } catch (SocketException ex) {
            if (closed) {
                throw new SocketException("receiver " + name + " is closed");
            }
            throw ex;
        } finally {
            restoreTimeout(previousTimeout);
        }
        try {
            return AlertDatagram.decode(packet.getData(), packet.getLength());
        } catch (MalformedAlertException ex) {
            System.err.printf("[multicast] receiver %s ignored malformed datagram: %s%n",
                    name, ex.getMessage());
            throw ex;
        }
    }

    private void restoreTimeout(int previousTimeout) {
        if (socket.isClosed()) {
            return;
        }
        try {
            socket.setSoTimeout(previousTimeout);
        } catch (SocketException ignored) {
            // The socket was closed while this receive was in progress.
        }
    }

    private void logReceived(AlertDatagram alert) {
        System.out.printf(
                "[multicast] receiver %s alert id=%s severity=%s room=%s source=%s message=%s%n",
                name, alert.alertId(), alert.severity(), alert.room(), alert.source(), alert.message());
    }

    private InetSocketAddress groupAddress() {
        return new InetSocketAddress(settings.groupAddress(), settings.port());
    }

    private static MulticastSocket openSharedSocket(MulticastSettings settings) throws IOException {
        MulticastSocket socket = new MulticastSocket(null);
        try {
            socket.setReuseAddress(true);
            socket.setOption(StandardSocketOptions.SO_REUSEADDR, true);
            if (socket.supportedOptions().contains(StandardSocketOptions.SO_REUSEPORT)) {
                try {
                    socket.setOption(StandardSocketOptions.SO_REUSEPORT, true);
                } catch (UnsupportedOperationException ignored) {
                    System.out.println("[multicast] SO_REUSEPORT is unavailable; using SO_REUSEADDR");
                }
            } else {
                System.out.println("[multicast] SO_REUSEPORT is unsupported; using SO_REUSEADDR");
            }
            try {
                socket.setNetworkInterface(settings.networkInterface());
            } catch (SocketException | UnsupportedOperationException ex) {
                if (!isOptionalInterfaceFailure(ex)) {
                    throw ex;
                }
                System.out.println("[multicast] OS rejected explicit interface binding; "
                        + "joinGroup will use the configured interface");
            }
            socket.bind(new InetSocketAddress(settings.port()));
            socket.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
            return socket;
        } catch (IOException | UnsupportedOperationException ex) {
            socket.close();
            if (ex instanceof IOException io) {
                throw io;
            }
            throw new IOException("this system cannot share the multicast port", ex);
        }
    }

    private static boolean isOptionalInterfaceFailure(Exception exception) {
        String message = exception.getMessage();
        return message != null
                && (message.contains("Invalid argument") || message.contains("not supported"));
    }
}
