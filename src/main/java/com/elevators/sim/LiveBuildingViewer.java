package com.elevators.sim;

import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.sim.BuildingSimulator.AlgoChoice;
import com.elevators.sim.BuildingSimulator.CarRuntime;
import com.elevators.sim.BuildingSimulator.CarStatus;
import com.elevators.sim.BuildingSimulator.RunSummary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Separate-terminal live building visualizer.
 *
 * Reads live frames written by LiveTerminalSimulator or InteractiveTerminalSimulator
 * (default: data/live_state.txt) and renders an always-fresh ASCII building representation
 * in its own dedicated terminal window so user input and live logs never collide with
 * the building animation.
 */
public class LiveBuildingViewer {

    public static final Path DEFAULT_STATE_FILE = Path.of("data/live_state.txt");
    public static final String END_MARKER = "[[SIMULATION_ENDED]]";
    private static final String CLEAR_HOME = "\033[H\033[2J";

    public static void main(String[] args) throws Exception {
        Path stateFile = args.length > 0 ? Path.of(args[0]) : DEFAULT_STATE_FILE;
        long pollMs = args.length > 1 ? Long.parseLong(args[1]) : 150L;
        boolean useAnsi = true;

        System.out.println("Waiting for live elevator simulation data at: " + stateFile.toAbsolutePath());

        String lastFrame = "";
        while (true) {
            if (Files.exists(stateFile)) {
                try {
                    String content = Files.readString(stateFile, StandardCharsets.UTF_8);
                    boolean ended = content.contains(END_MARKER);
                    String display = content.replace(END_MARKER, "").trim();

                    if (!display.isEmpty() && !display.equals(lastFrame)) {
                        clearScreen(useAnsi);
                        System.out.println(display);
                        System.out.flush();
                        lastFrame = display;
                    }
                    if (ended) {
                        System.out.println("\n[Simulation ended. You may close this window.]");
                        break;
                    }
                } catch (IOException ignored) {
                    // File might be mid-replace on Windows; retry on next poll
                }
            }
            Thread.sleep(pollMs);
        }
    }

    private static void clearScreen(boolean useAnsi) {
        if (useAnsi) {
            // Works in Windows Terminal and modern Windows 10/11 CMD/PowerShell
            System.out.print(CLEAR_HOME);
            System.out.flush();
        }
    }

    /**
     * Atomically writes a rendered building frame to the shared live state file.
     */
    public static void writeLiveFrame(Path stateFile, String frameContent) {
        try {
            if (stateFile.getParent() != null) {
                Files.createDirectories(stateFile.getParent());
            }
            Path tmp = stateFile.resolveSibling(stateFile.getFileName().toString() + ".tmp");
            Files.writeString(tmp, frameContent, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFallback) {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // Non-fatal if viewer has the file momentarily locked on Windows
        }
    }

    /**
     * Spawns a separate Windows terminal window running LiveBuildingViewer pointing at stateFile.
     */
    public static void launchViewerTerminal(Path stateFile) {
        try {
            String javaBin = ProcessHandle.current().info().command()
                    .orElse("java");
            String classpath = System.getProperty("java.class.path", "out");
            String absState = stateFile.toAbsolutePath().toString();

            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                // Launch a dedicated titled CMD window that runs the viewer and stays open cleanly
                new ProcessBuilder(
                        "cmd.exe", "/c", "start",
                        "\"Smart Elevator - Live Building Display\"",
                        "cmd.exe", "/c",
                        "\"" + javaBin + "\" -cp \"" + classpath + "\" com.elevators.sim.LiveBuildingViewer \"" + absState + "\" & pause"
                ).start();
            } else {
                System.out.println("Tip: Open a second terminal and run: java -cp " + classpath
                        + " com.elevators.sim.LiveBuildingViewer " + absState);
            }
        } catch (Exception ex) {
            System.out.println("Note: Could not auto-open separate viewer terminal (" + ex.getMessage() + ").");
            System.out.println("You can run it manually in another terminal: java -cp out com.elevators.sim.LiveBuildingViewer");
        }
    }

