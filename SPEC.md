# Smart Elevator Allocation System — Technical Specification

> **Assignment:** Introduction to Software Engineering (I2SE / OOP & OOD) — Exercise 3: End-to-End Design of a Smart Elevator System  
> **Data Contract:** Strictly conforms to [CONTRACT.md](CONTRACT.md) (JSON Schema draft 2020-12, `requests.csv`, `output.csv`)  
> **Target Stack:** Java 17+ (Core, Simulation, Algorithms, JUnit 5), Java Swing (Simple Building Display), ESP32 (WiFi/BLE JSON bridge)

---

## 1. System Overview & Objectives

### 1.1 Goal
Design and implement an end-to-end **Smart Elevator Allocation System** that assigns elevators in real time (online) upon receiving passenger destination calls, simulates building and elevator physics deterministically, visualizes the building in a simple desktop GUI, compares four distinct allocation algorithms, and supports offloading allocation decisions to an ESP32 microcontroller over WiFi or BLE.

### 1.2 Optimization Problem Formulation
- **Online Setting:** At time $t = \text{time\_s}$, a passenger at floor $\text{src}$ requests travel to floor $\text{dst}$ ($\text{src} \neq \text{dst}$). The allocator must immediately return a single `elevator_id` without knowledge of future requests.
- **Hard Constraints:**
  1. **Reachability:** The assigned elevator must serve both `src` and `dst`.
  2. **Capacity:** At no point may an elevator exceed `max_persons` or `max_weight_kg`. If an assigned elevator arrives full, the passenger re-issues a new `Request` with a new `request_id` (per [CONTRACT.md](CONTRACT.md) §9).
  3. **Commitment:** Once an assignment (`Response`) is returned, it is final for that `request_id`.
- **Objective Function:** Minimize the mean (and total) **overall time** across all $N$ requests:
  $$\min \frac{1}{N} \sum_{i=1}^{N} \bigl(t_{\text{DROPOFF}}(i) - t_{\text{ASSIGN}}(i)\bigr)$$
  where for each request $i$:
  - $\text{Waiting Time} = t_{\text{PICKUP}}(i) - t_{\text{ASSIGN}}(i)$
  - $\text{Travel Time} = t_{\text{DROPOFF}}(i) - t_{\text{PICKUP}}(i)$
  - $\text{Total Time} = t_{\text{DROPOFF}}(i) - t_{\text{ASSIGN}}(i)$

---

## 2. High-Level Architecture

The system follows the exact data-flow pipeline defined in [CONTRACT.md](CONTRACT.md) §1, with a clean `ElevatorAllocator` interface so local Java algorithms and the remote ESP32 microcontroller are interchangeable.

```text
example.config.json ──► RequestGenerator ──► requests.csv
        │                                         │
        ▼                                         ▼
  ┌──────────────────────────────────────────────────────────┐
  │                 BuildingSimulator (Java + Swing)         │
  │  • Loads SimulationConfig & requests.csv                 │
  │  • Physics engine (kinematics, doors, boarding, weight)  │
  │  • Simple Swing Building Display (live / playback)       │
  │  • Writes output.csv & computes summary metrics          │
  └───────────────┬────────────────────────────▲─────────────┘
                  │ SimulationConfig (once)    │
                  │ ElevatorState (updates)    │ Response (elevator_id)
                  │ Request (on arrival)       │
                  ▼                            │
  ┌──────────────────────────────────────────────────────────┐
  │            <<interface>> ElevatorAllocator               │
  ├───────────────────────┬──────────────────────────────────┤
  │ Local Implementations │ Remote Hardware Bridge           │
  │ 1. NearestCarAlgorithm│ • Esp32RemoteAllocator           │
  │ 2. ScanLookAlgorithm  │   (WiFi TCP/HTTP or BLE GATT)    │
  │ 3. SectoringAlgorithm │         │                        │
  │ 4. DestinationControl │         ▼                        │
  │    Algorithm          │   ESP32 Microcontroller Firmware │
  └───────────────────────┴──────────────────────────────────┘
```

---

## 3. Repository & File Structure

Each of the **4 allocation algorithms** lives in its own individual file, and the **building simulation + simple Swing display** lives in its own individual file (`BuildingSimulator.java`).

