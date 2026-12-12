package lk.ac.uom.campuspulse.http;

import lk.ac.uom.campuspulse.concurrency.ConcurrencyManager;
import lk.ac.uom.campuspulse.core.MonitoringState;
import lk.ac.uom.campuspulse.udp.UdpReceiver;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

class UdpHttpIntegrationTest {
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @Test
    void actualUdpPacketsAppearInRoomsAndAlertsApi() throws Exception {
        MonitoringState state = new MonitoringState();
        ConcurrencyManager udpPool = new ConcurrencyManager(2, 16);
        CountDownLatch receiverReady = new CountDownLatch(1);
        int[] udpPort = {-1};
        Thread receiver = new Thread(() -> UdpReceiver.run(
                0,
                100,
                null,
                state::acceptSensorMessage,
                udpPool,
                port -> {
                    udpPort[0] = port;
                    receiverReady.countDown();
                }
        ), "udp-http-integration-receiver");

        try (CampusHttpServer server = new CampusHttpServer(
                new CoreDataProviderAdapter(state));
             DatagramSocket sender = new DatagramSocket()) {
            server.start();
            receiver.start();
            assertTrue(receiverReady.await(5, TimeUnit.SECONDS));

            send(sender, udpPort[0], "SENSOR|B201|TEMP|36.8|1");
            send(sender, udpPort[0], "SENSOR|A102|TEMP|25.0|1");

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (state.activeRoomCount() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }

            String rooms = get(server, "/api/rooms").body();
            String alerts = get(server, "/api/alerts").body();

            assertTrue(rooms.contains("\"roomId\":\"B201\""));
            assertTrue(rooms.contains("\"temperature\":36.8"));
            assertTrue(rooms.contains("\"status\":\"WARNING\""));
            assertTrue(rooms.contains("\"roomId\":\"A102\""));
            assertTrue(rooms.contains("\"temperature\":25.0"));
            assertTrue(rooms.contains("\"occupancy\":null"));
            assertTrue(alerts.contains("High temperature detected"));
        } finally {
            receiver.interrupt();
            receiver.join(2000);
            udpPool.shutdown(5, TimeUnit.SECONDS);
            state.close();
        }
    }

    private static void send(DatagramSocket socket, int port, String message) throws Exception {
        byte[] payload = message.getBytes(StandardCharsets.UTF_8);
        socket.send(new DatagramPacket(payload, payload.length,
                InetAddress.getLoopbackAddress(), port));
    }

    private static HttpResponse<String> get(CampusHttpServer server, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://localhost:" + server.getPort() + path)).GET().build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
