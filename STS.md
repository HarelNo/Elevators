# System Technical Specification (STS) — Smart Elevator Allocation System

> **Course:** Introduction to Software Engineering (I2SE — OOP & OOD), Exercise 3  
> **Related Documents:** [I2SE_Exe3.docx.pdf](I2SE_Exe3.docx.pdf) | [CONTRACT.md](CONTRACT.md) | [SPEC.md](SPEC.md)  
> **Target Implementation:** Java 17+, Java Swing, ESP32 (WiFi/BLE)

---

## 1. The Problem

### 1.1 Background & Motivation
In modern multi-story buildings (office towers, hospitals, hotels, residential complexes), vertical transportation is a major bottleneck—especially during rush hours (morning up-peak, lunch inter-floor traffic, evening down-peak). Traditional elevator systems only collect a passenger's **direction** (`UP` or `DOWN`) at the landing, leaving the controller blind to where passengers are actually going until they step inside the cabin. This causes:
- **Excessive intermediate stops**, as passengers heading to unrelated floors share the same car.
- **Unbalanced load distribution**, where one elevator becomes overcrowded while others remain underutilized.
- **High total journey times**, combining long hall waiting times and slow, stop-heavy rides.

**Destination Dispatch (Smart Elevator) Systems** solve this by asking passengers to enter their target floor *before* boarding (via a lobby keypad, keycard, or mobile app). Knowing both the origin (`src`) and destination (`dst`) upfront allows a central controller to group passengers with similar destinations into the same elevator car.

### 1.2 Core Problem Statement
Given a multi-story building with a heterogeneous set of elevators (potentially serving different subsets of floors, with different speeds, accelerations, door timings, and capacities) and a stream of passenger destination calls arriving over time:

> **Design and implement an end-to-end online smart elevator allocation system** that, upon each incoming passenger call `(request_id, time_s, src, dst)`, immediately assigns the optimal elevator `elevator_id` in real time to **minimize the overall passenger journey time** (waiting time + travel time), while supporting deterministic building simulation, visual inspection, comparative evaluation of multiple allocation strategies, and execution on an ESP32 microcontroller.

---

## 2. Problem Details

### 2.1 Online Optimization Formulation
Let a building consist of a finite set of integer floors $F$ (where negative values denote basements, `0` is ground/lobby, and positive values are upper floors) and a set of elevators $E = \{e_1, e_2, \dots, e_m\}$.

Requests arrive sequentially as an online stream:
$$R = \{(id_i, t_i, s_i, d_i)\}_{i=1}^{N}, \quad t_1 \le t_2 \le \dots \le t_N, \quad s_i, d_i \in F, \quad s_i \neq d_i$$

At arrival time $t_i$, the controller knows only:
- Static building and elevator specifications (`SimulationConfig`).
- Past requests $r_1, \dots, r_{i-1}$ and their committed assignments.
- Current real-time elevator telemetry (`ElevatorState`: floor, stop queue, passenger count, load in kg).

The controller does **not** know future requests ($t > t_i$). It must immediately output a final, irrevocable assignment $a_i \in E$.

**Objective Function:** Minimize the average total time per passenger across the run:
$$\min \frac{1}{N} \sum_{i=1}^{N} \bigl(t_{\text{DROPOFF}}(i) - t_{\text{ASSIGN}}(i)\bigr)$$
which decomposes into:
- **Waiting Time:** $W_i = t_{\text{PICKUP}}(i) - t_{\text{ASSIGN}}(i)$
- **In-Car Travel Time:** $J_i = t_{\text{DROPOFF}}(i) - t_{\text{PICKUP}}(i)$
- **Total Time:** $T_i = W_i + J_i = t_{\text{DROPOFF}}(i) - t_{\text{ASSIGN}}(i)$

### 2.2 Domain Constraints & Real-World Complexities
All components must strictly adhere to the shared class contract ([CONTRACT.md](CONTRACT.md)):

1. **Heterogeneous Floor Reachability (Express & Local Shafts):**
   - Each elevator $e \in E$ serves a subset of building floors $F_e \subseteq F$ (specified as a range `{"min", "max"}` or explicit list `[0, 10, 11, ...]`).
   - An assignment $a_i = e$ is valid **only if** $s_i \in F_e$ and $d_i \in F_e$.
2. **Capacity Limits & Overflow Handling:**
   - Every elevator enforces both a passenger count limit (`max_persons`) and a weight limit (`max_weight_kg`).
   - If an assigned elevator arrives at $s_i$ already full, the waiting passenger cannot board and immediately issues a **new `Request`** with a fresh `request_id` at that timestamp.
3. **Physical Kinematics (Non-Linear Travel Time):**
   - Elevators do not move at constant velocity from standstill. They accelerate at constant `acceleration_floors_per_s2` ($a$) up to `max_speed_floors_per_s` ($v_{\max}$), cruise at $v_{\max}$ if distance permits, and decelerate symmetrically at $a$.
   - Short trips ($d \le v_{\max}^2 / a$) follow a **triangular** velocity profile ($T = 2\sqrt{d/a}$); longer trips follow a **trapezoidal** profile ($T = d/v_{\max} + v_{\max}/a$).
   - Consequently, every extra intermediate stop incurs a heavy penalty: deceleration + `door_open_s` + boarding/alighting time + `door_close_s` + re-acceleration.
