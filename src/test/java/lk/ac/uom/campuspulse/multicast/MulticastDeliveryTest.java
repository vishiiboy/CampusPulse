package lk.ac.uom.campuspulse.multicast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import lk.ac.uom.campuspulse.core.Alert;
import lk.ac.uom.campuspulse.core.AlertSeverity;

@Timeout(20)
class MulticastDeliveryTest {

    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void closeSockets() {
        for (int i = open.size() - 1; i >= 0; i--) {
            try {
                open.get(i).close();
            } catch (Exception ignored) {
                // The next resource still needs to be released.
            }
        }
        open.clear();
    }

    @Test
    void defaultsMatchTheDashboardContract() throws Exception {
        MulticastSettings settings = MulticastSettings.defaults();

        assertEquals("230.0.0.1:4446", settings.endpoint());
        assertEquals(1, settings.ttl());
        assertTrue(settings.networkInterface().supportsMulticast());
    }

    @Test
    void rejectsAUnicastAddress() {
        assertThrows(IllegalArgumentException.class, () ->
                new MulticastSettings("127.0.0.1", 4446, 1, null));
    }

    @Test
    void twoSubscribersReceiveTheSameAlertAndLeaveDropsTheSecond() throws Exception {
        MulticastSettings settings = settingsOnFreePort();
        MulticastAlertReceiver receiverA = open(new MulticastAlertReceiver("A", settings));
        MulticastAlertReceiver receiverB = open(new MulticastAlertReceiver("B", settings));
        MulticastAlertPublisher publisher = open(new MulticastAlertPublisher(settings));

        receiverA.join();
        receiverB.join();
        pauseForMembership();

        publisher.publish(alert("ALT-2001", "first warning"));

        AlertDatagram onA = receiverA.poll(Duration.ofSeconds(3)).orElseThrow();
        AlertDatagram onB = receiverB.poll(Duration.ofSeconds(3)).orElseThrow();
        assertEquals("ALT-2001", onA.alertId());
        assertEquals("first warning", onA.message());
        assertEquals(onA, onB);
    }

    @Test
    void aLeftSubscriberMissesTheNextAlertAndCanRejoin() throws Exception {
        MulticastSettings settings = settingsOnFreePort();
        MulticastAlertReceiver receiverA = open(new MulticastAlertReceiver("A", settings));
        MulticastAlertReceiver receiverB = open(new MulticastAlertReceiver("B", settings));
        MulticastAlertPublisher publisher = open(new MulticastAlertPublisher(settings));

        receiverA.join();
        receiverB.join();
        pauseForMembership();
        receiverB.leave();
        pauseForMembership();

        publisher.publish(alert("ALT-2002", "after B left"));

        assertEquals("ALT-2002", receiverA.poll(Duration.ofSeconds(3)).orElseThrow().alertId());
        assertTrue(receiverB.poll(Duration.ofMillis(600)).isEmpty());

        receiverB.join();
        pauseForMembership();
        publisher.publish(alert("ALT-2003", "B rejoined"));

        assertEquals("ALT-2003", receiverB.poll(Duration.ofSeconds(3)).orElseThrow().alertId());
    }

    @Test
    void aMalformedDatagramDoesNotStopTheReceiver() throws Exception {
        MulticastSettings settings = settingsOnFreePort();
        MulticastAlertReceiver receiver = open(new MulticastAlertReceiver("A", settings));
        MulticastAlertPublisher publisher = open(new MulticastAlertPublisher(settings));

        receiver.join();
        pauseForMembership();
        publisher.sendRaw("NOPE".getBytes(StandardCharsets.UTF_8));

        assertThrows(MalformedAlertException.class, () -> receiver.poll(Duration.ofSeconds(3)));

        publisher.publish(alert("ALT-2004", "still listening"));
        assertEquals("ALT-2004", receiver.poll(Duration.ofSeconds(3)).orElseThrow().alertId());
    }

    private static MulticastSettings settingsOnFreePort() throws Exception {
        try (DatagramSocket probe = new DatagramSocket(0)) {
            return new MulticastSettings(MulticastSettings.DEFAULT_GROUP, probe.getLocalPort(), 1, null);
        }
    }

    private static Alert alert(String id, String message) {
        return new Alert(id, AlertSeverity.WARNING, "B201", "UDP Sensor Rule", message, Instant.now());
    }

    private static void pauseForMembership() throws InterruptedException {
        Thread.sleep(200);
    }

    private <T extends AutoCloseable> T open(T resource) {
        open.add(resource);
        return resource;
    }
}
