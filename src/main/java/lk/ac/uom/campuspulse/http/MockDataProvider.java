package lk.ac.uom.campuspulse.http;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Standalone demo provider. Its simulator is deliberately local and replaceable
 * by an adapter to the shared application state.
 */
public final class MockDataProvider implements MonitoringDataProvider, AutoCloseable {
    private static final int MAX_ALERTS = 100;

    private final Map<String, RoomSnapshot> rooms = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<AlertEvent> alerts = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong alertIds = new AtomicLong();
    private final long startedAtNanos = System.nanoTime();
    private final ScheduledExecutorService simulator =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "campuspulse-mock-simulator");
                thread.setDaemon(true);
                return thread;
            });

    public MockDataProvider() {
        addRoom("B201", 23.5, 65);
        addRoom("B202", 22.1, 42);
        addRoom("A101", 24.0, 78);
        addRoom("C305", 21.8, 30);
        simulator.scheduleAtFixedRate(this::updateRandomRoom, 1, 1, TimeUnit.SECONDS);
    }

    private void addRoom(String roomId, double temperature, double occupancy) {
        rooms.put(roomId, new RoomSnapshot(roomId, temperature, occupancy,
                RoomSnapshot.Status.NORMAL, Instant.now(), sequence.incrementAndGet()));
    }

    @Override
    public List<RoomSnapshot> getRooms() {
        return rooms.values().stream()
                .sorted(Comparator.comparing(RoomSnapshot::roomId))
                .toList();
    }

    @Override
    public List<AlertEvent> getRecentAlerts(int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return alerts.stream().limit(limit).toList();
    }

    @Override
    public HealthInfo getHealth() {
        return new HealthInfo("UP",
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startedAtNanos),
                rooms.size(), alerts.size(), Instant.now());
    }

    private void updateRandomRoom() {
        List<RoomSnapshot> currentRooms = getRooms();
        RoomSnapshot previous = currentRooms.get(ThreadLocalRandom.current().nextInt(currentRooms.size()));
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double temperature = Math.max(18, Math.min(37,
                previous.temperature() + random.nextDouble(-1.0, 1.1)));
        if (random.nextInt(12) == 0) {
            temperature = random.nextDouble(35.0, 37.1);
        }
        double occupancy = Math.max(0, Math.min(100,
                previous.occupancy() + random.nextDouble(-8, 9)));
        RoomSnapshot.Status status = temperature >= 35
                ? RoomSnapshot.Status.WARNING
                : RoomSnapshot.Status.NORMAL;
        Instant now = Instant.now();
        RoomSnapshot updated = new RoomSnapshot(previous.roomId(), temperature, occupancy,
                status, now, sequence.incrementAndGet());
        rooms.put(updated.roomId(), updated);

        if (status == RoomSnapshot.Status.WARNING
                && previous.status() != RoomSnapshot.Status.WARNING) {
            alerts.add(0, new AlertEvent("MOCK-" + alertIds.incrementAndGet(),
                    AlertEvent.Type.WARNING, updated.roomId(),
                    String.format("High temperature detected: %.1f C", temperature), now, false));
            if (alerts.size() > MAX_ALERTS) {
                alerts.remove(alerts.size() - 1);
            }
        }
    }

    @Override
    public void close() {
        simulator.shutdownNow();
        try {
            simulator.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
