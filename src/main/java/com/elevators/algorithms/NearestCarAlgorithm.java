package com.elevators.algorithms;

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

/**
 * Algorithm 1: Nearest Car with Direction (SPEC.md §6.2).
 *
 * Adapts the classic Figure-of-Suitability (FS) elevator dispatch heuristic to destination calls.
 * Scores each eligible elevator by its distance to src, whether it is idle or moving toward src,
 * whether its direction matches sign(dst - src), and a light penalty for existing queued stops.
 */
public class NearestCarAlgorithm implements ElevatorAllocator {

    private static final double AVG_PASSENGER_KG = 75.0;
    private static final double REVERSAL_PENALTY = 1.5;
    private static final double QUEUE_STOP_PENALTY = 0.5;

    private SimulationConfig config;
    private int floorSpan;
    private final Map<String, Elevator> specs = new LinkedHashMap<>();
    private final Map<String, ElevatorState> states = new LinkedHashMap<>();
    private final Map<String, List<Integer>> predictedQueues = new LinkedHashMap<>();

    @Override
    public String getName() {
        return "Nearest Car with Direction";
    }

    @Override
    public void initialize(SimulationConfig config) {
        ContractValidator.validateConfig(config);
        this.config = config;
        this.specs.clear();
        this.states.clear();
        this.predictedQueues.clear();

        int minF = config.building().floors().minFloor();
        int maxF = config.building().floors().maxFloor();
        this.floorSpan = (maxF - minF) + 1;

        for (Elevator e : config.building().elevators()) {
            specs.put(e.id(), e);
            states.put(e.id(), ElevatorState.initial(e));
            predictedQueues.put(e.id(), new ArrayList<>());
        }
    }

    @Override
    public void onStateUpdate(ElevatorState state) {
        Objects.requireNonNull(state, "state must not be null");
        if (!specs.containsKey(state.elevatorId())) {
            return;
        }
        states.put(state.elevatorId(), state);
        predictedQueues.put(state.elevatorId(), new ArrayList<>(state.queue()));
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
        Elevator best = null;
        double bestScore = Double.NEGATIVE_INFINITY;

        for (Elevator candidate : candidates) {
            double score = computeFigureOfSuitability(candidate, request);
            if (best == null || isBetter(candidate, score, best, bestScore)) {
                best = candidate;
                bestScore = score;
            }
        }

        // Update internal predicted queue for the chosen elevator
        List<Integer> q = predictedQueues.get(best.id());
        if (q.isEmpty() || q.get(q.size() - 1) != request.src()) {
            q.add(request.src());
        }
        if (q.isEmpty() || q.get(q.size() - 1) != request.dst()) {
            q.add(request.dst());
        }

        return new Response(request.requestId(), best.id());
    }

    private double computeFigureOfSuitability(Elevator elevator, Request request) {
        ElevatorState st = states.get(elevator.id());
        List<Integer> queue = predictedQueues.get(elevator.id());
        int currentFloor = st.floor();
        int src = request.src();
        int reqDir = request.direction(); // +1 UP, -1 DOWN

        int elevDir = 0;
        if (!queue.isEmpty()) {
            elevDir = Integer.compare(queue.get(0), currentFloor);
        }

        int distance = Math.abs(currentFloor - src);
        double fs;

        if (elevDir == 0) {
            // Idle elevator
            fs = (floorSpan + 1.0) - distance;
        } else {
            boolean movingTowardSrc = (elevDir > 0 && src >= currentFloor)
                    || (elevDir < 0 && src <= currentFloor);
            if (movingTowardSrc && elevDir == reqDir) {
                // Moving toward src in the same direction as the request
                fs = (floorSpan + 2.0) - distance;
            } else if (movingTowardSrc) {
                // Moving toward src but will need to reverse for dst
                fs = (floorSpan + 1.0) - distance - REVERSAL_PENALTY;
            } else {
                // Moving away from src
                fs = 1.0;
            }
        }

        // Penalize busy queues slightly so evenly-distant cars share load
        return fs - QUEUE_STOP_PENALTY * queue.size();
    }

    private boolean isBetter(Elevator cand, double candScore, Elevator best, double bestScore) {
        if (Math.abs(candScore - bestScore) > 1e-9) {
            return candScore > bestScore;
        }
        // Tie-breaker 1: lower occupancy ratio
        double candOcc = occupancyRatio(cand, states.get(cand.id()));
        double bestOcc = occupancyRatio(best, states.get(best.id()));
        if (Math.abs(candOcc - bestOcc) > 1e-9) {
            return candOcc < bestOcc;
        }
        // Tie-breaker 2: higher max speed
        if (Math.abs(cand.maxSpeedFloorsPerS() - best.maxSpeedFloorsPerS()) > 1e-9) {
            return cand.maxSpeedFloorsPerS() > best.maxSpeedFloorsPerS();
        }
        // Tie-breaker 3: deterministic lexicographical ID
        return cand.id().compareTo(best.id()) < 0;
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

    private double occupancyRatio(Elevator e, ElevatorState st) {
        int persons = st.persons() != null ? st.persons() : 0;
        return (double) persons / e.maxPersons();
    }

    private void ensureInitialized() {
        if (config == null) {
            throw new IllegalStateException("Algorithm must be initialized with SimulationConfig before use");
        }
    }
}
