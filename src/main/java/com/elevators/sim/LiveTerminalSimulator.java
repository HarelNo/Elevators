package com.elevators.sim;

import com.elevators.algorithms.ElevatorAllocator;
import com.elevators.metrics.RunReportWriter;
import com.elevators.metrics.RunReportWriter.ActionEntry;
import com.elevators.model.ContractModels.BoardingTime;
import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingType;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.ElevatorState;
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
 * Real-time Active Terminal Elevator Simulator.
 *
 * Runs at 1.0x real-time by default (configurable via --speed), continuously generating
 * a deterministic seed-based stream of random passenger requests and rendering a live
 * ANSI terminal dashboard with each elevator's status, vertical ASCII shaft map, live
 * metrics, and recent events until stopped (Ctrl+C or --max-seconds).
 */
public class LiveTerminalSimulator {

    // ANSI escape codes for clean in-place terminal rendering
    private static final String CLEAR_HOME = "\033[H\033[2J";
    private static final String RESET  = "\033[0m";
    private static final String BOLD   = "\033[1m";
    private static final String DIM    = "\033[2m";
    private static final String RED    = "\033[31m";
    private static final String GREEN  = "\033[32m";
    private static final String YELLOW = "\033[33m";
    private static final String BLUE   = "\033[34m";
    private static final String CYAN   = "\033[36m";
    private static final String WHITE  = "\033[37m";

    private static final long TICK_MS = 200; // 5 FPS smooth terminal refresh