4. **Stochastic Boarding & Alighting Times:**
   - Each individual passenger entering or exiting takes a random duration sampled from a normal distribution $\mathcal{N}(\text{mean}, \text{std}^2)$ clamped at `min`.
   - All randomness is driven by a shared integer `seed` in `SimulationConfig`, guaranteeing exact reproducibility across runs and fair comparison between algorithms.
5. **Diverse Traffic Patterns:**
   - **Up-Peak (Morning Rush):** Heavy one-way flow from `lobby_floor` to upper floors (classic office bottleneck).
   - **Down-Peak (Evening Rush):** Many simultaneous calls from upper floors heading to `lobby_floor`.
   - **Inter-Floor / Mixed (Midday):** Balanced random traffic between arbitrary floors.
6. **Hardware & Real-Time Constraints (ESP32):**
   - The allocation logic must be lightweight enough (low RAM, fast decision time in milliseconds) to run on an ESP32 microcontroller communicating with the PC simulator over WiFi or BLE.
7. **Strict Contract Interoperability:**
   - No extra/unknown JSON properties are allowed (`additionalProperties: false`).
   - Eight semantic invariants (unique elevator IDs, subset floor rules, `initial_floor` validity, `max >= min`, `min <= mean`, `src != dst`, valid `lobby_floor`, valid `Response`) must be validated in code.

---

## 3. Planned Solutions

### 3.1 System-Level Architecture Solution
The project is designed as a **configurable building simulation platform** that lets a customer supply their own building specifications (`config.json` following [CONTRACT.md](CONTRACT.md)—including floor layout, number of elevators, speeds, capacities, and traffic profile) and **interactively choose between the 4 allocation algorithm strategies** (or run them back-to-back) to observe and compare how each strategy performs on their exact building before committing to a deployment.

To support this customer-driven simulation workflow alongside live visualization and ESP32 deployment, the system is structured around **strict separation of concerns** and a single **Strategy Pattern** interface (`ElevatorAllocator`):

```mermaid
flowchart LR
    CFG["config.json (SimulationConfig)"] --> GEN["RequestGenerator.java"]
    GEN --> REQ["requests.csv"]
    CFG --> SIM["BuildingSimulator.java (Engine + Swing GUI)"]
    REQ --> SIM
    SIM -- "Request + ElevatorState" --> ALLOC["<<interface>> ElevatorAllocator"]
    ALLOC -- "Response (elevator_id)" --> SIM
    SIM --> OUT["output.csv"]
    OUT --> MET["MetricsEvaluator.java"]

    ALLOC --- A1["1. NearestCarAlgorithm.java"]
    ALLOC --- A2["2. ScanLookAlgorithm.java"]
    ALLOC --- A3["3. SectoringAlgorithm.java"]
    ALLOC --- A4["4. DestinationControlAlgorithm.java"]
    ALLOC --- ESP["Esp32RemoteAllocator.java ↔ ESP32 (WiFi/BLE)"]
```

Key architectural decisions:
- **Pluggable Allocators:** Both local Java algorithms and the remote ESP32 client implement the exact same `ElevatorAllocator` interface (`initialize`, `onStateUpdate`, `allocate`). Swapping algorithms or switching to hardware requires zero changes to the simulator.
- **Single-File Building Simulator & Display (`BuildingSimulator.java`):** Combines an exact discrete-event physics engine with a lightweight **Java Swing** visual display (animated shafts, fractional car movement, door/occupancy state colors, waiting queues, playback speed controls, and live metrics). Supports both visual mode and fast `--headless` mode for batch benchmarking.
- **Deterministic Seeded Pipeline:** `RequestGenerator.java` and `BuildingSimulator.java` both derive all randomness from `SimulationConfig.seed`, ensuring 100% reproducible experiments.

---

### 3.2 Planned Allocation Algorithms (4 Individual Files)

To systematically study and solve the allocation problem, we will implement **four progressively smarter allocation algorithms**, each in its own standalone Java file, and benchmark them head-to-head:

#### Solution 1: Nearest Car with Direction (`NearestCarAlgorithm.java`)
- **Idea:** Adapts the classic elevator **Figure of Suitability (FS)** heuristic. Scores every eligible elevator based on its distance to `src`, whether it is idle or moving toward `src`, and whether its travel direction matches `sign(dst - src)`, with a penalty for existing queue length.
- **Strengths:** Extremely fast ($O(|E|)$), trivial to implement on ESP32, intuitive baseline.
- **Limitations:** Ignores the passenger's `dst` when grouping stops; can cause bunching and unnecessary intermediate stops under heavy load.

