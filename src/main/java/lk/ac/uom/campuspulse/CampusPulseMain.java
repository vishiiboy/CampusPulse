package lk.ac.uom.campuspulse;

import lk.ac.uom.campuspulse.concurrency.ConcurrencyManager;
import lk.ac.uom.campuspulse.core.MonitoringState;
import lk.ac.uom.campuspulse.http.CampusHttpServer;
import lk.ac.uom.campuspulse.http.CoreDataProviderAdapter;
import lk.ac.uom.campuspulse.multicast.MulticastAlertPublisher;
import lk.ac.uom.campuspulse.multicast.MulticastSettings;
import lk.ac.uom.campuspulse.udp.UdpReceiver;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Starts the live UDP, multicast and HTTP services over one shared state instance. */
public final class CampusPulseMain {
    private static final int DEFAULT_UDP_PORT = 6001;
    private static final int DEFAULT_HTTP_PORT = 8080;
    private static final int UDP_TIMEOUT_MS = 1000;

    private CampusPulseMain() {
    }

    public static void main(String[] args) throws Exception {
        int udpPort = Integer.getInteger("campuspulse.udp.port", DEFAULT_UDP_PORT);
        int httpPort = Integer.getInteger("campuspulse.http.port", DEFAULT_HTTP_PORT);
        ConcurrencyManager udpPool = new ConcurrencyManager(4, 256);
        MulticastAlertPublisher publisher = new MulticastAlertPublisher(MulticastSettings.defaults());

        try (MonitoringState state = new MonitoringState(publisher);
             CampusHttpServer httpServer = new CampusHttpServer(
                     httpPort, new CoreDataProviderAdapter(state))) {
            CountDownLatch shutdown = new CountDownLatch(1);
            Thread udpThread = new Thread(() -> UdpReceiver.run(
                    udpPort,
                    UDP_TIMEOUT_MS,
                    null,
                    state::acceptSensorMessage,
                    udpPool,
                    port -> System.out.println("CampusPulse UDP service listening on " + port)
            ), "campuspulse-udp-receiver");

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                udpThread.interrupt();
                try {
                    udpThread.join(2000);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
                httpServer.close();
                udpPool.shutdown(5, TimeUnit.SECONDS);
                state.close();
                shutdown.countDown();
            }, "campuspulse-shutdown"));

            httpServer.start();
            udpThread.start();
            System.out.println("CampusPulse integrated backend is running:");
            System.out.println("  Dashboard: http://localhost:" + httpServer.getPort() + "/");
            System.out.println("  Rooms:     http://localhost:" + httpServer.getPort() + "/api/rooms");
            System.out.println("  Alerts:    http://localhost:" + httpServer.getPort() + "/api/alerts");
            System.out.println("  Health:    http://localhost:" + httpServer.getPort() + "/api/health");
            System.out.println("  UDP port:  " + udpPort);
            System.out.println("  Multicast: " + MulticastSettings.defaults().endpoint());
            shutdown.await();
        } finally {
            udpPool.shutdown(5, TimeUnit.SECONDS);
            publisher.close();
        }
    }
}
