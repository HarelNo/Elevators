package com.elevators.model;

import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingMetadata;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.Floors;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;

import java.util.HashSet;
import java.util.Set;

/**
 * Enforces all 8 mandatory semantic validation rules from CONTRACT.md §13
 * that JSON Schema alone cannot check.
 */
public final class ContractValidator {

    private ContractValidator() {}

    /**
     * Validates rules 1-5 and 7 on SimulationConfig.
     */
    public static void validateConfig(SimulationConfig config) {
        if (config == null || config.building() == null) {
            throw new IllegalArgumentException("SimulationConfig and building must not be null");
        }
        Building building = config.building();
        Floors buildingFloors = building.floors();
        Set<Integer> buildingFloorSet = buildingFloors.toSortedSet();

        // Rule 7: lobby_floor (if present) must be one of the building's floors
        BuildingMetadata meta = building.metadata();
        if (meta != null && meta.lobbyFloor() != null && !buildingFloorSet.contains(meta.lobbyFloor())) {
            throw new IllegalArgumentException(
                    "Rule 7 violated: metadata.lobby_floor (" + meta.lobbyFloor()
                            + ") is not in building.floors");
        }

        // Rules 1, 2, 3, 4, 5 for each elevator
        Set<String> seenIds = new HashSet<>();
        for (Elevator elevator : building.elevators()) {
            // Rule 1: unique elevator IDs
            if (!seenIds.add(elevator.id())) {
                throw new IllegalArgumentException(
                        "Rule 1 violated: duplicate elevator id '" + elevator.id() + "'");
            }
            // Rule 2: elevator floors must be a subset of building floors
            for (int f : elevator.floors().toSortedSet()) {
                if (!buildingFloorSet.contains(f)) {
                    throw new IllegalArgumentException(
                            "Rule 2 violated: elevator '" + elevator.id()
                                    + "' serves floor " + f + " which is not in building.floors");
                }
            }
            // Rule 3: initial_floor must be one of the elevator's floors
            if (!elevator.floors().contains(elevator.initialFloor())) {
                throw new IllegalArgumentException(
                        "Rule 3 violated: elevator '" + elevator.id()
                                + "' initial_floor (" + elevator.initialFloor()
                                + ") is not served by that elevator");
            }
            // Rule 4 (max >= min) and Rule 5 (min <= mean) are also enforced in record constructors
        }
    }

    /**
     * Validates rule 6 on a Request against the building configuration.
     */
    public static void validateRequest(Request request, SimulationConfig config) {
        if (request == null) {
            throw new IllegalArgumentException("Request must not be null");
        }
        if (request.src() == request.dst()) {
            throw new IllegalArgumentException(
                    "Rule 6 violated: request '" + request.requestId()
                            + "' has src == dst (" + request.src() + ")");
        }
        boolean anyServes = config.building().elevators().stream()
                .anyMatch(e -> e.serves(request.src(), request.dst()));
        if (!anyServes) {
            throw new IllegalArgumentException(
                    "Rule 6 violated: no elevator serves both src=" + request.src()
                            + " and dst=" + request.dst() + " for request '" + request.requestId() + "'");
        }
    }

    /**
     * Validates rule 8 on a Response against the Request and SimulationConfig.
     */
    public static void validateResponse(Response response, Request request, SimulationConfig config) {
        if (response == null) {
            throw new IllegalArgumentException("Response must not be null");
        }
        if (!response.requestId().equals(request.requestId())) {
            throw new IllegalArgumentException(
                    "Response request_id '" + response.requestId()
                            + "' does not match request '" + request.requestId() + "'");
        }
        Elevator assigned = config.building().elevators().stream()
                .filter(e -> e.id().equals(response.elevatorId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Rule 8 violated: unknown elevator_id '" + response.elevatorId() + "'"));

        if (!assigned.serves(request.src(), request.dst())) {
            throw new IllegalArgumentException(
                    "Rule 8 violated: elevator '" + assigned.id()
                            + "' does not serve both src=" + request.src()
                            + " and dst=" + request.dst());
        }
    }
}
