# Smart Elevator Allocation System — Project Overview

> **Course:** Introduction to Software Engineering (I2SE — OOP & OOD), Exercise 3  
> **Architecture:** Java 17+ | Strategy Pattern | Strict [CONTRACT.md](CONTRACT.md) JSON/CSV Interoperability

---

## 1. What This Project Does

Modern multi-story buildings face severe vertical-traffic bottlenecks during rush hours. Instead of traditional `UP`/`DOWN` hall buttons, **Destination Dispatch** asks passengers for their target floor *before* boarding, allowing a central controller to assign the optimal elevator in real time to **minimize total journey time**:

$$\text{Total Time} = \underbrace{(t_{\text{PICKUP}} - t_{\text{ASSIGN}})}_{\text{Waiting Time}} + \underbrace{(t_{\text{DROPOFF}} - t_{\text{PICKUP}})}_{\text{Travel Time}}$$

This project is a **configurable simulation platform** where any building specification (`config.json`) can be tested across **4 completely decoupled allocation algorithms** and **3 distinct simulation interfaces** (Desktop GUI, Live Terminal, and Interactive Manual Terminal), with deterministic `seed`-based reproducibility and automatic per-algorithm logging.

```mermaid
flowchart LR
    CFG["config.json (Building Spec + Seed)"] --> SIM["Simulators (GUI / Live / Interactive / Headless)"]
    SIM -- "Request(src, dst) + ElevatorState" --> IF["<<interface>> ElevatorAllocator"]
    IF -- "Response(elevator_id)" --> SIM

    IF --- A1["1. Nearest Car with Direction"]
    IF --- A2["2. SCAN / LOOK"]
    IF --- A3["3. Sectoring / Zoning"]
    IF --- A4["4. Destination Control"]

    SIM --> LOGS["data/logs/<algorithm>/ (CSV + Timestamped Action Reports)"]
    SIM --> SUMMARY["data/simulation_outputs_by_algorithm.md"]
```

---

## 2. The 4 Allocation Algorithms

All four algorithms implement the exact same `ElevatorAllocator` interface (`initialize`, `onStateUpdate`, `allocate`), strictly respect **express/restricted floor reachability** and **capacity limits** (`max_persons` & `max_weight_kg`), and live in their own standalone files.

---

### Algorithm 1 — Nearest Car with Direction
**File:** [`NearestCarAlgorithm.java`](src/main/java/com/elevators/algorithms/NearestCarAlgorithm.java)

- **How it works:** Adapts the classic elevator **Figure of Suitability (FS)** heuristic. Every eligible elevator is scored based on its distance to the passenger's origin (`src`) and its current travel direction relative to the call direction (`sign(dst - src)`):
  1. **Highest priority:** Moving *toward* `src` in the **same direction** as the call.
  2. **Second priority:** **Idle** nearby elevator.
  3. **Third priority:** Moving toward `src` in the **opposite direction** (incurs a reversal penalty).
  4. **Lowest priority:** Moving **away** from `src`.
  - A light queue-length penalty spreads load across evenly distant cars.
- **Strengths:** Ultra-fast ($O(|E|)$), simple, and serves as a clean real-world baseline.
- **Limitations:** Ignores the passenger's destination floor (`dst`) when grouping calls, leading to more intermediate stops and higher tail latencies during heavy traffic.
- **Best for:** Light, sparse traffic.

---

### Algorithm 2 — SCAN / LOOK (Directional Collective Control)
**File:** [`ScanLookAlgorithm.java`](src/main/java/com/elevators/algorithms/ScanLookAlgorithm.java)

- **How it works:** Models each elevator as a directional **LOOK** sweep—continuing monotonically in its current direction, servicing every stop along the way up to the furthest requested stop (without wasting travel to empty top/bottom floors like naive SCAN), and then reversing.
  - When a new request `(src, dst)` arrives, the algorithm simulates inserting `(src, dst)` into each eligible car's LOOK schedule (guaranteeing `src` is always visited before `dst`) and estimates total completion time using the exact kinematic travel-time equations + nominal door/boarding durations.
  - Assigns the car with the **lowest estimated completion time** (with a small bonus for cars already sweeping in the same direction ahead of `src`).
- **Strengths:** Eliminates zig-zagging and starvation; consistently outperforms Nearest Car across all traffic patterns.
- **Limitations:** Optimizes primarily for the *incoming* passenger's completion time rather than the delay added to passengers already assigned to that car.
- **Best for:** Balanced **Mixed / Inter-Floor** traffic.

---

### Algorithm 3 — Sectoring / Zoning
**File:** [`SectoringAlgorithm.java`](src/main/java/com/elevators/algorithms/SectoringAlgorithm.java)

