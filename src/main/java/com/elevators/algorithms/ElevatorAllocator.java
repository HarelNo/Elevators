package com.elevators.algorithms;

import com.elevators.model.ContractModels.ElevatorState;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;

/**
 * Common Strategy interface for all elevator allocation algorithms
 * (both local Java implementations and the remote ESP32 client).
 */
public interface ElevatorAllocator {

    /** Human-readable algorithm name (e.g., "Nearest Car with Direction"). */
    String getName();

    /** Called once before simulation starts with the full SimulationConfig. */
    void initialize(SimulationConfig config);

    /** Called by the simulator whenever an elevator's state changes. */
    void onStateUpdate(ElevatorState state);

    /** Called when a new passenger request arrives; must return a valid Response. */
    Response allocate(Request request);
}
