package com.elevators.sim;

import com.elevators.algorithms.ElevatorAllocator;
import com.elevators.metrics.RunReportWriter;
import com.elevators.metrics.RunReportWriter.ActionEntry;
import com.elevators.model.ContractModels.BoardingTime;
import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingType;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.OutputEvent;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;
import com.elevators.model.Kinematics;
import com.elevators.sim.BuildingSimulator.AlgoChoice;
import com.elevators.sim.BuildingSimulator.CarRuntime;
import com.elevators.sim.BuildingSimulator.CarStatus;
import com.elevators.sim.BuildingSimulator.ContractJsonParser;
import com.elevators.sim.BuildingSimulator.PassengerRecord;
import com.elevators.sim.BuildingSimulator.RunSummary;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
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
import java.util.TreeSet;

/**
 * Interactive Manual-Input Terminal Simulator.
 *
 * Runs the building simulation in real-time (1.0x by default) while letting the user
 * manually inject passenger requests directly from the terminal by typing "src,dst"
 * (e.g., "1,8" for a passenger going from floor 1 to floor 8).
 *
 * Commands:
 *   <src>,<dst>   Add a new request from floor <src> to floor <dst> (e.g. 1,8 or 0,15)
 *   status / ""   Show elevator status table + ASCII building view + live metrics
 *   step <sec>    Advance simulation immediately by <sec> seconds
 *   speed <mult>  Set real-time speed multiplier (e.g. speed 2.0)
 *   pause/resume  Pause or resume real-time progression
 *   auto on|off   Toggle optional seeded random background arrivals
 *   help          Show command list
 *   quit / exit   Stop, print summary, and write run report + performance log
 */
public class InteractiveTerminalSimulator {

