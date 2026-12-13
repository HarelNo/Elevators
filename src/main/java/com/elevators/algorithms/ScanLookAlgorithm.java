package com.elevators.algorithms;

import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.ElevatorState;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;
import com.elevators.model.Kinematics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Algorithm 2: SCAN / LOOK — Directional Collective Control (SPEC.md §6.3).
 *
 * Each elevator sweeps monotonically in its current direction, servicing all queued stops
 * up to the furthest requested stop (LOOK, avoiding empty trips to building extremes),
 * then reverses. Incoming requests are assigned to the eligible elevator whose LOOK schedule
 * yields the lowest estimated total completion time (with a small same-direction bonus).
 */
public class ScanLookAlgorithm implements ElevatorAllocator {

    private static final double AVG_PASSENGER_KG = 75.0;
    private static final double SAME_DIRECTION_BONUS_S = 1.5;

    private SimulationConfig config;
    private final Map<String, Elevator> specs = new LinkedHashMap<>();
    private final Map<String, ElevatorState> states = new LinkedHashMap<>();
    private final Map<String, List<Integer>> plannedQueues = new LinkedHashMap<>();
    private final Map<String, Integer> sweepDirections = new LinkedHashMap<>();

    @Override
    public String getName() {
        return "SCAN / LOOK (Directional Collective Control)";
    }

    @Override
    public void initialize(SimulationConfig config) {
        ContractValidator.validateConfig(config);
        this.config = config;
        this.specs.clear();
        this.states.clear();
        this.plannedQueues.clear();
        this.sweepDirections.clear();

        for (Elevator e : config.building().elevators()) {
            specs.put(e.id(), e);
            states.put(e.id(), ElevatorState.initial(e));
            plannedQueues.put(e.id(), new ArrayList<>());
            sweepDirections.put(e.id(), 0);
        }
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
        Elevator best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        List<Integer> bestSchedule = null;

        for (Elevator candidate : candidates) {
            ElevatorState st = states.get(candidate.id());
            List<Integer> currentQueue = plannedQueues.get(candidate.id());
            int currentDir = sweepDirections.getOrDefault(candidate.id(), 0);

            List<Integer> candidateSchedule = buildLookScheduleWithRequest(
                    st.floor(), currentDir, currentQueue, request.src(), request.dst());
            double estTotalTime = estimateRequestCompletionTime(
                    candidate, st.floor(), candidateSchedule, request.src(), request.dst());

            // Slight bonus if already sweeping in the same direction and hasn't passed src
            boolean sameDirAhead = currentDir == request.direction()
                    && ((currentDir > 0 && request.src() >= st.floor())
                    || (currentDir < 0 && request.src() <= st.floor()));
            double score = sameDirAhead ? Math.max(0.0, estTotalTime - SAME_DIRECTION_BONUS_S) : estTotalTime;

            if (best == null || isBetter(candidate, score, best, bestScore)) {
                best = candidate;
                bestScore = score;
                bestSchedule = candidateSchedule;
            }
        }

        // Persist updated LOOK schedule and direction for chosen elevator
        plannedQueues.put(best.id(), bestSchedule);
        if (!bestSchedule.isEmpty()) {
            int curFloor = states.get(best.id()).floor();
            int newDir = Integer.compare(bestSchedule.get(0), curFloor);
            if (newDir != 0) {
                sweepDirections.put(best.id(), newDir);
            }
        }

        return new Response(request.requestId(), best.id());
    }

