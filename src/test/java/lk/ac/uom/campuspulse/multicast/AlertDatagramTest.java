package lk.ac.uom.campuspulse.multicast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import lk.ac.uom.campuspulse.core.AlertSeverity;

class AlertDatagramTest {

    @Test
    void roundTripsTheRoomB201Sample() {
        AlertDatagram original = AlertDatagram.from(PublisherMain.ROOM_B201_HEAT);

        assertEquals(
                "ALERT|ALT-1001|CRITICAL|B201|UDP Sensor Rule|High temperature detected: 36.8C exceeds 35.0C",
                original.encode());

        byte[] payload = original.toBytes();
        AlertDatagram decoded = AlertDatagram.decode(payload, payload.length);
        assertEquals(original, decoded);
    }

    @Test
    void keepsPipesInsideTheMessage() {
        String wire = "ALERT|ALT-9|info|L101|Staff|door | stuck";
        AlertDatagram decoded = AlertDatagram.decode(wire.getBytes(StandardCharsets.UTF_8), wire.length());

        assertEquals(AlertSeverity.INFO, decoded.severity());
        assertEquals("door | stuck", decoded.message());
    }

    @Test
    void stripsATrailingNewline() {
        String wire = "ALERT|ALT-1|WARNING|C305|UDP Sensor Rule|rack is warm\n";
        AlertDatagram decoded = AlertDatagram.decode(wire.getBytes(StandardCharsets.UTF_8), wire.length());

        assertEquals("rack is warm", decoded.message());
    }

    @Test
    void rejectsASensorPacketAndAShortPacket() {
        assertMalformed("SENSOR|B201|TEMP|36.8|1700");
        assertMalformed("ALERT|ALT-1|CRITICAL|B201");
        assertMalformed("");
    }

    @Test
    void rejectsAPipeInTheRoomField() {
        assertThrows(MalformedAlertException.class, () ->
                new AlertDatagram("ALT-1", AlertSeverity.CRITICAL, "B|201", "UDP Sensor Rule", "heat"));
    }

    @Test
    void rejectsAnOversizedPayload() {
        String message = "x".repeat(AlertDatagram.MAX_BYTES);
        AlertDatagram datagram = new AlertDatagram(
                "ALT-1", AlertSeverity.CRITICAL, "B201", "UDP Sensor Rule", message);

        MalformedAlertException ex = assertThrows(MalformedAlertException.class, datagram::toBytes);
        assertTrue(ex.getMessage().contains("maximum"));
    }

    private static void assertMalformed(String wire) {
        byte[] payload = wire.getBytes(StandardCharsets.UTF_8);
        assertThrows(MalformedAlertException.class, () -> AlertDatagram.decode(payload, payload.length));
    }
}
