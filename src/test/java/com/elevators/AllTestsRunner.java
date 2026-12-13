package com.elevators;

import java.util.List;

/**
 * Runs all test suites:
 * 1. JsonInputValidationTest (CONTRACT.md JSON schema & 8 semantic rules)
 * 2. AlgorithmsTest (all 4 allocation algorithms)
 * 3. SimulationTest (kinematics, BuildingSimulator, retries, reports & logs)
 */
public class AllTestsRunner {

    public static void main(String[] args) {
        List<TestSupport> results = List.of(
                JsonInputValidationTest.runAll(),
                AlgorithmsTest.runAll(),
                SimulationTest.runAll()
        );

        int totalPassed = results.stream().mapToInt(TestSupport::getPassed).sum();
        int totalFailed = results.stream().mapToInt(TestSupport::getFailed).sum();

        System.out.println("============================================================");
        System.out.printf("TOTAL: %d passed, %d failed%n", totalPassed, totalFailed);
        System.out.println("============================================================");

        if (totalFailed > 0) {
            System.out.println("Failures:");
            for (TestSupport r : results) {
                for (String f : r.getFailures()) {
                    System.out.println("  - " + f);
                }
            }
            System.exit(1);
        }
    }
}
