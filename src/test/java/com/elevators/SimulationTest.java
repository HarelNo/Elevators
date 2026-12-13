package com.elevators;

import com.elevators.algorithms.DestinationControlAlgorithm;
import com.elevators.hardware.Esp32RemoteAllocator;
import com.elevators.metrics.AlgorithmOutputStore;
import com.elevators.metrics.RunReportWriter;
import com.elevators.model.ContractModels.BoardingTime;
import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingMetadata;
import com.elevators.model.ContractModels.BuildingType;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.FloorRange;
import com.elevators.model.ContractModels.OutputEvent;
import com.elevators.model.ContractModels.OutputRow;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.Kinematics;
import com.elevators.sim.BuildingSimulator;
import com.elevators.sim.BuildingSimulator.AlgoChoice;
import com.elevators.sim.BuildingSimulator.RunSummary;
import com.elevators.sim.BuildingSimulator.SimulationEngine;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.elevators.TestSupport.assertClose;
import static com.elevators.TestSupport.assertEquals;
import static com.elevators.TestSupport.assertTrue;

/**
 * Tests for Kinematics, seeded RequestGenerator, BuildingSimulator engine,
 * contract output.csv invariants, full-car retry handling, RunReportWriter,
 * and AlgorithmOutputStore.
 */
public class SimulationTest {