```text
Elevators/
├── CONTRACT.md                                 # Shared class JSON/CSV contract
├── SPEC.md                                     # This specification
├── pom.xml                                     # Maven config (Java 17, Jackson, JUnit 5)
├── config/
│   └── example.config.json                     # Sample building config from CONTRACT.md
├── data/
│   ├── requests.csv                            # Generated request workload
│   ├── output.csv                              # Simulator output log
│   └── performance_log.csv                     # Persistent run log keyed by specs + seed + algorithm
├── src/
│   ├── main/java/com/elevators/
│   │   ├── model/
│   │   │   ├── ContractModels.java             # Records for SimulationConfig, Building, Elevator,
│   │   │   │                                   # Floors, ElevatorState, Request, Response, OutputRow
│   │   │   ├── ContractValidator.java          # Schema + 8 semantic rules (CONTRACT.md §13)
│   │   │   └── Kinematics.java                 # Acceleration/cruise/deceleration travel-time math
│   │   ├── algorithms/
│   │   │   ├── ElevatorAllocator.java          # Common allocator interface
│   │   │   ├── NearestCarAlgorithm.java        # [File 1] Nearest Car with Direction
│   │   │   ├── ScanLookAlgorithm.java          # [File 2] SCAN / LOOK (Directional Collective)
│   │   │   ├── SectoringAlgorithm.java         # [File 3] Sectoring / Zoning
│   │   │   └── DestinationControlAlgorithm.java# [File 4] Destination Control
│   │   ├── generator/
│   │   │   └── RequestGenerator.java           # Seeded requests.csv auto-generator
│   │   ├── hardware/
│   │   │   └── Esp32RemoteAllocator.java       # WiFi/BLE client implementing ElevatorAllocator
│   │   ├── sim/
│   │   │   └── BuildingSimulator.java          # [Single File] Simulation engine + Swing display
│   │   └── metrics/
│   │       └── MetricsEvaluator.java           # Parses output.csv & compares algorithms
│   └── test/java/com/elevators/
│       ├── ContractValidatorTest.java
│       ├── KinematicsTest.java
│       ├── AlgorithmsUnitTest.java
│       └── BenchmarkIntegrationTest.java
└── esp32/
    └── elevator_allocator_esp32.ino            # ESP32 firmware (WiFi/BLE JSON server)
```

---

## 4. Data Contract & Validation Rules

All JSON keys use `snake_case`, and **unknown properties are strictly forbidden** (`additionalProperties: false`).

### 4.1 Core Data Models (`ContractModels.java`)
| Contract Type | Java Representation | Required Fields | Notes |
|---|---|---|---|
| `SimulationConfig` | `record SimulationConfig(int seed, Building building)` | `seed`, `building` | Sent once at startup. All RNG uses `seed`. |
| `Building` | `record Building(String name, String address, Floors floors, BuildingMetadata metadata, List<Elevator> elevators)` | `name`, `floors`, `elevators` | At least 1 elevator. |
| `BuildingMetadata` | `record BuildingMetadata(BuildingType buildingType, Integer lobbyFloor, Integer occupants, String timezone, String notes)` | *(all optional)* | `building_type` $\in$ `{office, residential, hotel, hospital, mixed}`. |
| `Floors` | `sealed interface Floors` (`FloorRange(int min, int max)` \| `FloorList(List<Integer> floors)`) | `min`, `max` OR non-empty unique list | Helper `Set<Integer> toSet()` and `boolean contains(int floor)`. |
| `Elevator` | `record Elevator(String id, Floors floors, int initialFloor, double maxWeightKg, int maxPersons, double doorOpenS, double doorCloseS, double maxSpeedFloorsPerS, double accelerationFloorsPerS2, BoardingTime boardingTimeS)` | All 10 fields | Static elevator parameters. |
| `BoardingTime` | `record BoardingTime(double mean, double std, double min)` | `mean`, `std`, `min` | Sampled via `Math.max(min, mean + rng.nextGaussian() * std)` for each boarding/alighting passenger. |
| `ElevatorState` | `record ElevatorState(String elevatorId, double timeS, int floor, List<Integer> queue, Integer persons, Double loadKg)` | `elevator_id`, `time_s`, `floor`, `queue` | Sent from simulator/hardware to allocator. |
| `Request` | `record Request(String requestId, double timeS, int src, int dst)` | All 4 fields | Single passenger destination call. |
| `Response` | `record Response(String requestId, String elevatorId)` | All 2 fields | Final elevator assignment. |

