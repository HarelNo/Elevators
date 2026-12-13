package com.elevators;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight zero-dependency test runner and assertion helpers.
 */
public final class TestSupport {

    private int passed = 0;
    private int failed = 0;
    private final List<String> failures = new ArrayList<>();
    private final String suiteName;

    public TestSupport(String suiteName) {
        this.suiteName = suiteName;
    }

    public void test(String name, Runnable body) {
        try {
            body.run();
            passed++;
            System.out.println("  [PASS] " + name);
        } catch (Throwable t) {
            failed++;
            String msg = suiteName + " :: " + name + " -> " + t.getMessage();
            failures.add(msg);
            System.out.println("  [FAIL] " + name + " (" + t.getMessage() + ")");
        }
    }

    public int summary() {
        System.out.printf("==> %s: %d passed, %d failed%n%n", suiteName, passed, failed);
        return failed;
    }

    public int getPassed() { return passed; }
    public int getFailed() { return failed; }
    public List<String> getFailures() { return failures; }

    public static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void assertFalse(boolean condition, String message) {
        if (condition) throw new AssertionError(message);
    }

    public static void assertEquals(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + " | expected=" + expected + ", actual=" + actual);
        }
    }

    public static void assertClose(double expected, double actual, double eps, String message) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError(message + " | expected=" + expected + ", actual=" + actual);
        }
    }

    public static void assertThrows(Class<? extends Throwable> expectedType, Runnable action, String message) {
        try {
            action.run();
        } catch (Throwable t) {
            if (expectedType.isInstance(t)) {
                return;
            }
            throw new AssertionError(message + " | expected " + expectedType.getSimpleName()
                    + " but got " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        throw new AssertionError(message + " | expected " + expectedType.getSimpleName() + " but nothing was thrown");
    }
}
