package lk.ac.uom.campuspulse.tcp;

import lk.ac.uom.campuspulse.concurrency.ConcurrencyManager;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;

/**
 * Standalone launcher for the TCP command service, used in the live demo with one or
 * more {@link StaffClient} windows.
 * <pre>
 *   java -cp target/classes lk.ac.uom.campuspulse.tcp.TcpServerMain [port]
 * </pre>
 * Press Ctrl+C to stop. A shutdown hook closes the sockets and the thread pool.
 */
public class TcpServerMain {

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : TcpProtocol.DEFAULT_PORT;

        ConcurrencyManager pool = new ConcurrencyManager(8);
        IncidentRegistry registry = new IncidentRegistry();
        CommandProcessor processor = new CommandProcessor(registry);

        // Temporary hook until Member 3's multicast publisher is wired in
        processor.addListener(new TcpEventListener() {
            @Override
            public void onIncidentReported(Incident i) {
                System.out.println("        >> [hook] new " + i.getSeverity() + " incident " + i.getId()
                        + " in " + i.getRoom() + " -> would be multicast to alert subscribers");
            }

            @Override
            public void onThresholdChanged(String metric, double value) {
                System.out.println("        >> [hook] " + metric + " threshold is now " + value);
            }
        });

        TcpCommandServer server = new TcpCommandServer(port, pool, processor);
        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            pool.shutdownGracefully();
            stopped.countDown();
        }, "tcp-shutdown"));

        server.start();
        System.out.println("Connect staff clients with:");
        System.out.println("  java -cp target/classes lk.ac.uom.campuspulse.tcp.StaffClient localhost " + server.getPort());
        System.out.println("Press Ctrl+C to stop.");
        stopped.await();
    }
}
