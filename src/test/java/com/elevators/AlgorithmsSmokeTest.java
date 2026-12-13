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
import com.elevators.model.Kinematics;

import java.util.List;

/**
 * Self-contained verification suite for ContractValidator, Kinematics, and all 4 allocation algorithms.
 */
public class AlgorithmsSmokeTest {

    private static SimulationConfig arielTowerConfig() {
        Elevator e1 = new Elevator(
                "E1",
                new FloorRange(-2, 20),
                0,
                1000,
                13,
                2.0,
                2.5,
                0.8,
                0.3,
                new BoardingTime(1.2, 0.3, 0.3)
        );
        Elevator e2 = new Elevator(
                "E2",
                new FloorList(List.of(0, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20)),
                10,
                1600,
                20,
                1.8,
                2.2,
                1.2,
                0.4,
                new BoardingTime(1.0, 0.2, 0.3)
        );
        Building building = new Building(
                "Ariel Tower",
                "1 Science Park, Ariel",
                new FloorRange(-2, 20),
                new BuildingMetadata(BuildingType.OFFICE, 0, 900, "Asia/Jerusalem", null),
                List.of(e1, e2)
        );
        return new SimulationConfig(42, building);
    }

    private static SimulationConfig symmetricThreeCarConfig() {
        BoardingTime bt = new BoardingTime(1.0, 0.2, 0.3);
        Elevator e1 = new Elevator("E1", new FloorRange(0, 18), 0, 1000, 10, 2.0, 2.0, 1.0, 0.5, bt);
        Elevator e2 = new Elevator("E2", new FloorRange(0, 18), 0, 1000, 10, 2.0, 2.0, 1.0, 0.5, bt);
        Elevator e3 = new Elevator("E3", new FloorRange(0, 18), 0, 1000, 10, 2.0, 2.0, 1.0, 0.5, bt);
        Building building = new Building(
                "Symmetric Tower",
                null,
                new FloorRange(0, 18),
                new BuildingMetadata(BuildingType.OFFICE, 0, 300, null, null),
                List.of(e1, e2, e3)
        );
        return new SimulationConfig(42, building);
    }

    public static void main(String[] args) {
        SimulationConfig ariel = arielTowerConfig();
        ContractValidator.validateConfig(ariel);

        // 1. Kinematics sanity check (triangular vs trapezoidal)
        double tTri = Kinematics.travelTime(1.0, 1.0, 0.5); // dCrit = 2.0 -> triangular: 2*sqrt(1/0.5) = 2*sqrt(2)
        assertClose(tTri, 2.0 * Math.sqrt(2.0), 1e-6, "Triangular travelTime");
        double tTrap = Kinematics.travelTime(10.0, 1.0, 0.5); // dCrit = 2.0 -> trapezoidal: 10/1 + 1/0.5 = 12.0
        assertClose(tTrap, 12.0, 1e-6, "Trapezoidal travelTime");

        // 2. Express reachability check across ALL 4 algorithms:
        // Floor 5 is NOT served by E2, so every algorithm MUST choose E1.
        List<ElevatorAllocator> allFour = List.of(
                new NearestCarAlgorithm(),
                new ScanLookAlgorithm(),
                new SectoringAlgorithm(),
                new DestinationControlAlgorithm()
        );
        for (ElevatorAllocator algo : allFour) {
            algo.initialize(ariel);
            Request req = new Request("R1", 3.10, 0, 5);
            Response resp = algo.allocate(req);
            ContractValidator.validateResponse(resp, req, ariel);
            assertEqual("E1", resp.elevatorId(), algo.getName() + " must assign E1 for floor 5");
        }

        // 3. Capacity check across ALL 4 algorithms:
        // E1 is full (13/13) at floor 0, E2 is empty at floor 10; request 0 -> 15 must pick E2.
        for (ElevatorAllocator algo : allFour) {
            algo.initialize(ariel);
            algo.onStateUpdate(new ElevatorState("E1", 5.0, 0, List.of(12), 13, 980.0));
            algo.onStateUpdate(new ElevatorState("E2", 5.0, 10, List.of(), 0, 0.0));
            Request req = new Request("R2", 5.0, 0, 15);
            Response resp = algo.allocate(req);
            ContractValidator.validateResponse(resp, req, ariel);
            assertEqual("E2", resp.elevatorId(), algo.getName() + " must skip full E1 for E2");
        }

        // 4. NearestCarAlgorithm direction preference:
        // E1 at floor 4 moving UP toward 10; E2 at floor 4 moving DOWN toward 0.
        // Request 6 -> 12 (UP) must prefer E1.
        SimulationConfig sym = symmetricThreeCarConfig();
        NearestCarAlgorithm nearest = new NearestCarAlgorithm();
        nearest.initialize(sym);
        nearest.onStateUpdate(new ElevatorState("E1", 10.0, 4, List.of(10), 1, 75.0));
        nearest.onStateUpdate(new ElevatorState("E2", 10.0, 4, List.of(0), 1, 75.0));
        nearest.onStateUpdate(new ElevatorState("E3", 10.0, 18, List.of(), 0, 0.0));
        Response nearestResp = nearest.allocate(new Request("R3", 10.0, 6, 12));
        assertEqual("E1", nearestResp.elevatorId(), "NearestCar should prefer same-direction approaching car E1");

        // 5. SectoringAlgorithm zone partitioning:
        // Floors 1..18 split across E1 (1..6), E2 (7..12), E3 (13..18).
        SectoringAlgorithm sectoring = new SectoringAlgorithm();
        sectoring.initialize(sym);
        assertEqual("E1", sectoring.allocate(new Request("S1", 1.0, 0, 3)).elevatorId(), "Sectoring low zone -> E1");
        assertEqual("E2", sectoring.allocate(new Request("S2", 1.1, 0, 9)).elevatorId(), "Sectoring mid zone -> E2");
        assertEqual("E3", sectoring.allocate(new Request("S3", 1.2, 0, 16)).elevatorId(), "Sectoring high zone -> E3");

        // 6. DestinationControlAlgorithm destination grouping:
        // E1 already carries a passenger 0 -> 15; E2 carries 0 -> 4; E3 carries 0 -> 9.
        // A new passenger 0 -> 15 should group into E1 (zero extra stop overhead).
        DestinationControlAlgorithm destCtrl = new DestinationControlAlgorithm();
        destCtrl.initialize(sym);
        destCtrl.allocate(new Request("D1", 1.0, 0, 15)); // assigns E1
        destCtrl.allocate(new Request("D2", 1.1, 0, 4));  // assigns E2
        destCtrl.allocate(new Request("D3", 1.2, 0, 9));  // assigns E3
        Response grouped = destCtrl.allocate(new Request("D4", 1.3, 0, 15));
        assertEqual("E1", grouped.elevatorId(), "DestinationControl should group 0->15 with existing 0->15 car E1");

        System.out.println("ALL SMOKE TESTS PASSED!");
    }

    private static void assertEqual(Object expected, Object actual, String message) {
        if (!expected.equals(actual)) {
            throw new AssertionError(message + " | expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertClose(double actual, double expected, double eps, String message) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(message + " | expected=" + expected + ", actual=" + actual);
        }
    }
}
