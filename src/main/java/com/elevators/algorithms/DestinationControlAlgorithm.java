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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Algorithm 4: Destination Control (SPEC.md §6.5).
 *
 * Full Destination Dispatch optimization that exploits knowing both (src, dst) at call time.
 * Tracks active (assigned/onboard) passengers per elevator and simulates the exact kinematic
 * timeline before and after inserting the new request, selecting the elevator that minimizes
 * total marginal system cost:
 *
 *   DeltaC(e) = T_new(e) + lambda * sum_{p in P_e} (t_dropoff_after(p) - t_dropoff_before(p))
 *
 * Because coincident src/dst stops incur zero extra door or acceleration/deceleration overhead,
 * this naturally groups passengers with matching or adjacent destinations into the same car.
 */
public class DestinationControlAlgorithm implements ElevatorAllocator {

    private static final double AVG_PASSENGER_KG = 75.0;
    private static final double EXISTING_DELAY_WEIGHT = 1.0; // lambda = 1.0
    private static final double ADJACENT_DST_BONUS_S = 0.5;

    /** Internal passenger tracker for marginal delay calculation. */
    private static final class ActivePassenger {
        final String requestId;
        final int src;
        final int dst;
        boolean boarded;

        ActivePassenger(String requestId, int src, int dst, boolean boarded) {
            this.requestId = requestId;
            this.src = src;
            this.dst = dst;
            this.boarded = boarded;
        }

        ActivePassenger copy() {
            return new ActivePassenger(requestId, src, dst, boarded);
        }
    }

    private SimulationConfig config;
    private final Map<String, Elevator> specs = new LinkedHashMap<>();
    private final Map<String, ElevatorState> states = new LinkedHashMap<>();
    private final Map<String, Integer> sweepDirections = new LinkedHashMap<>();
    private final Map<String, List<ActivePassenger>> activePassengers = new LinkedHashMap<>();

    @Override
    public String getName() {
        return "Destination Control";
    }

    @Override
    public void initialize(SimulationConfig config) {
        ContractValidator.validateConfig(config);
        this.config = config;
        this.specs.clear();
        this.states.clear();
        this.sweepDirections.clear();
        this.activePassengers.clear();

        for (Elevator e : config.building().elevators()) {
            specs.put(e.id(), e);
            states.put(e.id(), ElevatorState.initial(e));
            sweepDirections.put(e.id(), 0);
            activePassengers.put(e.id(), new ArrayList<>());
        }
    }

