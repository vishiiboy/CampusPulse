package lk.ac.uom.campuspulse.core;

import lk.ac.uom.campuspulse.udp.SensorMessageValidator;
import lk.ac.uom.campuspulse.udp.TemperatureRule;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe in-memory source of truth for live sensor readings and alerts.
 * UDP workers call {@link #acceptSensorMessage(String, String)}; HTTP takes
 * immutable snapshots through the read methods.
 */
public final class MonitoringState implements AutoCloseable {
    private static final int MAX_ALERTS = 100;

    private final Map<String, SensorReading> latestByRoom = new ConcurrentHashMap<>();
    private final Map<String, Long> latestSequenceBySource = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<Alert> alerts = new ConcurrentLinkedDeque<>();
    private final AtomicLong alertSequence = new AtomicLong();
    private final long startedAtNanos = System.nanoTime();
    private final AlertPublisher alertPublisher;

    public MonitoringState() {
        this(null);
    }

    public MonitoringState(AlertPublisher alertPublisher) {
        this.alertPublisher = alertPublisher;
    }

    /**
     * Accepts a previously validated UDP packet. Sequence ordering is tracked
     * independently for each sender and room, so separate sensor clients may
     * legitimately use the same sequence values.
     *
     * @return true when the packet became the current reading, false when it
     *         was stale or invalid
     */
    public synchronized boolean acceptSensorMessage(String message, String sender) {
        if (!SensorMessageValidator.isValid(message)) {
            return false;
        }
        Objects.requireNonNull(sender, "sender");

        String[] fields = message.split("\\|", -1);
        String roomId = fields[1];
        double temperature = Double.parseDouble(fields[3]);
        long sequence = Long.parseLong(fields[4]);
        String sourceKey = sender + "|" + roomId;
        Long previousSequence = latestSequenceBySource.get(sourceKey);

        if (previousSequence != null && sequence <= previousSequence) {
            return false;
        }

        Instant now = Instant.now();
        SensorReading previousRoomReading = latestByRoom.get(roomId);
        SensorReading updated = new SensorReading(
                roomId,
                temperature,
                now,
                sequence,
                sender,
                TemperatureRule.isHighTemperature(temperature)
        );
        latestSequenceBySource.put(sourceKey, sequence);
        latestByRoom.put(roomId, updated);

        if (updated.warning() && (previousRoomReading == null || !previousRoomReading.warning())) {
            Alert alert = new Alert(
                    "UDP-" + alertSequence.incrementAndGet(),
                    AlertSeverity.WARNING,
                    roomId,
                    "UDP Sensor Rule",
                    String.format(java.util.Locale.ROOT,
                            "High temperature detected: %.1f C exceeds 35.0 C", temperature),
                    now
            );
            alerts.addFirst(alert);
            while (alerts.size() > MAX_ALERTS) {
                alerts.pollLast();
            }
            publish(alert);
        }
        return true;
    }

    public List<SensorReading> getRoomReadings() {
        return latestByRoom.values().stream()
                .sorted(Comparator.comparing(SensorReading::roomId))
                .toList();
    }

    public List<Alert> getAlerts(int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return new ArrayList<>(alerts).stream().limit(limit).toList();
    }

    public long uptimeSeconds() {
        return java.util.concurrent.TimeUnit.NANOSECONDS
                .toSeconds(System.nanoTime() - startedAtNanos);
    }

    public int activeRoomCount() {
        return latestByRoom.size();
    }

    public int alertCount() {
        return alerts.size();
    }

    private void publish(Alert alert) {
        if (alertPublisher == null) {
            return;
        }
        try {
            alertPublisher.publish(alert);
        } catch (IOException exception) {
            System.err.println("Could not publish UDP alert " + alert.id() + ": " + exception.getMessage());
        }
    }

    @Override
    public void close() {
        if (alertPublisher != null) {
            alertPublisher.close();
        }
    }

    public record SensorReading(
            String roomId,
            double temperature,
            Instant lastUpdated,
            long sequence,
            String sender,
            boolean warning
    ) {
    }
}
