package com.elevators.algorithms;

import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingMetadata;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.ElevatorState;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Algorithm 3: Sectoring / Zoning (SPEC.md §6.4).
 *
 * Partitions the building's non-lobby floors into contiguous vertical sectors (zones)
 * assigned to elevators. Express/restricted elevators naturally own their served floor span,
 * while full-range elevators divide the building into equal contiguous zones.
 * Includes load-aware overflow to adjacent sectors when a primary-sector car is saturated.
 */
public class SectoringAlgorithm implements ElevatorAllocator {

    private static final double AVG_PASSENGER_KG = 75.0;
    private static final int OVERFLOW_QUEUE_THRESHOLD = 4;
    private static final double OVERFLOW_WAIT_RATIO = 2.0;

    /** Inclusive vertical floor sector assigned to an elevator. */
    public record Sector(int minFloor, int maxFloor, int anchorFloor) {
        public boolean contains(int floor) {
            return floor >= minFloor && floor <= maxFloor;
        }

        public int distanceTo(int floor) {
            if (contains(floor)) return 0;
            return floor < minFloor ? (minFloor - floor) : (floor - maxFloor);
        }
    }

    private SimulationConfig config;
    private int lobbyFloor;
    private final Map<String, Elevator> specs = new LinkedHashMap<>();
    private final Map<String, ElevatorState> states = new LinkedHashMap<>();
    private final Map<String, List<Integer>> plannedQueues = new LinkedHashMap<>();
    private final Map<String, Integer> sweepDirections = new LinkedHashMap<>();
    private final Map<String, Sector> elevatorSectors = new LinkedHashMap<>();

    @Override
    public String getName() {
        return "Sectoring / Zoning";
    }

    @Override
    public void initialize(SimulationConfig config) {
        ContractValidator.validateConfig(config);
        this.config = config;
        this.specs.clear();
        this.states.clear();
        this.plannedQueues.clear();
        this.sweepDirections.clear();
        this.elevatorSectors.clear();

        Building building = config.building();
        this.lobbyFloor = resolveLobbyFloor(building);

        Set<Integer> buildingFloors = building.floors().toSortedSet();
        List<Elevator> fullRangeCars = new ArrayList<>();
        List<Elevator> restrictedCars = new ArrayList<>();

        for (Elevator e : building.elevators()) {
            specs.put(e.id(), e);
            states.put(e.id(), ElevatorState.initial(e));
            plannedQueues.put(e.id(), new ArrayList<>());
            sweepDirections.put(e.id(), 0);

            if (e.floors().count() == buildingFloors.size()) {
                fullRangeCars.add(e);
            } else {
                restrictedCars.add(e);
            }
        }

        // Restricted/express elevators own the non-lobby span of floors they actually serve
        for (Elevator e : restrictedCars) {
            List<Integer> nonLobby = e.floors().toSortedSet().stream()
                    .filter(f -> f != lobbyFloor)
                    .toList();
            if (nonLobby.isEmpty()) {
                elevatorSectors.put(e.id(), new Sector(lobbyFloor, lobbyFloor, lobbyFloor));
            } else {
                int minF = nonLobby.get(0);
                int maxF = nonLobby.get(nonLobby.size() - 1);
                elevatorSectors.put(e.id(), new Sector(minF, maxF, (minF + maxF) / 2));
            }
        }

        // Partition building's non-lobby floors evenly among full-range elevators
        if (!fullRangeCars.isEmpty()) {
            List<Integer> sortedNonLobby = buildingFloors.stream()
                    .filter(f -> f != lobbyFloor)
                    .toList();
            if (sortedNonLobby.isEmpty()) {
                for (Elevator e : fullRangeCars) {
                    elevatorSectors.put(e.id(), new Sector(lobbyFloor, lobbyFloor, lobbyFloor));
                }
            } else {
                int total = sortedNonLobby.size();
                int k = fullRangeCars.size();
                for (int i = 0; i < k; i++) {
                    int startIdx = (int) Math.floor((double) i * total / k);
                    int endIdx = (int) Math.floor((double) (i + 1) * total / k) - 1;
                    if (endIdx < startIdx) {
                        endIdx = startIdx;
                    }
                    int minF = sortedNonLobby.get(startIdx);
                    int maxF = sortedNonLobby.get(Math.min(endIdx, total - 1));
                    elevatorSectors.put(fullRangeCars.get(i).id(), new Sector(minF, maxF, (minF + maxF) / 2));
                }
            }
        }
    }

    /** Returns the computed home sector for a given elevator ID (useful for testing/inspection). */
    public Sector getSector(String elevatorId) {
        return elevatorSectors.get(elevatorId);
    }

    @Override
    public void onStateUpdate(ElevatorState state) {
        Objects.requireNonNull(state, "state must not be null");
        if (!specs.containsKey(state.elevatorId())) {
            return;
        }
        states.put(state.elevatorId(), state);
        List<Integer> q = new ArrayList<>(state.queue());
        plannedQueues.put(state.elevatorId(), q);
        if (q.isEmpty()) {
            sweepDirections.put(state.elevatorId(), 0);
        } else {
            int dir = Integer.compare(q.get(0), state.floor());
            if (dir != 0) {
                sweepDirections.put(state.elevatorId(), dir);
            }
        }
    }

