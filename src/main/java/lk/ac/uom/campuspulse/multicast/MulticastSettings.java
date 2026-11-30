package lk.ac.uom.campuspulse.multicast;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.Objects;

/**
 * Group address, port, hop limit, and network interface for CampusPulse alerts.
 * Defaults match the dashboard contract: {@code 230.0.0.1:4446}, TTL 1.
 */
public final class MulticastSettings {

    public static final String DEFAULT_GROUP = "230.0.0.1";
    public static final int DEFAULT_PORT = 4446;
    public static final int DEFAULT_TTL = 1;

    private final InetAddress groupAddress;
    private final int port;
    private final int ttl;
    private final NetworkInterface networkInterface;

    public MulticastSettings(String group, int port, int ttl, String interfaceName) throws SocketException {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("port must be between 1 and 65535: " + port);
        }
        if (ttl < 0 || ttl > 255) {
            throw new IllegalArgumentException("ttl must be between 0 and 255: " + ttl);
        }
        this.groupAddress = requireMulticastAddress(group);
        this.port = port;
        this.ttl = ttl;
        this.networkInterface = MulticastInterfaces.select(interfaceName);
    }

    public static MulticastSettings defaults() throws SocketException {
        return new MulticastSettings(DEFAULT_GROUP, DEFAULT_PORT, DEFAULT_TTL, null);
    }

    public static MulticastSettings from(CommandLine commandLine) throws SocketException {
        Objects.requireNonNull(commandLine, "commandLine");
        String group = commandLine.option("group").orElse(DEFAULT_GROUP);
        int port = parseInt(commandLine, "port", DEFAULT_PORT);
        int ttl = parseInt(commandLine, "ttl", DEFAULT_TTL);
        String interfaceName = commandLine.option("iface").orElse(null);
        return new MulticastSettings(group, port, ttl, interfaceName);
    }

    public InetAddress groupAddress() {
        return groupAddress;
    }

    public int port() {
        return port;
    }

    public int ttl() {
        return ttl;
    }

    public NetworkInterface networkInterface() {
        return networkInterface;
    }

    public String endpoint() {
        return groupAddress.getHostAddress() + ":" + port;
    }

    public String interfaceName() {
        return networkInterface.getName();
    }

    private static InetAddress requireMulticastAddress(String group) {
        if (group == null || group.isBlank()) {
            throw new IllegalArgumentException("multicast group is missing");
        }
        try {
            InetAddress address = InetAddress.getByName(group.trim());
            if (!address.isMulticastAddress()) {
                throw new IllegalArgumentException(group + " is not a multicast address");
            }
            return address;
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException("cannot resolve multicast group " + group, ex);
        }
    }

    private static int parseInt(CommandLine commandLine, String name, int defaultValue) {
        String raw = commandLine.option(name).orElse(null);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(name + " must be an integer: " + raw);
        }
    }
}
