package lk.ac.uom.campuspulse.multicast;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;

/**
 * Chooses the network interface used to send and join the alert group.
 * The publisher and the receivers must use the same interface, otherwise a
 * datagram sent on one NIC is invisible to a socket joined on another.
 */
final class MulticastInterfaces {

    private MulticastInterfaces() {
    }

    static NetworkInterface select(String preferredName) throws SocketException {
        if (preferredName != null && !preferredName.isBlank()) {
            NetworkInterface named = NetworkInterface.getByName(preferredName.trim());
            if (!isUsable(named)) {
                throw new IllegalArgumentException(
                        "Network interface '" + preferredName + "' is missing, down, or not multicast-capable");
            }
            return named;
        }

        NetworkInterface routed = interfaceForDefaultRoute();
        if (routed != null) {
            return routed;
        }

        NetworkInterface loopback = null;
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces.hasMoreElements()) {
            NetworkInterface candidate = interfaces.nextElement();
            if (!isUsable(candidate)) {
                continue;
            }
            if (candidate.isLoopback()) {
                loopback = candidate;
                continue;
            }
            return candidate;
        }
        if (loopback != null) {
            return loopback;
        }
        throw new IllegalStateException(
                "No multicast-capable network interface is up. Start again with --iface <name>.");
    }

    /**
     * Picks the interface of the source address the OS would use for an
     * outbound packet. {@code connect} does not transmit anything.
     */
    private static NetworkInterface interfaceForDefaultRoute() {
        try (DatagramSocket probe = new DatagramSocket()) {
            probe.connect(InetAddress.getByName("8.8.8.8"), 53);
            InetAddress local = probe.getLocalAddress();
            if (local == null || local.isAnyLocalAddress()) {
                return null;
            }
            NetworkInterface bound = NetworkInterface.getByInetAddress(local);
            return isUsable(bound) ? bound : null;
        } catch (IOException ex) {
            return null;
        }
    }

    private static boolean isUsable(NetworkInterface networkInterface) throws SocketException {
        return networkInterface != null
                && networkInterface.isUp()
                && networkInterface.supportsMulticast();
    }
}
