package com.elevators.sim;

import com.elevators.algorithms.DestinationControlAlgorithm;
import com.elevators.algorithms.ElevatorAllocator;
import com.elevators.algorithms.NearestCarAlgorithm;
import com.elevators.algorithms.ScanLookAlgorithm;
import com.elevators.algorithms.SectoringAlgorithm;
import com.elevators.hardware.Esp32RemoteAllocator;
import com.elevators.metrics.AlgorithmOutputStore;
import com.elevators.metrics.RunReportWriter;
import com.elevators.metrics.RunReportWriter.ActionEntry;
import com.elevators.model.ContractModels.BoardingTime;
import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingMetadata;
import com.elevators.model.ContractModels.BuildingType;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.ElevatorState;
import com.elevators.model.ContractModels.FloorList;
import com.elevators.model.ContractModels.FloorRange;
import com.elevators.model.ContractModels.Floors;
import com.elevators.model.ContractModels.OutputEvent;
import com.elevators.model.ContractModels.OutputRow;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;
import com.elevators.model.Kinematics;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.DefaultTableModel;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * Single-file Building Simulation Engine + Simple Java Swing Display (SPEC.md §7).
 *
 * Features:
 * - Strict CONTRACT.md JSON config parser (rejects unknown keys) and CSV I/O (requests.csv, output.csv)
 * - Built-in deterministic seeded request auto-generator when no requests.csv is supplied
 * - Startup algorithm selector (GUI launch dialog or CLI --algo flag)
 * - Exact discrete-event kinematics, doors, seeded normal boarding times, capacity & full-car retry
 * - Simple animated Java Swing building display + headless batch/comparison mode
 * - Automatic persistent performance logging keyed by building specifications + seed (performance_log.csv)
 */
public class BuildingSimulator {

    public static final double PASSENGER_WEIGHT_KG = 75.0;
    private static final String PERF_LOG_HEADER =
            "run_timestamp,config_file,config_sha256,building_name,building_type,floors_count,"
                    + "elevators_count,seed,requests_file,requests_count,algorithm,"
                    + "avg_wait_s,avg_travel_s,avg_total_s,p95_total_s,max_total_s,"
                    + "total_stops,full_car_retries";

    // =========================================================================
    // Algorithm Registry
    // =========================================================================

    public enum AlgoChoice {
        NEAREST("nearest", "1. Nearest Car with Direction"),
        SCAN("scan", "2. SCAN / LOOK (Directional Collective)"),
        SECTORING("sectoring", "3. Sectoring / Zoning"),
        DESTINATION("destination", "4. Destination Control"),
        ESP32("esp32", "5. ESP32 Remote (WiFi TCP)");

        public static String espHost = "192.168.1.100";
        public static int espPort = Esp32RemoteAllocator.DEFAULT_PORT;

        public final String cliKey;
        public final String label;

        AlgoChoice(String cliKey, String label) {
            this.cliKey = cliKey;
            this.label = label;
        }

        public static AlgoChoice[] localAlgorithms() {
            return new AlgoChoice[]{NEAREST, SCAN, SECTORING, DESTINATION};
        }

        public ElevatorAllocator create() {
            return switch (this) {
                case NEAREST -> new NearestCarAlgorithm();
                case SCAN -> new ScanLookAlgorithm();
                case SECTORING -> new SectoringAlgorithm();
                case DESTINATION -> new DestinationControlAlgorithm();
                case ESP32 -> new Esp32RemoteAllocator(espHost, espPort);
            };
        }

        public static AlgoChoice fromCli(String s) {
            if (s == null) return null;
            String norm = s.trim().toLowerCase(Locale.ROOT);
            for (AlgoChoice c : values()) {
                if (c.cliKey.equals(norm) || c.name().toLowerCase(Locale.ROOT).equals(norm)) {
                    return c;
                }
            }
            throw new IllegalArgumentException("Unknown algorithm '" + s
                    + "'. Use: nearest, scan, sectoring, destination, esp32, or all.");
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // =========================================================================
    // Main Entry Point (CLI + GUI Launch Selector)
    // =========================================================================

    public static void main(String[] args) throws Exception {
        String configPathStr = "config/example.config.json";
        String requestsPathStr = null;
        String outPathStr = "data/output.csv";
        String perfLogPathStr = "data/performance_log.csv";
        String algoArg = null;
        Integer seedOverride = null;
        boolean headless = false;
        int genCount = 100;
        double genDuration = 300.0;
        String genProfile = "auto";

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--config" -> configPathStr = args[++i];
                case "--requests" -> requestsPathStr = args[++i];
                case "--out" -> outPathStr = args[++i];
                case "--perf-log" -> perfLogPathStr = args[++i];
                case "--algo" -> algoArg = args[++i];
                case "--seed" -> seedOverride = Integer.parseInt(args[++i]);
                case "--esp-host" -> AlgoChoice.espHost = args[++i];
                case "--esp-port" -> AlgoChoice.espPort = Integer.parseInt(args[++i]);
                case "--count" -> genCount = Integer.parseInt(args[++i]);
                case "--duration" -> genDuration = Double.parseDouble(args[++i]);
                case "--profile" -> genProfile = args[++i];
                case "--headless" -> headless = true;
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> throw new IllegalArgumentException("Unknown flag: " + args[i]);
            }
        }

        if (headless) {
            Path configPath = Path.of(configPathStr);
            String rawJson = Files.readString(configPath, StandardCharsets.UTF_8);
            SimulationConfig config = ContractJsonParser.parseSimulationConfig(rawJson);
            if (seedOverride != null) {
                config = new SimulationConfig(seedOverride, config.building());
            }
            String configSha = sha256Prefix(rawJson);

            List<Request> requests;
            String reqLabel;
            if (requestsPathStr != null && Files.exists(Path.of(requestsPathStr))) {
                requests = CsvIO.readRequests(Path.of(requestsPathStr));
                reqLabel = requestsPathStr;
            } else {
                requests = generateRequests(config, genCount, genDuration, genProfile);
                Path autoReqPath = Path.of(requestsPathStr != null ? requestsPathStr : "data/requests.csv");
                CsvIO.writeRequests(autoReqPath, requests);
                reqLabel = autoReqPath.toString();
            }

            if (algoArg == null || algoArg.equalsIgnoreCase("all")) {
                System.out.printf(Locale.US, "%n=== Benchmark: %s (seed=%d, requests=%d) ===%n",
                        config.building().name(), config.seed(), requests.size());
                System.out.printf(Locale.US, "%-40s | %8s | %10s | %10s | %9s | %9s | %5s | %7s%n",
                        "Algorithm", "AvgWait", "AvgTravel", "AvgTotal", "P95Total", "MaxTotal", "Stops", "Retries");
                System.out.println("-".repeat(115));

                for (AlgoChoice choice : AlgoChoice.localAlgorithms()) {
                    SimulationEngine engine = new SimulationEngine(config, requests, choice.create());
                    engine.runToCompletion();
                    RunSummary summary = engine.computeSummary();
                    Path algoOut = Path.of("data/output_" + choice.cliKey + ".csv");
                    CsvIO.writeOutput(algoOut, engine.getOutputRows());
                    Path runReport = RunReportWriter.writeRunReport(
                            Path.of("data/logs"), configPathStr, configSha, config,
                            reqLabel + " (" + requests.size() + " reqs)",
                            choice.name(), choice.label, summary,
                            engine.getCars().values(), engine.getActionHistory());
                    appendPerformanceLog(Path.of(perfLogPathStr), configPathStr, configSha, config,
                            reqLabel, requests.size(), choice.name(), summary);
                    System.out.printf(Locale.US, "%-40s | %7.2fs | %9.2fs | %9.2fs | %8.2fs | %8.2fs | %5d | %7d%n",
                            choice.label, summary.avgWaitS, summary.avgTravelS, summary.avgTotalS,
                            summary.p95TotalS, summary.maxTotalS, summary.totalStops, summary.fullCarRetries);
                    System.out.println("   -> Run report: " + runReport);
                }
                System.out.println("\nLogged all runs to: " + perfLogPathStr);
            } else {
                AlgoChoice choice = AlgoChoice.fromCli(algoArg);
                SimulationEngine engine = new SimulationEngine(config, requests, choice.create());
                engine.runToCompletion();
                RunSummary summary = engine.computeSummary();
                CsvIO.writeOutput(Path.of(outPathStr), engine.getOutputRows());
                Path runReport = RunReportWriter.writeRunReport(
                        Path.of("data/logs"), configPathStr, configSha, config,
                        reqLabel + " (" + requests.size() + " reqs)",
                        choice.name(), choice.label, summary,
                        engine.getCars().values(), engine.getActionHistory());
                appendPerformanceLog(Path.of(perfLogPathStr), configPathStr, configSha, config,
                        reqLabel, requests.size(), choice.name(), summary);

                System.out.printf(Locale.US,
                        "Completed [%s] on %s (seed=%d): AvgWait=%.2fs, AvgTravel=%.2fs, AvgTotal=%.2fs, "
                                + "P95=%.2fs, Max=%.2fs, Stops=%d, Retries=%d%n",
                        choice.label, config.building().name(), config.seed(),
                        summary.avgWaitS, summary.avgTravelS, summary.avgTotalS,
                        summary.p95TotalS, summary.maxTotalS, summary.totalStops, summary.fullCarRetries);
                System.out.println("Detailed run report: " + runReport);
                System.out.println("Contract CSV output: " + outPathStr);
                System.out.println("Performance logged to: " + perfLogPathStr);
            }
            return;
        }