    @Override
    public Response allocate(Request request) {
        ensureInitialized();
        ContractValidator.validateRequest(request, config);

        List<Elevator> reachable = new ArrayList<>();
        List<Elevator> available = new ArrayList<>();
        for (Elevator e : specs.values()) {
            if (!e.serves(request.src(), request.dst())) {
                continue;
            }
            reachable.add(e);
            if (hasCapacity(e, states.get(e.id()))) {
                available.add(e);
            }
        }

        List<Elevator> candidates = available.isEmpty() ? reachable : available;

        // Target floor used to choose sector:
        // - Up-traffic from lobby -> destination's sector
        // - Down-traffic to lobby -> origin's sector
        // - Inter-floor -> destination's sector
        int sectorKeyFloor = (request.dst() == lobbyFloor) ? request.src() : request.dst();

        List<Elevator> primaryCandidates = new ArrayList<>();
        for (Elevator e : candidates) {
            Sector sector = elevatorSectors.get(e.id());
            if (sector != null && sector.contains(sectorKeyFloor)) {
                primaryCandidates.add(e);
            }
        }

        CandidateEval bestPrimary = evaluateBest(primaryCandidates, request, sectorKeyFloor);
        CandidateEval bestOverall = evaluateBest(candidates, request, sectorKeyFloor);

        CandidateEval chosen;
        if (bestPrimary == null) {
            chosen = bestOverall;
        } else {
            // Check load-aware overflow conditions (SPEC.md §6.4)
            boolean primaryOverloaded = plannedQueues.get(bestPrimary.elevator.id()).size() > OVERFLOW_QUEUE_THRESHOLD;
            boolean muchFasterOverflow = bestOverall != null
                    && !bestOverall.elevator.id().equals(bestPrimary.elevator.id())
                    && bestPrimary.estTime > OVERFLOW_WAIT_RATIO * bestOverall.estTime;

            chosen = (primaryOverloaded || muchFasterOverflow) ? bestOverall : bestPrimary;
        }

        // Persist updated schedule and sweep direction
        plannedQueues.put(chosen.elevator.id(), chosen.schedule);
        if (!chosen.schedule.isEmpty()) {
            int curFloor = states.get(chosen.elevator.id()).floor();
            int newDir = Integer.compare(chosen.schedule.get(0), curFloor);
            if (newDir != 0) {
                sweepDirections.put(chosen.elevator.id(), newDir);
            }
        }

        return new Response(request.requestId(), chosen.elevator.id());
    }

    private CandidateEval evaluateBest(List<Elevator> pool, Request request, int sectorKeyFloor) {
        CandidateEval best = null;
        for (Elevator e : pool) {
            ElevatorState st = states.get(e.id());
            List<Integer> currentQueue = plannedQueues.get(e.id());
            int currentDir = sweepDirections.getOrDefault(e.id(), 0);

            List<Integer> schedule = ScanLookAlgorithm.buildLookScheduleWithRequest(
                    st.floor(), currentDir, currentQueue, request.src(), request.dst());
            double estTime = ScanLookAlgorithm.estimateRequestCompletionTime(
                    e, st.floor(), schedule, request.src(), request.dst());

            Sector sector = elevatorSectors.get(e.id());
            int sectorDist = sector != null ? sector.distanceTo(sectorKeyFloor) : 0;

            CandidateEval eval = new CandidateEval(e, schedule, estTime, sectorDist);
            if (best == null || isBetter(eval, best)) {
                best = eval;
            }
        }
        return best;
    }

    private boolean isBetter(CandidateEval cand, CandidateEval best) {
        if (Math.abs(cand.estTime - best.estTime) > 1e-9) {
            return cand.estTime < best.estTime;
        }
        if (cand.sectorDist != best.sectorDist) {
            return cand.sectorDist < best.sectorDist;
        }
        return cand.elevator.id().compareTo(best.elevator.id()) < 0;
    }

    private static int resolveLobbyFloor(Building building) {
        BuildingMetadata meta = building.metadata();
        if (meta != null && meta.lobbyFloor() != null) {
            return meta.lobbyFloor();
        }
        if (building.floors().contains(0)) {
            return 0;
        }
        return building.floors().minFloor();
    }

    private boolean hasCapacity(Elevator e, ElevatorState st) {
        if (st.persons() != null && st.persons() >= e.maxPersons()) {
            return false;
        }
        if (st.loadKg() != null && (st.loadKg() + AVG_PASSENGER_KG) > e.maxWeightKg()) {
            return false;
        }
        return true;
    }

    private void ensureInitialized() {
        if (config == null) {
            throw new IllegalStateException("Algorithm must be initialized with SimulationConfig before use");
        }
    }

    private record CandidateEval(Elevator elevator, List<Integer> schedule, double estTime, int sectorDist) {}
}