### 4.2 CSV Formats
- **`requests.csv`** (UTF-8, comma-separated, `.` decimal):
  - Header: `request_id,time_s,src,dst`
  - Sorted ascending by `time_s`, tie-broken lexicographically by `request_id`.
- **`output.csv`** (UTF-8, comma-separated, `.` decimal):
  - Header: `request_id,time_s,src,dst,elevator_id,event,floor`
  - `event` $\in$ `{ASSIGN, PICKUP, DROPOFF}`
  - Exactly 3 rows per completed request:
    - `ASSIGN`: `time_s` = request arrival time, `floor` = `src`
    - `PICKUP`: `time_s` = moment doors finish opening at `src`, `floor` = `src`
    - `DROPOFF`: `time_s` = moment doors finish opening at `dst`, `floor` = `dst`

### 4.3 Mandatory Semantic Validation (`ContractValidator.java`)
In addition to JSON Schema validation, code **must** enforce all 8 rules from [CONTRACT.md](CONTRACT.md) §13:
1. All `Elevator.id` values in a building are unique.
2. Each elevator's `floors` is a subset of `Building.floors`.
3. Each elevator's `initial_floor` is in that elevator's `floors`.
4. For any range `Floors`, `max >= min`.
5. For `boarding_time_s`, `min <= mean`.
6. For every `Request`, `src != dst` and at least one elevator serves both `src` and `dst`.
7. If `BuildingMetadata.lobby_floor` is present, it must be in `Building.floors`.
8. For every `Response`, the assigned `elevator_id` exists and serves both `src` and `dst`.

---

## 5. Physics & Kinematics Model (`Kinematics.java`)

All distances are measured in **floors**, speeds in **floors/s**, and accelerations in **floors/s²** (symmetric acceleration and deceleration $a$).

Given travel distance $d = |f_{\text{end}} - f_{\text{start}}|$ (floors), maximum speed $v_{\max}$, and acceleration $a$:
- Distance required to reach $v_{\max}$ and decelerate back to $0$:
  $$d_{\text{crit}} = \frac{v_{\max}^2}{a}$$
- **Triangular profile** ($d \le d_{\text{crit}}$, never reaches $v_{\max}$):
  $$T_{\text{move}}(d) = 2 \sqrt{\frac{d}{a}}$$
- **Trapezoidal profile** ($d > d_{\text{crit}}$, accelerates to $v_{\max}$, cruises, decelerates):
  $$T_{\text{move}}(d) = \frac{d}{v_{\max}} + \frac{v_{\max}}{a}$$
- **Position interpolation** `floorAtTime(fStart, fEnd, elapsed, vMax, a)` returns the continuous fractional floor for smooth GUI rendering, while `ElevatorState.floor` reports the integer floor last passed (per [CONTRACT.md](CONTRACT.md) §8).
- **Stop duration at a floor** with $k_{\text{out}}$ alighting and $k_{\text{in}}$ boarding passengers:
  $$T_{\text{stop}} = \text{door\_open\_s} + \sum_{j=1}^{k_{\text{out}}} b_j + \sum_{j=1}^{k_{\text{in}}} b_j + \text{door\_close\_s}$$
  where each $b_j$ is drawn sequentially from the elevator's seeded normal distribution clamped at `min`.

---

## 6. Low-Level Design: Allocator Interface & The 4 Algorithms

### 6.1 Common Interface (`ElevatorAllocator.java`)
```java
public interface ElevatorAllocator {
    /** Human-readable name (e.g., "Nearest Car with Direction"). */
    String getName();

    /** Called once before simulation starts with the full SimulationConfig. */
    void initialize(SimulationConfig config);

    /** Called by the simulator whenever an elevator's state changes. */
    void onStateUpdate(ElevatorState state);

    /** Called when a new passenger request arrives; must return a valid Response. */
    Response allocate(Request request);
}
```
All 4 algorithms filter candidate elevators to those that:
1. Serve both `request.src()` and `request.dst()`.
2. Are not predicted to be at capacity (`persons < max_persons` and `load_kg + AVG_PASSENGER_KG <= max_weight_kg`, with fallback to all reachable elevators if every eligible car is currently full).

---

### 6.2 Algorithm 1 — Nearest Car with Direction (`NearestCarAlgorithm.java`)
**Concept:** Classic hall-call / Figure-of-Suitability (FS) dispatch adapted to destination calls. Prefers the closest elevator that is either idle or already moving toward `src` in the same direction as the request.

