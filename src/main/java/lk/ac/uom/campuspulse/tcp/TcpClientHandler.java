package lk.ac.uom.campuspulse.tcp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Serves one connected staff client: reads request lines from the socket's input
 * stream, passes each one to the {@link CommandProcessor}, and writes the reply back.
 * <p>
 * Runs as a task on Member 4's {@code ConcurrencyManager} thread pool, so many staff
 * clients are served at the same time without one blocking another.
 */
class TcpClientHandler implements Runnable {

    private final Socket socket;
    private final TcpCommandServer server;
    private final CommandProcessor processor;
    private final ClientSession session;

    TcpClientHandler(Socket socket, TcpCommandServer server, CommandProcessor processor) {
        this.socket = socket;
        this.server = server;
        this.processor = processor;
        this.session = new ClientSession(socket.getInetAddress().getHostAddress() + ":" + socket.getPort());
    }

    ClientSession getSession() {
        return session;
    }

    /** Called by the server during shutdown to unblock a thread waiting in readLine(). */
    void forceClose() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // already closing
        }
    }

    @Override
    public void run() {
        String who = session.getRemoteAddress();
        server.log("CONNECT", who, "session #" + session.getSessionNumber()
                + " served by thread [" + Thread.currentThread().getName() + "]");
        try (socket;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {

            socket.setSoTimeout(server.getIdleTimeoutMillis()); // don't hold a pool thread forever
            socket.setTcpNoDelay(true);                         // small request/reply messages
            send(out, TcpProtocol.greeting());

            try {
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    server.log("<-", who, line);
                    CommandProcessor.Response response = processor.process(line, session);
                    server.recordCommand(session, line);
                    send(out, response.text());
                    server.log("->", who, response.text().replace("\n", " \\n "));
                    if (response.closeConnection()) {
                        break;
                    }
                }
            } catch (SocketTimeoutException e) {
                server.log("TIMEOUT", who, "idle for " + server.getIdleTimeoutMillis() / 1000 + "s, closing");
                send(out, TcpProtocol.error(TcpProtocol.ERR_TIMEOUT, "Idle connection closed by server"));
            }
        } catch (SocketException e) {
            // Client vanished (reset) or server shut the socket during stop()
            server.log("DROP", who, e.getMessage());
        } catch (IOException e) {
            server.log("ERROR", who, e.toString());
        } finally {
            server.clientDisconnected(this);
            server.log("CLOSE", who, "session #" + session.getSessionNumber()
                    + " ended after " + session.getCommandCount() + " command(s)");
        }
    }

    private static void send(BufferedWriter out, String text) throws IOException {
        out.write(text);
        out.write('\n');  // always LF, never the platform separator
        out.flush();      // TCP is a stream: flush so the reply leaves now
    }
}
