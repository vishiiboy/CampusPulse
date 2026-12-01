package lk.ac.uom.campuspulse.multicast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Small argument parser for the publisher and receiver mains.
 * Options are {@code --name value}. Everything else is positional.
 */
final class CommandLine {

    private final Map<String, String> options;
    private final List<String> positionals;

    private CommandLine(Map<String, String> options, List<String> positionals) {
        this.options = options;
        this.positionals = positionals;
    }

    static CommandLine parse(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        List<String> positionals = new ArrayList<>();
        String[] values = args == null ? new String[0] : args;
        for (int i = 0; i < values.length; i++) {
            String arg = values[i];
            if ("--help".equals(arg) || "-h".equals(arg)) {
                options.put("help", "true");
                continue;
            }
            if (arg.startsWith("--")) {
                String name = arg.substring(2);
                if (name.isBlank() || i + 1 >= values.length || values[i + 1].startsWith("--")) {
                    throw new IllegalArgumentException("Missing value for --" + name);
                }
                options.put(name, values[++i]);
                continue;
            }
            positionals.add(arg);
        }
        return new CommandLine(options, List.copyOf(positionals));
    }

    boolean help() {
        return options.containsKey("help");
    }

    Optional<String> option(String name) {
        return Optional.ofNullable(options.get(name));
    }

    List<String> positionals() {
        return positionals;
    }
}