    @Override
    public void onStateUpdate(ElevatorState state) {
        Objects.requireNonNull(state, "state must not be null");
        if (!specs.containsKey(state.elevatorId())) {
            return;
        }
        states.put(state.elevatorId(), state);

        List<Integer> queue = state.queue();
        if (queue.isEmpty()) {
            sweepDirections.put(state.elevatorId(), 0);
            // If queue is empty and persons == 0 (or unspecified), clear completed internal passengers
            if (state.persons() == null || state.persons() == 0) {
                activePassengers.get(state.elevatorId()).clear();
            }
        } else {
            int dir = Integer.compare(queue.get(0), state.floor());
            if (dir != 0) {
                sweepDirections.put(state.elevatorId(), dir);
            }
            // Reconcile internal passenger list with live queue:
            // - if a passenger's src is no longer in queue (or equals current floor while queue moved on), mark boarded
            // - if a boarded passenger's dst is no longer in queue, remove as dropped off
            Set<Integer> queueSet = new TreeSet<>(queue);
            List<ActivePassenger> list = activePassengers.get(state.elevatorId());
            list.removeIf(p -> {
                if (!p.boarded && (!queueSet.contains(p.src) || p.src == state.floor())) {
                    p.boarded = true;
                }
                return p.boarded && !queueSet.contains(p.dst);
            });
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
        double bestCost = Double.POSITIVE_INFINITY;

        for (Elevator candidate : candidates) {
            double marginalCost = evaluateMarginalCost(candidate, request);
            if (best == null || isBetter(candidate, marginalCost, best, bestCost)) {
                best = candidate;
                bestCost = marginalCost;
            }
        }

        // Register the newly assigned passenger in the chosen elevator's internal model
        List<ActivePassenger> chosenPassengers = activePassengers.get(best.id());
        chosenPassengers.add(new ActivePassenger(request.requestId(), request.src(), request.dst(), false));

        ElevatorState st = states.get(best.id());
        if (sweepDirections.getOrDefault(best.id(), 0) == 0) {
            int dir = Integer.compare(request.src(), st.floor());
            if (dir == 0) {
                dir = request.direction();
            }
            sweepDirections.put(best.id(), dir);
        }

        return new Response(request.requestId(), best.id());
    }

    private double evaluateMarginalCost(Elevator elevator, Request newReq) {
        ElevatorState st = states.get(elevator.id());
        int currentFloor = st.floor();
        int currentDir = sweepDirections.getOrDefault(elevator.id(), 0);
        List<ActivePassenger> existing = activePassengers.get(elevator.id());

        // 1. Baseline dropoff times for all existing passengers before adding newReq
        Map<String, Double> beforeDropoffs = simulateTimeline(elevator, currentFloor, currentDir, existing);

        // 2. Dropoff times after adding newReq
        List<ActivePassenger> withNew = new ArrayList<>(existing.size() + 1);
        for (ActivePassenger p : existing) {
            withNew.add(p.copy());
        }
        withNew.add(new ActivePassenger(newReq.requestId(), newReq.src(), newReq.dst(), false));

        Map<String, Double> afterDropoffs = simulateTimeline(elevator, currentFloor, currentDir, withNew);

        double newPassengerTotalTime = afterDropoffs.getOrDefault(newReq.requestId(), 0.0);
        double existingDelaySum = 0.0;
        for (ActivePassenger p : existing) {
            double tBefore = beforeDropoffs.getOrDefault(p.requestId, 0.0);
            double tAfter = afterDropoffs.getOrDefault(p.requestId, tBefore);
            existingDelaySum += Math.max(0.0, tAfter - tBefore);
        }

        double cost = newPassengerTotalTime + EXISTING_DELAY_WEIGHT * existingDelaySum;

        // Small tie-breaker bonus for grouping passengers heading to identical or adjacent destinations
        boolean hasAdjacentDst = existing.stream()
                .anyMatch(p -> Math.abs(p.dst - newReq.dst()) <= 1);
        if (hasAdjacentDst) {
            cost = Math.max(0.0, cost - ADJACENT_DST_BONUS_S);
        }

        return cost;
    }

    /**
     * Simulates an elevator serving a set of active passengers using directional LOOK sweeps,
     * ensuring every unboarded passenger's src is visited before their dst.
     * Returns a map of requestId -> estimated elapsed seconds from now until DROPOFF (door open at dst).
     */
    private Map<String, Double> simulateTimeline(
            Elevator elevator, int startFloor, int initialDir, List<ActivePassenger> passengers) {

        Map<String, Double> dropoffTimes = new HashMap<>();
        if (passengers.isEmpty()) {
            return dropoffTimes;
        }

        List<ActivePassenger> remaining = new ArrayList<>(passengers.size());
        for (ActivePassenger p : passengers) {
            remaining.add(p.copy());
        }

        double t = 0.0;
        int curFloor = startFloor;
        int dir = initialDir;

        // Guard against infinite loops (at most 2 stops per passenger)
        int maxSteps = remaining.size() * 2 + 4;
        for (int step = 0; step < maxSteps && !remaining.isEmpty(); step++) {
            // Collect all currently actionable target floors:
            // - src for unboarded passengers
            // - dst for already-boarded passengers
            TreeSet<Integer> targets = new TreeSet<>();
            for (ActivePassenger p : remaining) {
                targets.add(p.boarded ? p.dst : p.src);
            }

            if (targets.isEmpty()) {
                break;
            }

            // Pick next stop in LOOK order
            int nextFloor = pickNextLookStop(curFloor, dir, targets);
            if (nextFloor != curFloor) {
                dir = Integer.compare(nextFloor, curFloor);
                t += Kinematics.travelTime(curFloor, nextFloor, elevator);
                curFloor = nextFloor;
            }

            // Doors open at curFloor
            double doorOpenTime = t + elevator.doorOpenS();
            int activityCount = 0;

            // Alight boarded passengers whose dst == curFloor
            List<ActivePassenger> stillRemaining = new ArrayList<>(remaining.size());
            for (ActivePassenger p : remaining) {
                if (p.boarded && p.dst == curFloor) {
                    dropoffTimes.put(p.requestId, doorOpenTime);
                    activityCount++;
                } else {
                    stillRemaining.add(p);
                }
            }
            remaining = stillRemaining;

            // Board unboarded passengers whose src == curFloor
            for (ActivePassenger p : remaining) {
                if (!p.boarded && p.src == curFloor) {
                    p.boarded = true;
                    activityCount++;
                }
            }

            // Advance clock by stop duration (door open + boarding/alighting + door close)
            t += Kinematics.nominalStopDuration(elevator, activityCount);
        }

        return dropoffTimes;
    }

    private static int pickNextLookStop(int curFloor, int dir, TreeSet<Integer> targets) {
        if (targets.contains(curFloor)) {
            return curFloor;
        }
        if (dir > 0) {
            Integer higher = targets.higher(curFloor);
            return higher != null ? higher : targets.lower(curFloor);
        } else if (dir < 0) {
            Integer lower = targets.lower(curFloor);
            return lower != null ? lower : targets.higher(curFloor);
        } else {
            // Idle: pick nearest target floor
            return targets.stream()
                    .min(Comparator.comparingInt((Integer f) -> Math.abs(f - curFloor))
                            .thenComparingInt(Integer::intValue))
                    .orElseThrow();
        }
    }

    private boolean isBetter(Elevator cand, double candCost, Elevator best, double bestCost) {
        if (Math.abs(candCost - bestCost) > 1e-9) {
            return candCost < bestCost;
        }
        int candLoad = activePassengers.get(cand.id()).size();
        int bestLoad = activePassengers.get(best.id()).size();
        if (candLoad != bestLoad) {
            return candLoad < bestLoad;
        }
        return cand.id().compareTo(best.id()) < 0;
    }

    private boolean hasCapacity(Elevator e, ElevatorState st) {
        int knownPersons = st.persons() != null ? st.persons() : activePassengers.get(e.id()).size();
        if (knownPersons >= e.maxPersons()) {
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