- **Direction derivation:**
  - Request direction: $d_{\text{req}} = \text{sign}(\text{dst} - \text{src}) \in \{+1, -1\}$.
  - Elevator direction: $d_e = 0$ if `queue` is empty (idle), else $\text{sign}(\text{queue}[0] - \text{floor})$.
- **Suitability Score ($FS$) Calculation** (with $N_{\text{floors}} = f_{\max} - f_{\min} + 1$, distance $D = |\text{floor}_e - \text{src}|$):
  1. **Moving toward `src` and same direction** ($d_e = d_{\text{req}}$ and `src` is ahead of `floor_e`):
     $$FS = (N_{\text{floors}} + 2) - D$$
  2. **Idle** ($d_e = 0$):
     $$FS = (N_{\text{floors}} + 1) - D$$
  3. **Moving toward `src` but opposite direction** ($d_e \neq d_{\text{req}}$ and `src` is ahead of `floor_e`):
     $$FS = (N_{\text{floors}} + 1) - D - \text{reversal\_penalty}$$
  4. **Moving away from `src`**:
     $$FS = 1$$
- **Queue Penalty & Tie-Breaking:** Subtract a small weight per existing stop in `queue` ($\alpha \cdot |\text{queue}|$) and break ties by lower `persons / max_persons`, then faster `max_speed_floors_per_s`, then lexicographical `elevator_id`.
- **Internal State:** Tracks each elevator's latest `ElevatorState` and appends `src`, `dst` to its internal predicted queue upon assignment.

---

### 6.3 Algorithm 2 — SCAN / LOOK (Directional Collective Control) (`ScanLookAlgorithm.java`)
**Concept:** Each elevator operates using the **LOOK** (elevator sweep) algorithm: it continues traveling in its current direction, servicing all queued stops along the way until the furthest requested stop in that direction (no wasted travel to empty building extremes as in naive SCAN), then reverses direction to service remaining stops.

- **Per-Elevator LOOK Queue Ordering:**
  - Given current `floor` and sweep direction $d_e \in \{+1, -1\}$:
    - All stops ahead in direction $d_e$ are ordered monotonically (ascending if UP, descending if DOWN).
    - All stops behind (or requiring reversal) are placed after the furthest stop in direction $d_e$, ordered in the opposite direction.
    - Constraint: For any assigned request, `dst` is only eligible to be serviced **after** `src` is visited.
- **Allocation Rule:**
  - For each eligible elevator $e$, simulate inserting `(src, dst)` into $e$'s LOOK-ordered stop schedule.
  - Estimate the request's completion time $\hat{T}_{\text{total}}(e) = \hat{t}_{\text{dropoff}}(e) - t_{\text{now}}$ using `Kinematics.travelTime(...)` plus nominal stop times (`door_open_s + door_close_s + 2 * boarding_time_s.mean`).
  - Select the elevator minimizing $\hat{T}_{\text{total}}(e)$ (with a slight bonus if the elevator is already sweeping in the same direction as the request and has not yet passed `src`).

---

### 6.4 Algorithm 3 — Sectoring / Zoning (`SectoringAlgorithm.java`)
**Concept:** Partitions the building's non-lobby floors into contiguous vertical **sectors (zones)** and assigns elevators to dedicated home sectors. This reduces average travel distance, limits stops per trip, and balances load across shafts.

- **Zone Partitioning (computed in `initialize`):**
  - Identify `lobby_floor` from `BuildingMetadata.lobby_floor` (default `0` if absent and `0` is in building floors, else lowest building floor).
  - Elevators with restricted floor lists (e.g., express cars like `E2` serving `[0, 10..20]`) are naturally bound to their reachable floors.
  - Remaining full-range elevators partition the building's floors into $K$ roughly equal contiguous zones $[Z_k^{\min}, Z_k^{\max}]$.
- **Allocation Rule:**
  1. **Primary Match:** Determine the target sector from `dst` (for up-traffic from lobby) or `src` (for down-traffic toward lobby). Prefer elevators whose home sector contains that floor and that serve both `src` and `dst`.
  2. **Load-Aware Overflow:** If all primary-sector elevators have queue length exceeding a threshold $Q_{\max}$ (e.g., 4 stops) or estimated wait time $> 2\times$ the best adjacent-sector elevator, allow overflow to an eligible elevator in an adjacent sector.
  3. **Intra-Sector Selection:** If multiple elevators share a sector (or during overflow), pick the one with the shortest estimated LOOK travel time to `src` and `dst`.
