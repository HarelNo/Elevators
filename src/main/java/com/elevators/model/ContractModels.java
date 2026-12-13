package com.elevators.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Core immutable data models strictly matching CONTRACT.md (JSON Schema draft 2020-12).
 * All JSON property names in CONTRACT.md use snake_case; these Java records map 1-to-1.
 */
public final class ContractModels {

    private ContractModels() {}

    /** Building traffic hint from BuildingMetadata.building_type. */
    public enum BuildingType {
        OFFICE("office"),
        RESIDENTIAL("residential"),
        HOTEL("hotel"),
        HOSPITAL("hospital"),
        MIXED("mixed");

        private final String jsonValue;

        BuildingType(String jsonValue) {
            this.jsonValue = jsonValue;
        }

        public String jsonValue() {
            return jsonValue;
        }

        public static BuildingType fromJson(String value) {
            if (value == null) return null;
            for (BuildingType type : values()) {
                if (type.jsonValue.equals(value)) {
                    return type;
                }
            }
            throw new IllegalArgumentException("Invalid building_type: " + value);
        }
    }

    /** Output CSV event types from CONTRACT.md §12. */
    public enum OutputEvent {
        ASSIGN,
        PICKUP,
        DROPOFF
    }

    /**
     * Floor set representation: either a contiguous inclusive range {"min", "max"}
     * or an explicit non-empty list of unique integer floors.
     */
    public sealed interface Floors permits FloorRange, FloorList {
        boolean contains(int floor);
        int minFloor();
        int maxFloor();
        int count();
        Set<Integer> toSortedSet();
    }

    public record FloorRange(int min, int max) implements Floors {
        public FloorRange {
            if (max < min) {
                throw new IllegalArgumentException("FloorRange requires max >= min, got min=" + min + ", max=" + max);
            }
        }

        @Override
        public boolean contains(int floor) {
            return floor >= min && floor <= max;
        }

        @Override
        public int minFloor() {
            return min;
        }

        @Override
        public int maxFloor() {
            return max;
        }

        @Override
        public int count() {
            return (max - min) + 1;
        }

        @Override
        public Set<Integer> toSortedSet() {
            TreeSet<Integer> set = new TreeSet<>();
            for (int f = min; f <= max; f++) {
                set.add(f);
            }
            return Collections.unmodifiableNavigableSet(set);
        }
    }

    public record FloorList(List<Integer> floors) implements Floors {
        public FloorList {
            Objects.requireNonNull(floors, "floors must not be null");
            if (floors.isEmpty()) {
                throw new IllegalArgumentException("FloorList must contain at least one floor");
            }
            Set<Integer> unique = new LinkedHashSet<>(floors);
            if (unique.size() != floors.size()) {
                throw new IllegalArgumentException("FloorList must not contain duplicate floors");
            }
            floors = List.copyOf(floors);
        }

        @Override
        public boolean contains(int floor) {
            return floors.contains(floor);
        }

        @Override
        public int minFloor() {
            return floors.stream().mapToInt(Integer::intValue).min().orElseThrow();
        }

        @Override
        public int maxFloor() {
            return floors.stream().mapToInt(Integer::intValue).max().orElseThrow();
        }

        @Override
        public int count() {
            return floors.size();
        }

        @Override
        public Set<Integer> toSortedSet() {
            return Collections.unmodifiableNavigableSet(new TreeSet<>(floors));
        }
    }

    /** Root configuration object (SimulationConfig). */
    public record SimulationConfig(int seed, Building building) {
        public SimulationConfig {
            Objects.requireNonNull(building, "building must not be null");
        }
    }

