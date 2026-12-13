package com.elevators;

import com.elevators.algorithms.DestinationControlAlgorithm;
import com.elevators.algorithms.ElevatorAllocator;
import com.elevators.algorithms.NearestCarAlgorithm;
import com.elevators.algorithms.ScanLookAlgorithm;
import com.elevators.algorithms.SectoringAlgorithm;
import com.elevators.model.ContractModels.BoardingTime;
import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingMetadata;
import com.elevators.model.ContractModels.BuildingType;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.ElevatorState;
import com.elevators.model.ContractModels.FloorList;
import com.elevators.model.ContractModels.FloorRange;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;

import java.util.List;

import static com.elevators.TestSupport.assertEquals;
import static com.elevators.TestSupport.assertTrue;

/**
 * Unit tests for each of the 4 allocation algorithms:
 * 1. NearestCarAlgorithm
 * 2. ScanLookAlgorithm
 * 3. SectoringAlgorithm
 * 4. DestinationControlAlgorithm
 */
public class AlgorithmsTest {

    static SimulationConfig arielTowerConfig() {
        Elevator e1 = new Elevator("E1", new FloorRange(-2, 20), 0, 1000, 13, 2.0, 2.5, 0.8, 0.3,
                new BoardingTime(1.2, 0.3, 0.3));
        Elevator e2 = new Elevator("E2",
                new FloorList(List.of(0, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20)),
                10, 1600, 20, 1.8, 2.2, 1.2, 0.4, new BoardingTime(1.0, 0.2, 0.3));
        return new SimulationConfig(42, new Building(
                "Ariel Tower", "1 Science Park, Ariel", new FloorRange(-2, 20),
                new BuildingMetadata(BuildingType.OFFICE, 0, 900, "Asia/Jerusalem", null),
                List.of(e1, e2)));
    }

    static SimulationConfig symmetricThreeCarConfig() {
        BoardingTime bt = new BoardingTime(1.0, 0.2, 0.3);
        Elevator e1 = new Elevator("E1", new FloorRange(0, 18), 0, 1000, 10, 2.0, 2.0, 1.0, 0.5, bt);
        Elevator e2 = new Elevator("E2", new FloorRange(0, 18), 0, 1000, 10, 2.0, 2.0, 1.0, 0.5, bt);
        Elevator e3 = new Elevator("E3", new FloorRange(0, 18), 0, 1000, 10, 2.0, 2.0, 1.0, 0.5, bt);
        return new SimulationConfig(42, new Building(
                "Symmetric Tower", null, new FloorRange(0, 18),
                new BuildingMetadata(BuildingType.OFFICE, 0, 300, null, null),
                List.of(e1, e2, e3)));
    }

