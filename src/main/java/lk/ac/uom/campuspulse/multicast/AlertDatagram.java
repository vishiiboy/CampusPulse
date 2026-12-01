package lk.ac.uom.campuspulse.multicast;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import lk.ac.uom.campuspulse.core.Alert;
import lk.ac.uom.campuspulse.core.AlertSeverity;

/**
 * One multicast datagram. The wire text uses the same pipe-separated style as
 * the UDP and TCP contracts, with one alert per packet:
 *
 * <pre>
 * ALERT|ALT-1001|CRITICAL|B201|UDP Sensor Rule|High temperature detected: 36.8C exceeds 35.0C
 * </pre>
 *
 * Fields, in order: type, alert id, severity, room, source, message.
 * The message is everything after the fifth separator, so it may contain
 * {@code |}. The other fields may not.
 */
public record AlertDatagram(
        String alertId,
        AlertSeverity severity,
        String room,
        String source,
        String message
) {
    public static final String TYPE = "ALERT";
    public static final int MAX_BYTES = 512;
    private static final int FIELD_COUNT = 6;

    public AlertDatagram {
        alertId = header("alertId", alertId);
        if (severity == null) {
            throw new MalformedAlertException("severity is missing");
        }
        room = header("room", room);
        source = header("source", source);
        message = body(message);
    }

    public static AlertDatagram from(Alert alert) {
        return new AlertDatagram(
                alert.id(),
                alert.severity(),
                alert.room(),
                alert.source(),
                alert.message()
        );
    }

    public String encode() {
        return TYPE + '|' + alertId + '|' + severity.name() + '|' + room + '|' + source + '|' + message;
    }

    public byte[] toBytes() {
        byte[] payload = encode().getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_BYTES) {
            throw new MalformedAlertException(
                    "Alert datagram is " + payload.length + " bytes; maximum is " + MAX_BYTES);
        }
        return payload;
    }

    public static AlertDatagram decode(byte[] data, int length) {
        if (data == null) {
            throw new MalformedAlertException("datagram is missing");
        }
        if (length < 0 || length > data.length) {
            throw new MalformedAlertException("datagram length is out of range: " + length);
        }
        if (length > MAX_BYTES) {
            throw new MalformedAlertException(
                    "datagram length " + length + " exceeds " + MAX_BYTES + " bytes");
        }

        String text = new String(data, 0, length, StandardCharsets.UTF_8).replaceAll("[\\r\\n]+$", "");
        String[] parts = text.split("\\|", FIELD_COUNT);
        if (parts.length != FIELD_COUNT || !TYPE.equals(parts[0].trim())) {
            throw new MalformedAlertException("expected " + TYPE + "|id|severity|room|source|message");
        }

        AlertSeverity parsedSeverity;
        try {
            parsedSeverity = AlertSeverity.valueOf(parts[2].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new MalformedAlertException("unsupported severity: " + preview(parts[2]));
        }
        return new AlertDatagram(parts[1], parsedSeverity, parts[3], parts[4], parts[5]);
    }

    private static String header(String label, String value) {
        String trimmed = required(label, value);
        if (trimmed.indexOf('|') >= 0) {
            throw new MalformedAlertException(label + " must not contain '|'");
        }
        return trimmed;
    }

    private static String body(String value) {
        return required("message", value);
    }

    private static String required(String label, String value) {
        if (value == null || value.isBlank()) {
            throw new MalformedAlertException(label + " must not be blank");
        }
        String trimmed = value.trim();
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) {
            throw new MalformedAlertException(label + " must be a single line");
        }
        return trimmed;
    }

    private static String preview(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= 40 ? trimmed : trimmed.substring(0, 40);
    }
}
