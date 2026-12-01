
package lk.ac.uom.campuspulse.udp;

public class SensorMessageValidator {

    private static final String ROOM_ID_PATTERN = "[A-Z][0-9]{3}";
    private static final String DECIMAL_PATTERN = "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)";
    private static final String SEQUENCE_PATTERN = "[0-9]+";

    public static boolean isValid(String message) {

        if (message == null || message.isBlank()) {
            return false;
        }

        String[] fields = message.split("\\|", -1);

        if (fields.length != 5) {
            return false;
        }

        if (!fields[0].equals("SENSOR")) {
            return false;
        }

        if (!fields[1].matches(ROOM_ID_PATTERN)) {
            return false;
        }

        if (!fields[2].equals("TEMP")) {
            return false;
        }

        if (!fields[3].matches(DECIMAL_PATTERN)
                || !fields[4].matches(SEQUENCE_PATTERN)) {
            return false;
        }

        try {
            double temperature = Double.parseDouble(fields[3]);

            if (!Double.isFinite(temperature)
                    || temperature < -50
                    || temperature > 100) {
                return false;
            }

            long sequence = Long.parseLong(fields[4]);

            if (sequence <= 0) {
                return false;
            }

        } catch (NumberFormatException e) {
            return false;
        }

        return true;
    }
}