#### Solution 2: SCAN / LOOK — Directional Collective Control (`ScanLookAlgorithm.java`)
- **Idea:** Models each elevator as a directional **LOOK** sweep—continuing in its current direction to service all queued stops along the way until the furthest requested stop, then reversing (avoiding wasted travel to empty extreme floors). For each eligible car, it simulates inserting `(src, dst)` into the car's LOOK schedule and assigns the car with the lowest estimated completion time.
- **Strengths:** Eliminates zig-zagging and starvation; handles mixed inter-floor traffic well with low computational cost ($O(|E| \cdot |Q|)$).
- **Limitations:** Optimizes primarily for the incoming passenger's completion time rather than the marginal delay imposed on passengers already riding or waiting.

#### Solution 3: Sectoring / Zoning (`SectoringAlgorithm.java`)
- **Idea:** Partitions the building's non-lobby floors into contiguous vertical **sectors (zones)** assigned to elevators (respecting restricted/express shafts automatically). Calls are routed primarily to the elevator(s) owning the call's target sector, with load-aware overflow to adjacent sectors if a zone car is saturated.
- **Strengths:** Dramatically reduces average stops per trip during **up-peak** and **down-peak** rush hours by naturally separating low-rise and high-rise traffic.
- **Limitations:** Less flexible during unbalanced or light inter-floor traffic unless overflow thresholds are tuned carefully.

#### Solution 4: Destination Control (`DestinationControlAlgorithm.java`)
- **Idea:** Full **Destination Dispatch** marginal-cost optimization. Maintains an internal model of every active passenger `(src, dst, boarded)` per car. For each eligible elevator, it simulates the exact kinematic timeline (acceleration, cruise, deceleration, door open/close, and mean boarding times) before and after inserting the new request, and selects the car minimizing the **total system cost increase**:
  $$\Delta C(e) = \hat{T}_{\text{new}}(e) + \sum_{p \in P_e} \bigl(\hat{t}_{\text{dropoff}}^{\text{after}}(p) - \hat{t}_{\text{dropoff}}^{\text{before}}(p)\bigr)$$
- **Strengths:** Exploits full `(src, dst)` knowledge to automatically group passengers sharing origins or destinations (zero extra door/deceleration overhead for coincident stops); directly optimizes the assignment's exact objective function.
- **Limitations:** Higher per-request computation than simple heuristics (still well under 1 ms for typical building sizes, and feasible on ESP32 with bounded queues).

#### Comparative Summary of Planned Solutions
| Algorithm File | Uses `dst` for Grouping? | Complexity per Request | Best Traffic Scenario | Expected Total Time |
|---|---|---|---|---|
| `NearestCarAlgorithm.java` | No (direction only) | $O(\|E\|)$ | Light / low-load traffic | Baseline (highest) |
| `ScanLookAlgorithm.java` | Partially (sweep order) | $O(\|E\| \cdot \|Q\|)$ | Mixed / inter-floor | Moderate |
| `SectoringAlgorithm.java` | Yes (by destination zone) | $O(\|E\| \cdot \|Q\|)$ | Up-peak & Down-peak | Low (rush hour) |
| `DestinationControlAlgorithm.java` | Yes (exact marginal cost) | $O(\|E\| \cdot \|Q\| \cdot \|P\|)$ | All scenarios (overall best) | Lowest overall |

---

### 3.3 Planned Simulation, Visualization & Hardware Solutions
1. **Request Auto-Generator (`RequestGenerator.java`):** Generates valid, contract-compliant `requests.csv` workloads from any `SimulationConfig` JSON across four traffic profiles (`up_peak`, `down_peak`, `mixed`, `uniform`).
2. **Building Simulation & Simple Swing Display (`BuildingSimulator.java`):**
   - Enforces exact kinematics, door timers, seeded normal boarding times, capacity limits, and full-car re-requests.
   - Displays a clean 2D building grid with animated elevator shafts, floor labels, non-serviced floor shading, car occupancy/direction indicators, waiting passenger counts, playback controls, and live waiting/travel/total time statistics.
   - Outputs `output.csv` in exact [CONTRACT.md](CONTRACT.md) §12 format.
3. **ESP32 Hardware Deployment (`Esp32RemoteAllocator.java` + `esp32/elevator_allocator_esp32.ino`):**
   - Communicates via newline-delimited JSON over WiFi TCP (or BLE GATT) using the exact contract schemas (`SimulationConfig`, `ElevatorState`, `Request`, `Response`).
   - Runs the best-performing algorithm directly on the ESP32 so the PC simulator can drive live hardware-in-the-loop (HIL) simulations.

---

### 3.4 Verification & Success Criteria
The planned solution will be verified through:
- **Contract Compliance:** Automated JUnit 5 tests validating JSON schema strictness and all 8 semantic rules in [CONTRACT.md](CONTRACT.md) §13.
- **Physics & Determinism:** Unit tests for triangular/trapezoidal kinematics and bit-for-bit identical `output.csv` across repeated runs with the same `seed`.
- **Comparative Benchmarks:** Running all 4 algorithms on identical `(config.json, requests.csv)` datasets across Up-Peak, Down-Peak, and Mixed scenarios via `MetricsEvaluator.java` to demonstrate measurable reductions in average total time (`DROPOFF - ASSIGN`).
- **ESP32 Integration Test:** Validating end-to-end request/response round trips between `BuildingSimulator` and the ESP32 (both via local mock server and real device).