    public static TestSupport runAll() {
        TestSupport t = new TestSupport("AlgorithmsTest");
        System.out.println("=== Running AlgorithmsTest ===");

        // ---------------------------------------------------------------------
        // Shared invariants across ALL 4 algorithms
        // ---------------------------------------------------------------------
        List<ElevatorAllocator> allFour = List.of(
                new NearestCarAlgorithm(),
                new ScanLookAlgorithm(),
                new SectoringAlgorithm(),
                new DestinationControlAlgorithm()
        );

        t.test("[All 4] Express reachability: never assigns E2 to unserved floor 5", () -> {
            SimulationConfig ariel = arielTowerConfig();
            for (ElevatorAllocator algo : allFour) {
                algo.initialize(ariel);
                Request req = new Request("R1", 1.0, 0, 5);
                Response resp = algo.allocate(req);
                ContractValidator.validateResponse(resp, req, ariel);
                assertEquals("E1", resp.elevatorId(), algo.getName() + " must pick E1");
            }
        });

        t.test("[All 4] Capacity limit (persons): skips full car when another serves (src, dst)", () -> {
            SimulationConfig ariel = arielTowerConfig();
            for (ElevatorAllocator algo : allFour) {
                algo.initialize(ariel);
                algo.onStateUpdate(new ElevatorState("E1", 5.0, 0, List.of(12), 13, 975.0));
                algo.onStateUpdate(new ElevatorState("E2", 5.0, 10, List.of(), 0, 0.0));
                Request req = new Request("R2", 5.0, 0, 15);
                Response resp = algo.allocate(req);
                ContractValidator.validateResponse(resp, req, ariel);
                assertEquals("E2", resp.elevatorId(), algo.getName() + " must skip full E1");
            }
        });

        t.test("[All 4] Capacity limit (weight): skips overweight car", () -> {
            SimulationConfig ariel = arielTowerConfig();
            for (ElevatorAllocator algo : allFour) {
                algo.initialize(ariel);
                // E1 has 10 persons but 960kg (adding 75kg > 1000kg max_weight_kg)
                algo.onStateUpdate(new ElevatorState("E1", 5.0, 0, List.of(14), 10, 960.0));
                algo.onStateUpdate(new ElevatorState("E2", 5.0, 10, List.of(), 0, 0.0));
                Request req = new Request("R3", 5.0, 0, 14);
                Response resp = algo.allocate(req);
                assertEquals("E2", resp.elevatorId(), algo.getName() + " must skip overweight E1");
            }
        });

        t.test("[All 4] Fallback when every reachable car is full still returns a valid Response", () -> {
            SimulationConfig ariel = arielTowerConfig();
            for (ElevatorAllocator algo : allFour) {
                algo.initialize(ariel);
                algo.onStateUpdate(new ElevatorState("E1", 5.0, 0, List.of(5), 13, 975.0));
                algo.onStateUpdate(new ElevatorState("E2", 5.0, 10, List.of(18), 20, 1550.0));
                Request req = new Request("R4", 5.0, 0, 15);
                Response resp = algo.allocate(req);
                ContractValidator.validateResponse(resp, req, ariel);
            }
        });

        // ---------------------------------------------------------------------
        // 1. NearestCarAlgorithm
        // ---------------------------------------------------------------------
        t.test("[NearestCar] Prefers approaching same-direction car over opposite-direction car", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            NearestCarAlgorithm algo = new NearestCarAlgorithm();
            algo.initialize(sym);
            algo.onStateUpdate(new ElevatorState("E1", 10.0, 4, List.of(10), 1, 75.0)); // UP toward 6
            algo.onStateUpdate(new ElevatorState("E2", 10.0, 4, List.of(0), 1, 75.0));  // DOWN away from 6
            algo.onStateUpdate(new ElevatorState("E3", 10.0, 18, List.of(), 0, 0.0));   // IDLE far away
            Response resp = algo.allocate(new Request("N1", 10.0, 6, 12));
            assertEquals("E1", resp.elevatorId(), "Should pick approaching UP car E1");
        });

