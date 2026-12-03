package lk.ac.uom.campuspulse.http;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;

public final class HttpDemoMain {
    private HttpDemoMain() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        try (MockDataProvider provider = new MockDataProvider();
             CampusHttpServer server = new CampusHttpServer(provider)) {
            server.start();
            int port = server.getPort();
            String baseUrl = "http://localhost:" + port;
            System.out.println("CampusPulse HTTP demo is running:");
            System.out.println("  Dashboard: " + baseUrl + "/");
            System.out.println("  Rooms:     " + baseUrl + "/api/rooms");
            System.out.println("  Alerts:    " + baseUrl + "/api/alerts");
            System.out.println("  Health:    " + baseUrl + "/api/health");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.stop();
                provider.close();
            }, "campuspulse-http-shutdown"));
            new CountDownLatch(1).await();
        }
    }
}
