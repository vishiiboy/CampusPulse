package lk.ac.uom.campuspulse.udp;

import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UdpReceiverTest {

    @Test
    void continuesAfterInvalidPacketAndProcessesFollowingValidPacket() throws Exception {
        int port;
        try (DatagramSocket portFinder = new DatagramSocket(0)) {
            port = portFinder.getLocalPort();
        }

        CountDownLatch validMessageReceived = new CountDownLatch(1);
        Thread receiverThread = new Thread(
                () -> UdpReceiver.run(
                        port,
                        100,
                        message -> validMessageReceived.countDown()
                ),
                "udp-receiver-test"
        );
        receiverThread.start();

        try (DatagramSocket sender = new DatagramSocket()) {
            InetAddress localhost = InetAddress.getLoopbackAddress();

            for (int attempt = 0; attempt < 10 && validMessageReceived.getCount() > 0; attempt++) {
                send(sender, localhost, port, "not-a-sensor-message");
                send(sender, localhost, port, "SENSOR|B201|TEMP|36.8|1");
                Thread.sleep(50);
            }
        } finally {
            receiverThread.interrupt();
            receiverThread.join(1000);
        }

        assertEquals(0, validMessageReceived.getCount(),
                "The receiver should continue after rejecting an invalid packet");
    }

    private static void send(
            DatagramSocket socket,
            InetAddress address,
            int port,
            String message) throws Exception {
        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        socket.send(new DatagramPacket(data, data.length, address, port));
    }
}
