package lk.ac.uom.campuspulse.tcp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * TCP staff client: connects with {@link Socket}, sends one command line, and blocks
 * until the server's reply arrives. TCP delivers bytes reliably and in order, so each
 * reply belongs to the request just sent.
 * <p>
 * Interactive use:
 * <pre>
 *   java -cp target/classes lk.ac.uom.campuspulse.tcp.StaffClient [host] [port]
 *   staff> HELLO|staff-01
 *   staff> INCIDENT|B201|SMOKE|Smoke near fume hood
 * </pre>
 * One-shot use (sends each argument after host/port as a command, then quits):
 * <pre>
 *   java -cp target/classes lk.ac.uom.campuspulse.tcp.StaffClient localhost 6000 "INCIDENT|B201|SMOKE"
 * </pre>
 */
public class StaffClient implements AutoCloseable {

    private final Socket socket;
    private final BufferedReader in;
    private final BufferedWriter out;
    private final String greeting;

    public StaffClient(String host, int port) throws IOException {
        this(host, port, 3000, 10_000);
    }

    public StaffClient(String host, int port, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);  // TCP 3-way handshake
        socket.setSoTimeout(readTimeoutMs);                                     // never wait forever for a reply
        socket.setTcpNoDelay(true);
        in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        greeting = in.readLine();
        if (greeting == null) {
            throw new IOException("Server closed the connection before greeting");
        }
        if (TcpProtocol.isError(greeting)) {
            socket.close();
            throw new IOException("Server refused connection: " + greeting);
        }
    }

    public String getGreeting() {
        return greeting;
    }

    /**
     * Sends one command and returns the full reply. For {@code LIST} the header and the
     * incident lines are joined with '\n'.
     */
    public synchronized String send(String command) throws IOException {
        out.write(command);
        out.write('\n');
        out.flush();

        String header = in.readLine();
        if (header == null) {
            throw new IOException("Server closed the connection");
        }
        StringBuilder reply = new StringBuilder(header);
        int extra = TcpProtocol.extraLinesFor(header);
        for (int i = 0; i < extra; i++) {
            String line = in.readLine();
            if (line == null) {
                throw new IOException("Connection closed in the middle of a LIST reply");
            }
            reply.append('\n').append(line);
        }
        return reply.toString();
    }

    public String getLocalAddress() {
        return socket.getLocalAddress().getHostAddress() + ":" + socket.getLocalPort();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    // ---------------------------------------------------------------------

    public static void main(String[] args) {
        String host = args.length > 0 ? args[0] : "localhost";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : TcpProtocol.DEFAULT_PORT;

        try (StaffClient client = new StaffClient(host, port, 3000, 0)) {
            System.out.println("Connected to " + host + ":" + port + " from " + client.getLocalAddress());
            System.out.println("server> " + client.getGreeting());

            if (args.length > 2) {
                for (int i = 2; i < args.length; i++) {
                    System.out.println("staff> " + args[i]);
                    System.out.println("server> " + client.send(args[i]).replace("\n", "\n        "));
                }
                client.send(TcpProtocol.QUIT);
                return;
            }

            BufferedReader console = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            System.out.println("Type HELP for commands, QUIT to exit.");
            while (true) {
                System.out.print("staff> ");
                String line = console.readLine();
                if (line == null) {
                    client.send(TcpProtocol.QUIT);
                    break;
                }
                if (line.isBlank()) {
                    continue;
                }
                String reply = client.send(line.strip());
                System.out.println("server> " + reply.replace("\n", "\n        "));
                if (line.strip().equalsIgnoreCase(TcpProtocol.QUIT) || reply.startsWith("ERROR|TIMEOUT")) {
                    break;
                }
            }
        } catch (IOException e) {
            System.err.println("Connection failed: " + e.getMessage());
            System.err.println("Is the server running?  java -cp target/classes lk.ac.uom.campuspulse.tcp.TcpServerMain");
            System.exit(1);
        }
    }
}
