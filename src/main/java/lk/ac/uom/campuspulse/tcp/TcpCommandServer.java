package lk.ac.uom.campuspulse.tcp;

import lk.ac.uom.campuspulse.concurrency.ConcurrencyManager;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CampusPulse TCP staff command server (Member 1: TCP Socket Programming).
 * <p>
 * A dedicated acceptor thread blocks in {@link ServerSocket#accept()}. Each accepted
 * {@link Socket} becomes a {@link TcpClientHandler} task on Member 4's
 * {@link ConcurrencyManager}, so the acceptor goes straight back to accepting.
 *
 * <pre>
 *   ConcurrencyManager pool = new ConcurrencyManager(8);
 *   TcpCommandServer tcp = new TcpCommandServer(6000, pool, new CommandProcessor(new IncidentRegistry()));
 *   tcp.start();
 *   ...
 *   tcp.stop();
 * </pre>
 */
public class TcpCommandServer implements AutoCloseable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final int requestedPort;
    private final ConcurrencyManager pool;
    private final CommandProcessor processor;
    private final int backlog;
    private volatile int idleTimeoutMillis = 5 * 60 * 1000;
    private volatile boolean verbose = true;

    private volatile ServerSocket serverSocket;
    private volatile Thread acceptThread;
    private volatile boolean running;

    private final Set<TcpClientHandler> activeClients = ConcurrentHashMap.newKeySet();
    private final AtomicLong totalConnections = new AtomicLong();
    private final AtomicLong totalCommands = new AtomicLong();
    private final AtomicLong rejectedConnections = new AtomicLong();
    private volatile String lastActivity = "Server not started";

    public TcpCommandServer(int port, ConcurrencyManager pool, CommandProcessor processor) {
        this(port, pool, processor, 50);
    }

    public TcpCommandServer(int port, ConcurrencyManager pool, CommandProcessor processor, int backlog) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port " + port);
        }
        this.requestedPort = port;
        this.pool = Objects.requireNonNull(pool);
        this.processor = Objects.requireNonNull(processor);
        this.backlog = backlog;
    }

    /** Binds the port and starts the acceptor thread. Returns once the server is listening. */
    public synchronized void start() throws IOException {
        if (running) {
            throw new IllegalStateException("TCP server already running on port " + getPort());
        }
        ServerSocket ss = new ServerSocket();
        // Allows an immediate restart on the same port while old connections sit in TIME_WAIT
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(requestedPort), backlog);
        serverSocket = ss;
        running = true;

        acceptThread = new Thread(this::acceptLoop, "tcp-acceptor");
        acceptThread.start();
        lastActivity = "Listening on port " + getPort();
        log("START", "server", "TCP command service listening on port " + getPort()
                + " (pool size " + pool.getPoolSize() + ")");
    }

    private void acceptLoop() {
        while (running) {
            Socket client;
            try {
                client = serverSocket.accept();   // blocks until a staff client connects
            } catch (SocketException e) {
                if (running) {
                    log("ERROR", "server", "accept failed: " + e.getMessage());
                }
                break;                             // socket closed by stop()
            } catch (IOException e) {
                log("ERROR", "server", "accept failed: " + e.getMessage());
                continue;
            }
            totalConnections.incrementAndGet();
            TcpClientHandler handler = new TcpClientHandler(client, this, processor);
            activeClients.add(handler);
            try {
                pool.submitTask(handler);
            } catch (RejectedExecutionException e) {
                activeClients.remove(handler);
                rejectedConnections.incrementAndGet();
                refuse(client, "Server busy, try again shortly");
            }
        }
        log("STOP", "server", "acceptor thread exiting");
    }

    /** Sends a polite error and closes a connection the pool could not take. */
    private void refuse(Socket client, String reason) {
        String who = client.getInetAddress().getHostAddress() + ":" + client.getPort();
        log("REJECT", who, reason);
        try (client;
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))) {
            out.write(TcpProtocol.error(TcpProtocol.ERR_BUSY, reason));
            out.write('\n');
            out.flush();
        } catch (IOException ignored) {
            // client already gone
        }
    }

    /** Stops accepting, closes every open client socket, and waits for the acceptor thread. */
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        try {
            serverSocket.close();     // unblocks accept()
        } catch (IOException ignored) {
        }
        activeClients.forEach(TcpClientHandler::forceClose);   // unblocks readLine() in workers
        try {
            acceptThread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        lastActivity = "Server stopped";
        log("STOP", "server", "TCP command service stopped");
    }

    @Override
    public void close() {
        stop();
    }

    // ---- callbacks from handlers ----------------------------------------

    void clientDisconnected(TcpClientHandler handler) {
        activeClients.remove(handler);
    }

    void recordCommand(ClientSession session, String line) {
        totalCommands.incrementAndGet();
        lastActivity = "TCP command " + TcpProtocol.clean(line) + " from " + session.displayName();
    }

    void log(String event, String who, String detail) {
        if (verbose) {
            System.out.printf("[%s] [TCP] [%-8s] %-21s %s%n",
                    LocalTime.now().format(TIME), event, who, detail);
        }
    }

    // ---- status / configuration -------------------------------------------

    /** Actual bound port (useful when constructed with port 0). */
    public int getPort() {
        ServerSocket ss = serverSocket;
        return ss != null ? ss.getLocalPort() : requestedPort;
    }

    public boolean isRunning() { return running; }
    public int getActiveClientCount() { return activeClients.size(); }
    public long getTotalConnections() { return totalConnections.get(); }
    public long getTotalCommands() { return totalCommands.get(); }
    public long getRejectedConnections() { return rejectedConnections.get(); }
    public String getLastActivity() { return lastActivity; }
    public CommandProcessor getProcessor() { return processor; }
    public IncidentRegistry getRegistry() { return processor.getRegistry(); }

    public int getIdleTimeoutMillis() { return idleTimeoutMillis; }
    public void setIdleTimeoutMillis(int millis) { this.idleTimeoutMillis = millis; }
    public void setVerbose(boolean verbose) { this.verbose = verbose; }

    /** Snapshot that Member 5 can expose as services.tcp in GET /api/health. */
    public TcpStatus getStatus() {
        return new TcpStatus(running ? "UP" : "DOWN", getPort(), getActiveClientCount(),
                getTotalConnections(), getTotalCommands(), getRegistry().size(),
                getRegistry().openCount(), lastActivity);
    }

    public record TcpStatus(String status, int port, int activeClients, long totalConnections,
                            long totalCommands, int incidents, long unacknowledged, String lastActivity) {
    }
}
