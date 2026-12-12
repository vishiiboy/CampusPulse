package lk.ac.uom.campuspulse.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MonitoringStateTest {

    @Test
    void ignoresOlderPacketsPerSenderAndRoom() {
        MonitoringState state = new MonitoringState();

        assertTrue(state.acceptSensorMessage("SENSOR|B201|TEMP|30.0|2", "127.0.0.1:5001"));
        assertFalse(state.acceptSensorMessage("SENSOR|B201|TEMP|36.8|1", "127.0.0.1:5001"));

        MonitoringState.SensorReading reading = state.getRoomReadings().get(0);
        assertEquals(30.0, reading.temperature());
        assertEquals(2, reading.sequence());
        assertEquals(0, state.alertCount());
    }

    @Test
    void tracksIndependentSequencesForDifferentSensorClients() {
        MonitoringState state = new MonitoringState();

        assertTrue(state.acceptSensorMessage("SENSOR|B201|TEMP|36.8|1", "127.0.0.1:5001"));
        assertTrue(state.acceptSensorMessage("SENSOR|B201|TEMP|25.0|1", "127.0.0.1:5002"));

        assertEquals(25.0, state.getRoomReadings().get(0).temperature());
        assertEquals("127.0.0.1:5002", state.getRoomReadings().get(0).sender());
    }

    @Test
    void createsWarningAlertForHighTemperature() {
        MonitoringState state = new MonitoringState();

        assertTrue(state.acceptSensorMessage("SENSOR|B201|TEMP|36.8|1", "127.0.0.1:5001"));

        assertEquals(1, state.alertCount());
        assertEquals("B201", state.getAlerts(10).get(0).room());
        assertEquals(AlertSeverity.WARNING, state.getAlerts(10).get(0).severity());
    }
}
