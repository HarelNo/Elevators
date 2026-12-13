package com.elevators.metrics;

import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.sim.BuildingSimulator.CarRuntime;
import com.elevators.sim.BuildingSimulator.RunSummary;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Writes a detailed per-run output file containing:
 * 1. Overall simulation statistics, building specifications, and per-elevator totals
 * 2. Complete chronological history with exact timestamps for every elevator action
 */
public final class RunReportWriter {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final DateTimeFormatter HUMAN_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** Single timestamped action performed by an elevator during a simulation run. */
    public record ActionEntry(
            double timeS,
            String elevatorId,
            String action,
            int floor,
            int onboardCount,
            int maxPersons,
            String details
    ) {}

    private RunReportWriter() {}

    /**
     * Maps an algorithm key (e.g., NEAREST, SCAN, SECTORING, DESTINATION) to its folder name.
     */
    public static String algorithmFolderName(String algorithmKey) {
        if (algorithmKey == null) return "other";
        return switch (algorithmKey.trim().toUpperCase(Locale.ROOT)) {
            case "NEAREST" -> "nearest";
            case "SCAN" -> "scan";
            case "SECTORING" -> "sectoring";
            case "DESTINATION" -> "destination";
            default -> algorithmKey.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        };
    }

    /**
     * Generates a unique file path under <logsRootDir>/<algo>/runs/ and writes the complete run report.
     * Returns the path of the created file.
     */
    public static Path writeRunReport(
            Path logsRootDir,
            String configFile,
            String configSha,
            SimulationConfig config,
            String workloadLabel,
            String algorithmKey,
            String algorithmLabel,
            RunSummary summary,
            Collection<CarRuntime> cars,
            List<ActionEntry> actionHistory) throws IOException {

        String safeAlgo = algorithmFolderName(algorithmKey);
        Path algoRunsDir = logsRootDir.resolve(safeAlgo).resolve("runs");
        Files.createDirectories(algoRunsDir);
        LocalDateTime now = LocalDateTime.now();
        String fileName = String.format(Locale.US, "run_%s_%s_seed%d.txt",
                now.format(FILE_TS), safeAlgo, config.seed());
        Path outPath = algoRunsDir.resolve(fileName);

        Building b = config.building();
        String bType = (b.metadata() != null && b.metadata().buildingType() != null)
                ? b.metadata().buildingType().jsonValue() : "unspecified";

        try (BufferedWriter w = Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)) {
            w.write("================================================================================\n");
            w.write("                  SMART ELEVATOR SIMULATION - RUN REPORT\n");
            w.write("================================================================================\n");
            w.write(String.format(Locale.US, "Run Timestamp     : %s%n", now.format(HUMAN_TS)));
            w.write(String.format(Locale.US, "Algorithm         : %s (%s)%n", algorithmLabel, algorithmKey));
            w.write(String.format(Locale.US, "Building          : %s (type=%s, floors=%d..%d [%d total], elevators=%d)%n",
                    b.name(), bType, b.floors().minFloor(), b.floors().maxFloor(),
                    b.floors().count(), b.elevators().size()));
            w.write(String.format(Locale.US, "Config File       : %s (sha256=%s)%n", configFile, configSha));
            w.write(String.format(Locale.US, "Seed              : %d%n", config.seed()));
            w.write(String.format(Locale.US, "Workload          : %s%n", workloadLabel));
            w.write("\n");

            w.write("--------------------------------------------------------------------------------\n");
            w.write("OVERALL PERFORMANCE STATISTICS\n");
            w.write("--------------------------------------------------------------------------------\n");
            w.write(String.format(Locale.US, "Total Requests    : %d%n", summary.totalRequests()));
            w.write(String.format(Locale.US, "Completed         : %d%n", summary.completedRequests()));
            w.write(String.format(Locale.US, "Average Wait Time : %.3f s%n", summary.avgWaitS()));
            w.write(String.format(Locale.US, "Average Travel    : %.3f s%n", summary.avgTravelS()));
            w.write(String.format(Locale.US, "Average Total Time: %.3f s  <-- Primary Objective%n", summary.avgTotalS()));
            w.write(String.format(Locale.US, "P95 Total Time    : %.3f s%n", summary.p95TotalS()));
            w.write(String.format(Locale.US, "Max Total Time    : %.3f s%n", summary.maxTotalS()));
            w.write(String.format(Locale.US, "Total Stops       : %d%n", summary.totalStops()));
            w.write(String.format(Locale.US, "Full-Car Retries  : %d%n", summary.fullCarRetries()));
            w.write("\n");

            w.write("PER-ELEVATOR SUMMARY\n");
            w.write(String.format(Locale.US, "  %-6s | %-10s | %-12s | %-10s | %s%n",
                    "ID", "Stops", "Final Floor", "Capacity", "Served Floors"));
            w.write("  -------+------------+--------------+------------+-----------------------------\n");
            for (CarRuntime car : cars) {
                w.write(String.format(Locale.US, "  %-6s | %-10d | %-12d | %2d / %4.0fkg | %d..%d (%d floors)%n",
                        car.spec.id(), car.totalStops, car.lastReportedFloor,
                        car.spec.maxPersons(), car.spec.maxWeightKg(),
                        car.spec.floors().minFloor(), car.spec.floors().maxFloor(),
                        car.spec.floors().count()));
            }
            w.write("\n");

            w.write("================================================================================\n");
            w.write(String.format(Locale.US, "EXACT ELEVATOR ACTION HISTORY (%d events)%n", actionHistory.size()));
            w.write("================================================================================\n");
            w.write(String.format(Locale.US, "%-10s | %-4s | %-16s | %-5s | %-7s | %s%n",
                    "TIME (s)", "ELEV", "ACTION", "FLOOR", "ONBOARD", "DETAILS"));
            w.write("-----------+------+------------------+-------+---------+----------------------------------------\n");

            for (ActionEntry e : actionHistory) {
                w.write(String.format(Locale.US, "%9.2fs | %-4s | %-16s | %5d | %2d / %-2d | %s%n",
                        e.timeS(), e.elevatorId(), e.action(), e.floor(),
                        e.onboardCount(), e.maxPersons(), e.details()));
            }
        }

        return outPath;
    }
}