        t.test("[NearestCar] Prefers closer idle car over distant idle car", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            NearestCarAlgorithm algo = new NearestCarAlgorithm();
            algo.initialize(sym);
            algo.onStateUpdate(new ElevatorState("E1", 2.0, 0, List.of(), 0, 0.0));
            algo.onStateUpdate(new ElevatorState("E2", 2.0, 12, List.of(), 0, 0.0));
            algo.onStateUpdate(new ElevatorState("E3", 2.0, 18, List.of(), 0, 0.0));
            Response resp = algo.allocate(new Request("N2", 2.0, 11, 2));
            assertEquals("E2", resp.elevatorId(), "Should pick closest idle car E2 at floor 12");
        });

        // ---------------------------------------------------------------------
        // 2. ScanLookAlgorithm
        // ---------------------------------------------------------------------
        t.test("[ScanLook] Picks car with shortest LOOK completion time", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            ScanLookAlgorithm algo = new ScanLookAlgorithm();
            algo.initialize(sym);
            // E1 is busy with 3 stops; E2 is idle right at floor 5; E3 is idle at floor 18
            algo.onStateUpdate(new ElevatorState("E1", 5.0, 0, List.of(2, 4, 8), 3, 225.0));
            algo.onStateUpdate(new ElevatorState("E2", 5.0, 5, List.of(), 0, 0.0));
            algo.onStateUpdate(new ElevatorState("E3", 5.0, 18, List.of(), 0, 0.0));
            Response resp = algo.allocate(new Request("L1", 5.0, 6, 12));
            assertEquals("E2", resp.elevatorId(), "Should pick E2 with fastest LOOK completion");
        });

        t.test("[ScanLook] Handles downward reversal request validly", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            ScanLookAlgorithm algo = new ScanLookAlgorithm();
            algo.initialize(sym);
            algo.onStateUpdate(new ElevatorState("E1", 10.0, 3, List.of(10, 15), 2, 150.0));
            algo.onStateUpdate(new ElevatorState("E2", 10.0, 16, List.of(12, 8), 2, 150.0)); // already sweeping DOWN
            algo.onStateUpdate(new ElevatorState("E3", 10.0, 0, List.of(14), 1, 75.0));
            Response resp = algo.allocate(new Request("L2", 10.0, 11, 2));
            assertEquals("E2", resp.elevatorId(), "Should pick E2 already sweeping downward past 11");
        });

        // ---------------------------------------------------------------------
        // 3. SectoringAlgorithm
        // ---------------------------------------------------------------------
        t.test("[Sectoring] Partitions 1..18 into 3 contiguous zones for E1, E2, E3", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            SectoringAlgorithm algo = new SectoringAlgorithm();
            algo.initialize(sym);
            assertTrue(algo.getSector("E1").contains(3), "E1 should own low floor 3");
            assertTrue(algo.getSector("E2").contains(9), "E2 should own mid floor 9");
            assertTrue(algo.getSector("E3").contains(16), "E3 should own high floor 16");

            assertEquals("E1", algo.allocate(new Request("Z1", 1.0, 0, 3)).elevatorId(), "Low call -> E1");
            assertEquals("E2", algo.allocate(new Request("Z2", 1.1, 0, 9)).elevatorId(), "Mid call -> E2");
            assertEquals("E3", algo.allocate(new Request("Z3", 1.2, 0, 16)).elevatorId(), "High call -> E3");
        });

        t.test("[Sectoring] Overflows to adjacent sector when primary sector car is overloaded", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            SectoringAlgorithm algo = new SectoringAlgorithm();
            algo.initialize(sym);
            // Overload E1 with >4 queued stops far away while E2 is idle at floor 0
            algo.onStateUpdate(new ElevatorState("E1", 10.0, 6, List.of(5, 4, 3, 2, 1), 5, 375.0));
            algo.onStateUpdate(new ElevatorState("E2", 10.0, 0, List.of(), 0, 0.0));
            algo.onStateUpdate(new ElevatorState("E3", 10.0, 18, List.of(), 0, 0.0));
            Response resp = algo.allocate(new Request("Z4", 10.0, 0, 2));
            assertEquals("E2", resp.elevatorId(), "Should overflow from saturated E1 to idle E2");
        });

        // ---------------------------------------------------------------------
        // 4. DestinationControlAlgorithm
        // ---------------------------------------------------------------------
        t.test("[DestinationControl] Groups passengers heading to the exact same destination", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            DestinationControlAlgorithm algo = new DestinationControlAlgorithm();
            algo.initialize(sym);
            algo.allocate(new Request("D1", 1.0, 0, 15)); // E1
            algo.allocate(new Request("D2", 1.1, 0, 4));  // E2
            algo.allocate(new Request("D3", 1.2, 0, 9));  // E3
            Response grouped = algo.allocate(new Request("D4", 1.3, 0, 15));
            assertEquals("E1", grouped.elevatorId(), "Should group 0->15 with E1 already serving 0->15");
        });

        t.test("[DestinationControl] Avoids delaying crowded car when an idle car is cheaper", () -> {
            SimulationConfig sym = symmetricThreeCarConfig();
            DestinationControlAlgorithm algo = new DestinationControlAlgorithm();
            algo.initialize(sym);
            // Load E1 with 4 passengers heading to floor 18
            algo.allocate(new Request("D1", 1.0, 0, 18));
            algo.allocate(new Request("D2", 1.1, 0, 18));
            algo.allocate(new Request("D3", 1.2, 0, 18));
            algo.allocate(new Request("D4", 1.3, 0, 18));
            // New call 0 -> 2 would delay all 4 passengers on E1; should use idle E2 instead
            Response resp = algo.allocate(new Request("D5", 1.4, 0, 2));
            assertEquals("E2", resp.elevatorId(), "Should assign 0->2 to idle E2 to avoid delaying E1's 4 riders");
        });

        t.summary();
        return t;
    }

    public static void main(String[] args) {
        if (runAll().getFailed() > 0) System.exit(1);
    }
}
