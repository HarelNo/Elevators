# Smart Elevator Allocation System (I2SE — Ex3)

An end-to-end **Smart Elevator Allocation System** in Java 17+ implementing **4 decoupled allocation algorithms**, **3 interactive/visual simulators**, **ESP32-S3 WiFi TCP hardware offloading**, strict [CONTRACT.md](CONTRACT.md) validation, and per-algorithm performance logging.

> **Docs:** [OVERVIEW.md](OVERVIEW.md) | [SPEC.md](SPEC.md) | [STS.md](STS.md) | [CONTRACT.md](CONTRACT.md)

---

## How to Run (Execution Tree)

```text
Smart Elevator Allocation System
│
├── launch.bat  (or .\run.ps1)  ──► Compiles src\main\java & opens Interactive Launcher
│   │
│   ├── 1) Building Spec JSON   ──► Default: config/example.config.json (or any CONTRACT.md JSON)
│   │
│   ├── 2) Seed Option
│   │   ├── 1) Use seed from config JSON (e.g. seed=42)
│   │   ├── 2) Random seed in range (min..max)  ──► Overrides seed in memory
│   │   └── 3) Custom seed manually
│   │
│   ├── 3) Allocation Algorithm (Modes 1–4)
│   │   ├── 1) Nearest Car with Direction       (NearestCarAlgorithm.java)
│   │   ├── 2) SCAN / LOOK                      (ScanLookAlgorithm.java)
│   │   ├── 3) Sectoring / Zoning               (SectoringAlgorithm.java)
│   │   ├── 4) Destination Control              (DestinationControlAlgorithm.java)
│   │   └── 5) ESP32 Remote (WiFi TCP)          (Esp32RemoteAllocator.java -> IP:5000)
│   │
│   └── 4) Simulation Mode
│       ├── 1) Visual Desktop GUI (BuildingSimulator.java — Java Swing)
│       │      • Animated building shafts, lobby highlight, car occupancy & states
│       │      • Controls: Play/Pause, Step, Reset, Speed (1x–Max), Run All & Compare, View Log
│       │      • Outputs: data/output.csv + data/logs/<algo>/
│       │
│       ├── 2) Live Active Terminal (LiveTerminalSimulator.java)
│       │      • Continuous seeded random passenger stream at 1.0x real-time (Ctrl+C to stop)
│       │      • Auto-opens 2nd window: LiveBuildingViewer (reads data/live_state.txt)
│       │      • Outputs: data/logs/<algo>/ (performance_log.csv + timestamped run report)
│       │
│       ├── 3) Interactive Manual Terminal (InteractiveTerminalSimulator.java)
│       │      • Live 1.0x simulation controlled by terminal commands:
│       │          "1,8" (add request floor 1 -> 8), "status", "step <sec>",
│       │          "speed <x>", "pause"/"resume", "auto on|off", "quit"
│       │      • Auto-opens 2nd window: LiveBuildingViewer (reads data/live_state.txt)
│       │      • Outputs: data/logs/<algo>/ (performance_log.csv + timestamped run report)
│       │
│       ├── 4) Fast Headless Simulation (BuildingSimulator.java --headless)
│       │      • Instant discrete-event run for 1 selected algorithm (profiles: auto/up_peak/down_peak/mixed/uniform)
│       │      • Outputs: data/output_<algo>.csv + data/logs/<algo>/
│       │
│       └── 5) Fast Headless Benchmark — Compare All 4 (BuildingSimulator.java --algo all --headless)
│              • Runs Algorithms 1–4 back-to-back on identical config + seed + requests
│              • Prints comparison table + saves data/output_<algo>.csv + data/logs/<algo>/
│              • Auto-updates data/simulation_outputs_by_algorithm.md
│
├── flash_esp32.bat [COM3]      ──► ESP32-S3 Firmware Setup (run once or after WiFi/code edits)
│   ├── 1) Compiles esp32/elevator_allocator_esp32/elevator_allocator_esp32.ino (Destination Control)
│   ├── 2) Uploads to ESP32-S3 over USB (COM3)
│   └── 3) Opens Serial Monitor (115200 baud) to display "[READY] ESP32 IP Address: x.x.x.x"
│
└── test.bat                    ──► Compiles & runs AllTestsRunner (40 automated tests)
    ├── JsonInputValidationTest (19 tests: example.config.json + 16 invalid files in config/invalid/ + Rules 6 & 8)
    ├── AlgorithmsTest          (12 tests: reachability, capacity, and each of the 4 algorithms)
    └── SimulationTest          (9 tests: kinematics, determinism, output.csv, full-car retries, logs, mock ESP32 TCP)
```
