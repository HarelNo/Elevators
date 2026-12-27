# Simulation Outputs Separated by Algorithm

> Auto-generated from `data/performance_log.csv`. Every completed simulation run (GUI, Live Terminal, or Headless) is automatically grouped under the algorithm it used.

## Overall Summary by Algorithm

| Algorithm | Logged Runs | Mean Avg Wait (s) | Mean Avg Travel (s) | **Mean Avg Total (s)** | Mean P95 Total (s) | Total Stops (avg) | Full-Car Retries (avg) |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1. Nearest Car with Direction | 12 | 96.73 | 71.37 | **168.09** | 385.26 | 101.5 | 62.5 |
| 2. SCAN / LOOK (Directional Collective Control) | 11 | 93.73 | 70.11 | **163.84** | 373.92 | 105.8 | 53.6 |
| 3. Sectoring / Zoning | 11 | 92.82 | 70.21 | **163.03** | 373.57 | 105.6 | 54.5 |
| 4. Destination Control | 17 | 62.36 | 49.93 | **112.30** | 233.72 | 69.2 | 34.2 |

---

## 1. Nearest Car with Direction

| Run Timestamp | Building (Spec Hash) | Floors / Elevators | Seed | Workload (Requests) | Avg Wait (s) | Avg Travel (s) | **Avg Total (s)** | P95 Total (s) | Max Total (s) | Stops | Retries |
|---|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|
| 2026-12-09 16:47:52 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_up_peak.csv (200) | 79.37 | 75.30 | **154.67** | 315.55 | 376.01 | 153 | 235 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_down_peak.csv (200) | 148.40 | 66.77 | **215.18** | 600.18 | 1078.48 | 132 | 28 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_mixed.csv (200) | 143.34 | 84.67 | **228.01** | 491.24 | 1049.18 | 154 | 51 |
| 2026-12-09 17:07:04 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (50) | 77.40 | 56.41 | **133.81** | 239.13 | 246.41 | 49 | 8 |
| 2026-12-09 17:11:40 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (20) | 42.06 | 57.71 | **99.77** | 163.58 | 184.03 | 23 | 0 |
| 2026-12-09 17:23:41 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | live-stream(mixed@20.0/min) (38) | 16.43 | 31.35 | **47.78** | 73.23 | 73.23 | 17 | 0 |
| 2026-12-13 10:31:59 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 67.12 | 75.93 | **143.06** | 305.13 | 339.06 | 122 | 155 |
| 2026-12-13 10:32:00 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 107.46 | 70.08 | **177.54** | 458.36 | 583.27 | 97 | 8 |
| 2026-12-13 10:32:01 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 133.94 | 85.18 | **219.12** | 523.73 | 882.15 | 127 | 62 |
| 2026-12-13 10:32:02 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 191.75 | 95.49 | **287.25** | 770.81 | 910.00 | 156 | 114 |
| 2026-12-13 11:17:06 | Ariel Tower (`8ced7037`) | 23F / 2E | 607 | data\requests.csv (20) | 28.86 | 71.65 | **100.51** | 189.43 | 202.83 | 28 | 2 |
| 2026-12-13 11:25:42 | Ariel Tower (`8ced7037`) | 23F / 2E | 15991 | data\requests.csv (200) | 124.60 | 85.83 | **210.43** | 492.72 | 801.32 | 160 | 87 |

## 2. SCAN / LOOK (Directional Collective Control)

| Run Timestamp | Building (Spec Hash) | Floors / Elevators | Seed | Workload (Requests) | Avg Wait (s) | Avg Travel (s) | **Avg Total (s)** | P95 Total (s) | Max Total (s) | Stops | Retries |
|---|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|
| 2026-12-09 16:47:52 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_up_peak.csv (200) | 85.36 | 74.72 | **160.09** | 297.67 | 388.79 | 148 | 224 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_down_peak.csv (200) | 114.26 | 73.25 | **187.51** | 452.67 | 796.90 | 125 | 21 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_mixed.csv (200) | 123.42 | 80.79 | **204.22** | 434.74 | 853.35 | 148 | 39 |
| 2026-12-09 17:07:04 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (50) | 48.81 | 64.69 | **113.50** | 207.84 | 214.69 | 51 | 0 |
| 2026-12-09 17:11:40 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (20) | 40.83 | 43.11 | **83.94** | 130.92 | 133.35 | 23 | 0 |
| 2026-12-13 10:31:59 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 70.07 | 71.04 | **141.11** | 295.62 | 347.45 | 116 | 130 |
| 2026-12-13 10:32:00 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 101.18 | 62.57 | **163.75** | 451.87 | 684.07 | 98 | 1 |
| 2026-12-13 10:32:01 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 121.22 | 84.00 | **205.22** | 491.09 | 846.75 | 121 | 37 |
| 2026-12-13 10:32:02 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 185.62 | 93.49 | **279.11** | 749.37 | 883.52 | 152 | 103 |
| 2026-12-13 11:17:06 | Ariel Tower (`8ced7037`) | 23F / 2E | 607 | data\requests.csv (20) | 35.50 | 39.16 | **74.66** | 148.50 | 152.93 | 24 | 0 |
| 2026-12-13 11:25:42 | Ariel Tower (`8ced7037`) | 23F / 2E | 15991 | data\requests.csv (200) | 104.70 | 84.40 | **189.10** | 452.81 | 700.59 | 158 | 35 |