    /**
     * Renders a crisp, pure-ASCII live building visualization frame shared by all live simulators.
     */
    public static String renderBuildingFrame(
            SimulationConfig config,
            AlgoChoice algo,
            double now,
            double speed,
            boolean paused,
            String modeNote,
            Collection<CarRuntime> cars,
            Map<Integer, Integer> waitingByFloor,
            RunSummary summary,
            int waitingTotal,
            int inTransitTotal,
            List<String> recentEvents) {

        StringBuilder sb = new StringBuilder(4096);
        sb.append("====================================================================================\n");
        sb.append(String.format(Locale.US,
                "  LIVE BUILDING VISUALIZER  |  %s (seed=%d)  |  t = %6.1fs (%s%.1fx)%n",
                config.building().name(), config.seed(), now, paused ? "PAUSED, " : "", speed));
        sb.append(String.format(Locale.US,
                "  Algorithm: %s  |  %s%n", algo.label, modeNote));
        sb.append("====================================================================================\n");

        // 1. Per-Elevator Status Table
        sb.append(String.format(
                " %-4s | %-10s | %-7s | %-6s | %-8s | %-11s | %-5s | %s%n",
                "ID", "STATUS", "FLOOR", "TARGET", "PERSONS", "LOAD (kg)", "STOPS", "QUEUE"));
        sb.append("------+------------+---------+--------+----------+-------------+-------+------------\n");

        List<CarRuntime> carList = new ArrayList<>(cars);
        for (CarRuntime car : carList) {
            double frac = car.currentFractionalFloor(now);
            String arrow = car.direction > 0 ? "^" : (car.direction < 0 ? "v" : " ");
            String st = switch (car.status) {
                case IDLE -> "IDLE";
                case MOVING -> "MOVING " + arrow;
                case DOOR_OPENING -> "OPENING";
                case BOARDING -> "BOARDING";
                case DOOR_CLOSING -> "CLOSING";
            };
            String target = car.status == CarStatus.MOVING
                    ? String.valueOf((int) Math.round(car.tripTargetFloor)) : "-";
            sb.append(String.format(Locale.US,
                    " %-4s | %-10s | %6.1f  | %-6s | %2d / %-2d  | %5.0f / %-4.0f| %5d | %s%s%n",
                    car.spec.id(), st, frac, target,
                    car.onboard.size(), car.spec.maxPersons(),
                    car.currentLoadKg(), car.spec.maxWeightKg(),
                    car.totalStops, car.queue, car.isFull() ? " FULL" : ""));
        }

        // 2. Vertical ASCII Building Shaft Representation
        sb.append("\n  BUILDING SHAFTS:\n");
        int minF = config.building().floors().minFloor();
        int maxF = config.building().floors().maxFloor();
        Integer lobby = config.building().metadata() != null ? config.building().metadata().lobbyFloor() : 0;

        sb.append("  Floor  | Wait |");
        for (CarRuntime car : carList) {
            sb.append(String.format("  %-11s|", car.spec.id()));
        }
        sb.append('\n');

        for (int f = maxF; f >= minF; f--) {
            String fTag = (lobby != null && f == lobby)
                    ? String.format("%3d(L)", f)
                    : String.format("%3d   ", f);
            int wCount = waitingByFloor.getOrDefault(f, 0);
            String wText = wCount > 0 ? String.format(" *%-2d", wCount) : "  . ";

            sb.append("  ").append(fTag).append(" | ").append(wText).append(" |");
            for (CarRuntime car : carList) {
                int vis = (int) Math.round(car.currentFractionalFloor(now));
                if (vis == f) {
                    String arrow = car.direction > 0 ? "^" : (car.direction < 0 ? "v" : "-");
                    String stateMark = switch (car.status) {
                        case DOOR_OPENING, BOARDING -> "O";
                        case DOOR_CLOSING -> "C";
                        case MOVING -> arrow;
                        case IDLE -> "-";
                    };
                    String cabin = String.format("[%2d/%-2d %s]", car.onboard.size(), car.spec.maxPersons(), stateMark);
                    sb.append(String.format(" %-11s |", cabin));
                } else if (!car.spec.floors().contains(f)) {
                    sb.append(" xxxxxxxxxxx |");
                } else {
                    sb.append("      |      |");
                }
            }
            sb.append('\n');
        }

        // 3. Live Metrics Footer
        sb.append("------------------------------------------------------------------------------------\n");
        sb.append(String.format(Locale.US,
                "  Requests: %d | Waiting: %d | In Transit: %d | Completed: %d | Full Retries: %d%n",
                summary.totalRequests(), waitingTotal, inTransitTotal,
                summary.completedRequests(), summary.fullCarRetries()));
        sb.append(String.format(Locale.US,
                "  Avg Wait: %.2fs | Avg Travel: %.2fs | Avg Total: %.2fs | P95: %.2fs%n",
                summary.avgWaitS(), summary.avgTravelS(), summary.avgTotalS(), summary.p95TotalS()));

        if (recentEvents != null && !recentEvents.isEmpty()) {
            sb.append("------------------------------------------------------------------------------------\n");
            sb.append("  Recent Activity:\n");
            int start = Math.max(0, recentEvents.size() - 5);
            for (int i = start; i < recentEvents.size(); i++) {
                sb.append("    ").append(recentEvents.get(i)).append('\n');
            }
        }
        sb.append("====================================================================================\n");
        return sb.toString();
    }
}