        // Interactive Swing GUI Mode
        final String initConfig = configPathStr;
        final String initReq = requestsPathStr;
        final String initOut = outPathStr;
        final String initPerf = perfLogPathStr;
        final AlgoChoice initAlgo = (algoArg != null && !algoArg.equalsIgnoreCase("all"))
                ? AlgoChoice.fromCli(algoArg) : null;
        final Integer initSeedOverride = seedOverride;
        final int initGenCount = genCount;
        final double initGenDuration = genDuration;
        final String initGenProfile = genProfile;

        SwingUtilities.invokeLater(() -> {
            LaunchSelection sel = showLaunchDialog(
                    initConfig, initReq, initAlgo, initGenCount, initGenDuration, initGenProfile);
            if (sel == null) {
                System.exit(0);
            }
            try {
                Path cfgPath = Path.of(sel.configPath);
                String rawJson = Files.readString(cfgPath, StandardCharsets.UTF_8);
                SimulationConfig config = ContractJsonParser.parseSimulationConfig(rawJson);
                if (initSeedOverride != null) {
                    config = new SimulationConfig(initSeedOverride, config.building());
                }
                String configSha = sha256Prefix(rawJson);

                List<Request> requests;
                String reqLabel;
                if (sel.autoGenerate || sel.requestsPath == null || sel.requestsPath.isBlank()) {
                    requests = generateRequests(config, sel.genCount, sel.genDuration, sel.genProfile);
                    Path autoPath = Path.of("data/requests.csv");
                    CsvIO.writeRequests(autoPath, requests);
                    reqLabel = autoPath + " (auto:" + sel.genProfile + ")";
                } else {
                    requests = CsvIO.readRequests(Path.of(sel.requestsPath));
                    reqLabel = sel.requestsPath;
                }

                SimulatorFrame frame = new SimulatorFrame(
                        config, sel.configPath, configSha, requests, reqLabel,
                        sel.algoChoice, Path.of(initOut), Path.of(initPerf));
                frame.setVisible(true);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(null,
                        "Failed to start simulation:\n" + ex.getMessage(),
                        "Startup Error", JOptionPane.ERROR_MESSAGE);
                ex.printStackTrace();
                System.exit(1);
            }
        });
    }

    private static void printUsage() {
        System.out.println("""
                Usage: java com.elevators.sim.BuildingSimulator [options]
                  --config <path>     SimulationConfig JSON (default: config/example.config.json)
                  --requests <path>   requests.csv input (auto-generated if omitted)
                  --algo <name>       nearest | scan | sectoring | destination | all
                  --seed <int>        Override seed from config JSON
                  --out <path>        output.csv path (default: data/output.csv)
                  --perf-log <path>   performance_log.csv path (default: data/performance_log.csv)
                  --count <N>         Auto-generated request count (default: 100)
                  --duration <sec>    Auto-generated time horizon in seconds (default: 300)
                  --profile <name>    auto | up_peak | down_peak | mixed | uniform
                  --headless          Run without Swing GUI
                """);
    }

    // =========================================================================
    // Startup Launch Dialog (Algorithm & Spec Selector)
    // =========================================================================

    private record LaunchSelection(
            String configPath,
            String requestsPath,
            boolean autoGenerate,
            int genCount,
            double genDuration,
            String genProfile,
            AlgoChoice algoChoice
    ) {}