    public static TestSupport runAll() {
        TestSupport t = new TestSupport("SimulationTest");
        System.out.println("=== Running SimulationTest ===");

        // 1. Kinematics tests
        t.test("Kinematics: zero distance returns 0.0s", () -> {
            assertClose(0.0, Kinematics.travelTime(0.0, 1.0, 0.5), 1e-9, "zero distance");
        });

        t.test("Kinematics: triangular vs trapezoidal travel time formulas", () -> {
            // dCrit = v^2 / a = 1^2 / 0.5 = 2.0
            assertClose(2.0 * Math.sqrt(2.0), Kinematics.travelTime(1.0, 1.0, 0.5), 1e-6, "triangular");
            assertClose(12.0, Kinematics.travelTime(10.0, 1.0, 0.5), 1e-6, "trapezoidal");
        });

        t.test("Kinematics: floorAtTime is monotonic from start to end", () -> {
            double total = Kinematics.travelTime(10.0, 1.0, 0.5);
            double prev = 0.0;
            for (int i = 0; i <= 20; i++) {
                double cur = Kinematics.floorAtTime(0.0, 10.0, total * i / 20.0, 1.0, 0.5);
                assertTrue(cur >= prev - 1e-9, "floorAtTime must be non-decreasing");
                prev = cur;
            }
            assertClose(10.0, prev, 1e-6, "floorAtTime must reach endFloor");
        });

        // 2. RequestGenerator determinism & validity
        t.test("RequestGenerator: deterministic for same seed and satisfies all rules", () -> {
            SimulationConfig ariel = AlgorithmsTest.arielTowerConfig();
            List<Request> run1 = BuildingSimulator.generateRequests(ariel, 50, 200.0, "up_peak");
            List<Request> run2 = BuildingSimulator.generateRequests(ariel, 50, 200.0, "up_peak");
            assertEquals(run1, run2, "Same seed must produce identical request list");
            assertEquals(50, run1.size(), "Generated count");

            double prevT = -1.0;
            for (Request r : run1) {
                assertTrue(r.src() != r.dst(), "src != dst");
                assertTrue(r.timeS() >= prevT, "Sorted ascending by time_s");
                boolean served = ariel.building().elevators().stream().anyMatch(e -> e.serves(r.src(), r.dst()));
                assertTrue(served, "At least one elevator must serve (src, dst)");
                prevT = r.timeS();
            }
        });

        // 3. Simulation determinism
        t.test("BuildingSimulator: deterministic output for identical (config, requests, algorithm)", () -> {
            SimulationConfig ariel = AlgorithmsTest.arielTowerConfig();
            List<Request> reqs = BuildingSimulator.generateRequests(ariel, 30, 120.0, "mixed");

            SimulationEngine e1 = new SimulationEngine(ariel, reqs, AlgoChoice.DESTINATION.create());
            e1.runToCompletion();
            SimulationEngine e2 = new SimulationEngine(ariel, reqs, AlgoChoice.DESTINATION.create());
            e2.runToCompletion();

            assertEquals(e1.getOutputRows(), e2.getOutputRows(), "Output rows must be bit-for-bit identical");
            assertEquals(e1.computeSummary(), e2.computeSummary(), "RunSummary must be identical");
        });

        // 4. Contract output.csv invariants across ALL 4 algorithms
        t.test("BuildingSimulator: all 4 algorithms satisfy output.csv invariants (ASSIGN <= PICKUP <= DROPOFF)", () -> {
            SimulationConfig ariel = AlgorithmsTest.arielTowerConfig();
            List<Request> reqs = BuildingSimulator.generateRequests(ariel, 25, 100.0, "mixed");

            for (AlgoChoice choice : AlgoChoice.localAlgorithms()) {
                SimulationEngine engine = new SimulationEngine(ariel, reqs, choice.create());
                engine.runToCompletion();
                RunSummary summary = engine.computeSummary();
                assertEquals(25, summary.completedRequests(), choice.label + " must complete all 25 requests");

                Map<String, Double> assignT = new HashMap<>();
                Map<String, Double> pickupT = new HashMap<>();
                Map<String, Double> dropoffT = new HashMap<>();

                for (OutputRow row : engine.getOutputRows()) {
                    Elevator assigned = ariel.building().elevators().stream()
                            .filter(e -> e.id().equals(row.elevatorId())).findFirst().orElseThrow();
                    assertTrue(assigned.serves(row.src(), row.dst()), "Assigned elevator must serve src & dst");

                    if (row.event() == OutputEvent.ASSIGN) {
                        assertEquals(row.src(), row.floor(), "ASSIGN floor == src");
                        assignT.put(row.requestId(), row.timeS());
                    } else if (row.event() == OutputEvent.PICKUP) {
                        assertEquals(row.src(), row.floor(), "PICKUP floor == src");
                        pickupT.put(row.requestId(), row.timeS());
                    } else if (row.event() == OutputEvent.DROPOFF) {
                        assertEquals(row.dst(), row.floor(), "DROPOFF floor == dst");
                        dropoffT.put(row.requestId(), row.timeS());
                    }
                }

                for (String reqId : dropoffT.keySet()) {
                    assertTrue(assignT.containsKey(reqId), "Missing ASSIGN for " + reqId);
                    assertTrue(pickupT.containsKey(reqId), "Missing PICKUP for " + reqId);
                    assertTrue(assignT.get(reqId) <= pickupT.get(reqId) + 1e-9, "t_ASSIGN <= t_PICKUP");
                    assertTrue(pickupT.get(reqId) <= dropoffT.get(reqId) + 1e-9, "t_PICKUP <= t_DROPOFF");
                }
            }
        });

        // 5. Full-car retry handling without infinite loops
        t.test("BuildingSimulator: full-car retries complete all passengers without stalling", () -> {
            // Single tiny 1-person elevator with 3 simultaneous passengers at floor 0
            Elevator tiny = new Elevator("E1", new FloorRange(0, 5), 0, 200, 1, 1.0, 1.0, 1.0, 0.5,
                    new BoardingTime(1.0, 0.0, 0.5));
            SimulationConfig cfg = new SimulationConfig(99, new Building(
                    "Tiny Tower", null, new FloorRange(0, 5),
                    new BuildingMetadata(BuildingType.OFFICE, 0, 10, null, null),
                    List.of(tiny)));
            List<Request> reqs = List.of(
                    new Request("R1", 0.0, 0, 3),
                    new Request("R2", 0.0, 0, 4),
                    new Request("R3", 0.0, 0, 5)
            );
            SimulationEngine engine = new SimulationEngine(cfg, reqs, AlgoChoice.DESTINATION.create());
            engine.runToCompletion();
            RunSummary summary = engine.computeSummary();
            assertEquals(3, summary.completedRequests(), "All 3 passengers must eventually be delivered");
            assertTrue(summary.fullCarRetries() >= 2, "At least 2 full-car retries must occur");
        });

        // 6. RunReportWriter & AlgorithmOutputStore file generation
        t.test("RunReportWriter & AlgorithmOutputStore: write valid report and grouped summary", () -> {
            try {
                Path tmpDir = Files.createTempDirectory("elevators_test_");
                SimulationConfig ariel = AlgorithmsTest.arielTowerConfig();
                List<Request> reqs = BuildingSimulator.generateRequests(ariel, 10, 40.0, "up_peak");
                SimulationEngine engine = new SimulationEngine(ariel, reqs, AlgoChoice.SCAN.create());
                engine.runToCompletion();
                RunSummary summary = engine.computeSummary();

                Path report = RunReportWriter.writeRunReport(
                        tmpDir.resolve("logs"), "config/example.config.json", "deadbeef", ariel,
                        "test (10 reqs)", "SCAN", AlgoChoice.SCAN.label,
                        summary, engine.getCars().values(), engine.getActionHistory());
                assertTrue(Files.exists(report), "Run report file must exist");
                assertTrue(report.toString().contains("scan"), "Run report must be inside scan algorithm folder");
                String content = Files.readString(report, StandardCharsets.UTF_8);
                assertTrue(content.contains("OVERALL PERFORMANCE STATISTICS"), "Report must start with overall stats");
                assertTrue(content.contains("EXACT ELEVATOR ACTION HISTORY"), "Report must include action history");
                assertTrue(content.contains("ASSIGN") && content.contains("PICKUP") && content.contains("DROPOFF"),
                        "Report must log ASSIGN, PICKUP, and DROPOFF actions");

                Path perfCsv = tmpDir.resolve("performance_log.csv");
                BuildingSimulator.appendPerformanceLog(perfCsv, "config/example.config.json", "deadbeef",
                        ariel, "test.csv", 10, "SCAN", summary);
                Path groupedMd = tmpDir.resolve("simulation_outputs_by_algorithm.md");
                assertTrue(Files.exists(groupedMd), "Grouped algorithm output file must be auto-created");
                assertTrue(Files.exists(tmpDir.resolve("logs/nearest/performance_log.csv")), "nearest folder log must exist");
                assertTrue(Files.exists(tmpDir.resolve("logs/scan/performance_log.csv")), "scan folder log must exist");
                assertTrue(Files.exists(tmpDir.resolve("logs/sectoring/performance_log.csv")), "sectoring folder log must exist");
                assertTrue(Files.exists(tmpDir.resolve("logs/destination/performance_log.csv")), "destination folder log must exist");
                String groupedContent = Files.readString(groupedMd, StandardCharsets.UTF_8);
                assertTrue(groupedContent.contains("## 2. SCAN / LOOK"), "Grouped file must have SCAN section");
                assertTrue(groupedContent.contains("Ariel Tower (`deadbeef`)"), "Grouped file must include run row");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        // 7. Mock ESP32 TCP integration test (verifies Esp32RemoteAllocator protocol end-to-end)
        t.test("Esp32RemoteAllocator: end-to-end NDJSON TCP simulation against mock ESP32 server", () -> {
            try (java.net.ServerSocket server = new java.net.ServerSocket(0)) {
                int port = server.getLocalPort();
                SimulationConfig ariel = AlgorithmsTest.arielTowerConfig();
                List<Request> reqs = BuildingSimulator.generateRequests(ariel, 10, 40.0, "up_peak");

                Thread mockEsp = new Thread(() -> {
                    try (java.net.Socket s = server.accept();
                         java.io.BufferedReader br = new java.io.BufferedReader(
                                 new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                         java.io.BufferedWriter bw = new java.io.BufferedWriter(
                                 new java.io.OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8))) {
                        DestinationControlAlgorithm localAlgo = new DestinationControlAlgorithm();
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (line.contains("\"type\":\"CONFIG\"")) {
                                localAlgo.initialize(ariel);
                                bw.write("{\"status\":\"OK\"}\n");
                                bw.flush();
                            } else if (line.contains("\"type\":\"REQUEST\"")) {
                                // Extract request_id, src, dst and delegate to DestinationControl
                                String reqId = extractStr(line, "request_id");
                                int src = extractInt(line, "src");
                                int dst = extractInt(line, "dst");
                                var resp = localAlgo.allocate(new Request(reqId, 0.0, src, dst));
                                bw.write("{\"request_id\":\"" + resp.requestId()
                                        + "\",\"elevator_id\":\"" + resp.elevatorId() + "\"}\n");
                                bw.flush();
                            }
                        }
                    } catch (Exception ignored) {}
                });
                mockEsp.setDaemon(true);
                mockEsp.start();

                try (Esp32RemoteAllocator remote = new Esp32RemoteAllocator("127.0.0.1", port, 3000)) {
                    SimulationEngine engine = new SimulationEngine(ariel, reqs, remote);
                    engine.runToCompletion();
                    RunSummary summary = engine.computeSummary();
                    assertEquals(10, summary.completedRequests(), "All 10 requests completed via ESP32 TCP");
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        t.summary();
        return t;
    }

    private static String extractStr(String json, String key) {
        int i = json.indexOf("\"" + key + "\"");
        int q1 = json.indexOf('"', json.indexOf(':', i) + 1);
        int q2 = json.indexOf('"', q1 + 1);
        return json.substring(q1 + 1, q2);
    }

    private static int extractInt(String json, String key) {
        int i = json.indexOf("\"" + key + "\"");
        int c = json.indexOf(':', i) + 1;
        int end = c;
        while (end < json.length() && (json.charAt(end) == '-' || Character.isDigit(json.charAt(end)) || json.charAt(end) == ' ')) {
            end++;
        }
        return Integer.parseInt(json.substring(c, end).trim());
    }

    public static void main(String[] args) {
        if (runAll().getFailed() > 0) System.exit(1);
    }
}