    /** Building static specification (Building). */
    public record Building(
            String name,
            String address,
            Floors floors,
            BuildingMetadata metadata,
            List<Elevator> elevators
    ) {
        public Building {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Building.name must be non-empty");
            }
            Objects.requireNonNull(floors, "Building.floors must not be null");
            Objects.requireNonNull(elevators, "Building.elevators must not be null");
            if (elevators.isEmpty()) {
                throw new IllegalArgumentException("Building.elevators must have at least one elevator");
            }
            elevators = List.copyOf(elevators);
        }
    }

    /** Optional building hints (BuildingMetadata). */
    public record BuildingMetadata(
            BuildingType buildingType,
            Integer lobbyFloor,
            Integer occupants,
            String timezone,
            String notes
    ) {
        public BuildingMetadata {
            if (occupants != null && occupants < 0) {
                throw new IllegalArgumentException("occupants must be >= 0");
            }
        }
    }

    /** Per-passenger boarding/alighting normal distribution parameters (boarding_time_s). */
    public record BoardingTime(double mean, double std, double min) {
        public BoardingTime {
            if (mean <= 0) {
                throw new IllegalArgumentException("boarding_time_s.mean must be > 0");
            }
            if (std < 0) {
                throw new IllegalArgumentException("boarding_time_s.std must be >= 0");
            }
            if (min < 0) {
                throw new IllegalArgumentException("boarding_time_s.min must be >= 0");
            }
            if (min > mean) {
                throw new IllegalArgumentException("boarding_time_s.min must be <= mean");
            }
        }
    }

    /** Static elevator parameters (Elevator). */
    public record Elevator(
            String id,
            Floors floors,
            int initialFloor,
            double maxWeightKg,
            int maxPersons,
            double doorOpenS,
            double doorCloseS,
            double maxSpeedFloorsPerS,
            double accelerationFloorsPerS2,
            BoardingTime boardingTimeS
    ) {
        public Elevator {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Elevator.id must be non-empty");
            }
            Objects.requireNonNull(floors, "Elevator.floors must not be null");
            if (maxWeightKg <= 0) {
                throw new IllegalArgumentException("max_weight_kg must be > 0");
            }
            if (maxPersons < 1) {
                throw new IllegalArgumentException("max_persons must be >= 1");
            }
            if (doorOpenS < 0 || doorCloseS < 0) {
                throw new IllegalArgumentException("door_open_s and door_close_s must be >= 0");
            }
            if (maxSpeedFloorsPerS <= 0 || accelerationFloorsPerS2 <= 0) {
                throw new IllegalArgumentException("max_speed_floors_per_s and acceleration_floors_per_s2 must be > 0");
            }
            Objects.requireNonNull(boardingTimeS, "boarding_time_s must not be null");
        }

        public boolean serves(int src, int dst) {
            return floors.contains(src) && floors.contains(dst);
        }
    }

    /** Dynamic elevator state update (ElevatorState). */
    public record ElevatorState(
            String elevatorId,
            double timeS,
            int floor,
            List<Integer> queue,
            Integer persons,
            Double loadKg
    ) {
        public ElevatorState {
            Objects.requireNonNull(elevatorId, "elevator_id must not be null");
            if (timeS < 0) {
                throw new IllegalArgumentException("time_s must be >= 0");
            }
            Objects.requireNonNull(queue, "queue must not be null");
            if (persons != null && persons < 0) {
                throw new IllegalArgumentException("persons must be >= 0");
            }
            if (loadKg != null && loadKg < 0) {
                throw new IllegalArgumentException("load_kg must be >= 0");
            }
            queue = List.copyOf(queue);
        }

        public static ElevatorState initial(Elevator elevator) {
            return new ElevatorState(elevator.id(), 0.0, elevator.initialFloor(), List.of(), 0, 0.0);
        }
    }

    /** Single passenger destination dispatch call (Request). */
    public record Request(
            String requestId,
            double timeS,
            int src,
            int dst
    ) {
        public Request {
            if (requestId == null || requestId.isBlank()) {
                throw new IllegalArgumentException("request_id must be non-empty");
            }
            if (timeS < 0) {
                throw new IllegalArgumentException("time_s must be >= 0");
            }
        }

        /** Returns +1 for UP, -1 for DOWN, 0 if src == dst. */
        public int direction() {
            return Integer.compare(dst, src);
        }
    }

    /** Allocator assignment response (Response). */
    public record Response(String requestId, String elevatorId) {
        public Response {
            Objects.requireNonNull(requestId, "request_id must not be null");
            Objects.requireNonNull(elevatorId, "elevator_id must not be null");
        }
    }

    /** Single row in output.csv (OutputCsvRow). */
    public record OutputRow(
            String requestId,
            double timeS,
            int src,
            int dst,
            String elevatorId,
            OutputEvent event,
            int floor
    ) {
        public OutputRow {
            Objects.requireNonNull(requestId);
            Objects.requireNonNull(elevatorId);
            Objects.requireNonNull(event);
            if (timeS < 0) {
                throw new IllegalArgumentException("time_s must be >= 0");
            }
        }
    }
}