    private static LaunchSelection showLaunchDialog(
            String defaultConfig, String defaultRequests, AlgoChoice preselected,
            int defaultCount, double defaultDuration, String defaultProfile) {

        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(5, 6, 5, 6);
        gbc.fill = GridBagConstraints.HORIZONTAL;

        JTextField cfgField = new JTextField(defaultConfig, 28);
        JButton cfgBrowse = new JButton("Browse...");
        cfgBrowse.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(".");
            if (fc.showOpenDialog(panel) == JFileChooser.APPROVE_OPTION) {
                cfgField.setText(fc.getSelectedFile().getPath());
            }
        });

        JComboBox<AlgoChoice> algoCombo = new JComboBox<>(AlgoChoice.values());
        if (preselected != null) {
            algoCombo.setSelectedItem(preselected);
        } else {
            algoCombo.setSelectedItem(AlgoChoice.DESTINATION);
        }

        JCheckBox autoGenCheck = new JCheckBox("Auto-generate seeded requests from config", defaultRequests == null);
        JTextField reqField = new JTextField(defaultRequests != null ? defaultRequests : "data/requests.csv", 28);
        JButton reqBrowse = new JButton("Browse...");
        reqBrowse.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(".");
            if (fc.showOpenDialog(panel) == JFileChooser.APPROVE_OPTION) {
                reqField.setText(fc.getSelectedFile().getPath());
            }
        });

        JSpinner countSpinner = new JSpinner(new SpinnerNumberModel(defaultCount, 1, 10000, 10));
        JSpinner durSpinner = new JSpinner(new SpinnerNumberModel(defaultDuration, 10.0, 86400.0, 30.0));
        JComboBox<String> profileCombo = new JComboBox<>(new String[]{"auto", "up_peak", "down_peak", "mixed", "uniform"});
        profileCombo.setSelectedItem(defaultProfile);

        Runnable syncFields = () -> {
            boolean auto = autoGenCheck.isSelected();
            reqField.setEnabled(!auto);
            reqBrowse.setEnabled(!auto);
            countSpinner.setEnabled(auto);
            durSpinner.setEnabled(auto);
            profileCombo.setEnabled(auto);
        };
        autoGenCheck.addActionListener(e -> syncFields.run());
        syncFields.run();

        int row = 0;
        gbc.gridx = 0; gbc.gridy = row; panel.add(new JLabel("Building Spec (JSON):"), gbc);
        gbc.gridx = 1; panel.add(cfgField, gbc);
        gbc.gridx = 2; panel.add(cfgBrowse, gbc);

        row++;
        gbc.gridx = 0; gbc.gridy = row; panel.add(new JLabel("Allocation Algorithm:"), gbc);
        gbc.gridx = 1; gbc.gridwidth = 2; panel.add(algoCombo, gbc);
        gbc.gridwidth = 1;

        row++;
        gbc.gridx = 0; gbc.gridy = row; gbc.gridwidth = 3; panel.add(autoGenCheck, gbc);
        gbc.gridwidth = 1;

        row++;
        gbc.gridx = 0; gbc.gridy = row; panel.add(new JLabel("Requests CSV:"), gbc);
        gbc.gridx = 1; panel.add(reqField, gbc);
        gbc.gridx = 2; panel.add(reqBrowse, gbc);

        row++;
        gbc.gridx = 0; gbc.gridy = row; panel.add(new JLabel("Auto-Gen Count / Sec:"), gbc);
        JPanel genRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        genRow.add(countSpinner);
        genRow.add(new JLabel("reqs over"));
        genRow.add(durSpinner);
        genRow.add(new JLabel("s  Profile:"));
        genRow.add(profileCombo);
        gbc.gridx = 1; gbc.gridwidth = 2; panel.add(genRow, gbc);

        int res = JOptionPane.showConfirmDialog(
                null, panel, "Launch Smart Elevator Simulation",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (res != JOptionPane.OK_OPTION) {
            return null;
        }
        return new LaunchSelection(
                cfgField.getText().trim(),
                reqField.getText().trim(),
                autoGenCheck.isSelected(),
                ((Number) countSpinner.getValue()).intValue(),
                ((Number) durSpinner.getValue()).doubleValue(),
                (String) profileCombo.getSelectedItem(),
                (AlgoChoice) algoCombo.getSelectedItem()
        );
    }

    // =========================================================================
    // Discrete-Event Simulation Engine
    // =========================================================================

    public enum CarStatus { IDLE, MOVING, DOOR_OPENING, BOARDING, DOOR_CLOSING }

    public record RunSummary(
            int totalRequests,
            int completedRequests,
            double avgWaitS,
            double avgTravelS,
            double avgTotalS,
            double p95TotalS,
            double maxTotalS,
            int totalStops,
            int fullCarRetries
    ) {}

    public static final class PassengerRecord {
        public final Request request;
        public final String assignedElevatorId;
        public double pickupTime = -1;
        public double dropoffTime = -1;

        PassengerRecord(Request request, String assignedElevatorId) {
            this.request = request;
            this.assignedElevatorId = assignedElevatorId;
        }
    }

    public static final class CarRuntime {
        public final Elevator spec;
        public CarStatus status = CarStatus.IDLE;
        public int lastReportedFloor;
        public double tripStartFloor;
        public double tripTargetFloor;
        public double tripStartTime;
        public double tripDuration;
        public int direction = 0; // +1 UP, -1 DOWN, 0 IDLE
        public int totalStops = 0;

        public final List<PassengerRecord> waitingAssigned = new ArrayList<>();
        public final List<PassengerRecord> onboard = new ArrayList<>();
        public List<Integer> queue = new ArrayList<>();

        CarRuntime(Elevator spec) {
            this.spec = spec;
            this.lastReportedFloor = spec.initialFloor();
            this.tripStartFloor = spec.initialFloor();
            this.tripTargetFloor = spec.initialFloor();
        }

        public double currentFractionalFloor(double now) {
            if (status != CarStatus.MOVING) {
                return lastReportedFloor;
            }
            return Kinematics.floorAtTime(
                    tripStartFloor, tripTargetFloor, now - tripStartTime,
                    spec.maxSpeedFloorsPerS(), spec.accelerationFloorsPerS2());
        }

        public double currentLoadKg() {
            return onboard.size() * PASSENGER_WEIGHT_KG;
        }

        public boolean isFull() {
            return onboard.size() >= spec.maxPersons()
                    || (currentLoadKg() + PASSENGER_WEIGHT_KG) > spec.maxWeightKg();
        }

        public ElevatorState toElevatorState(double now) {
            return new ElevatorState(
                    spec.id(), now, lastReportedFloor,
                    List.copyOf(queue), onboard.size(), currentLoadKg());
        }
    }

    private enum EventKind { REQUEST_ARRIVAL, FLOOR_PASS, ARRIVE_STOP, DOORS_OPENED, BOARDING_DONE, DOORS_CLOSED }

    private static final class SimEvent implements Comparable<SimEvent> {
        final double timeS;
        final long seq;
        final EventKind kind;
        final String elevatorId;
        final int floor;
        final Request request;

        SimEvent(double timeS, long seq, EventKind kind, String elevatorId, int floor, Request request) {
            this.timeS = timeS;
            this.seq = seq;
            this.kind = kind;
            this.elevatorId = elevatorId;
            this.floor = floor;
            this.request = request;
        }

        @Override
        public int compareTo(SimEvent o) {
            int cmp = Double.compare(this.timeS, o.timeS);
            return cmp != 0 ? cmp : Long.compare(this.seq, o.seq);
        }
    }

    public static final class SimulationEngine {
        private final SimulationConfig config;
        private final ElevatorAllocator allocator;
        private final Random rng;
        private final PriorityQueue<SimEvent> events = new PriorityQueue<>();
        private final Map<String, CarRuntime> cars = new LinkedHashMap<>();
        private final List<OutputRow> outputRows = new ArrayList<>();
        private final List<ActionEntry> actionHistory = new ArrayList<>();
        private final List<PassengerRecord> allPassengers = new ArrayList<>();
        private final Map<String, Integer> retryCounts = new HashMap<>();
        private final List<String> recentLog = new ArrayList<>();

        private long nextSeq = 0;
        private double currentTime = 0.0;
        private int fullCarRetries = 0;
        private int initialRequestCount;

        public SimulationEngine(SimulationConfig config, List<Request> requests, ElevatorAllocator allocator) {
            ContractValidator.validateConfig(config);
            this.config = config;
            this.allocator = allocator;
            this.rng = new Random(config.seed());
            this.initialRequestCount = requests.size();

            this.allocator.initialize(config);
            for (Elevator e : config.building().elevators()) {
                cars.put(e.id(), new CarRuntime(e));
            }
            for (Request r : requests) {
                ContractValidator.validateRequest(r, config);
                schedule(r.timeS(), EventKind.REQUEST_ARRIVAL, null, r.src(), r);
            }
        }

        private void schedule(double timeS, EventKind kind, String elevatorId, int floor, Request request) {
            events.add(new SimEvent(timeS, nextSeq++, kind, elevatorId, floor, request));
        }

        public boolean isFinished() {
            return events.isEmpty();
        }

        public double getCurrentTime() {
            return currentTime;
        }

        public double peekNextEventTime() {
            return events.isEmpty() ? currentTime : events.peek().timeS;
        }

        public Map<String, CarRuntime> getCars() {
            return Collections.unmodifiableMap(cars);
        }

        public List<OutputRow> getOutputRows() {
            return Collections.unmodifiableList(outputRows);
        }

        public List<ActionEntry> getActionHistory() {
            return Collections.unmodifiableList(actionHistory);
        }

        private void recordAction(double timeS, CarRuntime car, String action, int floor, String details) {
            actionHistory.add(new ActionEntry(
                    timeS, car.spec.id(), action, floor,
                    car.onboard.size(), car.spec.maxPersons(), details));
        }

        public List<String> getRecentLog() {
            return Collections.unmodifiableList(recentLog);
        }

        public int getAssignedCount() {
            return allPassengers.size();
        }

        public int getInTransitCount() {
            int c = 0;
            for (CarRuntime car : cars.values()) {
                c += car.onboard.size();
            }
            return c;
        }

        public int getCompletedCount() {
            int c = 0;
            for (PassengerRecord p : allPassengers) {
                if (p.dropoffTime >= 0) c++;
            }
            return c;
        }

        public Map<Integer, Integer> getWaitingCountsByFloor() {
            Map<Integer, Integer> map = new HashMap<>();
            for (CarRuntime car : cars.values()) {
                for (PassengerRecord p : car.waitingAssigned) {
                    map.merge(p.request.src(), 1, Integer::sum);
                }
            }
            return map;
        }

        public void runToCompletion() {
            while (!events.isEmpty()) {
                stepNextEvent();
            }
        }

        public void advanceTo(double targetTime) {
            while (!events.isEmpty() && events.peek().timeS <= targetTime) {
                stepNextEvent();
            }
            if (!events.isEmpty()) {
                currentTime = Math.max(currentTime, targetTime);
            }
        }

        public void stepNextEvent() {
            SimEvent ev = events.poll();
            if (ev == null) return;
            currentTime = ev.timeS;

            switch (ev.kind) {
                case REQUEST_ARRIVAL -> handleRequestArrival(ev.request);
                case FLOOR_PASS -> handleFloorPass(ev.elevatorId, ev.floor);
                case ARRIVE_STOP -> handleArriveStop(ev.elevatorId, ev.floor);
                case DOORS_OPENED -> handleDoorsOpened(ev.elevatorId, ev.floor);
                case BOARDING_DONE -> handleBoardingDone(ev.elevatorId);
                case DOORS_CLOSED -> handleDoorsClosed(ev.elevatorId);
            }
        }

        private void handleRequestArrival(Request req) {
            Response resp = allocator.allocate(req);
            ContractValidator.validateResponse(resp, req, config);

            CarRuntime car = cars.get(resp.elevatorId());
            PassengerRecord rec = new PassengerRecord(req, car.spec.id());
            allPassengers.add(rec);
            car.waitingAssigned.add(rec);

            logEvent(req.requestId(), currentTime, req.src(), req.dst(), car.spec.id(), OutputEvent.ASSIGN, req.src());
            recordAction(currentTime, car, "ASSIGN", req.src(),
                    String.format(Locale.US, "%s assigned (floor %d -> %d)", req.requestId(), req.src(), req.dst()));
            rebuildLookQueue(car);
            allocator.onStateUpdate(car.toElevatorState(currentTime));

            if (car.status == CarStatus.IDLE) {
                dispatchNextAction(car);
            }
        }

        private void handleFloorPass(String elevatorId, int passedFloor) {
            CarRuntime car = cars.get(elevatorId);
            if (car.status == CarStatus.MOVING) {
                car.lastReportedFloor = passedFloor;
                recordAction(currentTime, car, "FLOOR_PASS", passedFloor,
                        String.format(Locale.US, "Passing floor %d (heading to %d)", passedFloor, (int) Math.round(car.tripTargetFloor)));
                allocator.onStateUpdate(car.toElevatorState(currentTime));
            }
        }

        private void handleArriveStop(String elevatorId, int floor) {
            CarRuntime car = cars.get(elevatorId);
            car.lastReportedFloor = floor;
            car.tripStartFloor = floor;
            car.tripTargetFloor = floor;
            car.status = CarStatus.DOOR_OPENING;
            car.totalStops++;
            recordAction(currentTime, car, "ARRIVE", floor,
                    String.format(Locale.US, "Arrived at floor %d; opening doors (%.2fs)", floor, car.spec.doorOpenS()));
            rebuildLookQueue(car);
            allocator.onStateUpdate(car.toElevatorState(currentTime));
            schedule(currentTime + car.spec.doorOpenS(), EventKind.DOORS_OPENED, elevatorId, floor, null);
        }

        private void handleDoorsOpened(String elevatorId, int floor) {
            CarRuntime car = cars.get(elevatorId);
            double tOpen = currentTime;
            int activityCount = 0;

            recordAction(tOpen, car, "DOOR_OPENED", floor, "Doors fully open");

            // 1. Alight onboard passengers whose dst == floor
            List<PassengerRecord> stillOnboard = new ArrayList<>();
            for (PassengerRecord p : car.onboard) {
                if (p.request.dst() == floor) {
                    p.dropoffTime = tOpen;
                    logEvent(p.request.requestId(), tOpen, p.request.src(), p.request.dst(),
                            elevatorId, OutputEvent.DROPOFF, floor);
                    recordAction(tOpen, car, "DROPOFF", floor,
                            String.format(Locale.US, "%s exited (wait=%.2fs, travel=%.2fs, total=%.2fs)",
                                    p.request.requestId(), p.pickupTime - p.request.timeS(),
                                    tOpen - p.pickupTime, tOpen - p.request.timeS()));
                    activityCount++;
                } else {
                    stillOnboard.add(p);
                }
            }
            car.onboard.clear();
            car.onboard.addAll(stillOnboard);

            // 2. Board waiting assigned passengers at src == floor (FIFO)
            List<PassengerRecord> remainingWaiting = new ArrayList<>();
            List<Request> retriesToIssue = new ArrayList<>();
            for (PassengerRecord p : car.waitingAssigned) {
                if (p.request.src() == floor) {
                    if (!car.isFull()) {
                        p.pickupTime = tOpen;
                        car.onboard.add(p);
                        logEvent(p.request.requestId(), tOpen, p.request.src(), p.request.dst(),
                                elevatorId, OutputEvent.PICKUP, floor);
                        recordAction(tOpen, car, "PICKUP", floor,
                                String.format(Locale.US, "%s boarded -> dst %d (wait=%.2fs)",
                                        p.request.requestId(), p.request.dst(), tOpen - p.request.timeS()));
                        activityCount++;
                    } else {
                        // Full car: passenger re-issues a new Request with a new request_id (CONTRACT.md §9)
                        fullCarRetries++;
                        String baseId = p.request.requestId().replaceAll("_retry\\d+$", "");
                        int n = retryCounts.merge(baseId, 1, Integer::sum);
                        String retryId = baseId + "_retry" + n;
                        recordAction(tOpen, car, "FULL_RETRY", floor,
                                String.format(Locale.US, "%s could not board (car full) -> re-issued as %s",
                                        p.request.requestId(), retryId));
                        retriesToIssue.add(new Request(retryId, tOpen, p.request.src(), p.request.dst()));
                    }
                } else {
                    remainingWaiting.add(p);
                }
            }
            car.waitingAssigned.clear();
            car.waitingAssigned.addAll(remainingWaiting);

            // Sample seeded normal boarding/alighting durations
            double boardingTotal = 0.0;
            BoardingTime bt = car.spec.boardingTimeS();
            for (int i = 0; i < activityCount; i++) {
                double sample = bt.mean() + rng.nextGaussian() * bt.std();
                boardingTotal += Math.max(bt.min(), sample);
            }

            car.status = CarStatus.BOARDING;
            recordAction(tOpen, car, "BOARDING", floor,
                    String.format(Locale.US, "%d passenger movement(s), duration=%.2fs", activityCount, boardingTotal));
            rebuildLookQueue(car);
            allocator.onStateUpdate(car.toElevatorState(tOpen));
            schedule(tOpen + boardingTotal, EventKind.BOARDING_DONE, elevatorId, floor, null);

            // Immediately schedule any full-car retry requests at tOpen
            for (Request retry : retriesToIssue) {
                schedule(tOpen, EventKind.REQUEST_ARRIVAL, null, retry.src(), retry);
            }
        }

        private void handleBoardingDone(String elevatorId) {
            CarRuntime car = cars.get(elevatorId);
            car.status = CarStatus.DOOR_CLOSING;
            recordAction(currentTime, car, "DOOR_CLOSING", car.lastReportedFloor,
                    String.format(Locale.US, "Closing doors (%.2fs)", car.spec.doorCloseS()));
            schedule(currentTime + car.spec.doorCloseS(), EventKind.DOORS_CLOSED, elevatorId, car.lastReportedFloor, null);
        }

        private void handleDoorsClosed(String elevatorId) {
            CarRuntime car = cars.get(elevatorId);
            rebuildLookQueue(car);
            recordAction(currentTime, car, "DOOR_CLOSED", car.lastReportedFloor,
                    "Doors closed; queue=" + car.queue);
            dispatchNextAction(car);
        }

        private void dispatchNextAction(CarRuntime car) {
            rebuildLookQueue(car);
            if (car.queue.isEmpty()) {
                car.status = CarStatus.IDLE;
                car.direction = 0;
                recordAction(currentTime, car, "IDLE", car.lastReportedFloor, "Queue empty; waiting for calls");
                allocator.onStateUpdate(car.toElevatorState(currentTime));
                return;
            }

            int nextStop = car.queue.get(0);
            if (nextStop == car.lastReportedFloor) {
                // Passenger waiting or alighting at current floor
                car.status = CarStatus.DOOR_OPENING;
                car.totalStops++;
                recordAction(currentTime, car, "DOOR_OPENING", car.lastReportedFloor,
                        String.format(Locale.US, "Opening doors at current floor %d (%.2fs)",
                                car.lastReportedFloor, car.spec.doorOpenS()));
                allocator.onStateUpdate(car.toElevatorState(currentTime));
                schedule(currentTime + car.spec.doorOpenS(), EventKind.DOORS_OPENED,
                        car.spec.id(), car.lastReportedFloor, null);
                return;
            }

            // Start moving toward nextStop
            car.status = CarStatus.MOVING;
            car.tripStartFloor = car.lastReportedFloor;
            car.tripTargetFloor = nextStop;
            car.tripStartTime = currentTime;
            car.direction = Integer.compare(nextStop, car.lastReportedFloor);
            car.tripDuration = Kinematics.travelTime(car.lastReportedFloor, nextStop, car.spec);
            recordAction(currentTime, car, "MOVE_START", car.lastReportedFloor,
                    String.format(Locale.US, "Moving %s from floor %d -> %d (eta=%.2fs, queue=%s)",
                            car.direction > 0 ? "UP" : "DOWN", car.lastReportedFloor, nextStop,
                            car.tripDuration, car.queue));

            // Schedule intermediate integer floor crossing notifications
            int step = car.direction;
            int totalDist = Math.abs(nextStop - car.lastReportedFloor);
            for (int f = car.lastReportedFloor + step; f != nextStop; f += step) {
                int covered = Math.abs(f - car.lastReportedFloor);
                double approxPassTime = currentTime + car.tripDuration * ((double) covered / totalDist);
                schedule(approxPassTime, EventKind.FLOOR_PASS, car.spec.id(), f, null);
            }

            schedule(currentTime + car.tripDuration, EventKind.ARRIVE_STOP, car.spec.id(), nextStop, null);
            allocator.onStateUpdate(car.toElevatorState(currentTime));
        }

        private void rebuildLookQueue(CarRuntime car) {
            TreeSet<Integer> targets = new TreeSet<>();
            for (PassengerRecord p : car.onboard) {
                targets.add(p.request.dst());
            }
            // Only visit pickup floors if the car has room (or has no onboard passengers to drop off first)
            if (!car.isFull() || car.onboard.isEmpty()) {
                for (PassengerRecord p : car.waitingAssigned) {
                    targets.add(p.request.src());
                }
            }
            if (targets.isEmpty()) {
                car.queue = new ArrayList<>();
                return;
            }

            int cur = car.lastReportedFloor;
            int dir = car.direction;
            if (dir == 0) {
                int nearest = targets.stream()
                        .min(Comparator.comparingInt((Integer f) -> Math.abs(f - cur))
                                .thenComparingInt(Integer::intValue))
                        .orElse(cur);
                dir = Integer.compare(nearest, cur);
                if (dir == 0) dir = 1;
            }

            List<Integer> ahead = new ArrayList<>();
            List<Integer> behind = new ArrayList<>();
            for (int f : targets) {
                if (dir >= 0) {
                    if (f >= cur) ahead.add(f);
                    else behind.add(f);
                } else {
                    if (f <= cur) ahead.add(f);
                    else behind.add(f);
                }
            }
            if (dir >= 0) {
                ahead.sort(Comparator.naturalOrder());
                behind.sort(Comparator.reverseOrder());
            } else {
                ahead.sort(Comparator.reverseOrder());
                behind.sort(Comparator.naturalOrder());
            }

            List<Integer> q = new ArrayList<>(ahead.size() + behind.size());
            q.addAll(ahead);
            q.addAll(behind);
            car.queue = q;
        }

        private void logEvent(String reqId, double timeS, int src, int dst,
                              String elevatorId, OutputEvent event, int floor) {
            outputRows.add(new OutputRow(reqId, timeS, src, dst, elevatorId, event, floor));
            String line = String.format(Locale.US, "[%6.2fs] %-7s %-4s %s (%d -> %d) @ floor %d",
                    timeS, event.name(), reqId, elevatorId, src, dst, floor);
            recentLog.add(line);
            if (recentLog.size() > 300) {
                recentLog.remove(0);
            }
        }

        public RunSummary computeSummary() {
            List<Double> waits = new ArrayList<>();
            List<Double> travels = new ArrayList<>();
            List<Double> totals = new ArrayList<>();

            for (PassengerRecord p : allPassengers) {
                if (p.pickupTime >= 0 && p.dropoffTime >= 0) {
                    double w = p.pickupTime - p.request.timeS();
                    double tr = p.dropoffTime - p.pickupTime;
                    double tot = p.dropoffTime - p.request.timeS();
                    waits.add(w);
                    travels.add(tr);
                    totals.add(tot);
                }
            }

            Collections.sort(totals);
            double avgWait = mean(waits);
            double avgTravel = mean(travels);
            double avgTotal = mean(totals);
            double p95 = totals.isEmpty() ? 0.0
                    : totals.get(Math.min(totals.size() - 1, (int) Math.ceil(0.95 * totals.size()) - 1));
            double maxTot = totals.isEmpty() ? 0.0 : totals.get(totals.size() - 1);
            int totalStops = cars.values().stream().mapToInt(c -> c.totalStops).sum();

            return new RunSummary(
                    initialRequestCount, totals.size(),
                    avgWait, avgTravel, avgTotal, p95, maxTot,
                    totalStops, fullCarRetries);
        }

        private static double mean(List<Double> vals) {
            if (vals.isEmpty()) return 0.0;
            double sum = 0.0;
            for (double v : vals) sum += v;
            return sum / vals.size();
        }
    }

    // =========================================================================
    // Simple Java Swing Display (SPEC.md §7.3)
    // =========================================================================

    private static final class SimulatorFrame extends JFrame {
        private final SimulationConfig config;
        private final String configPathStr;
        private final String configSha;
        private final List<Request> requests;
        private final String requestsLabel;
        private final Path outCsvPath;
        private final Path perfLogPath;

        private AlgoChoice activeAlgo;
        private SimulationEngine engine;
        private boolean loggedCurrentRun = false;

        private final JComboBox<AlgoChoice> algoSelector;
        private final JButton playPauseBtn;
        private final JLabel clockLabel;
        private final JComboBox<String> speedCombo;
        private final BuildingCanvas canvas;
        private final JLabel statsLabel;
        private final JTextArea eventLogArea;
        private final Timer swingTimer;

        private double speedMultiplier = 5.0;
        private boolean maxSpeed = false;

        SimulatorFrame(SimulationConfig config, String configPathStr, String configSha,
                       List<Request> requests, String requestsLabel,
                       AlgoChoice initialAlgo, Path outCsvPath, Path perfLogPath) {
            super("Smart Elevator Simulator — " + config.building().name() + " (seed=" + config.seed() + ")");
            this.config = config;
            this.configPathStr = configPathStr;
            this.configSha = configSha;
            this.requests = requests;
            this.requestsLabel = requestsLabel;
            this.activeAlgo = initialAlgo;
            this.outCsvPath = outCsvPath;
            this.perfLogPath = perfLogPath;

            this.engine = new SimulationEngine(config, requests, initialAlgo.create());

            setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            setSize(1120, 740);
            setLocationRelativeTo(null);
            setLayout(new BorderLayout(8, 8));

            // 1. Top Control Bar
            JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
            topBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY));

            algoSelector = new JComboBox<>(AlgoChoice.values());
            algoSelector.setSelectedItem(initialAlgo);
            algoSelector.addActionListener(e -> {
                AlgoChoice picked = (AlgoChoice) algoSelector.getSelectedItem();
                if (picked != null && picked != activeAlgo) {
                    activeAlgo = picked;
                    resetSimulation();
                }
            });

            playPauseBtn = new JButton("Play");
            JButton stepBtn = new JButton("Step");
            JButton resetBtn = new JButton("Reset");
            JButton compareAllBtn = new JButton("Run All & Compare");
            speedCombo = new JComboBox<>(new String[]{"1x", "2x", "5x", "20x", "Max"});
            speedCombo.setSelectedItem("5x");
            speedCombo.addActionListener(e -> updateSpeed());

            clockLabel = new JLabel("t = 000.0 s");
            clockLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, 14));

            topBar.add(new JLabel("Algorithm:"));
            topBar.add(algoSelector);
            topBar.add(playPauseBtn);
            topBar.add(stepBtn);
            topBar.add(resetBtn);
            topBar.add(new JLabel("Speed:"));
            topBar.add(speedCombo);
            topBar.add(compareAllBtn);
            topBar.add(Box.createHorizontalStrut(12));
            topBar.add(clockLabel);
            add(topBar, BorderLayout.NORTH);

            // 2. Center Building Canvas
            canvas = new BuildingCanvas();

            // 3. Right Live Metrics & Log Panel
            JPanel rightPanel = new JPanel(new BorderLayout(6, 6));
            rightPanel.setPreferredSize(new Dimension(350, 600));
            rightPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            statsLabel = new JLabel();
            statsLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            statsLabel.setBorder(BorderFactory.createTitledBorder("Live Metrics"));
            rightPanel.add(statsLabel, BorderLayout.NORTH);

            eventLogArea = new JTextArea();
            eventLogArea.setEditable(false);
            eventLogArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            JScrollPane logScroll = new JScrollPane(eventLogArea);
            logScroll.setBorder(BorderFactory.createTitledBorder("Recent Events (ASSIGN / PICKUP / DROPOFF)"));
            rightPanel.add(logScroll, BorderLayout.CENTER);

            JButton viewPerfBtn = new JButton("View Performance Log");
            viewPerfBtn.addActionListener(e -> showPerformanceLogDialog());
            rightPanel.add(viewPerfBtn, BorderLayout.SOUTH);

            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, rightPanel);
            split.setResizeWeight(0.68);
            add(split, BorderLayout.CENTER);

            // 30 FPS Animation Timer
            swingTimer = new Timer(33, e -> onTick());

            playPauseBtn.addActionListener(e -> togglePlayPause());
            stepBtn.addActionListener(e -> {
                swingTimer.stop();
                playPauseBtn.setText("Play");
                if (!engine.isFinished()) {
                    engine.stepNextEvent();
                    checkCompletionAndLog();
                    refreshUI();
                }
            });
            resetBtn.addActionListener(e -> resetSimulation());
            compareAllBtn.addActionListener(e -> runAllAndCompare());

            refreshUI();
        }

        private void updateSpeed() {
            String sel = (String) speedCombo.getSelectedItem();
            if ("Max".equals(sel)) {
                maxSpeed = true;
            } else {
                maxSpeed = false;
                speedMultiplier = Double.parseDouble(sel.replace("x", ""));
            }
        }

        private void togglePlayPause() {
            if (swingTimer.isRunning()) {
                swingTimer.stop();
                playPauseBtn.setText("Play");
            } else {
                if (engine.isFinished()) {
                    resetSimulation();
                }
                swingTimer.start();
                playPauseBtn.setText("Pause");
            }
        }

        private void resetSimulation() {
            swingTimer.stop();
            playPauseBtn.setText("Play");
            this.engine = new SimulationEngine(config, requests, activeAlgo.create());
            this.loggedCurrentRun = false;
            refreshUI();
        }

        private void onTick() {
            if (engine.isFinished()) {
                swingTimer.stop();
                playPauseBtn.setText("Play");
                checkCompletionAndLog();
                refreshUI();
                return;
            }
            if (maxSpeed) {
                engine.runToCompletion();
            } else {
                double dt = 0.033 * speedMultiplier;
                engine.advanceTo(engine.getCurrentTime() + dt);
            }
            checkCompletionAndLog();
            refreshUI();
        }

        private void checkCompletionAndLog() {
            if (engine.isFinished() && !loggedCurrentRun) {
                loggedCurrentRun = true;
                try {
                    CsvIO.writeOutput(outCsvPath, engine.getOutputRows());
                    RunSummary s = engine.computeSummary();
                    RunReportWriter.writeRunReport(
                            Path.of("data/logs"), configPathStr, configSha, config,
                            requestsLabel + " (" + requests.size() + " reqs)",
                            activeAlgo.name(), activeAlgo.label, s,
                            engine.getCars().values(), engine.getActionHistory());
                    appendPerformanceLog(perfLogPath, configPathStr, configSha, config,
                            requestsLabel, requests.size(), activeAlgo.name(), s);
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(this, "Error saving output/log: " + ex.getMessage());
                }
            }
        }

        private void runAllAndCompare() {
            swingTimer.stop();
            playPauseBtn.setText("Play");

            String[] cols = {"Algorithm", "Avg Wait (s)", "Avg Travel (s)", "Avg Total (s)",
                    "P95 Total (s)", "Max Total (s)", "Stops", "Retries"};
            DefaultTableModel model = new DefaultTableModel(cols, 0);

            for (AlgoChoice choice : AlgoChoice.values()) {
                SimulationEngine batch = new SimulationEngine(config, requests, choice.create());
                batch.runToCompletion();
                RunSummary s = batch.computeSummary();
                try {
                    CsvIO.writeOutput(Path.of("data/output_" + choice.cliKey + ".csv"), batch.getOutputRows());
                    RunReportWriter.writeRunReport(
                            Path.of("data/logs"), configPathStr, configSha, config,
                            requestsLabel + " (" + requests.size() + " reqs)",
                            choice.name(), choice.label, s,
                            batch.getCars().values(), batch.getActionHistory());
                    appendPerformanceLog(perfLogPath, configPathStr, configSha, config,
                            requestsLabel, requests.size(), choice.name(), s);
                } catch (IOException ex) {
                    ex.printStackTrace();
                }
                model.addRow(new Object[]{
                        choice.label,
                        String.format(Locale.US, "%.2f", s.avgWaitS),
                        String.format(Locale.US, "%.2f", s.avgTravelS),
                        String.format(Locale.US, "%.2f", s.avgTotalS),
                        String.format(Locale.US, "%.2f", s.p95TotalS),
                        String.format(Locale.US, "%.2f", s.maxTotalS),
                        s.totalStops,
                        s.fullCarRetries
                });
            }

            JTable table = new JTable(model);
            table.setFillsViewportHeight(true);
            JDialog dlg = new JDialog(this, "Comparison — " + config.building().name()
                    + " (seed=" + config.seed() + ", reqs=" + requests.size() + ")", true);
            dlg.setSize(760, 220);
            dlg.setLocationRelativeTo(this);
            dlg.add(new JScrollPane(table));
            dlg.setVisible(true);
        }

        private void showPerformanceLogDialog() {
            if (!Files.exists(perfLogPath)) {
                JOptionPane.showMessageDialog(this, "No performance log entries yet (" + perfLogPath + ").");
                return;
            }
            try {
                List<String> lines = Files.readAllLines(perfLogPath, StandardCharsets.UTF_8);
                if (lines.isEmpty()) return;
                String[] headers = lines.get(0).split(",");
                DefaultTableModel model = new DefaultTableModel(headers, 0);
                for (int i = 1; i < lines.size(); i++) {
                    if (!lines.get(i).isBlank()) {
                        model.addRow(lines.get(i).split(",", -1));
                    }
                }
                JTable table = new JTable(model);
                table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
                JDialog dlg = new JDialog(this, "Performance Log (" + perfLogPath + ")", false);
                dlg.setSize(960, 400);
                dlg.setLocationRelativeTo(this);
                dlg.add(new JScrollPane(table));
                dlg.setVisible(true);
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, "Failed to read log: " + ex.getMessage());
            }
        }

        private void refreshUI() {
            clockLabel.setText(String.format(Locale.US, "t = %6.1f s", engine.getCurrentTime()));
            RunSummary s = engine.computeSummary();
            statsLabel.setText(String.format(Locale.US,
                    "<html>"
                            + "Building: <b>%s</b> (seed=%d)<br>"
                            + "Algorithm: <b>%s</b><br>"
                            + "Assigned: %d | In Transit: %d | Done: %d / %d<br>"
                            + "Avg Wait:   <b>%.2f s</b><br>"
                            + "Avg Travel: <b>%.2f s</b><br>"
                            + "Avg Total:  <b>%.2f s</b> (P95: %.2f s)<br>"
                            + "Total Stops: %d | Full Retries: %d%s"
                            + "</html>",
                    config.building().name(), config.seed(),
                    activeAlgo.label,
                    engine.getAssignedCount(), engine.getInTransitCount(),
                    s.completedRequests, s.totalRequests,
                    s.avgWaitS, s.avgTravelS, s.avgTotalS, s.p95TotalS,
                    s.totalStops, s.fullCarRetries,
                    engine.isFinished() ? "<br><font color='green'><b>COMPLETED (logged)</b></font>" : ""
            ));

            List<String> log = engine.getRecentLog();
            int start = Math.max(0, log.size() - 40);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < log.size(); i++) {
                sb.append(log.get(i)).append('\n');
            }
            eventLogArea.setText(sb.toString());
            canvas.repaint();
        }

        private final class BuildingCanvas extends JPanel {
            BuildingCanvas() {
                setBackground(new Color(248, 250, 252));
            }

            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g;
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                int minF = config.building().floors().minFloor();
                int maxF = config.building().floors().maxFloor();
                int floorCount = (maxF - minF) + 1;
                Integer lobby = config.building().metadata() != null
                        ? config.building().metadata().lobbyFloor() : 0;

                int topPad = 36;
                int bottomPad = 24;
                int leftMargin = 115;
                int rightMargin = 24;
                int availH = Math.max(100, getHeight() - topPad - bottomPad);
                double floorH = (double) availH / floorCount;

                List<CarRuntime> carList = new ArrayList<>(engine.getCars().values());
                int shafts = carList.size();
                int availW = Math.max(120, getWidth() - leftMargin - rightMargin);
                int shaftW = Math.min(130, Math.max(68, availW / Math.max(1, shafts)));
                int shaftGap = 14;

                Map<Integer, Integer> waitingByFloor = engine.getWaitingCountsByFloor();

                // Draw floor lines, labels, and waiting passenger badges
                g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(10, Math.min(13, (int) floorH - 4))));
                FontMetrics fm = g2.getFontMetrics();

                for (int f = minF; f <= maxF; f++) {
                    int yBottom = (int) Math.round(topPad + (maxF - f + 1) * floorH);
                    int yTop = (int) Math.round(topPad + (maxF - f) * floorH);

                    if (lobby != null && f == lobby) {
                        g2.setColor(new Color(254, 249, 195));
                        g2.fillRect(0, yTop, getWidth(), Math.max(1, yBottom - yTop));
                    }

                    g2.setColor(new Color(220, 224, 230));
                    g2.drawLine(0, yBottom, getWidth(), yBottom);

                    g2.setColor(new Color(51, 65, 85));
                    String fLabel = (lobby != null && f == lobby) ? ("F" + f + " (L)") : ("F" + f);
                    g2.drawString(fLabel, 10, yBottom - Math.max(3, (int) (floorH - fm.getAscent()) / 2));

                    int wCount = waitingByFloor.getOrDefault(f, 0);
                    if (wCount > 0) {
                        g2.setColor(new Color(220, 38, 38));
                        g2.drawString("● " + wCount, 62, yBottom - Math.max(3, (int) (floorH - fm.getAscent()) / 2));
                    }
                }

                // Draw shafts and animated elevator cabins
                double now = engine.getCurrentTime();
                for (int i = 0; i < shafts; i++) {
                    CarRuntime car = carList.get(i);
                    int x = leftMargin + i * (shaftW + shaftGap);

                    // Header label
                    g2.setColor(new Color(15, 23, 42));
                    g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
                    g2.drawString(car.spec.id(), x + shaftW / 2 - 10, topPad - 10);

                    // Shaft outline & non-serviced floor shading
                    for (int f = minF; f <= maxF; f++) {
                        int yTop = (int) Math.round(topPad + (maxF - f) * floorH);
                        int h = Math.max(1, (int) Math.round(floorH));
                        if (!car.spec.floors().contains(f)) {
                            g2.setColor(new Color(226, 232, 240));
                            g2.fillRect(x, yTop, shaftW, h);
                        }
                    }
                    g2.setColor(new Color(148, 163, 184));
                    g2.drawRect(x, topPad, shaftW, availH);

                    // Animated cabin rectangle
                    double fracFloor = car.currentFractionalFloor(now);
                    int carH = Math.max(16, (int) Math.round(floorH) - 2);
                    int carY = (int) Math.round(topPad + (maxF - fracFloor) * floorH) + 1;

                    Color fill = switch (car.status) {
                        case IDLE -> new Color(148, 163, 184);
                        case MOVING -> new Color(59, 130, 246);
                        case DOOR_OPENING, BOARDING -> new Color(34, 197, 94);
                        case DOOR_CLOSING -> new Color(245, 158, 11);
                    };
                    g2.setColor(fill);
                    g2.fillRoundRect(x + 3, carY, shaftW - 6, carH, 6, 6);

                    if (car.isFull()) {
                        g2.setColor(Color.RED);
                        g2.setStroke(new BasicStroke(2.5f));
                        g2.drawRoundRect(x + 3, carY, shaftW - 6, carH, 6, 6);
                        g2.setStroke(new BasicStroke(1f));
                    }

                    String arrow = car.direction > 0 ? "▲" : (car.direction < 0 ? "▼" : "•");
                    String text = String.format("%s [%d/%d] %s",
                            car.spec.id(), car.onboard.size(), car.spec.maxPersons(), arrow);
                    g2.setColor(Color.WHITE);
                    g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(9, Math.min(11, carH - 4))));
                    g2.drawString(text, x + 7, carY + carH / 2 + 4);
                }
            }
        }
    }

    // =========================================================================
    // Seeded Request Auto-Generator (SPEC.md §8)
    // =========================================================================

    public static List<Request> generateRequests(
            SimulationConfig config, int count, double durationS, String profile) {
        ContractValidator.validateConfig(config);
        Random rng = new Random(config.seed());
        Building building = config.building();
        int lobby = (building.metadata() != null && building.metadata().lobbyFloor() != null)
                ? building.metadata().lobbyFloor()
                : (building.floors().contains(0) ? 0 : building.floors().minFloor());

        String effectiveProfile = profile;
        if (effectiveProfile == null || effectiveProfile.equalsIgnoreCase("auto")) {
            BuildingType bt = building.metadata() != null ? building.metadata().buildingType() : null;
            effectiveProfile = (bt == BuildingType.OFFICE) ? "up_peak" : "mixed";
        }

        List<Integer> allFloors = new ArrayList<>(building.floors().toSortedSet());
        List<Integer> nonLobby = allFloors.stream().filter(f -> f != lobby).toList();

        // Precompute valid (src, dst) pairs served by at least one elevator
        List<int[]> fromLobbyPairs = new ArrayList<>();
        List<int[]> toLobbyPairs = new ArrayList<>();
        List<int[]> interFloorPairs = new ArrayList<>();
        List<int[]> allValidPairs = new ArrayList<>();

        for (int src : allFloors) {
            for (int dst : allFloors) {
                if (src == dst) continue;
                boolean reachable = building.elevators().stream().anyMatch(e -> e.serves(src, dst));
                if (!reachable) continue;
                int[] pair = new int[]{src, dst};
                allValidPairs.add(pair);
                if (src == lobby) fromLobbyPairs.add(pair);
                else if (dst == lobby) toLobbyPairs.add(pair);
                else interFloorPairs.add(pair);
            }
        }

        // Exponential inter-arrival times scaled to durationS
        double[] rawTimes = new double[count];
        double sum = 0.0;
        for (int i = 0; i < count; i++) {
            double u = Math.max(1e-9, 1.0 - rng.nextDouble());
            sum += -Math.log(u);
            rawTimes[i] = sum;
        }
        double scale = sum > 0 ? (durationS / sum) : 1.0;

        List<Request> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double t = Math.round(rawTimes[i] * scale * 100.0) / 100.0;
            int[] pair = pickPair(rng, effectiveProfile, fromLobbyPairs, toLobbyPairs, interFloorPairs, allValidPairs);
            result.add(new Request("R" + (i + 1), t, pair[0], pair[1]));
        }

        result.sort(Comparator.comparingDouble(Request::timeS).thenComparing(Request::requestId));
        return result;
    }

    private static int[] pickPair(Random rng, String profile,
                                  List<int[]> fromLobby, List<int[]> toLobby,
                                  List<int[]> interFloor, List<int[]> allValid) {
        double r = rng.nextDouble();
        List<int[]> pool = switch (profile.toLowerCase(Locale.ROOT)) {
            case "up_peak" -> r < 0.80 ? fromLobby : (r < 0.90 ? toLobby : interFloor);
            case "down_peak" -> r < 0.80 ? toLobby : (r < 0.90 ? fromLobby : interFloor);
            case "mixed", "inter_floor" -> r < 0.30 ? fromLobby : (r < 0.60 ? toLobby : interFloor);
            default -> allValid;
        };
        if (pool.isEmpty()) pool = allValid;
        return pool.get(rng.nextInt(pool.size()));
    }

    // =========================================================================
    // CSV I/O & Persistent Performance Logger (SPEC.md §7.4 & CONTRACT.md §11-12)
    // =========================================================================

    public static void appendPerformanceLog(
            Path perfLogPath, String configFile, String configSha, SimulationConfig config,
            String requestsFile, int requestsCount, String algorithm, RunSummary s) throws IOException {
        if (perfLogPath.getParent() != null) {
            Files.createDirectories(perfLogPath.getParent());
        }
        boolean writeHeader = !Files.exists(perfLogPath) || Files.size(perfLogPath) == 0;
        Building b = config.building();
        String bType = (b.metadata() != null && b.metadata().buildingType() != null)
                ? b.metadata().buildingType().jsonValue() : "unspecified";

        String row = String.format(Locale.US,
                "%s,%s,%s,%s,%s,%d,%d,%d,%s,%d,%s,%.3f,%.3f,%.3f,%.3f,%.3f,%d,%d%n",
                LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                sanitizeCsv(configFile),
                configSha,
                sanitizeCsv(b.name()),
                bType,
                b.floors().count(),
                b.elevators().size(),
                config.seed(),
                sanitizeCsv(requestsFile),
                requestsCount,
                algorithm,
                s.avgWaitS, s.avgTravelS, s.avgTotalS, s.p95TotalS, s.maxTotalS,
                s.totalStops, s.fullCarRetries);

        try (BufferedWriter w = Files.newBufferedWriter(perfLogPath, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            if (writeHeader) {
                w.write(PERF_LOG_HEADER);
                w.newLine();
            }
            w.write(row);
        }
        // Automatically update the algorithm-separated summary and per-algorithm log folders
        Path parentDir = perfLogPath.getParent();
        Path groupedOut = (parentDir != null)
                ? parentDir.resolve("simulation_outputs_by_algorithm.md")
                : AlgorithmOutputStore.DEFAULT_GROUPED_OUTPUT;
        Path logsRootDir = (parentDir != null)
                ? parentDir.resolve("logs")
                : AlgorithmOutputStore.DEFAULT_LOGS_DIR;
        AlgorithmOutputStore.rebuildFromPerformanceLog(perfLogPath, groupedOut);
        AlgorithmOutputStore.splitPerformanceLogByAlgorithm(perfLogPath, logsRootDir);
    }

    private static String sanitizeCsv(String s) {
        return s == null ? "" : s.replace(",", "_").replace("\n", " ").replace("\r", "");
    }

    private static String sha256Prefix(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "00000000";
        }
    }

    public static final class CsvIO {
        public static List<Request> readRequests(Path path) throws IOException {
            List<Request> list = new ArrayList<>();
            try (BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                String header = br.readLine();
                if (header == null || !header.trim().equals("request_id,time_s,src,dst")) {
                    throw new IllegalArgumentException("Invalid requests.csv header: " + header);
                }
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isBlank()) continue;
                    String[] p = line.split(",");
                    if (p.length != 4) {
                        throw new IllegalArgumentException("Invalid requests.csv row: " + line);
                    }
                    list.add(new Request(
                            p[0].trim(),
                            Double.parseDouble(p[1].trim()),
                            Integer.parseInt(p[2].trim()),
                            Integer.parseInt(p[3].trim())));
                }
            }
            list.sort(Comparator.comparingDouble(Request::timeS).thenComparing(Request::requestId));
            return list;
        }

        public static void writeRequests(Path path, List<Request> requests) throws IOException {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            try (BufferedWriter bw = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                bw.write("request_id,time_s,src,dst\n");
                for (Request r : requests) {
                    bw.write(String.format(Locale.US, "%s,%.2f,%d,%d%n",
                            r.requestId(), r.timeS(), r.src(), r.dst()));
                }
            }
        }

        public static void writeOutput(Path path, List<OutputRow> rows) throws IOException {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            try (BufferedWriter bw = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                bw.write("request_id,time_s,src,dst,elevator_id,event,floor\n");
                for (OutputRow r : rows) {
                    bw.write(String.format(Locale.US, "%s,%.2f,%d,%d,%s,%s,%d%n",
                            r.requestId(), r.timeS(), r.src(), r.dst(),
                            r.elevatorId(), r.event().name(), r.floor()));
                }
            }
        }
    }

    // =========================================================================
    // Strict Zero-Dependency JSON Parser for CONTRACT.md SimulationConfig
    // =========================================================================

    public static final class ContractJsonParser {
        private final String src;
        private int pos = 0;

        private ContractJsonParser(String src) {
            this.src = src;
        }

        public static SimulationConfig parseSimulationConfig(String json) {
            ContractJsonParser p = new ContractJsonParser(json);
            Object root = p.parseValue();
            p.skipWs();
            if (p.pos != p.src.length()) {
                throw new IllegalArgumentException("Trailing content in JSON at offset " + p.pos);
            }
            Map<String, Object> obj = asObject(root, "SimulationConfig");
            checkAllowedKeys(obj, Set.of("seed", "building"), "SimulationConfig");
            int seed = reqInt(obj, "seed", "SimulationConfig");
            Building building = parseBuilding(asObject(req(obj, "building", "SimulationConfig"), "Building"));
            SimulationConfig cfg = new SimulationConfig(seed, building);
            ContractValidator.validateConfig(cfg);
            return cfg;
        }

        private static Building parseBuilding(Map<String, Object> obj) {
            checkAllowedKeys(obj, Set.of("name", "address", "floors", "metadata", "elevators"), "Building");
            String name = reqString(obj, "name", "Building");
            String address = optString(obj, "address", "Building");
            Floors floors = parseFloors(req(obj, "floors", "Building"), "Building.floors");
            BuildingMetadata meta = obj.containsKey("metadata")
                    ? parseMetadata(asObject(obj.get("metadata"), "BuildingMetadata")) : null;
            List<Object> elevArr = asArray(req(obj, "elevators", "Building"), "Building.elevators");
            List<Elevator> elevators = new ArrayList<>();
            for (Object item : elevArr) {
                elevators.add(parseElevator(asObject(item, "Elevator")));
            }
            return new Building(name, address, floors, meta, elevators);
        }

        private static BuildingMetadata parseMetadata(Map<String, Object> obj) {
            checkAllowedKeys(obj, Set.of("building_type", "lobby_floor", "occupants", "timezone", "notes"), "BuildingMetadata");
            BuildingType type = obj.containsKey("building_type")
                    ? BuildingType.fromJson(reqString(obj, "building_type", "BuildingMetadata")) : null;
            Integer lobby = obj.containsKey("lobby_floor") ? reqInt(obj, "lobby_floor", "BuildingMetadata") : null;
            Integer occupants = obj.containsKey("occupants") ? reqInt(obj, "occupants", "BuildingMetadata") : null;
            String tz = optString(obj, "timezone", "BuildingMetadata");
            String notes = optString(obj, "notes", "BuildingMetadata");
            return new BuildingMetadata(type, lobby, occupants, tz, notes);
        }

        private static Elevator parseElevator(Map<String, Object> obj) {
            checkAllowedKeys(obj, Set.of(
                    "id", "floors", "initial_floor", "max_weight_kg", "max_persons",
                    "door_open_s", "door_close_s", "max_speed_floors_per_s",
                    "acceleration_floors_per_s2", "boarding_time_s"), "Elevator");
            String id = reqString(obj, "id", "Elevator");
            Floors floors = parseFloors(req(obj, "floors", "Elevator"), "Elevator.floors");
            int initFloor = reqInt(obj, "initial_floor", "Elevator");
            double maxWeight = reqDouble(obj, "max_weight_kg", "Elevator");
            int maxPersons = reqInt(obj, "max_persons", "Elevator");
            double doorOpen = reqDouble(obj, "door_open_s", "Elevator");
            double doorClose = reqDouble(obj, "door_close_s", "Elevator");
            double maxSpeed = reqDouble(obj, "max_speed_floors_per_s", "Elevator");
            double accel = reqDouble(obj, "acceleration_floors_per_s2", "Elevator");
            Map<String, Object> btObj = asObject(req(obj, "boarding_time_s", "Elevator"), "boarding_time_s");
            checkAllowedKeys(btObj, Set.of("mean", "std", "min"), "boarding_time_s");
            BoardingTime bt = new BoardingTime(
                    reqDouble(btObj, "mean", "boarding_time_s"),
                    reqDouble(btObj, "std", "boarding_time_s"),
                    reqDouble(btObj, "min", "boarding_time_s"));
            return new Elevator(id, floors, initFloor, maxWeight, maxPersons,
                    doorOpen, doorClose, maxSpeed, accel, bt);
        }

        private static Floors parseFloors(Object val, String ctx) {
            if (val instanceof Map<?, ?>) {
                Map<String, Object> obj = asObject(val, ctx);
                checkAllowedKeys(obj, Set.of("min", "max"), ctx);
                return new FloorRange(reqInt(obj, "min", ctx), reqInt(obj, "max", ctx));
            } else if (val instanceof List<?>) {
                List<Object> arr = asArray(val, ctx);
                List<Integer> list = new ArrayList<>(arr.size());
                for (Object item : arr) {
                    list.add(toExactInt(item, ctx));
                }
                return new FloorList(list);
            }
            throw new IllegalArgumentException(ctx + " must be {\"min\",\"max\"} or an integer array");
        }

        private static void checkAllowedKeys(Map<String, Object> obj, Set<String> allowed, String ctx) {
            for (String key : obj.keySet()) {
                if (!allowed.contains(key)) {
                    throw new IllegalArgumentException(
                            "Unknown property '" + key + "' in " + ctx + " (additionalProperties: false)");
                }
            }
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> asObject(Object v, String ctx) {
            if (!(v instanceof Map<?, ?>)) throw new IllegalArgumentException(ctx + " must be a JSON object");
            return (Map<String, Object>) v;
        }

        @SuppressWarnings("unchecked")
        private static List<Object> asArray(Object v, String ctx) {
            if (!(v instanceof List<?>)) throw new IllegalArgumentException(ctx + " must be a JSON array");
            return (List<Object>) v;
        }

        private static Object req(Map<String, Object> obj, String key, String ctx) {
            if (!obj.containsKey(key) || obj.get(key) == null) {
                throw new IllegalArgumentException("Missing required field '" + key + "' in " + ctx);
            }
            return obj.get(key);
        }

        private static String reqString(Map<String, Object> obj, String key, String ctx) {
            Object v = req(obj, key, ctx);
            if (!(v instanceof String s)) throw new IllegalArgumentException(ctx + "." + key + " must be string");
            return s;
        }

        private static String optString(Map<String, Object> obj, String key, String ctx) {
            if (!obj.containsKey(key) || obj.get(key) == null) return null;
            return reqString(obj, key, ctx);
        }

        private static int reqInt(Map<String, Object> obj, String key, String ctx) {
            return toExactInt(req(obj, key, ctx), ctx + "." + key);
        }

        private static int toExactInt(Object v, String ctx) {
            if (v instanceof Number n) {
                double d = n.doubleValue();
                if (d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return (int) d;
                }
            }
            throw new IllegalArgumentException(ctx + " must be an integer, got: " + v);
        }

        private static double reqDouble(Map<String, Object> obj, String key, String ctx) {
            Object v = req(obj, key, ctx);
            if (!(v instanceof Number n)) throw new IllegalArgumentException(ctx + "." + key + " must be number");
            return n.doubleValue();
        }

        // Recursive-descent JSON tokenizer
        private Object parseValue() {
            skipWs();
            if (pos >= src.length()) throw new IllegalArgumentException("Unexpected end of JSON");
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) { pos++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos >= src.length() || src.charAt(pos++) != ':') {
                    throw new IllegalArgumentException("Expected ':' at offset " + pos);
                }
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek(',')) { pos++; continue; }
                if (peek('}')) { pos++; break; }
                throw new IllegalArgumentException("Expected ',' or '}' at offset " + pos);
            }
            return map;
        }

        private List<Object> parseArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) { pos++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) { pos++; continue; }
                if (peek(']')) { pos++; break; }
                throw new IllegalArgumentException("Expected ',' or ']' at offset " + pos);
            }
            return list;
        }

        private String parseString() {
            if (pos >= src.length() || src.charAt(pos++) != '"') {
                throw new IllegalArgumentException("Expected '\"' at offset " + pos);
            }
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            String hex = src.substring(pos, pos + 4);
                            sb.append((char) Integer.parseInt(hex, 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid escape \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            String num = src.substring(start, pos);
            return isFloat ? Double.parseDouble(num) : Long.parseLong(num);
        }

        private void expect(String lit) {
            if (!src.startsWith(lit, pos)) {
                throw new IllegalArgumentException("Expected '" + lit + "' at offset " + pos);
            }
            pos += lit.length();
        }

        private boolean peek(char c) {
            return pos < src.length() && src.charAt(pos) == c;
        }

        private void skipWs() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
        }
    }
}