    /**
     * Builds a LOOK-ordered stop list that includes all existing stops plus src and dst,
     * guaranteeing that dst appears strictly after src in the resulting stop sequence.
     */
    static List<Integer> buildLookScheduleWithRequest(
            int currentFloor, int currentDir, List<Integer> existingQueue, int src, int dst) {

        TreeSet<Integer> stops = new TreeSet<>(existingQueue);
        stops.add(src);

        int dir = currentDir;
        if (dir == 0) {
            if (!existingQueue.isEmpty()) {
                dir = Integer.compare(existingQueue.get(0), currentFloor);
            }
            if (dir == 0) {
                dir = Integer.compare(src, currentFloor);
            }
            if (dir == 0) {
                dir = Integer.compare(dst, src);
            }
        }

        List<Integer> schedule = new ArrayList<>();
        List<Integer> ahead = new ArrayList<>();
        List<Integer> behind = new ArrayList<>();

        for (int f : stops) {
            if (dir >= 0) {
                if (f >= currentFloor) ahead.add(f);
                else behind.add(f);
            } else {
                if (f <= currentFloor) ahead.add(f);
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

        schedule.addAll(ahead);
        schedule.addAll(behind);

        // Insert dst into the first valid LOOK position strictly after src
        int srcIdx = schedule.indexOf(src);
        int reqDir = Integer.compare(dst, src);

        // Check if dst is already in schedule after src
        for (int i = srcIdx + 1; i < schedule.size(); i++) {
            if (schedule.get(i) == dst) {
                return schedule;
            }
        }

        // Determine travel direction right after src
        int legDir;
        if (srcIdx + 1 < schedule.size()) {
            legDir = Integer.compare(schedule.get(srcIdx + 1), src);
        } else {
            legDir = reqDir;
        }

        if (legDir == reqDir) {
            // Insert dst in sorted order along the current sweep segment after src
            int insertPos = srcIdx + 1;
            while (insertPos < schedule.size()) {
                int stop = schedule.get(insertPos);
                int prev = schedule.get(insertPos - 1);
                int segDir = Integer.compare(stop, prev);
                if (segDir != reqDir) {
                    // Reversal point reached; insert dst before reversal
                    break;
                }
                if ((reqDir > 0 && dst < stop) || (reqDir < 0 && dst > stop)) {
                    break;
                }
                insertPos++;
            }
            schedule.add(insertPos, dst);
        } else {
            // Wait until the sweep reverses into reqDir, then insert in sorted order
            int insertPos = srcIdx + 1;
            boolean reversed = false;
            while (insertPos < schedule.size()) {
                int stop = schedule.get(insertPos);
                int prev = schedule.get(insertPos - 1);
                int segDir = Integer.compare(stop, prev);
                if (!reversed && segDir == reqDir) {
                    reversed = true;
                }
                if (reversed) {
                    if (segDir != reqDir) {
                        break;
                    }
                    if ((reqDir > 0 && dst < stop) || (reqDir < 0 && dst > stop)) {
                        break;
                    }
                }
                insertPos++;
            }
            schedule.add(insertPos, dst);
        }

        return schedule;
    }

    /**
     * Estimates the time (seconds from now) until the elevator opens doors at dst
     * after visiting src along the given LOOK schedule.
     */
    static double estimateRequestCompletionTime(
            Elevator elevator, int startFloor, List<Integer> schedule, int src, int dst) {
        double t = 0.0;
        int cur = startFloor;
        boolean pickedUp = false;
        double nominalStop = Kinematics.nominalStopDuration(elevator, 2);

        for (int stop : schedule) {
            t += Kinematics.travelTime(cur, stop, elevator);
            // Doors open at this stop
            double doorOpenArrival = t + elevator.doorOpenS();
            if (!pickedUp && stop == src) {
                pickedUp = true;
            } else if (pickedUp && stop == dst) {
                return doorOpenArrival;
            }
            t += nominalStop;
            cur = stop;
        }
        return t;
    }

    private boolean isBetter(Elevator cand, double candScore, Elevator best, double bestScore) {
        if (Math.abs(candScore - bestScore) > 1e-9) {
            return candScore < bestScore;
        }
        int candQ = plannedQueues.get(cand.id()).size();
        int bestQ = plannedQueues.get(best.id()).size();
        if (candQ != bestQ) {
            return candQ < bestQ;
        }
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

    private void ensureInitialized() {
        if (config == null) {
            throw new IllegalStateException("Algorithm must be initialized with SimulationConfig before use");
        }
    }
}