- **Idle Parking Hint (internal):** When an elevator's queue becomes empty, the allocator tracks its home sector anchor floor (sector midpoint or lobby during up-peak).

---

### 6.5 Algorithm 4 — Destination Control (`DestinationControlAlgorithm.java`)
**Concept:** Full **Destination Dispatch** optimization that leverages knowing both `src` and `dst` at request time to group passengers with identical or adjacent destinations into the same car, minimizing total system-wide waiting + travel time.

- **Exact Marginal Cost Simulation:**
  - Maintains an internal list of active (not yet dropped off) passengers per elevator: `(src, dst, boarded, assign_time)`.
  - For each eligible elevator $e$:
    1. Construct the optimal valid stop sequence for $e$'s existing passengers plus the new request `(src, dst)` using directional LOOK ordering (ensuring every unboarded passenger's `src` precedes their `dst`).
    2. Simulate the exact kinematic timeline of that stop sequence using `Kinematics.travelTime`, `door_open_s`, `door_close_s`, and `boarding_time_s.mean`.
    3. Compute the **total system cost increase**:
       $$\Delta C(e) = \underbrace{\bigl(\hat{t}_{\text{dropoff}}(\text{new}) - t_{\text{now}}\bigr)}_{\text{New passenger total time}} + \lambda \sum_{p \in P_e} \bigl(\hat{t}_{\text{dropoff}}^{\text{after}}(p) - \hat{t}_{\text{dropoff}}^{\text{before}}(p)\bigr)$$
       where $\lambda = 1.0$ weights the delay imposed on existing passengers equally with the new passenger's total time.
    4. **Destination Coincidence Bonus:** Because existing stops at `src` or `dst` require zero extra `door_open_s + door_close_s` overhead and zero extra deceleration/acceleration cycles, the timeline simulation naturally rewards grouping passengers sharing `src` or `dst`! An optional small tie-breaker bonus favors grouping adjacent destinations ($|\text{dst} - f| \le 1$).
  - Select $\arg\min_e \Delta C(e)$.

---

## 7. Building Simulation & Simple Swing Display (`BuildingSimulator.java`)

All simulation mechanics and the simple desktop visualization live in a single self-contained file: `BuildingSimulator.java`.

### 7.1 Launch & Algorithm Selection
Upon launching `BuildingSimulator`, the user **must select which allocation algorithm to run** before the simulation begins:
- **Interactive GUI Launch (default):** Displays a startup launch dialog (or pre-run setup screen) allowing the customer/user to:
  1. Select the building specification file (`config.json`, default `config/example.config.json`) and request file (`requests.csv`, or auto-generate one from the config).
  2. Choose the allocation algorithm to run:
     - `1. Nearest Car with Direction` (`NearestCarAlgorithm`)
     - `2. SCAN / LOOK` (`ScanLookAlgorithm`)
     - `3. Sectoring / Zoning` (`SectoringAlgorithm`)
     - `4. Destination Control` (`DestinationControlAlgorithm`)
     - `5. ESP32 Remote` (`Esp32RemoteAllocator`, optional host/port)
  3. Click **Start Simulation** (the user can also switch algorithms later via the top control bar and click `Reset` to re-run the exact same `config.json` + `seed` + `requests.csv`).
- **CLI / Headless Launch:** Accepts explicit flags so runs can be automated or scripted:
  ```bash
  java -cp ... com.elevators.sim.BuildingSimulator \
      --config config/example.config.json \
      --requests data/requests.csv \
      --algo <nearest|scan|sectoring|destination|esp32|all> \
      --out data/output.csv \
      --perf-log data/performance_log.csv \
      [--headless]
  ```
  - Passing `--algo all` runs all 4 algorithms sequentially on the exact same `config.json` + `seed` + `requests.csv` and logs every result.

### 7.2 Simulation Engine Design
- **Dual Mode Execution:**
  - **Headless / Batch Mode (`--headless`):** Advances directly from event to event for instant execution and benchmarking across all 4 algorithms.
  - **Visual GUI Mode (default):** Runs a Swing `javax.swing.Timer` (e.g., 30 FPS) advancing simulated time by `dt * speedMultiplier` while firing exact discrete events in chronological order.
- **Deterministic Randomness:**
  - Initializes `Random rng = new Random(config.seed())`.
  - Uses `rng` exclusively for passenger boarding/alighting durations (`boarding_time_s`) and passenger weight (default fixed `75.0 kg` or seeded normal if configured), ensuring identical runs for the same `(config, requests.csv, algorithm)`.
