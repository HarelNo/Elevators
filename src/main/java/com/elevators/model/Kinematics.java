package com.elevators.model;

import com.elevators.model.ContractModels.Elevator;

/**
 * Physics & kinematics helper implementing CONTRACT.md §7 and SPEC.md §5:
 * constant acceleration up to max speed, cruise, and symmetric constant deceleration.
 */
public final class Kinematics {

    private Kinematics() {}

    /**
     * Exact travel time (seconds) to move between two floors from standstill to standstill.
     */
    public static double travelTime(int fromFloor, int toFloor, Elevator elevator) {
        return travelTime(Math.abs(toFloor - fromFloor),
                elevator.maxSpeedFloorsPerS(),
                elevator.accelerationFloorsPerS2());
    }

    /**
     * Exact travel time (seconds) for distance d (in floors) given maxSpeed (floors/s)
     * and symmetric acceleration/deceleration (floors/s^2).
     */
    public static double travelTime(double distanceFloors, double maxSpeed, double acceleration) {
        double d = Math.abs(distanceFloors);
        if (d <= 0.0) {
            return 0.0;
        }
        double dCrit = (maxSpeed * maxSpeed) / acceleration;
        if (d <= dCrit) {
            // Triangular velocity profile: never reaches maxSpeed
            return 2.0 * Math.sqrt(d / acceleration);
        } else {
            // Trapezoidal velocity profile: accelerate, cruise, decelerate
            return (d / maxSpeed) + (maxSpeed / acceleration);
        }
    }

    /**
     * Continuous fractional floor position at elapsed seconds into a trip from startFloor to endFloor.
     * Used for smooth GUI animation; integer floor reporting uses last-passed floor.
     */
    public static double floorAtTime(double startFloor, double endFloor, double elapsedS,
                                     double maxSpeed, double acceleration) {
        double delta = endFloor - startFloor;
        double d = Math.abs(delta);
        if (d <= 0.0 || elapsedS <= 0.0) {
            return startFloor;
        }
        double totalTime = travelTime(d, maxSpeed, acceleration);
        if (elapsedS >= totalTime) {
            return endFloor;
        }

        double dir = Math.signum(delta);
        double dCrit = (maxSpeed * maxSpeed) / acceleration;
        double covered;

        if (d <= dCrit) {
            double tHalf = totalTime / 2.0;
            if (elapsedS <= tHalf) {
                covered = 0.5 * acceleration * elapsedS * elapsedS;
            } else {
                double rem = totalTime - elapsedS;
                covered = d - 0.5 * acceleration * rem * rem;
            }
        } else {
            double tAccel = maxSpeed / acceleration;
            double dAccel = 0.5 * acceleration * tAccel * tAccel;
            double tCruiseEnd = totalTime - tAccel;
            if (elapsedS <= tAccel) {
                covered = 0.5 * acceleration * elapsedS * elapsedS;
            } else if (elapsedS <= tCruiseEnd) {
                covered = dAccel + maxSpeed * (elapsedS - tAccel);
            } else {
                double rem = totalTime - elapsedS;
                covered = d - 0.5 * acceleration * rem * rem;
            }
        }

        return startFloor + dir * covered;
    }

    /**
     * Nominal stop duration (seconds) for an elevator when kPassengers board or alight.
     */
    public static double nominalStopDuration(Elevator elevator, int boardingAndAlightingCount) {
        return elevator.doorOpenS()
                + elevator.doorCloseS()
                + Math.max(0, boardingAndAlightingCount) * elevator.boardingTimeS().mean();
    }
}