    public static void main(String[] args) throws Exception {
        String configPathStr = "config/example.config.json";
        String algoArg = null;
        Integer seedOverride = null;
        double speed = 1.0;
        boolean autoRandom = false;
        double ratePerMin = 6.0;
        String profile = "auto";
        String perfLogPath = "data/performance_log.csv";
        boolean openViewer = true;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--config" -> configPathStr = args[++i];
                case "--algo" -> algoArg = args[++i];
                case "--seed" -> seedOverride = Integer.parseInt(args[++i]);
                case "--esp-host" -> AlgoChoice.espHost = args[++i];
                case "--esp-port" -> AlgoChoice.espPort = Integer.parseInt(args[++i]);
                case "--speed" -> speed = Double.parseDouble(args[++i]);
                case "--auto-random" -> autoRandom = true;
                case "--rate" -> ratePerMin = Double.parseDouble(args[++i]);
                case "--profile" -> profile = args[++i];
                case "--perf-log" -> perfLogPath = args[++i];
                case "--no-viewer" -> openViewer = false;
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> throw new IllegalArgumentException("Unknown flag: " + args[i]);
            }
        }

        Path cfgPath = Path.of(configPathStr);
        String rawJson = Files.readString(cfgPath, StandardCharsets.UTF_8);
        SimulationConfig config = ContractJsonParser.parseSimulationConfig(rawJson);
        if (seedOverride != null) {
            config = new SimulationConfig(seedOverride, config.building());
        }
        String configSha = sha256Prefix(rawJson);

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        AlgoChoice algoChoice = (algoArg != null) ? AlgoChoice.fromCli(algoArg) : promptAlgorithmChoice(in);

        InteractiveEngine engine = new InteractiveEngine(config, algoChoice.create(), ratePerMin, profile, autoRandom);
        final Object lock = new Object();
        final boolean[] running = {true};
        final boolean[] paused = {false};
        final double[] speedRef = {speed};

        final SimulationConfig finalConfig = config;
        final Path liveStateFile = LiveBuildingViewer.DEFAULT_STATE_FILE;
        final List<String> recentFeed = new ArrayList<>();

        Runnable publishLiveFrame = () -> {
            String note = "Interactive Manual (Auto-Random: " + (engine.isAutoRandom() ? "ON" : "OFF") + ")";
            String frame = LiveBuildingViewer.renderBuildingFrame(
                    finalConfig, algoChoice, engine.getCurrentTime(), speedRef[0], paused[0],
                    note, engine.getCars().values(), engine.getWaitingCountsByFloor(),
                    engine.computeSummary(), engine.getWaitingCount(), engine.getInTransitCount(),
                    recentFeed);
            LiveBuildingViewer.writeLiveFrame(liveStateFile, frame);
        };

        // Write initial frame and launch separate Building Display terminal window
        synchronized (lock) {
            publishLiveFrame.run();
        }
        if (openViewer) {
            LiveBuildingViewer.launchViewerTerminal(liveStateFile);
        }

        // Background real-time ticker thread
        Thread ticker = new Thread(() -> {
            long lastNs = System.nanoTime();
            while (running[0]) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    break;
                }
                long nowNs = System.nanoTime();
                double realDt = (nowNs - lastNs) / 1_000_000_000.0;
                lastNs = nowNs;

                synchronized (lock) {
                    if (!paused[0]) {
                        List<String> newEvents = engine.advanceTo(engine.getCurrentTime() + realDt * speedRef[0]);
                        for (String ev : newEvents) {
                            recentFeed.add(ev);
                            if (recentFeed.size() > 30) recentFeed.remove(0);
                            System.out.println("\n  " + ev);
                        }
                        publishLiveFrame.run();
                        if (!newEvents.isEmpty()) {
                            System.out.print("> ");
                            System.out.flush();
                        }
                    }
                }
            }
        }, "elevator-realtime-ticker");
        ticker.setDaemon(true);
        ticker.start();

        System.out.println();
        System.out.println("============================================================================");
        System.out.printf(Locale.US, "  INTERACTIVE ELEVATOR SIMULATOR - %s (seed=%d)%n",
                config.building().name(), config.seed());
        System.out.printf(Locale.US, "  Algorithm: %s | Floors: %d..%d | Speed: %.1fx | Auto-Random: %s%n",
                algoChoice.label, config.building().floors().minFloor(),
                config.building().floors().maxFloor(), speed, autoRandom ? "ON" : "OFF");
        System.out.println("============================================================================");
        printHelp();

        synchronized (lock) {
            printStatus(engine, config, algoChoice, speedRef[0], paused[0]);
        }

        // Main command loop
        while (true) {
            System.out.print("> ");
            System.out.flush();
            String line = in.readLine();
            if (line == null) {
                break; // EOF
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.equalsIgnoreCase("status") || trimmed.equalsIgnoreCase("s")) {
                synchronized (lock) {
                    printStatus(engine, config, algoChoice, speedRef[0], paused[0]);
                }
                continue;
            }

            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.equals("quit") || lower.equals("exit") || lower.equals("q")) {
                break;
            }
            if (lower.equals("help") || lower.equals("h") || lower.equals("?")) {
                printHelp();
                continue;
            }
            if (lower.equals("pause")) {
                synchronized (lock) {
                    paused[0] = true;
                    System.out.printf(Locale.US, "Paused at t=%.2fs.%n", engine.getCurrentTime());
                }
                continue;
            }
            if (lower.equals("resume")) {
                synchronized (lock) {
                    paused[0] = false;
                    System.out.printf(Locale.US, "Resumed from t=%.2fs.%n", engine.getCurrentTime());
                }
                continue;
            }
            if (lower.startsWith("speed ")) {
                try {
                    double newSpeed = Double.parseDouble(trimmed.substring(6).trim());
                    if (newSpeed <= 0) throw new NumberFormatException();
                    synchronized (lock) {
                        speedRef[0] = newSpeed;
                    }
                    System.out.printf(Locale.US, "Speed set to %.1fx.%n", newSpeed);
                } catch (NumberFormatException ex) {
                    System.out.println("Invalid speed. Example: speed 2.5");
                }
                continue;
            }
            if (lower.startsWith("step ")) {
                try {
                    double dt = Double.parseDouble(trimmed.substring(5).trim());
                    if (dt < 0) throw new NumberFormatException();
                    synchronized (lock) {
                        List<String> evs = engine.advanceTo(engine.getCurrentTime() + dt);
                        for (String ev : evs) {
                            recentFeed.add(ev);
                            if (recentFeed.size() > 30) recentFeed.remove(0);
                            System.out.println("  " + ev);
                        }
                        publishLiveFrame.run();
                        System.out.printf(Locale.US, "Advanced %.1fs -> now t=%.2fs.%n", dt, engine.getCurrentTime());
                    }
                } catch (NumberFormatException ex) {
                    System.out.println("Invalid step seconds. Example: step 10");
                }
                continue;
            }
            if (lower.equals("auto on") || lower.equals("auto off")) {
                boolean enable = lower.endsWith("on");
                synchronized (lock) {
                    engine.setAutoRandom(enable);
                }
                System.out.println("Random background passengers: " + (enable ? "ON" : "OFF"));
                continue;
            }

            // Otherwise, parse manual request: "src,dst" (also accepts "src dst" or "src->dst")
            int[] pair = parseRequestPair(trimmed);
            if (pair == null) {
                System.out.println("Unrecognized command '" + trimmed + "'. Type '1,8' to request floor 1 -> 8, or 'help'.");
                continue;
            }

            synchronized (lock) {
                try {
                    String confirmation = engine.submitManualRequest(pair[0], pair[1]);
                    recentFeed.add(confirmation);
                    if (recentFeed.size() > 30) recentFeed.remove(0);
                    publishLiveFrame.run();
                    System.out.println("  " + confirmation);
                } catch (IllegalArgumentException ex) {
                    System.out.println("  [Invalid request] " + ex.getMessage());
                }
            }
        }

        // Shutdown cleanly & write full report + performance log
        running[0] = false;
        ticker.interrupt();

        synchronized (lock) {
            String finalFrame = LiveBuildingViewer.renderBuildingFrame(
                    finalConfig, algoChoice, engine.getCurrentTime(), speedRef[0], true,
                    "Interactive Manual (FINISHED)", engine.getCars().values(), engine.getWaitingCountsByFloor(),
                    engine.computeSummary(), engine.getWaitingCount(), engine.getInTransitCount(),
                    recentFeed);
            LiveBuildingViewer.writeLiveFrame(liveStateFile, finalFrame + "\n" + LiveBuildingViewer.END_MARKER);
            RunSummary summary = engine.computeSummary();
            String workload = String.format(Locale.US, "interactive-manual(%d manual, %d total)",
                    engine.getManualCount(), engine.getTotalSpawnedCount());
            Path report = RunReportWriter.writeRunReport(
                    Path.of("data/logs"), configPathStr, configSha, config,
                    workload, algoChoice.name(), algoChoice.label, summary,
                    engine.getCars().values(), engine.getActionHistory());
            BuildingSimulator.appendPerformanceLog(
                    Path.of(perfLogPath), configPathStr, configSha, config,
                    workload, engine.getTotalSpawnedCount(), algoChoice.name(), summary);

            System.out.println("\n============================================================================");
            System.out.printf(Locale.US,
                    "Session ended at t=%.2fs | Requests=%d | Completed=%d | AvgWait=%.2fs | AvgTravel=%.2fs | AvgTotal=%.2fs%n",
                    engine.getCurrentTime(), engine.getTotalSpawnedCount(), summary.completedRequests(),
                    summary.avgWaitS(), summary.avgTravelS(), summary.avgTotalS());
            System.out.println("Detailed run report : " + report);
            System.out.println("Performance log     : " + perfLogPath);
            System.out.println("============================================================================");
        }
    }

    /** Parses "1,8", "1 8", or "1->8" into {src, dst}, or null if not a floor pair. */
    static int[] parseRequestPair(String input) {
        String normalized = input.replace("->", ",").replaceAll("\\s+", ",");
        String[] parts = normalized.split(",");
        List<String> tokens = new ArrayList<>();
        for (String p : parts) {
            if (!p.isBlank()) tokens.add(p.trim());
        }
        if (tokens.size() != 2) return null;
        try {
            return new int[]{Integer.parseInt(tokens.get(0)), Integer.parseInt(tokens.get(1))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static AlgoChoice promptAlgorithmChoice(BufferedReader in) throws Exception {
        System.out.println("Select Allocation Algorithm:");
        AlgoChoice[] values = AlgoChoice.values();
        for (int i = 0; i < values.length; i++) {
            System.out.printf("  %d) %s%n", i + 1, values[i].label);
        }
        System.out.print("Enter choice [1-4] (default 4): ");
        String line = in.readLine();
        if (line == null || line.isBlank()) return AlgoChoice.DESTINATION;
        int idx = Integer.parseInt(line.trim()) - 1;
        if (idx < 0 || idx >= values.length) {
            throw new IllegalArgumentException("Choice must be 1.." + values.length);
        }
        return values[idx];
    }

    private static void printHelp() {
        System.out.println("Commands:");
        System.out.println("  1,8           Add a new passenger request from floor 1 to floor 8 (also: '1 8' or '1->8')");
        System.out.println("  status        Show elevator table & building view (or just press Enter)");
        System.out.println("  step <sec>    Advance simulation immediately by <sec> seconds");
        System.out.println("  speed <x>     Change real-time speed multiplier (e.g. 'speed 3')");
        System.out.println("  pause/resume  Pause or resume real-time clock");
        System.out.println("  auto on|off   Toggle seeded random background passengers");
        System.out.println("  quit          Stop, save detailed run report & performance log");
    }

    private static void printStatus(
            InteractiveEngine engine, SimulationConfig config, AlgoChoice algo,
            double speed, boolean paused) {

        double now = engine.getCurrentTime();
        System.out.println("----------------------------------------------------------------------------");
        System.out.printf(Locale.US, " t = %6.2fs (%s%.1fx) | %s | Auto-Random: %s%n",
                now, paused ? "PAUSED, " : "", speed, algo.label, engine.isAutoRandom() ? "ON" : "OFF");
        System.out.printf(" %-4s | %-10s | %-7s | %-6s | %-8s | %-11s | %-5s | %s%n",
                "ID", "STATUS", "FLOOR", "TARGET", "PERSONS", "LOAD (kg)", "STOPS", "QUEUE");
        System.out.println("------+------------+---------+--------+----------+-------------+-------+------------");

        for (CarRuntime car : engine.getCars().values()) {
            double frac = car.currentFractionalFloor(now);
            String arrow = car.direction > 0 ? "^" : (car.direction < 0 ? "v" : " ");
            String st = switch (car.status) {
                case IDLE -> "IDLE";
                case MOVING -> "MOVING " + arrow;
                case DOOR_OPENING -> "OPENING";
                case BOARDING -> "BOARDING";
                case DOOR_CLOSING -> "CLOSING";
            };
            String target = car.status == CarStatus.MOVING
                    ? String.valueOf((int) Math.round(car.tripTargetFloor)) : "-";
            System.out.printf(Locale.US,
                    " %-4s | %-10s | %6.1f  | %-6s | %2d / %-2d  | %5.0f / %-4.0f| %5d | %s%s%n",
                    car.spec.id(), st, frac, target,
                    car.onboard.size(), car.spec.maxPersons(),
                    car.currentLoadKg(), car.spec.maxWeightKg(),
                    car.totalStops, car.queue, car.isFull() ? " FULL" : "");
        }

        // Compact ASCII building shaft view
        int minF = config.building().floors().minFloor();
        int maxF = config.building().floors().maxFloor();
        Integer lobby = config.building().metadata() != null ? config.building().metadata().lobbyFloor() : 0;
        Map<Integer, Integer> waitingByFloor = engine.getWaitingCountsByFloor();
        List<CarRuntime> carList = new ArrayList<>(engine.getCars().values());

        System.out.print("\n  Floor  | Wait |");
        for (CarRuntime car : carList) System.out.printf("  %-10s|", car.spec.id());
        System.out.println();

        for (int f = maxF; f >= minF; f--) {
            String fTag = (lobby != null && f == lobby) ? String.format("%3d(L)", f) : String.format("%3d   ", f);
            int wCount = waitingByFloor.getOrDefault(f, 0);
            String wText = wCount > 0 ? String.format(" %2d ", wCount) : "  . ";
            System.out.print("  " + fTag + " | " + wText + " |");
            for (CarRuntime car : carList) {
                int vis = (int) Math.round(car.currentFractionalFloor(now));
                if (vis == f) {
                    String arrow = car.direction > 0 ? "^" : (car.direction < 0 ? "v" : "-");
                    System.out.printf(" [%-2d/%-2d %s] |", car.onboard.size(), car.spec.maxPersons(), arrow);
                } else if (!car.spec.floors().contains(f)) {
                    System.out.print(" xxxxxxxxxx |");
                } else {
                    System.out.print("     |      |");
                }
            }
            System.out.println();
        }

        RunSummary s = engine.computeSummary();
        System.out.printf(Locale.US,
                "%n  Requests: %d (manual: %d) | Waiting: %d | In Transit: %d | Completed: %d | Avg Total: %.2fs%n",
                engine.getTotalSpawnedCount(), engine.getManualCount(),
                engine.getWaitingCount(), engine.getInTransitCount(),
                s.completedRequests(), s.avgTotalS());
        System.out.println("----------------------------------------------------------------------------");
    }

    private static void printUsage() {
        System.out.println("""
                Usage: java com.elevators.sim.InteractiveTerminalSimulator [options]
                  --config <path>     SimulationConfig JSON (default: config/example.config.json)
                  --algo <name>       nearest | scan | sectoring | destination (prompts if omitted)
                  --speed <mult>      Time multiplier (default: 1.0 = real-time)
                  --auto-random       Also enable seeded random background requests on startup
                  --rate <reqs/min>   Background arrival rate when auto-random is ON (default: 6.0)
                  --profile <name>    auto | up_peak | down_peak | mixed | uniform
                  --perf-log <path>   Performance log CSV (default: data/performance_log.csv)
                """);
    }

    // =========================================================================
    // Interactive Simulation Engine
    // =========================================================================

    private enum EventKind {
        SPAWN_RANDOM, REQUEST_ARRIVAL, FLOOR_PASS, ARRIVE_STOP, DOORS_OPENED, BOARDING_DONE, DOORS_CLOSED
    }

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

    static final class InteractiveEngine {
        private final SimulationConfig config;
        private final ElevatorAllocator allocator;
        private final Random boardingRng;
        private final Random requestRng;
        private final double meanInterArrivalS;
        private final String effectiveProfile;
        private final List<int[]> fromLobbyPairs = new ArrayList<>();
        private final List<int[]> toLobbyPairs = new ArrayList<>();
        private final List<int[]> interFloorPairs = new ArrayList<>();
        private final List<int[]> allValidPairs = new ArrayList<>();

        private final PriorityQueue<SimEvent> events = new PriorityQueue<>();
        private final Map<String, CarRuntime> cars = new LinkedHashMap<>();
        private final List<PassengerRecord> allPassengers = new ArrayList<>();
        private final List<ActionEntry> actionHistory = new ArrayList<>();
        private final Map<String, Integer> retryCounts = new HashMap<>();

        private long nextSeq = 0;
        private int nextReqNum = 1;
        private int manualCount = 0;
        private double currentTime = 0.0;
        private int fullCarRetries = 0;
        private boolean autoRandom;

        InteractiveEngine(SimulationConfig config, ElevatorAllocator allocator,
                          double ratePerMin, String profile, boolean autoRandom) {
            ContractValidator.validateConfig(config);
            this.config = config;
            this.allocator = allocator;
            this.boardingRng = new Random(config.seed());
            this.requestRng = new Random(config.seed() * 31L + 17L);
            this.meanInterArrivalS = 60.0 / Math.max(0.1, ratePerMin);
            this.autoRandom = autoRandom;

            Building building = config.building();
            int lobby = (building.metadata() != null && building.metadata().lobbyFloor() != null)
                    ? building.metadata().lobbyFloor()
                    : (building.floors().contains(0) ? 0 : building.floors().minFloor());

            if (profile == null || profile.equalsIgnoreCase("auto")) {
                BuildingType bt = building.metadata() != null ? building.metadata().buildingType() : null;
                this.effectiveProfile = (bt == BuildingType.OFFICE) ? "up_peak" : "mixed";
            } else {
                this.effectiveProfile = profile.toLowerCase(Locale.ROOT);
            }

            List<Integer> allFloors = new ArrayList<>(building.floors().toSortedSet());
            for (int src : allFloors) {
                for (int dst : allFloors) {
                    if (src == dst) continue;
                    if (building.elevators().stream().noneMatch(e -> e.serves(src, dst))) continue;
                    int[] pair = new int[]{src, dst};
                    allValidPairs.add(pair);
                    if (src == lobby) fromLobbyPairs.add(pair);
                    else if (dst == lobby) toLobbyPairs.add(pair);
                    else interFloorPairs.add(pair);
                }
            }

            this.allocator.initialize(config);
            for (Elevator e : building.elevators()) {
                cars.put(e.id(), new CarRuntime(e));
            }
            if (autoRandom) {
                schedule(currentTime + Math.min(2.0, nextInterArrival()), EventKind.SPAWN_RANDOM, null, 0, null);
            }
        }

        boolean isAutoRandom() { return autoRandom; }

        void setAutoRandom(boolean enable) {
            boolean wasOff = !this.autoRandom;
            this.autoRandom = enable;
            if (enable && wasOff) {
                schedule(currentTime + Math.min(2.0, nextInterArrival()), EventKind.SPAWN_RANDOM, null, 0, null);
            }
        }

        double getCurrentTime() { return currentTime; }
        int getManualCount() { return manualCount; }
        int getTotalSpawnedCount() { return nextReqNum - 1; }
        Map<String, CarRuntime> getCars() { return Collections.unmodifiableMap(cars); }
        List<ActionEntry> getActionHistory() { return Collections.unmodifiableList(actionHistory); }

        int getWaitingCount() {
            int c = 0;
            for (CarRuntime car : cars.values()) c += car.waitingAssigned.size();
            return c;
        }

        int getInTransitCount() {
            int c = 0;
            for (CarRuntime car : cars.values()) c += car.onboard.size();
            return c;
        }

        Map<Integer, Integer> getWaitingCountsByFloor() {
            Map<Integer, Integer> map = new HashMap<>();
            for (CarRuntime car : cars.values()) {
                for (PassengerRecord p : car.waitingAssigned) {
                    map.merge(p.request.src(), 1, Integer::sum);
                }
            }
            return map;
        }

        /** Manually adds a passenger request at currentTime and immediately allocates an elevator. */
        String submitManualRequest(int src, int dst) {
            Request req = new Request("M" + (nextReqNum), currentTime, src, dst);
            ContractValidator.validateRequest(req, config);
            nextReqNum++;
            manualCount++;
            List<String> out = new ArrayList<>();
            handleRequestArrival(req, out);
            return out.isEmpty() ? ("Submitted " + req.requestId()) : out.get(0);
        }

        /** Advances simulation to targetTime and returns human-readable lines for notable events. */
        List<String> advanceTo(double targetTime) {
            List<String> notifications = new ArrayList<>();
            while (!events.isEmpty() && events.peek().timeS <= targetTime) {
                SimEvent ev = events.poll();
                currentTime = ev.timeS;
                switch (ev.kind) {
                    case SPAWN_RANDOM -> {
                        if (autoRandom) {
                            handleSpawnRandom(notifications);
                        }
                    }
                    case REQUEST_ARRIVAL -> handleRequestArrival(ev.request, notifications);
                    case FLOOR_PASS -> handleFloorPass(ev.elevatorId, ev.floor);
                    case ARRIVE_STOP -> handleArriveStop(ev.elevatorId, ev.floor, notifications);
                    case DOORS_OPENED -> handleDoorsOpened(ev.elevatorId, ev.floor, notifications);
                    case BOARDING_DONE -> handleBoardingDone(ev.elevatorId);
                    case DOORS_CLOSED -> handleDoorsClosed(ev.elevatorId);
                }
            }
            currentTime = Math.max(currentTime, targetTime);
            return notifications;
        }

        private double nextInterArrival() {
            double u = Math.max(1e-9, 1.0 - requestRng.nextDouble());
            return -Math.log(u) * meanInterArrivalS;
        }

        private void schedule(double timeS, EventKind kind, String elevatorId, int floor, Request request) {
            events.add(new SimEvent(timeS, nextSeq++, kind, elevatorId, floor, request));
        }

        private void recordAction(double timeS, CarRuntime car, String action, int floor, String details) {
            actionHistory.add(new ActionEntry(
                    timeS, car.spec.id(), action, floor,
                    car.onboard.size(), car.spec.maxPersons(), details));
        }

        private void handleSpawnRandom(List<String> notifications) {
            double r = requestRng.nextDouble();
            List<int[]> pool = switch (effectiveProfile) {
                case "up_peak" -> r < 0.80 ? fromLobbyPairs : (r < 0.90 ? toLobbyPairs : interFloorPairs);
                case "down_peak" -> r < 0.80 ? toLobbyPairs : (r < 0.90 ? fromLobbyPairs : interFloorPairs);
                case "mixed", "inter_floor" -> r < 0.30 ? fromLobbyPairs : (r < 0.60 ? toLobbyPairs : interFloorPairs);
                default -> allValidPairs;
            };
            if (pool.isEmpty()) pool = allValidPairs;
            int[] pair = pool.get(requestRng.nextInt(pool.size()));

            Request req = new Request("R" + (nextReqNum++), currentTime, pair[0], pair[1]);
            handleRequestArrival(req, notifications);
            schedule(currentTime + nextInterArrival(), EventKind.SPAWN_RANDOM, null, 0, null);
        }

        private void handleRequestArrival(Request req, List<String> notifications) {
            Response resp = allocator.allocate(req);
            ContractValidator.validateResponse(resp, req, config);

            CarRuntime car = cars.get(resp.elevatorId());
            PassengerRecord rec = new PassengerRecord(req, car.spec.id());
            allPassengers.add(rec);
            car.waitingAssigned.add(rec);

            recordAction(currentTime, car, "ASSIGN", req.src(),
                    String.format(Locale.US, "%s assigned (floor %d -> %d)", req.requestId(), req.src(), req.dst()));
            notifications.add(String.format(Locale.US, "[%6.2fs] ASSIGN  %-4s -> %s (floor %d -> %d)",
                    currentTime, req.requestId(), car.spec.id(), req.src(), req.dst()));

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
                        String.format(Locale.US, "Passing floor %d (heading to %d)",
                                passedFloor, (int) Math.round(car.tripTargetFloor)));
                allocator.onStateUpdate(car.toElevatorState(currentTime));
            }
        }

        private void handleArriveStop(String elevatorId, int floor, List<String> notifications) {
            CarRuntime car = cars.get(elevatorId);
            car.lastReportedFloor = floor;
            car.tripStartFloor = floor;
            car.tripTargetFloor = floor;
            car.status = CarStatus.DOOR_OPENING;
            car.totalStops++;
            recordAction(currentTime, car, "ARRIVE", floor,
                    String.format(Locale.US, "Arrived at floor %d; opening doors (%.2fs)", floor, car.spec.doorOpenS()));
            notifications.add(String.format(Locale.US, "[%6.2fs] ARRIVE  %s reached floor %d (opening doors)",
                    currentTime, elevatorId, floor));
            rebuildLookQueue(car);
            allocator.onStateUpdate(car.toElevatorState(currentTime));
            schedule(currentTime + car.spec.doorOpenS(), EventKind.DOORS_OPENED, elevatorId, floor, null);
        }

        private void handleDoorsOpened(String elevatorId, int floor, List<String> notifications) {
            CarRuntime car = cars.get(elevatorId);
            double tOpen = currentTime;
            int activityCount = 0;

            recordAction(tOpen, car, "DOOR_OPENED", floor, "Doors fully open");

            List<PassengerRecord> stillOnboard = new ArrayList<>();
            for (PassengerRecord p : car.onboard) {
                if (p.request.dst() == floor) {
                    p.dropoffTime = tOpen;
                    recordAction(tOpen, car, "DROPOFF", floor,
                            String.format(Locale.US, "%s exited (wait=%.2fs, travel=%.2fs, total=%.2fs)",
                                    p.request.requestId(), p.pickupTime - p.request.timeS(),
                                    tOpen - p.pickupTime, tOpen - p.request.timeS()));
                    notifications.add(String.format(Locale.US,
                            "[%6.2fs] DROPOFF %-4s <- %s at floor %d (total=%.2fs)",
                            tOpen, p.request.requestId(), elevatorId, floor, tOpen - p.request.timeS()));
                    activityCount++;
                } else {
                    stillOnboard.add(p);
                }
            }
            car.onboard.clear();
            car.onboard.addAll(stillOnboard);

            List<PassengerRecord> remainingWaiting = new ArrayList<>();
            List<Request> retries = new ArrayList<>();
            for (PassengerRecord p : car.waitingAssigned) {
                if (p.request.src() == floor) {
                    if (!car.isFull()) {
                        p.pickupTime = tOpen;
                        car.onboard.add(p);
                        recordAction(tOpen, car, "PICKUP", floor,
                                String.format(Locale.US, "%s boarded -> dst %d (wait=%.2fs)",
                                        p.request.requestId(), p.request.dst(), tOpen - p.request.timeS()));
                        notifications.add(String.format(Locale.US,
                                "[%6.2fs] PICKUP  %-4s -> %s at floor %d (heading to %d)",
                                tOpen, p.request.requestId(), elevatorId, floor, p.request.dst()));
                        activityCount++;
                    } else {
                        fullCarRetries++;
                        String baseId = p.request.requestId().replaceAll("_retry\\d+$", "");
                        int n = retryCounts.merge(baseId, 1, Integer::sum);
                        String retryId = baseId + "_retry" + n;
                        recordAction(tOpen, car, "FULL_RETRY", floor,
                                String.format(Locale.US, "%s could not board (car full) -> re-issued as %s",
                                        p.request.requestId(), retryId));
                        retries.add(new Request(retryId, tOpen, p.request.src(), p.request.dst()));
                    }
                } else {
                    remainingWaiting.add(p);
                }
            }
            car.waitingAssigned.clear();
            car.waitingAssigned.addAll(remainingWaiting);

            double boardingTotal = 0.0;
            BoardingTime bt = car.spec.boardingTimeS();
            for (int i = 0; i < activityCount; i++) {
                double sample = bt.mean() + boardingRng.nextGaussian() * bt.std();
                boardingTotal += Math.max(bt.min(), sample);
            }

            car.status = CarStatus.BOARDING;
            recordAction(tOpen, car, "BOARDING", floor,
                    String.format(Locale.US, "%d passenger movement(s), duration=%.2fs", activityCount, boardingTotal));
            rebuildLookQueue(car);
            allocator.onStateUpdate(car.toElevatorState(tOpen));
            schedule(tOpen + boardingTotal, EventKind.BOARDING_DONE, elevatorId, floor, null);

            for (Request retry : retries) {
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

            int step = car.direction;
            int totalDist = Math.abs(nextStop - car.lastReportedFloor);
            for (int f = car.lastReportedFloor + step; f != nextStop; f += step) {
                int covered = Math.abs(f - car.lastReportedFloor);
                double approxPass = currentTime + car.tripDuration * ((double) covered / totalDist);
                schedule(approxPass, EventKind.FLOOR_PASS, car.spec.id(), f, null);
            }
            schedule(currentTime + car.tripDuration, EventKind.ARRIVE_STOP, car.spec.id(), nextStop, null);
            allocator.onStateUpdate(car.toElevatorState(currentTime));
        }

        private void rebuildLookQueue(CarRuntime car) {
            TreeSet<Integer> targets = new TreeSet<>();
            for (PassengerRecord p : car.onboard) targets.add(p.request.dst());
            if (!car.isFull() || car.onboard.isEmpty()) {
                for (PassengerRecord p : car.waitingAssigned) targets.add(p.request.src());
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
                    if (f >= cur) ahead.add(f); else behind.add(f);
                } else {
                    if (f <= cur) ahead.add(f); else behind.add(f);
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

        RunSummary computeSummary() {
            List<Double> waits = new ArrayList<>();
            List<Double> travels = new ArrayList<>();
            List<Double> totals = new ArrayList<>();
            for (PassengerRecord p : allPassengers) {
                if (p.pickupTime >= 0 && p.dropoffTime >= 0) {
                    waits.add(p.pickupTime - p.request.timeS());
                    travels.add(p.dropoffTime - p.pickupTime);
                    totals.add(p.dropoffTime - p.request.timeS());
                }
            }
            Collections.sort(totals);
            double p95 = totals.isEmpty() ? 0.0
                    : totals.get(Math.min(totals.size() - 1, (int) Math.ceil(0.95 * totals.size()) - 1));
            double maxTot = totals.isEmpty() ? 0.0 : totals.get(totals.size() - 1);
            int totalStops = cars.values().stream().mapToInt(c -> c.totalStops).sum();
            return new RunSummary(
                    getTotalSpawnedCount(), totals.size(),
                    mean(waits), mean(travels), mean(totals), p95, maxTot,
                    totalStops, fullCarRetries);
        }

        private static double mean(List<Double> vals) {
            if (vals.isEmpty()) return 0.0;
            double s = 0.0;
            for (double v : vals) s += v;
            return s / vals.size();
        }
    }

    private static String sha256Prefix(String content) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(content.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) sb.append(String.format("%02x", hash[i]));
        return sb.toString();
    }
}
