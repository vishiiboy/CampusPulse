package lk.ac.uom.campuspulse.udp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SensorMessageValidatorTest {

    @Test
    void acceptsValidSensorMessage() {
        assertTrue(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8|1"));
    }

    @Test
    void rejectsMalformedMessages() {
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8|1|extra"));
        assertFalse(SensorMessageValidator.isValid(""));
        assertFalse(SensorMessageValidator.isValid(null));
    }

    @Test
    void rejectsInvalidRoomIds() {
        assertFalse(SensorMessageValidator.isValid("SENSOR|b201|TEMP|36.8|1"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B20|TEMP|36.8|1"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|ROOM1|TEMP|36.8|1"));
    }

    @Test
    void rejectsTemperatureOutsideAllowedRange() {
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|-50.1|1"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|100.1|1"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|NaN|1"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|Infinity|1"));
    }

    @Test
    void rejectsInvalidSequenceNumbers() {
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8|0"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8|-1"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8|abc"));
        assertFalse(SensorMessageValidator.isValid("SENSOR|B201|TEMP|36.8|9223372036854775808"));
    }
}