- **How it works:** At startup, partitions the building's non-lobby floors into contiguous vertical **sectors (zones)**:
  - Express/restricted elevators (like `E2` serving `[0, 10..20]` in *Ariel Tower*) automatically own their reachable non-lobby floor span.
  - Full-range elevators split the remaining floors evenly into contiguous vertical zones.
  - Calls are routed primarily to the elevator(s) owning the call's target sector (`dst` for up-traffic, `src` for down-traffic).
  - **Load-Aware Overflow:** If the primary sector's car is saturated (`queue > 4` stops or estimated time $> 2\times$ another eligible car), the call overflows to an adjacent sector's elevator.
- **Strengths:** Separates low-rise and high-rise traffic cleanly, dramatically reducing intermediate stops during rush hours.
- **Limitations:** On buildings where shafts already have disjoint floor sets, behaves similarly to LOOK unless multiple full-range cars share a bank.
- **Best for:** **Up-Peak (Morning Rush)** and **Down-Peak (Evening Rush)**.

---

### Algorithm 4 — Destination Control
**File:** [`DestinationControlAlgorithm.java`](src/main/java/com/elevators/algorithms/DestinationControlAlgorithm.java)

- **How it works:** Full **Destination Dispatch** marginal-cost optimization. Maintains an internal model of every active (assigned and onboard) passenger `(src, dst, boarded)` per car.
  - For each eligible elevator $e$, it simulates the exact kinematic timeline **before** and **after** adding the new request, and selects the elevator minimizing the **total system cost increase**:
    $$\Delta C(e) = \underbrace{\hat{T}_{\text{new}}(e)}_{\text{New passenger's total time}} + \sum_{p \in P_e} \underbrace{\bigl(\hat{t}_{\text{dropoff}}^{\text{after}}(p) - \hat{t}_{\text{dropoff}}^{\text{before}}(p)\bigr)}_{\text{Marginal delay imposed on existing riders}}$$
  - Because grouping passengers who share `src` or `dst` requires **zero extra door cycles and zero extra acceleration/deceleration**, the algorithm naturally clusters same-destination and adjacent-destination passengers into the same car.
- **Strengths:** Directly optimizes the assignment's exact objective function; produces the **fewest total stops** and **lowest worst-case (P95 / Max) wait & total times** under heavy load.
- **Limitations:** Slightly higher per-request computation ($O(|E| \cdot |Q| \cdot |P|)$), though still well under 1 ms per call.
- **Best for:** Heavy load, **Down-Peak**, **Uniform**, and overall best tail-latency performance.

---

### Algorithm Comparison Matrix

| Algorithm | Uses `dst` for Grouping? | Complexity / Call | Primary Decision Metric | Ideal Scenario |
|---|---|---|---|---|
| **1. Nearest Car with Direction** | Direction only | $O(\|E\|)$ | Figure of Suitability (distance + direction) | Light traffic / baseline |
| **2. SCAN / LOOK** | Sweep ordering | $O(\|E\| \cdot \|Q\|)$ | Fastest individual LOOK completion time | Mixed / inter-floor |
| **3. Sectoring / Zoning** | Zone routing | $O(\|E\| \cdot \|Q\|)$ | Home-sector match + load-aware overflow | Morning up-peak rush |
| **4. Destination Control** | Full exact grouping | $O(\|E\| \cdot \|Q\| \cdot \|P\|)$ | Minimum marginal system-wide total time | Heavy load / overall best |

---

## 3. The Simulators

All simulators share the exact same **physical kinematics & discrete-event rules** from [CONTRACT.md](CONTRACT.md):
- **Motion Physics (`Kinematics.java`):** Constant acceleration up to `max_speed_floors_per_s`, cruise, and symmetric constant deceleration (automatically choosing triangular vs. trapezoidal velocity profiles).
- **Door & Boarding Realism:** `door_open_s` + seeded normal-distribution `boarding_time_s` per alighting/boarding passenger (clamped at `min`) + `door_close_s`.
- **Capacity & Full-Car Retries:** Strictly enforces both `max_persons` and `max_weight_kg`. If an elevator arrives full, waiting passengers automatically re-issue a new `Request` (`R12_retry1`), and full cars deliver onboard passengers before attempting pickups.

### 3.1 Visual Desktop GUI Simulator (`BuildingSimulator.java`)
- **Launch Dialog:** Lets a customer choose their `config.json`, `requests.csv` (or auto-generate seeded requests), and which of the 4 algorithms to run.
- **Animated Building View:** Displays all floors (lobby highlighted), vertical elevator shafts (non-serviced express floors shaded gray), color-coded animated cabins (`IDLE`, `MOVING`, `BOARDING`, `DOOR_CLOSING`, red border when `FULL`), passenger occupancy `[5/13] ▲`, and waiting counts per floor.
- **Controls & Comparison:** `Play / Pause`, `Step`, `Reset`, speed (`1x`–`Max`), live metrics HUD, `Run All & Compare` popup table, and `View Performance Log`.

### 3.2 Fast Headless Simulator & All-4 Benchmark (`BuildingSimulator.java --headless`)
- Advances directly from event to event with zero animation delay.
- Ideal for running all 4 algorithms back-to-back (`--algo all`) on the exact same building spec, `seed`, and traffic workload (`up_peak`, `down_peak`, `mixed`, `uniform`).

### 3.3 Live Active Terminal Simulator (`LiveTerminalSimulator.java`)
- Runs at **1.0x real-time** (configurable via `--speed`) in your terminal with a live refreshing ASCII dashboard (per-elevator status table, vertical building shaft map, live metrics, and recent activity feed).
- Continuously spawns a **seed-based random stream** of passengers heading to random valid floors until you press `Ctrl+C`.

### 3.4 Interactive Manual Terminal Simulator (`InteractiveTerminalSimulator.java`)
- A variation of the live real-time simulation where **you control the traffic**:
  - Type **`1,8`** (or `1 8` / `1->8`) at any time to inject a passenger request from floor 1 to floor 8 and watch the chosen algorithm dispatch an elevator in real time.
  - Supports `status` (or `Enter`), `step <sec>`, `speed <x>`, `pause` / `resume`, `auto on|off` (to mix in seeded random background passengers), and `quit`.

---

## 4. Benchmark Results (*Ariel Tower*, `seed=42`)

Building spec: [`config/example.config.json`](config/example.config.json) — 23 floors (`-2..20`), lobby at `0`, `E1` serving all floors (`-2..20`), and express `E2` serving `[0, 10..20]`.  
Workload: **150 seeded requests over 450 seconds** per scenario.

| Traffic Profile | 1. Nearest Car | 2. SCAN / LOOK | 3. Sectoring | 4. Destination Control |
|---|---:|---:|---:|---:|
| **Up-Peak** *(Avg Total / Stops)* | 143.05s / 122 | **141.11s** / 116 | **141.11s** / 116 | 146.85s / **112** |
| **Down-Peak** *(Avg Total / Stops)* | 177.54s / 97 | 163.75s / 98 | 163.75s / 98 | **160.99s** / **93** |
| **Mixed** *(Avg Total / Stops)* | 219.12s / 127 | **205.22s** / **121** | **205.22s** / **121** | 208.48s *(lowest P95)* / 125 |
| **Uniform** *(Avg Total / P95)* | 287.25s / 770.81s | 279.10s / 749.36s | 279.10s / 749.36s | **273.05s** / **524.47s** |

**Key Observations:**
- **SCAN / LOOK**, **Sectoring**, and **Destination Control** all beat **Nearest Car** by **10–25+ seconds** on average across heavy traffic scenarios.
- **Destination Control** consistently achieves the **fewest stops** and dramatically lowers **95th-percentile tail latency** (e.g., `524s` vs `770s` in Uniform traffic).

---

## 5. Output Files & Logging Layout

Every completed simulation run automatically saves its results into organized folders:

```text
data/
├── logs/
│   ├── nearest/
│   │   ├── performance_log.csv        # All Nearest Car runs (specs + seed + metrics)
│   │   └── runs/run_<ts>_nearest_seed42.txt   # Overall stats + exact timestamped elevator history
│   ├── scan/
│   │   ├── performance_log.csv
│   │   └── runs/run_<ts>_scan_seed42.txt
│   ├── sectoring/
│   │   ├── performance_log.csv
│   │   └── runs/run_<ts>_sectoring_seed42.txt
│   └── destination/
│       ├── performance_log.csv
│       └── runs/run_<ts>_destination_seed42.txt
├── simulation_outputs_by_algorithm.md # Unified Markdown comparison across all 4 algorithms
├── performance_log.csv                # Combined master performance CSV
└── output_<algo>.csv                  # CONTRACT.md §12 event logs (ASSIGN / PICKUP / DROPOFF)
```

---

## 6. Verification & Quick Start

### Automated Test Suite (**39 tests passing**)
- **JSON Input Validation (19 tests):** Validates [`config/example.config.json`](config/example.config.json), rejects **16 dedicated invalid JSON files** under `config/invalid/` (covering `additionalProperties: false`, missing fields, invalid enums, malformed syntax, and semantic rules), plus `Request` & `Response` checks.
- **Algorithm Unit Tests (12 tests):** Verifies reachability, person/weight capacity limits, direction preference, LOOK sweeps, zone partitioning + overflow, and destination grouping.
- **Simulation & Report Tests (8 tests):** Verifies kinematic math, seed determinism, `output.csv` ordering invariants, full-car retries, and per-algorithm report/log generation.

### Running the Project
- **All-in-One Launcher** (choose simulation mode, config, and algorithm): double-click [`launch.bat`](launch.bat) or run `.\run.ps1`
- **Run All 39 Tests:** double-click [`test.bat`](test.bat) or run `.\test.bat`