    public static void main(String[] args) throws Exception {
        String configPathStr = "config/example.config.json";
        String algoArg = null;
        Integer seedOverride = null;
        double speed = 1.0;          // 1.0x real-time by default
        double ratePerMin = 12.0;    // ~1 new passenger every 5 seconds
        String profile = "auto";
        double maxSeconds = 0.0;     // 0 = run continuously until Ctrl+C
        boolean plain = false;
        boolean openViewer = true;
        String perfLogPath = "data/performance_log.csv";

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--config" -> configPathStr = args[++i];
                case "--algo" -> algoArg = args[++i];
                case "--seed" -> seedOverride = Integer.parseInt(args[++i]);
                case "--esp-host" -> AlgoChoice.espHost = args[++i];
                case "--esp-port" -> AlgoChoice.espPort = Integer.parseInt(args[++i]);
                case "--speed" -> speed = Double.parseDouble(args[++i]);
                case "--rate" -> ratePerMin = Double.parseDouble(args[++i]);
                case "--profile" -> profile = args[++i];
                case "--max-seconds" -> maxSeconds = Double.parseDouble(args[++i]);
                case "--perf-log" -> perfLogPath = args[++i];
                case "--plain" -> plain = true;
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
        SimulationConfig parsedConfig = ContractJsonParser.parseSimulationConfig(rawJson);
        final SimulationConfig config = (seedOverride != null)
                ? new SimulationConfig(seedOverride, parsedConfig.building()) : parsedConfig;
        String configSha = sha256Prefix(rawJson);

        AlgoChoice algoChoice = (algoArg != null) ? AlgoChoice.fromCli(algoArg) : promptAlgorithmChoice();

        LiveEngine engine = new LiveEngine(config, algoChoice.create(), ratePerMin, profile);
        final String finalConfigPath = configPathStr;
        final String finalPerfLog = perfLogPath;
        final double finalRatePerMin = ratePerMin;
        final boolean[] logged = {false};

        final Path liveStateFile = LiveBuildingViewer.DEFAULT_STATE_FILE;
        final double finalSpeed = speed;
        Runnable publishLiveFrame = () -> {
            String note = String.format(Locale.US, "Stream: %s (%.1f req/min)", engine.effectiveProfile, finalRatePerMin);
            String frame = LiveBuildingViewer.renderBuildingFrame(
                    config, algoChoice, engine.getCurrentTime(), finalSpeed, false,
                    note, engine.getCars().values(), engine.getWaitingCountsByFloor(),
                    engine.computeSummary(), engine.getWaitingCount(), engine.getInTransitCount(),
                    engine.getRecentLog());
            LiveBuildingViewer.writeLiveFrame(liveStateFile, frame);
        };

        publishLiveFrame.run();
        if (openViewer) {
            LiveBuildingViewer.launchViewerTerminal(liveStateFile);
        }

        final Path[] writtenReport = {null};
        Runnable finalizeAndLog = () -> {
            if (logged[0]) return;
            logged[0] = true;
            try {
                String note = String.format(Locale.US, "Stream: %s (FINISHED)", engine.effectiveProfile);
                String endFrame = LiveBuildingViewer.renderBuildingFrame(
                        config, algoChoice, engine.getCurrentTime(), finalSpeed, true,
                        note, engine.getCars().values(), engine.getWaitingCountsByFloor(),
                        engine.computeSummary(), engine.getWaitingCount(), engine.getInTransitCount(),
                        engine.getRecentLog());
                LiveBuildingViewer.writeLiveFrame(liveStateFile, endFrame + "\n" + LiveBuildingViewer.END_MARKER);
                RunSummary s = engine.computeSummary();
                String workload = "live-stream(" + engine.effectiveProfile + "@" + finalRatePerMin + "/min, "
                        + engine.getSpawnedCount() + " spawned)";
                writtenReport[0] = RunReportWriter.writeRunReport(
                        Path.of("data/logs"), finalConfigPath, configSha, config,
                        workload, algoChoice.name(), algoChoice.label, s,
                        engine.getCars().values(), engine.getActionHistory());
                BuildingSimulator.appendPerformanceLog(
                        Path.of(finalPerfLog), finalConfigPath, configSha, config,
                        "live-stream(" + engine.effectiveProfile + "@" + finalRatePerMin + "/min)",
                        engine.getSpawnedCount(), algoChoice.name(), s);
            } catch (Exception ignored) {
                // Best-effort log on shutdown
            }
        };

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            finalizeAndLog.run();
            System.out.println("\nSimulation stopped.");
            if (writtenReport[0] != null) {
                System.out.println("Detailed run report : " + writtenReport[0]);
            }
            System.out.println("Performance log     : " + finalPerfLog);
        }));

        long lastWallNs = System.nanoTime();
        while (true) {
            long nowNs = System.nanoTime();
            double realDt = (nowNs - lastWallNs) / 1_000_000_000.0;
            lastWallNs = nowNs;

            double nextSimTime = engine.getCurrentTime() + realDt * speed;
            if (maxSeconds > 0 && nextSimTime >= maxSeconds) {
                engine.advanceTo(maxSeconds);
                publishLiveFrame.run();
                renderDashboard(engine, config, algoChoice, speed, ratePerMin, plain);
                break;
            }

            engine.advanceTo(nextSimTime);
            publishLiveFrame.run();
            renderDashboard(engine, config, algoChoice, speed, ratePerMin, plain);

            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        finalizeAndLog.run();
        RunSummary s = engine.computeSummary();
        System.out.printf(Locale.US,
                "%nSession finished at t=%.1fs | Spawned=%d | Completed=%d | AvgWait=%.2fs | AvgTravel=%.2fs | AvgTotal=%.2fs | Logged to %s%n",
                engine.getCurrentTime(), engine.getSpawnedCount(), s.completedRequests(),
                s.avgWaitS(), s.avgTravelS(), s.avgTotalS(), finalPerfLog);
    }

    private static AlgoChoice promptAlgorithmChoice() throws Exception {
        System.out.println("====================================================");
        System.out.println("  Smart Elevator — Live Active Terminal Simulator");
        System.out.println("====================================================");
        System.out.println("Select Allocation Algorithm:");
        AlgoChoice[] values = AlgoChoice.values();
        for (int i = 0; i < values.length; i++) {
            System.out.printf("  %d) %s%n", i + 1, values[i].label);
        }
        System.out.print("Enter choice [1-4] (default 4): ");
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line = br.readLine();
        if (line == null || line.isBlank()) {
            return AlgoChoice.DESTINATION;
        }
        int idx = Integer.parseInt(line.trim()) - 1;
        if (idx < 0 || idx >= values.length) {
            throw new IllegalArgumentException("Choice must be between 1 and " + values.length);
        }
        return values[idx];
    }

    private static void printUsage() {
        System.out.println("""
                Usage: java com.elevators.sim.LiveTerminalSimulator [options]
                  --config <path>       SimulationConfig JSON (default: config/example.config.json)
                  --algo <name>         nearest | scan | sectoring | destination (prompts if omitted)
                  --speed <multiplier>  Time multiplier (default: 1.0 = real-time)
                  --rate <reqs/min>     Mean random passenger arrival rate per minute (default: 12.0)
                  --profile <name>      auto | up_peak | down_peak | mixed | uniform
                  --max-seconds <sec>   Optional stop time in simulated seconds (0 = continuous)
                  --perf-log <path>     Performance log CSV (default: data/performance_log.csv)
                  --plain               Disable ANSI color/clear sequences
                """);
    }

    // =========================================================================
    // Terminal Renderer
    // =========================================================================

    private static void renderDashboard(
            LiveEngine engine, SimulationConfig config, AlgoChoice algo,
            double speed, double ratePerMin, boolean plain) {

        StringBuilder sb = new StringBuilder(4096);
        if (!plain) {
            sb.append(CLEAR_HOME);
        } else {
            sb.append("\n================================================================================\n");
        }

        String b = plain ? "" : BOLD;
        String r = plain ? "" : RESET;
        String c = plain ? "" : CYAN;
        String d = plain ? "" : DIM;

        // Header
        sb.append(b).append(c)
                .append(String.format(Locale.US,
                        " SMART ELEVATOR LIVE TERMINAL  |  %s (seed=%d)  |  t = %6.1fs  (%.1fx)%n",
                        config.building().name(), config.seed(), engine.getCurrentTime(), speed))
                .append(r);
        sb.append(String.format(Locale.US,
                " Algorithm: %s%s%s  |  Stream: %s (%.1f req/min)  |  Press Ctrl+C to stop%n",
                b, algo.label, r, engine.effectiveProfile, ratePerMin));
        sb.append("------------------------------------------------------------------------------------------\n");

        // 1. Per-Elevator Status Table
        sb.append(b).append(String.format(
                " %-4s | %-11s | %-9s | %-6s | %-9s | %-11s | %-5s | %s%n",
                "ID", "STATUS", "FLOOR", "TARGET", "PERSONS", "LOAD (kg)", "STOPS", "QUEUE"))
                .append(r);
        sb.append("------+-------------+-----------+--------+-----------+-------------+-------+--------------\n");

        double now = engine.getCurrentTime();
        for (CarRuntime car : engine.getCars().values()) {
            double fracFloor = car.currentFractionalFloor(now);
            String arrow = car.direction > 0 ? "^" : (car.direction < 0 ? "v" : " ");
            String statusText = switch (car.status) {
                case IDLE -> "IDLE";
                case MOVING -> "MOVING " + arrow;
                case DOOR_OPENING -> "OPENING";
                case BOARDING -> "BOARDING";
                case DOOR_CLOSING -> "CLOSING";
            };
            String statusColor = plain ? "" : switch (car.status) {
                case IDLE -> DIM;
                case MOVING -> BLUE;
                case DOOR_OPENING, BOARDING -> GREEN;
                case DOOR_CLOSING -> YELLOW;
            };
            String fullTag = car.isFull() ? (plain ? " FULL" : RED + " FULL" + RESET) : "";
            String targetStr = car.status == CarStatus.MOVING
                    ? String.format("%d", (int) Math.round(car.tripTargetFloor)) : "-";

            sb.append(String.format(Locale.US,
                    " %-4s | %s%-11s%s | %6.1f    | %-6s | %2d / %-2d   | %5.0f / %-4.0f| %5d | %s%s%n",
                    car.spec.id(),
                    statusColor, statusText, r,
                    fracFloor,
                    targetStr,
                    car.onboard.size(), car.spec.maxPersons(),
                    car.currentLoadKg(), car.spec.maxWeightKg(),
                    car.totalStops,
                    car.queue,
                    fullTag));
        }

        // 2. Vertical ASCII Building Shaft Display
        sb.append("\n").append(b).append(" LIVE BUILDING VIEW:").append(r).append('\n');
        int minF = config.building().floors().minFloor();
        int maxF = config.building().floors().maxFloor();
        Integer lobby = config.building().metadata() != null ? config.building().metadata().lobbyFloor() : 0;
        Map<Integer, Integer> waitingByFloor = engine.getWaitingCountsByFloor();
        List<CarRuntime> carList = new ArrayList<>(engine.getCars().values());

        // Shaft column headers
        sb.append("  Floor  | Wait |");
        for (CarRuntime car : carList) {
            sb.append(String.format("  %-10s|", car.spec.id()));
        }
        sb.append('\n');

        for (int f = maxF; f >= minF; f--) {
            String fTag = (lobby != null && f == lobby)
                    ? String.format("%3d(L)", f)
                    : String.format("%3d   ", f);
            int wCount = waitingByFloor.getOrDefault(f, 0);
            String wText = wCount > 0
                    ? (plain ? String.format(" %2d ", wCount) : RED + String.format("*%2d ", wCount) + RESET)
                    : "  . ";

            sb.append("  ").append(fTag).append(" | ").append(wText).append(" |");
            for (CarRuntime car : carList) {
                int carVisualFloor = (int) Math.round(car.currentFractionalFloor(now));
                if (carVisualFloor == f) {
                    String arrow = car.direction > 0 ? "^" : (car.direction < 0 ? "v" : "-");
                    String cell = String.format("[%2d/%-2d %s]", car.onboard.size(), car.spec.maxPersons(), arrow);
                    String col = plain ? "" : switch (car.status) {
                        case IDLE -> WHITE;
                        case MOVING -> BLUE;
                        case DOOR_OPENING, BOARDING -> GREEN;
                        case DOOR_CLOSING -> YELLOW;
                    };
                    if (car.isFull() && !plain) col = RED;
                    sb.append(' ').append(b).append(col).append(String.format("%-10s", cell)).append(r).append(" |");
                } else if (!car.spec.floors().contains(f)) {
                    sb.append(d).append(" xxxxxxxxxx ").append(r).append('|');
                } else {
                    sb.append("     |      |");
                }
            }
            sb.append('\n');
        }

        // 3. Live Metrics Summary
        RunSummary s = engine.computeSummary();
        sb.append("------------------------------------------------------------------------------------------\n");
        sb.append(String.format(Locale.US,
                " Spawned: %d | Waiting: %d | In Transit: %d | Completed: %d | Full Retries: %d%n",
                engine.getSpawnedCount(), engine.getWaitingCount(), engine.getInTransitCount(),
                s.completedRequests(), s.fullCarRetries()));
        sb.append(String.format(Locale.US,
                " Avg Wait: %s%.2fs%s | Avg Travel: %s%.2fs%s | Avg Total: %s%.2fs%s | P95 Total: %.2fs%n",
                b, s.avgWaitS(), r, b, s.avgTravelS(), r, b, s.avgTotalS(), r, s.p95TotalS()));

        // 4. Recent Activity Feed
        sb.append("------------------------------------------------------------------------------------------\n");
        sb.append(b).append(" Recent Activity:").append(r).append('\n');
        List<String> recent = engine.getRecentLog();
        int start = Math.max(0, recent.size() - 6);
        for (int i = start; i < recent.size(); i++) {
            sb.append("  ").append(recent.get(i)).append('\n');
        }

        System.out.print(sb);
        System.out.flush();
    }

    // =========================================================================
    // Continuous Seeded Discrete-Event Engine
    // =========================================================================

    private enum EventKind {
        SPAWN_RANDOM_REQUEST, REQUEST_ARRIVAL, FLOOR_PASS, ARRIVE_STOP, DOORS_OPENED, BOARDING_DONE, DOORS_CLOSED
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

    private static final class LiveEngine {
        final String effectiveProfile;

        private final SimulationConfig config;
        private final ElevatorAllocator allocator;
        private final Random boardingRng;
        private final Random requestRng;
        private final double meanInterArrivalS;
        private final List<int[]> fromLobbyPairs = new ArrayList<>();
        private final List<int[]> toLobbyPairs = new ArrayList<>();
        private final List<int[]> interFloorPairs = new ArrayList<>();
        private final List<int[]> allValidPairs = new ArrayList<>();

        private final PriorityQueue<SimEvent> events = new PriorityQueue<>();
        private final Map<String, CarRuntime> cars = new LinkedHashMap<>();
        private final List<PassengerRecord> allPassengers = new ArrayList<>();
        private final List<ActionEntry> actionHistory = new ArrayList<>();
        private final Map<String, Integer> retryCounts = new HashMap<>();
        private final List<String> recentLog = new ArrayList<>();

        private long nextSeq = 0;
        private int nextRequestNum = 1;
        private double currentTime = 0.0;
        private int fullCarRetries = 0;

        LiveEngine(SimulationConfig config, ElevatorAllocator allocator, double ratePerMin, String profile) {
            ContractValidator.validateConfig(config);
            this.config = config;
            this.allocator = allocator;
            this.boardingRng = new Random(config.seed());
            // Deterministic separate stream derived from seed so boarding randomness doesn't perturb arrivals
            this.requestRng = new Random(config.seed() * 31L + 17L);
            this.meanInterArrivalS = 60.0 / Math.max(0.1, ratePerMin);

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
                    boolean reachable = building.elevators().stream().anyMatch(e -> e.serves(src, dst));
                    if (!reachable) continue;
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

            // Kick off the first random passenger arrival quickly (within ~0.5-2s)
            double firstArrival = Math.min(1.5, nextInterArrival());
            schedule(firstArrival, EventKind.SPAWN_RANDOM_REQUEST, null, 0, null);
        }

        private double nextInterArrival() {
            double u = Math.max(1e-9, 1.0 - requestRng.nextDouble());
            return -Math.log(u) * meanInterArrivalS;
        }

        private void schedule(double timeS, EventKind kind, String elevatorId, int floor, Request request) {
            events.add(new SimEvent(timeS, nextSeq++, kind, elevatorId, floor, request));
        }

        double getCurrentTime() { return currentTime; }
        int getSpawnedCount() { return nextRequestNum - 1; }
        Map<String, CarRuntime> getCars() { return Collections.unmodifiableMap(cars); }
        List<String> getRecentLog() { return Collections.unmodifiableList(recentLog); }
        List<ActionEntry> getActionHistory() { return Collections.unmodifiableList(actionHistory); }

        private void recordAction(double timeS, CarRuntime car, String action, int floor, String details) {
            actionHistory.add(new ActionEntry(
                    timeS, car.spec.id(), action, floor,
                    car.onboard.size(), car.spec.maxPersons(), details));
        }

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

        void advanceTo(double targetTime) {
            while (!events.isEmpty() && events.peek().timeS <= targetTime) {
                SimEvent ev = events.poll();
                currentTime = ev.timeS;
                switch (ev.kind) {
                    case SPAWN_RANDOM_REQUEST -> handleSpawnRandom();
                    case REQUEST_ARRIVAL -> handleRequestArrival(ev.request);
                    case FLOOR_PASS -> handleFloorPass(ev.elevatorId, ev.floor);
                    case ARRIVE_STOP -> handleArriveStop(ev.elevatorId, ev.floor);
                    case DOORS_OPENED -> handleDoorsOpened(ev.elevatorId, ev.floor);
                    case BOARDING_DONE -> handleBoardingDone(ev.elevatorId);
                    case DOORS_CLOSED -> handleDoorsClosed(ev.elevatorId);
                }
            }
            currentTime = Math.max(currentTime, targetTime);
        }

        private void handleSpawnRandom() {
            double r = requestRng.nextDouble();
            List<int[]> pool = switch (effectiveProfile) {
                case "up_peak" -> r < 0.80 ? fromLobbyPairs : (r < 0.90 ? toLobbyPairs : interFloorPairs);
                case "down_peak" -> r < 0.80 ? toLobbyPairs : (r < 0.90 ? fromLobbyPairs : interFloorPairs);
                case "mixed", "inter_floor" -> r < 0.30 ? fromLobbyPairs : (r < 0.60 ? toLobbyPairs : interFloorPairs);
                default -> allValidPairs;
            };
            if (pool.isEmpty()) pool = allValidPairs;
            int[] pair = pool.get(requestRng.nextInt(pool.size()));

            Request req = new Request("R" + (nextRequestNum++), currentTime, pair[0], pair[1]);
            handleRequestArrival(req);

            // Schedule the next continuous random passenger
            schedule(currentTime + nextInterArrival(), EventKind.SPAWN_RANDOM_REQUEST, null, 0, null);
        }

        private void handleRequestArrival(Request req) {
            Response resp = allocator.allocate(req);
            ContractValidator.validateResponse(resp, req, config);

            CarRuntime car = cars.get(resp.elevatorId());
            PassengerRecord rec = new PassengerRecord(req, car.spec.id());
            allPassengers.add(rec);
            car.waitingAssigned.add(rec);

            addLog(String.format(Locale.US, "[%6.1fs] %-7s %-5s -> %s  (floor %d -> %d)",
                    currentTime, OutputEvent.ASSIGN, req.requestId(), car.spec.id(), req.src(), req.dst()));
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

            List<PassengerRecord> stillOnboard = new ArrayList<>();
            for (PassengerRecord p : car.onboard) {
                if (p.request.dst() == floor) {
                    p.dropoffTime = tOpen;
                    addLog(String.format(Locale.US, "[%6.1fs] %-7s %-5s <- %s  (arrived at floor %d, total=%.1fs)",
                            tOpen, OutputEvent.DROPOFF, p.request.requestId(), elevatorId,
                            floor, tOpen - p.request.timeS()));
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

            List<PassengerRecord> remainingWaiting = new ArrayList<>();
            List<Request> retries = new ArrayList<>();
            for (PassengerRecord p : car.waitingAssigned) {
                if (p.request.src() == floor) {
                    if (!car.isFull()) {
                        p.pickupTime = tOpen;
                        car.onboard.add(p);
                        addLog(String.format(Locale.US, "[%6.1fs] %-7s %-5s -> %s  (boarded at floor %d -> %d)",
                                tOpen, OutputEvent.PICKUP, p.request.requestId(), elevatorId,
                                floor, p.request.dst()));
                        recordAction(tOpen, car, "PICKUP", floor,
                                String.format(Locale.US, "%s boarded -> dst %d (wait=%.2fs)",
                                        p.request.requestId(), p.request.dst(), tOpen - p.request.timeS()));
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
            for (PassengerRecord p : car.onboard) {
                targets.add(p.request.dst());
            }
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

        private void addLog(String line) {
            recentLog.add(line);
            if (recentLog.size() > 50) {
                recentLog.remove(0);
            }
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
                    getSpawnedCount(), totals.size(),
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
