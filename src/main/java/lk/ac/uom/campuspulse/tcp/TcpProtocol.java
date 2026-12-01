package lk.ac.uom.campuspulse.tcp;

import java.util.regex.Pattern;

/**
 * Shared wire contract for the CampusPulse TCP staff command service.
 * <p>
 * Member 1 Responsibility: TCP Socket Programming.
 * <p>
 * The protocol is line based (UTF-8, one request per line, terminated by {@code \n}).
 * Fields are separated by {@code |}. Every request receives exactly one response line,
 * except {@code LIST}, whose header line tells the client how many extra lines follow.
 *
 * <pre>
 * Server greeting on connect:  OK|CAMPUSPULSE-TCP|1.0|Type HELP for commands
 *
 * HELLO|staff-01                        -> OK|WELCOME|staff-01
 * INCIDENT|B201|SMOKE                   -> OK|INCIDENT-001
 * INCIDENT|B201|SMOKE|Smoke near hood   -> OK|INCIDENT-002
 * ACK|INCIDENT-001                      -> OK|ACKED|INCIDENT-001|staff-01
 * RESOLVE|INCIDENT-001                  -> OK|RESOLVED|INCIDENT-001
 * STATUS|INCIDENT-001                   -> OK|INCIDENT-001|B201|SMOKE|CRITICAL|RESOLVED|staff-01
 * LIST                                  -> OK|LIST|2   (followed by 2 incident lines)
 * SET_THRESHOLD|TEMP|33.5               -> OK|THRESHOLD|TEMP|33.5
 * GET_THRESHOLD|OCCUPANCY               -> OK|THRESHOLD|OCCUPANCY|90.0
 * PING                                  -> OK|PONG|2026-11-24T10:15:30Z
 * HELP                                  -> OK|HELP|...
 * QUIT                                  -> OK|BYE      (server closes the connection)
 *
 * Any failure                           -> ERROR|CODE|human readable message
 * </pre>
 */
public final class TcpProtocol {

    public static final int DEFAULT_PORT = 6000;
    public static final String VERSION = "1.0";
    public static final String SEPARATOR = "|";
    public static final int MAX_LINE_LENGTH = 512;

    /** Room IDs used across CampusPulse look like B201, A102, C305. */
    public static final Pattern ROOM_ID = Pattern.compile("[A-Z][0-9]{3}");

    // ---- Command keywords -------------------------------------------------
    public static final String HELLO = "HELLO";
    public static final String INCIDENT = "INCIDENT";
    public static final String ACK = "ACK";
    public static final String RESOLVE = "RESOLVE";
    public static final String STATUS = "STATUS";
    public static final String LIST = "LIST";
    public static final String SET_THRESHOLD = "SET_THRESHOLD";
    public static final String GET_THRESHOLD = "GET_THRESHOLD";
    public static final String PING = "PING";
    public static final String HELP = "HELP";
    public static final String QUIT = "QUIT";

    // ---- Error codes ------------------------------------------------------
    public static final String ERR_UNKNOWN_COMMAND = "UNKNOWN_COMMAND";
    public static final String ERR_BAD_ARGS = "BAD_ARGS";
    public static final String ERR_INVALID_ROOM = "INVALID_ROOM";
    public static final String ERR_INVALID_TYPE = "INVALID_TYPE";
    public static final String ERR_INVALID_VALUE = "INVALID_VALUE";
    public static final String ERR_NOT_FOUND = "NOT_FOUND";
    public static final String ERR_ALREADY_ACKED = "ALREADY_ACKED";
    public static final String ERR_ALREADY_RESOLVED = "ALREADY_RESOLVED";
    public static final String ERR_TOO_LONG = "TOO_LONG";
    public static final String ERR_TIMEOUT = "TIMEOUT";
    public static final String ERR_BUSY = "BUSY";
    public static final String ERR_INTERNAL = "INTERNAL";

    private TcpProtocol() {
    }

    /** Greeting line the server writes as soon as a client connects. */
    public static String greeting() {
        return ok("CAMPUSPULSE-TCP", VERSION, "Type HELP for commands");
    }

    public static String ok(String... fields) {
        return join("OK", fields);
    }

    public static String error(String code, String message) {
        return join("ERROR", code, clean(message));
    }

    public static boolean isOk(String responseLine) {
        return responseLine != null && responseLine.startsWith("OK" + SEPARATOR);
    }

    public static boolean isError(String responseLine) {
        return responseLine != null && responseLine.startsWith("ERROR" + SEPARATOR);
    }

    /**
     * Number of additional lines that follow a response header line.
     * Only {@code OK|LIST|n} is multi-line; every other response is a single line.
     */
    public static int extraLinesFor(String headerLine) {
        String prefix = "OK" + SEPARATOR + LIST + SEPARATOR;
        if (headerLine == null || !headerLine.startsWith(prefix)) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(headerLine.substring(prefix.length()).trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Removes characters that would break the line/field framing. */
    public static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('|', '/').replace('\r', ' ').replace('\n', ' ').strip();
    }

    private static String join(String head, String... fields) {
        StringBuilder sb = new StringBuilder(head);
        for (String field : fields) {
            sb.append(SEPARATOR).append(field == null ? "" : field);
        }
        return sb.toString();
    }
}
