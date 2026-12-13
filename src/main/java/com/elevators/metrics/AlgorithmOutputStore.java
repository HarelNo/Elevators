package com.elevators.metrics;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads data/performance_log.csv and writes a unified, human-readable file
 * (data/simulation_outputs_by_algorithm.md) storing all simulation outputs
 * separated into dedicated sections based on which allocation algorithm was used.
 */
public final class AlgorithmOutputStore {

    public static final Path DEFAULT_PERF_LOG = Path.of("data/performance_log.csv");
    public static final Path DEFAULT_GROUPED_OUTPUT = Path.of("data/simulation_outputs_by_algorithm.md");
    public static final Path DEFAULT_LOGS_DIR = Path.of("data/logs");

    private static final Map<String, String> ALGO_TITLES = new LinkedHashMap<>();
    static {
        ALGO_TITLES.put("NEAREST", "1. Nearest Car with Direction");
        ALGO_TITLES.put("SCAN", "2. SCAN / LOOK (Directional Collective Control)");
        ALGO_TITLES.put("SECTORING", "3. Sectoring / Zoning");
        ALGO_TITLES.put("DESTINATION", "4. Destination Control");
    }

    private AlgorithmOutputStore() {}

    public static void main(String[] args) throws IOException {
        Path perfLog = args.length > 0 ? Path.of(args[0]) : DEFAULT_PERF_LOG;
        Path outFile = args.length > 1 ? Path.of(args[1]) : DEFAULT_GROUPED_OUTPUT;
        Path logsDir = args.length > 2 ? Path.of(args[2]) : DEFAULT_LOGS_DIR;
        rebuildFromPerformanceLog(perfLog, outFile);
        splitPerformanceLogByAlgorithm(perfLog, logsDir);
        System.out.println("Generated grouped summary at: " + outFile);
        System.out.println("Generated per-algorithm log folders under: " + logsDir);
    }

