package com.elevators;

import com.elevators.sim.BuildingSimulator;
import com.elevators.sim.BuildingSimulator.AlgoChoice;
import com.elevators.sim.InteractiveTerminalSimulator;
import com.elevators.sim.LiveTerminalSimulator;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * All-in-one interactive launcher for the Smart Elevator Allocation System.
 * Lets the user choose the simulation mode, allocation algorithm, building config,
 * and traffic profile from a single menu.
 */
public class Launcher {

    private static final BufferedReader IN =
            new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));

    public static void main(String[] args) throws Exception {
        System.out.println("============================================================");
        System.out.println("        SMART ELEVATOR ALLOCATION SYSTEM - LAUNCHER         ");
        System.out.println("============================================================");
        System.out.println();

        // 1. Select Simulation Mode
        System.out.println("Select Simulation Mode:");
        System.out.println("  1) Visual Desktop GUI Simulator (Java Swing)");
        System.out.println("  2) Live Active Terminal Simulator (real-time continuous random stream)");
        System.out.println("  3) Interactive Manual Terminal Simulator (type '1,8' to add requests)");
        System.out.println("  4) Fast Headless Simulation (single algorithm -> output.csv)");
        System.out.println("  5) Fast Headless Benchmark (compare all 4 algorithms)");
        int mode = promptInt("Enter simulation mode [1-5]", 1, 5, 3);
        System.out.println();

        // 2. Select Building Config JSON
        String configPath = promptString("Building config JSON path", "config/example.config.json");
        while (!Files.exists(Path.of(configPath))) {
            System.out.println("  File not found: " + configPath);
            configPath = promptString("Building config JSON path", "config/example.config.json");
        }
        System.out.println();

        // 2b. Optional Seed Override (config seed, random seed in scope, or custom seed)
        Integer seedOverride = null;
        System.out.println("Seed Option:");
        System.out.println("  1) Use seed from config JSON");
        System.out.println("  2) Override with a random seed in a range (min..max)");
        System.out.println("  3) Enter a custom seed manually");
        int seedChoice = promptInt("Enter seed option [1-3]", 1, 3, 1);
        if (seedChoice == 2) {
            int minSeed = promptInt("Random seed min", Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1, 1);
            int maxSeed = promptInt("Random seed max", minSeed, Integer.MAX_VALUE - 1, Math.max(minSeed, 100000));
            seedOverride = ThreadLocalRandom.current().nextInt(minSeed, maxSeed + 1);
            System.out.println("  -> Generated random seed: " + seedOverride);
        } else if (seedChoice == 3) {
            seedOverride = promptInt("Enter custom seed", Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1, 42);
            System.out.println("  -> Using custom seed: " + seedOverride);
        }
        System.out.println();

        // 3. Select Allocation Algorithm (unless mode 5 runs all 4 local algorithms)
        AlgoChoice algo = null;
        String espHost = null;
        Integer espPort = null;
        if (mode != 5) {
            System.out.println("Select Allocation Algorithm:");
            AlgoChoice[] algos = AlgoChoice.values();
            for (int i = 0; i < algos.length; i++) {
                System.out.printf("  %d) %s%n", i + 1, algos[i].label);
            }
            int algoIdx = promptInt("Enter algorithm [1-" + algos.length + "]", 1, algos.length, 4) - 1;
            algo = algos[algoIdx];
            if (algo == AlgoChoice.ESP32) {
                espHost = promptString("ESP32 IP address (from Arduino Serial Monitor)", AlgoChoice.espHost);
                espPort = promptInt("ESP32 TCP port", 1, 65535, AlgoChoice.espPort);
            }
            System.out.println();
        }

        // 4. Select Traffic Profile (not needed for manual-only mode 3 unless desired)
        String profile = "auto";
        if (mode != 3) {
            String[] profiles = {"auto", "up_peak", "down_peak", "mixed", "uniform"};
            System.out.println("Select Traffic Profile:");
            System.out.println("  1) auto      (infer from building_type in config)");
            System.out.println("  2) up_peak   (morning rush: 80% lobby -> upper floors)");
            System.out.println("  3) down_peak (evening rush: 80% upper floors -> lobby)");
            System.out.println("  4) mixed     (balanced lobby + inter-floor)");
            System.out.println("  5) uniform   (uniformly random valid floor pairs)");
            profile = profiles[promptInt("Enter profile [1-5]", 1, 5, 1) - 1];
            System.out.println();
        }

        // 5. Mode-specific parameters & launch
        switch (mode) {
            case 1 -> {
                // Visual Swing GUI
                int count = promptInt("Number of seeded requests to generate", 1, 10000, 100);
                double duration = promptDouble("Request time horizon (seconds)", 10.0, 86400.0, 300.0);
                List<String> simArgs = new ArrayList<>(List.of(
                        "--config", configPath,
                        "--algo", algo.cliKey,
                        "--count", String.valueOf(count),
                        "--duration", String.valueOf(duration),
                        "--profile", profile
                ));
                appendSeedArg(simArgs, seedOverride);
                appendEspArgs(simArgs, espHost, espPort);
                System.out.println("\nLaunching Visual Swing GUI with [" + algo.label + "]...");
                BuildingSimulator.main(simArgs.toArray(new String[0]));
            }
            case 2 -> {
                // Live Active Terminal Simulator
                double speed = promptDouble("Simulation speed multiplier (1.0 = real-time)", 0.1, 100.0, 1.0);
                double rate = promptDouble("Random passenger arrival rate (requests/min)", 0.5, 300.0, 12.0);
                double maxSec = promptDouble("Max simulated seconds (0 = run continuously until Ctrl+C)", 0.0, 86400.0, 0.0);
                List<String> termArgs = new ArrayList<>(List.of(
                        "--config", configPath,
                        "--algo", algo.cliKey,
                        "--speed", String.valueOf(speed),
                        "--rate", String.valueOf(rate),
                        "--profile", profile
                ));
                appendSeedArg(termArgs, seedOverride);
                appendEspArgs(termArgs, espHost, espPort);
                if (maxSec > 0) {
                    termArgs.add("--max-seconds");
                    termArgs.add(String.valueOf(maxSec));
                }
                System.out.println("\nLaunching Live Terminal Simulator with [" + algo.label + "]...");
                LiveTerminalSimulator.main(termArgs.toArray(new String[0]));
            }
            case 3 -> {
                // Interactive Manual Terminal Simulator
                double speed = promptDouble("Simulation speed multiplier (1.0 = real-time)", 0.1, 100.0, 1.0);
                List<String> manualArgs = new ArrayList<>(List.of(
                        "--config", configPath,
                        "--algo", algo.cliKey,
                        "--speed", String.valueOf(speed)
                ));
                appendSeedArg(manualArgs, seedOverride);
                appendEspArgs(manualArgs, espHost, espPort);
                System.out.println("\nLaunching Interactive Manual Simulator with [" + algo.label + "]...");
                InteractiveTerminalSimulator.main(manualArgs.toArray(new String[0]));
            }
            case 4 -> {
                // Fast Headless Single Algorithm
                int count = promptInt("Number of seeded requests", 1, 10000, 200);
                double duration = promptDouble("Request time horizon (seconds)", 10.0, 86400.0, 600.0);
                String outCsv = promptString("Output CSV path", "data/output_" + algo.cliKey + ".csv");
                List<String> simArgs = new ArrayList<>(List.of(
                        "--config", configPath,
                        "--algo", algo.cliKey,
                        "--count", String.valueOf(count),
                        "--duration", String.valueOf(duration),
                        "--profile", profile,
                        "--out", outCsv,
                        "--headless"
                ));
                appendSeedArg(simArgs, seedOverride);
                appendEspArgs(simArgs, espHost, espPort);
                BuildingSimulator.main(simArgs.toArray(new String[0]));
            }
            case 5 -> {
                // Fast Headless Compare All 4
                int count = promptInt("Number of seeded requests", 1, 10000, 200);
                double duration = promptDouble("Request time horizon (seconds)", 10.0, 86400.0, 600.0);
                List<String> simArgs = new ArrayList<>(List.of(
                        "--config", configPath,
                        "--algo", "all",
                        "--count", String.valueOf(count),
                        "--duration", String.valueOf(duration),
                        "--profile", profile,
                        "--headless"
                ));
                appendSeedArg(simArgs, seedOverride);
                BuildingSimulator.main(simArgs.toArray(new String[0]));
            }
        }
    }

    private static void appendSeedArg(List<String> args, Integer seedOverride) {
        if (seedOverride != null) {
            args.add("--seed");
            args.add(String.valueOf(seedOverride));
        }
    }

    private static void appendEspArgs(List<String> args, String espHost, Integer espPort) {
        if (espHost != null) {
            args.add("--esp-host");
            args.add(espHost);
        }
        if (espPort != null) {
            args.add("--esp-port");
            args.add(String.valueOf(espPort));
        }
    }

    private static String promptString(String label, String defaultValue) throws Exception {
        System.out.print(label + " [" + defaultValue + "]: ");
        String line = IN.readLine();
        if (line == null || line.isBlank()) {
            return defaultValue;
        }
        return line.trim();
    }

    private static int promptInt(String label, int min, int max, int defaultValue) throws Exception {
        while (true) {
            System.out.print(label + " (default " + defaultValue + "): ");
            String line = IN.readLine();
            if (line == null || line.isBlank()) {
                return defaultValue;
            }
            try {
                int val = Integer.parseInt(line.trim());
                if (val >= min && val <= max) {
                    return val;
                }
            } catch (NumberFormatException ignored) {}
            System.out.println("  Please enter an integer between " + min + " and " + max + ".");
        }
    }

    private static double promptDouble(String label, double min, double max, double defaultValue) throws Exception {
        while (true) {
            System.out.print(label + " (default " + defaultValue + "): ");
            String line = IN.readLine();
            if (line == null || line.isBlank()) {
                return defaultValue;
            }
            try {
                double val = Double.parseDouble(line.trim());
                if (val >= min && val <= max) {
                    return val;
                }
            } catch (NumberFormatException ignored) {}
            System.out.println("  Please enter a number between " + min + " and " + max + ".");
        }
    }
}