- **Elevator State Machine (per car):**
  - `IDLE`: Stopped at `floor`, doors closed, `queue` empty.
  - `MOVING`: Traveling from `startFloor` to `targetFloor` using `Kinematics` profile; updates `currentFloor` continuously and emits `ElevatorState` whenever crossing an integer floor.
  - `DOOR_OPENING`: Waits `door_open_s`. Upon completion at time $t_{\text{open}}$:
    - Alight all onboard passengers with `dst == floor` → log `DROPOFF` at $t_{\text{open}}$.
    - Board waiting assigned passengers at `src == floor` (in FIFO order) while `persons < max_persons` and `load_kg + passengerWeight <= max_weight_kg` → log `PICKUP` at $t_{\text{open}}$.
    - Any assigned passenger who cannot board because the car is full immediately generates a new `Request` at $t_{\text{open}}$ with a new unique `request_id` (e.g., `R12_retry1`) and is re-submitted to `allocator.allocate(...)`.
  - `BOARDING`: Waits the sum of sampled `boarding_time_s` for all alighting and boarding passengers at this stop.
  - `DOOR_CLOSING`: Waits `door_close_s`, then transitions to `MOVING` (if `queue` non-empty) or `IDLE`.
- **Stop Ordering in Simulator:**
  - Each elevator serves its assigned passengers in directional LOOK order (or respects the allocator's `queue` order), emitting `ElevatorState` to the allocator after every arrival, boarding completion, and floor crossing.
- **Output Generation & Performance Logging:**
  - Writes `output.csv` in exact [CONTRACT.md](CONTRACT.md) §12 format upon completion.
  - Automatically appends a summary row to `data/performance_log.csv` (see §7.4) tying the run's performance metrics to the building specifications, `seed`, and selected algorithm.

### 7.3 Simple Java Swing Display (Embedded in `BuildingSimulator.java`)
A clean, lightweight Swing `JFrame` with three panels:
1. **Top Control Bar (`JPanel`):**
   - Algorithm selector dropdown (`Nearest Car`, `SCAN / LOOK`, `Sectoring`, `Destination Control`, `ESP32 Remote`).
   - Buttons: `Play / Pause`, `Step`, `Reset`, `Run All & Compare`.
   - Speed slider / buttons: `1x`, `2x`, `5x`, `20x`, `Max`.
   - Simulation clock display (`t = 000.0 s`).
2. **Center Building Canvas (`JPanel` with custom `paintComponent`):**
   - Horizontal grid lines for every building floor (labeled `min..max`, lobby highlighted).
   - Vertical shafts for each elevator (`E1`, `E2`, ...); non-serviced floors shaded gray (e.g., floors `1..9` for express car `E2`).
   - Animated elevator car rectangles positioned at continuous fractional floor:
     - Color indicates state: Gray = `IDLE`, Blue = `MOVING`, Green = `DOOR_OPENING/BOARDING`, Amber = `DOOR_CLOSING`, Red border = `FULL`.
     - Inside label: `E1 [5/13] ▲` (ID, passenger count/capacity, direction arrow).
   - Left of shafts: waiting passenger badges per floor (e.g., `● 3 waiting`).
3. **Right / Bottom Live Metrics Panel:**
   - Live counters: `Assigned`, `In Transit`, `Completed / Total`.
   - Live averages: `Avg Wait (s)`, `Avg Travel (s)`, `Avg Total (s)`.
   - Scrollable recent event log (`ASSIGN`, `PICKUP`, `DROPOFF`).
   - Button: `View Performance Log` (opens a table comparing all logged runs for the current building spec + seed).

### 7.4 Performance Logging by Specifications & Seed (`performance_log.csv`)
Every completed simulation run (GUI or headless) appends one row to `data/performance_log.csv` (UTF-8, comma-separated, `.` decimal, created with header if absent) so customers and developers can track and compare algorithm performance for any `(building specification, seed)` combination:

| Column | Type | Description |
|---|---|---|
| `run_timestamp` | ISO-8601 string | Wall-clock time of the run (e.g., `2026-12-09T15:45:00`) |
| `config_file` | string | Path/filename of the `SimulationConfig` JSON used |
| `config_sha256` | string (8-char prefix) | Hash of the building specification JSON to detect any spec changes |
| `building_name` | string | `building.name` from `SimulationConfig` |
| `building_type` | string | `building.metadata.building_type` (or `unspecified`) |
| `floors_count` | integer | Total number of floors in `building.floors` |
| `elevators_count` | integer | Number of elevators in `building.elevators` |
| `seed` | integer | `SimulationConfig.seed` used for deterministic reproducibility |
| `requests_file` | string | Path/filename of `requests.csv` |
| `requests_count` | integer | Total initial requests in the workload |
| `algorithm` | string | Selected algorithm name (`NearestCar`, `ScanLook`, `Sectoring`, `DestinationControl`, `Esp32Remote`) |
| `avg_wait_s` | number | Mean waiting time (`PICKUP - ASSIGN`) |
| `avg_travel_s` | number | Mean travel time (`DROPOFF - PICKUP`) |
| `avg_total_s` | number | Mean overall time (`DROPOFF - ASSIGN`) — primary objective |
| `p95_total_s` | number | 95th-percentile overall time |
| `max_total_s` | number | Worst-case overall time |
| `total_stops` | integer | Total elevator stops across all shafts |
| `full_car_retries` | integer | Number of re-issued requests caused by full elevators |

---

## 8. Request Auto-Generator (`RequestGenerator.java`)

Takes a `SimulationConfig` JSON file and produces a valid `requests.csv` file deterministically using `config.seed()`.

### 8.1 CLI / API Parameters
- `--config <path>`: Path to `SimulationConfig` JSON.
- `--out <path>`: Output path for `requests.csv`.
- `--count <N>`: Number of requests to generate (default: `200`).
- `--duration <seconds>`: Time horizon in seconds (default: `600.0`).
- `--profile <name>`: Traffic profile (default inferred from `building.metadata.building_type`):
  - `up_peak` (morning rush — e.g., `office`): 80% of requests start at `lobby_floor` going to upper floors, 10% down, 10% inter-floor.
  - `down_peak` (evening rush): 80% start at upper floors going to `lobby_floor`, 10% up, 10% inter-floor.
  - `inter_floor` / `mixed` (midday / `hotel` / `hospital`): 30% from lobby, 30% to lobby, 40% random inter-floor.
  - `uniform`: Uniformly random valid `(src, dst)` pairs.

### 8.2 Generation Guarantees
- Inter-arrival times follow an exponential distribution (Poisson process) seeded by `config.seed()`.
- Every `(src, dst)` pair is verified to have `src != dst` and at least one elevator serving both floors.
- Rows are sorted by `(time_s ASC, request_id ASC)` and formatted with `.` decimal separator (`Locale.US`).

---

## 9. ESP32 Microcontroller Integration (`Esp32RemoteAllocator.java` & `esp32/`)

Satisfies Ex3 ToDo #11 while keeping the PC simulator completely decoupled from hardware details.

### 9.1 Communication Protocol (WiFi TCP/HTTP or BLE GATT)
Uses newline-delimited JSON (NDJSON) over **WiFi TCP socket** (default, lowest latency & simplest) or **BLE UART Service (NUS)**, carrying the exact [CONTRACT.md](CONTRACT.md) schemas wrapped in a thin envelope:
```json
{"type": "CONFIG", "payload": { ...SimulationConfig... }}
{"type": "STATE",  "payload": { ...ElevatorState... }}
{"type": "REQUEST","payload": { ...Request... }}
```
ESP32 replies to `REQUEST` with:
```json
{"request_id": "R1", "elevator_id": "E1"}
```
(and `{"status": "OK"}` to `CONFIG`).

### 9.2 PC Side (`Esp32RemoteAllocator.java`)
- Implements `ElevatorAllocator`.
- Connects to ESP32 IP/port (WiFi) or serial/BLE bridge.
- Sends `SimulationConfig` in `initialize()`, streams `ElevatorState` in `onStateUpdate()`, and sends `Request` / awaits `Response` in `allocate()`.
- Validates the returned `Response` with `ContractValidator`; enforces a configurable timeout (e.g., `2000 ms`) with clear error reporting if the device disconnects.

### 9.3 ESP32 Firmware (`esp32/elevator_allocator_esp32.ino`)
- Written in C++ (Arduino / ESP-IDF) using `ArduinoJson` and `WiFi.h` (or `BLEDevice.h`).
- Stores compact static elevator specs and live states in RAM.
- Runs the best-performing lightweight algorithm (e.g., Destination Control or SCAN/LOOK) directly on the ESP32 and returns `Response` JSON.

---

## 10. Testing & Verification Strategy

### 10.1 Unit Tests (JUnit 5)
- **`ContractValidatorTest`:** Verifies rejection of unknown JSON keys and tests all 8 semantic rules (duplicate elevator IDs, out-of-range floors, `initial_floor` not served, `max < min`, `min > mean`, `src == dst`, unreachable `(src, dst)`, invalid `lobby_floor`, invalid `Response`).
- **`KinematicsTest`:** Verifies triangular vs. trapezoidal travel times, zero-distance travel (`0.0 s`), and monotonicity of floor interpolation.
- **`AlgorithmsUnitTest`:** Tests all 4 algorithms individually on deterministic edge cases:
  - Express elevator (`E2` skipping floors `1..9`) never assigned to floor `5`.
  - Full elevator skipped in favor of available elevator.
  - Direction preference in `NearestCarAlgorithm`.
  - Sweep ordering in `ScanLookAlgorithm`.
  - Zone assignment and overflow in `SectoringAlgorithm`.
  - Destination grouping in `DestinationControlAlgorithm`.

### 10.2 Simulation & Determinism Tests
- Running `BuildingSimulator` twice with the same `(config.json, requests.csv, algorithm)` produces byte-for-byte identical `output.csv`.
- Every `output.csv` satisfies: 3 rows per request (`ASSIGN`, `PICKUP`, `DROPOFF`), `t_ASSIGN <= t_PICKUP <= t_DROPOFF`, valid `elevator_id`, and `floor` matches `src`/`dst`.

### 10.3 Hardware-in-the-Loop (HIL) & Mock Tests
- A local Java mock TCP server mimics the ESP32 NDJSON protocol to test `Esp32RemoteAllocator` without hardware attached.
- Live hardware smoke test: run 50 requests from `BuildingSimulator` against the real ESP32 over WiFi/BLE and verify 100% valid `Response` rate and round-trip latency.

---

## 11. Benchmark & Evaluation Plan (Ex3 ToDo #12)

Use `MetricsEvaluator.java` to run all 4 algorithms on the exact same `config.json` and generated `requests.csv` datasets across multiple traffic scenarios, then record the results in the table below:

| Scenario | Algorithm | Avg Wait (s) | Avg Travel (s) | **Avg Total (s)** | P95 Total (s) | Max Total (s) | Total Stops |
|---|---|---:|---:|---:|---:|---:|---:|
| Up-Peak (Morning) | 1. Nearest Car with Direction | | | | | | |
| Up-Peak (Morning) | 2. SCAN / LOOK | | | | | | |
| Up-Peak (Morning) | 3. Sectoring / Zoning | | | | | | |
| Up-Peak (Morning) | 4. Destination Control | | | | | | |
| Down-Peak (Evening) | 1. Nearest Car with Direction | | | | | | |
| Down-Peak (Evening) | 2. SCAN / LOOK | | | | | | |
| Down-Peak (Evening) | 3. Sectoring / Zoning | | | | | | |
| Down-Peak (Evening) | 4. Destination Control | | | | | | |
| Mixed / Inter-Floor | 1. Nearest Car with Direction | | | | | | |
| Mixed / Inter-Floor | 2. SCAN / LOOK | | | | | | |
| Mixed / Inter-Floor | 3. Sectoring / Zoning | | | | | | |
| Mixed / Inter-Floor | 4. Destination Control | | | | | | |

---

## 12. Implementation Milestones

1. **Foundation:** Maven setup, `ContractModels.java`, `ContractValidator.java`, `Kinematics.java`, and unit tests.
2. **Request Generator:** `RequestGenerator.java` generating seeded `requests.csv` for `example.config.json`.
3. **The 4 Algorithms:** Implement `ElevatorAllocator.java` and each of the 4 individual algorithm files (`NearestCarAlgorithm.java`, `ScanLookAlgorithm.java`, `SectoringAlgorithm.java`, `DestinationControlAlgorithm.java`).
4. **Simulator + Swing Display:** Implement `BuildingSimulator.java` (headless + interactive Swing GUI) and `MetricsEvaluator.java`.
5. **ESP32 Integration:** Implement `Esp32RemoteAllocator.java` and `esp32/elevator_allocator_esp32.ino`.
6. **Benchmark & Report:** Run all scenarios, populate the comparison table, and write the final conclusion.