## 3. Sectoring / Zoning

| Run Timestamp | Building (Spec Hash) | Floors / Elevators | Seed | Workload (Requests) | Avg Wait (s) | Avg Travel (s) | **Avg Total (s)** | P95 Total (s) | Max Total (s) | Stops | Retries |
|---|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_up_peak.csv (200) | 75.41 | 75.77 | **151.18** | 293.81 | 356.63 | 146 | 233 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_down_peak.csv (200) | 114.26 | 73.25 | **187.51** | 452.67 | 796.90 | 125 | 21 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_mixed.csv (200) | 123.42 | 80.79 | **204.22** | 434.74 | 853.35 | 148 | 39 |
| 2026-12-09 17:07:04 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (50) | 48.81 | 64.69 | **113.50** | 207.84 | 214.69 | 51 | 0 |
| 2026-12-09 17:11:40 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (20) | 40.83 | 43.11 | **83.94** | 130.92 | 133.35 | 23 | 0 |
| 2026-12-13 10:31:59 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 70.07 | 71.04 | **141.11** | 295.62 | 347.45 | 116 | 130 |
| 2026-12-13 10:32:00 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 101.18 | 62.57 | **163.75** | 451.87 | 684.07 | 98 | 1 |
| 2026-12-13 10:32:01 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 121.22 | 84.00 | **205.22** | 491.09 | 846.75 | 121 | 37 |
| 2026-12-13 10:32:02 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 185.62 | 93.49 | **279.11** | 749.37 | 883.52 | 152 | 103 |
| 2026-12-13 11:17:06 | Ariel Tower (`8ced7037`) | 23F / 2E | 607 | data\requests.csv (20) | 35.50 | 39.16 | **74.66** | 148.50 | 152.93 | 24 | 0 |
| 2026-12-13 11:25:42 | Ariel Tower (`8ced7037`) | 23F / 2E | 15991 | data\requests.csv (200) | 104.70 | 84.40 | **189.10** | 452.81 | 700.59 | 158 | 35 |

## 4. Destination Control

| Run Timestamp | Building (Spec Hash) | Floors / Elevators | Seed | Workload (Requests) | Avg Wait (s) | Avg Travel (s) | **Avg Total (s)** | P95 Total (s) | Max Total (s) | Stops | Retries |
|---|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_up_peak.csv (200) | 81.88 | 74.38 | **156.26** | 290.03 | 341.84 | 142 | 198 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_down_peak.csv (200) | 112.73 | 70.31 | **183.03** | 402.71 | 777.08 | 124 | 36 |
| 2026-12-09 16:47:53 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests_mixed.csv (200) | 127.28 | 79.68 | **206.95** | 444.46 | 828.75 | 144 | 38 |
| 2026-12-09 16:57:25 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | live-stream(up_peak@12.0/min) (4) | 0.00 | 0.00 | **0.00** | 0.00 | 0.00 | 1 | 0 |
| 2026-12-09 16:57:51 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | live-stream(up_peak@12.0/min) (5) | 2.00 | 13.94 | **15.94** | 15.94 | 15.94 | 2 | 0 |
| 2026-12-09 17:07:04 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (50) | 61.97 | 55.83 | **117.80** | 230.60 | 255.67 | 49 | 11 |
| 2026-12-09 17:11:40 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (20) | 40.83 | 43.11 | **83.94** | 130.92 | 133.35 | 23 | 0 |
| 2026-12-09 17:28:25 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (15) | 30.12 | 31.84 | **61.96** | 129.76 | 129.76 | 16 | 0 |
| 2026-12-13 10:24:15 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | interactive-manual(2 manual_ 2 total) (2) | 5.65 | 17.46 | **23.11** | 23.11 | 23.11 | 3 | 0 |
| 2026-12-13 10:31:59 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 72.79 | 74.06 | **146.85** | 294.38 | 341.71 | 112 | 99 |
| 2026-12-13 10:32:00 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 100.58 | 60.41 | **160.99** | 459.68 | 574.80 | 93 | 11 |
| 2026-12-13 10:32:01 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 128.00 | 80.48 | **208.48** | 451.99 | 861.30 | 125 | 40 |
| 2026-12-13 10:32:02 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | data\requests.csv (150) | 177.78 | 95.27 | **273.05** | 524.47 | 774.29 | 153 | 109 |
| 2026-12-13 11:17:06 | Ariel Tower (`8ced7037`) | 23F / 2E | 607 | data\requests.csv (20) | 20.94 | 68.10 | **89.04** | 159.10 | 194.19 | 28 | 1 |
| 2026-12-13 11:25:42 | Ariel Tower (`8ced7037`) | 23F / 2E | 15991 | data\requests.csv (200) | 97.65 | 84.03 | **181.68** | 416.15 | 743.38 | 159 | 39 |
| 2026-12-13 11:29:34 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | interactive-manual(2 manual_ 2 total) (2) | 0.00 | 0.00 | **0.00** | 0.00 | 0.00 | 2 | 0 |
| 2026-12-13 22:53:30 | Ariel Tower (`8ced7037`) | 23F / 2E | 42 | interactive-manual(0 manual_ 0 total) (0) | 0.00 | 0.00 | **0.00** | 0.00 | 0.00 | 0 | 0 |