    /**
     * Splits the combined performance_log.csv into 4 separate folders (1 CSV file per algorithm):
     *   <logsRootDir>/nearest/performance_log.csv
     *   <logsRootDir>/scan/performance_log.csv
     *   <logsRootDir>/sectoring/performance_log.csv
     *   <logsRootDir>/destination/performance_log.csv
     */
    public static void splitPerformanceLogByAlgorithm(Path perfLogPath, Path logsRootDir) throws IOException {
        String header = "run_timestamp,config_file,config_sha256,building_name,building_type,floors_count,"
                + "elevators_count,seed,requests_file,requests_count,algorithm,"
                + "avg_wait_s,avg_travel_s,avg_total_s,p95_total_s,max_total_s,"
                + "total_stops,full_car_retries";

        Map<String, List<String>> rowsByAlgo = new LinkedHashMap<>();
        for (String key : ALGO_TITLES.keySet()) {
            rowsByAlgo.put(key, new ArrayList<>());
        }

        if (Files.exists(perfLogPath)) {
            List<String> lines = Files.readAllLines(perfLogPath, StandardCharsets.UTF_8);
            if (!lines.isEmpty() && !lines.get(0).isBlank()) {
                header = lines.get(0);
            }
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.isEmpty()) continue;
                String[] cols = line.split(",", -1);
                if (cols.length < 18) continue;
                String algoKey = cols[10].trim().toUpperCase(Locale.ROOT);
                rowsByAlgo.computeIfAbsent(algoKey, k -> new ArrayList<>()).add(line);
            }
        }

        for (Map.Entry<String, List<String>> entry : rowsByAlgo.entrySet()) {
            String folder = RunReportWriter.algorithmFolderName(entry.getKey());
            Path algoDir = logsRootDir.resolve(folder);
            Files.createDirectories(algoDir);
            Path algoCsv = algoDir.resolve("performance_log.csv");
            try (BufferedWriter w = Files.newBufferedWriter(algoCsv, StandardCharsets.UTF_8)) {
                w.write(header);
                w.newLine();
                for (String row : entry.getValue()) {
                    w.write(row);
                    w.newLine();
                }
            }
        }
    }

    /**
     * Rebuilds the algorithm-separated output file from performance_log.csv.
     */
    public static void rebuildFromPerformanceLog(Path perfLogPath, Path outputPath) throws IOException {
        Map<String, List<String[]>> grouped = new LinkedHashMap<>();
        for (String key : ALGO_TITLES.keySet()) {
            grouped.put(key, new ArrayList<>());
        }

        if (Files.exists(perfLogPath)) {
            List<String> lines = Files.readAllLines(perfLogPath, StandardCharsets.UTF_8);
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.isEmpty()) continue;
                String[] cols = line.split(",", -1);
                if (cols.length < 18) continue;
                String algoKey = cols[10].trim().toUpperCase(Locale.ROOT);
                grouped.computeIfAbsent(algoKey, k -> new ArrayList<>()).add(cols);
            }
        }

        if (outputPath.getParent() != null) {
            Files.createDirectories(outputPath.getParent());
        }

        try (BufferedWriter w = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8)) {
            w.write("# Simulation Outputs Separated by Algorithm\n\n");
            w.write("> Auto-generated from `data/performance_log.csv`. Every completed simulation run (GUI, Live Terminal, or Headless) is automatically grouped under the algorithm it used.\n\n");

            // Overall quick summary table across algorithms
            w.write("## Overall Summary by Algorithm\n\n");
            w.write("| Algorithm | Logged Runs | Mean Avg Wait (s) | Mean Avg Travel (s) | **Mean Avg Total (s)** | Mean P95 Total (s) | Total Stops (avg) | Full-Car Retries (avg) |\n");
            w.write("|---|---:|---:|---:|---:|---:|---:|---:|\n");

            for (Map.Entry<String, List<String[]>> entry : grouped.entrySet()) {
                String key = entry.getKey();
                String title = ALGO_TITLES.getOrDefault(key, key);
                List<String[]> rows = entry.getValue();
                if (rows.isEmpty()) {
                    w.write(String.format(Locale.US, "| %s | 0 | - | - | - | - | - | - |%n", title));
                } else {
                    double sumWait = 0, sumTravel = 0, sumTotal = 0, sumP95 = 0, sumStops = 0, sumRetries = 0;
                    for (String[] r : rows) {
                        sumWait += parseDouble(r[11]);
                        sumTravel += parseDouble(r[12]);
                        sumTotal += parseDouble(r[13]);
                        sumP95 += parseDouble(r[14]);
                        sumStops += parseDouble(r[16]);
                        sumRetries += parseDouble(r[17]);
                    }
                    int n = rows.size();
                    w.write(String.format(Locale.US,
                            "| %s | %d | %.2f | %.2f | **%.2f** | %.2f | %.1f | %.1f |%n",
                            title, n, sumWait / n, sumTravel / n, sumTotal / n,
                            sumP95 / n, sumStops / n, sumRetries / n));
                }
            }

            w.write("\n---\n");

            // Individual sections per algorithm
            for (Map.Entry<String, List<String[]>> entry : grouped.entrySet()) {
                String key = entry.getKey();
                String title = ALGO_TITLES.getOrDefault(key, key);
                List<String[]> rows = entry.getValue();

                w.write("\n## " + title + "\n\n");
                if (rows.isEmpty()) {
                    w.write("_No simulation runs recorded yet for this algorithm._\n");
                    continue;
                }

                w.write("| Run Timestamp | Building (Spec Hash) | Floors / Elevators | Seed | Workload (Requests) | Avg Wait (s) | Avg Travel (s) | **Avg Total (s)** | P95 Total (s) | Max Total (s) | Stops | Retries |\n");
                w.write("|---|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|\n");

                for (String[] r : rows) {
                    String ts = r[0].length() >= 19 ? r[0].substring(0, 19).replace('T', ' ') : r[0];
                    String building = r[3] + " (`" + r[2] + "`)";
                    String shape = r[5] + "F / " + r[6] + "E";
                    String seed = r[7];
                    String workload = r[8] + " (" + r[9] + ")";
                    w.write(String.format(Locale.US,
                            "| %s | %s | %s | %s | %s | %.2f | %.2f | **%.2f** | %.2f | %.2f | %s | %s |%n",
                            ts, building, shape, seed, workload,
                            parseDouble(r[11]), parseDouble(r[12]), parseDouble(r[13]),
                            parseDouble(r[14]), parseDouble(r[15]), r[16], r[17]));
                }
            }
        }
    }

    private static double parseDouble(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0.0;
        }
    }
}
