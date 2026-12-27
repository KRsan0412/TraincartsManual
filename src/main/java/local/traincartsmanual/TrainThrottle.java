package local.traincartsmanual;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.util.Vector;

final class TrainThrottle {
    private static final int HIGHEST_POWER_GEAR = 4;
    private static final int REVERSE_GEARS = 6;
    private static final int EMERGENCY = -REVERSE_GEARS - 1;
    private static final double STOPPED_SPEED = 1.0e-4;
    private static final double DIRECTION_EPSILON = 1.0e-6;
    private static final double[] POWER = {0.0012, 0.0032, 0.009, 0.022};
    private static final double[] PREVIOUS_POWER = {0.003, 0.007, 0.014, 0.022};
    private static final double[] REVERSE_POWER = {0.0008, 0.0012, 0.0025, 0.0045, 0.0075, 0.012};
    private static final double[] FORWARD_PERCENT = {25, 50, 75};
    private static final double[] REVERSE_PERCENT = {5, 12, 30, 40, 50, 60};
    private static final String POWER_PROFILE = "driving.power-profile-version";

    private int gear;
    private boolean holdEmergencyUntilNeutral;
    private Vector travelDirection;
    private MinecartMember<?> leadingEnd;

    static boolean updatePowerDefaults(FileConfiguration config) {
        int version = config.contains(POWER_PROFILE, true) ? config.getInt(POWER_PROFILE) : 0;
        if (version >= 3) {
            return false;
        }
        if (version < 2) {
            for (int index = 0; index < POWER.length; index++) {
                String key = "driving.power.P" + (index + 1);
                if (config.contains(key, true) && config.getDouble(key) == PREVIOUS_POWER[index]) {
                    config.set(key, POWER[index]);
                }
            }
        }
        double previousPeak = positive(config.getDouble("driving.reverse-acceleration", 0.012), 0.012);
        for (int index = 0; index < REVERSE_GEARS; index++) {
            int level = index + 1;
            String powerKey = "driving.power.B" + level;
            if (!config.contains(powerKey, true)) {
                config.set(powerKey, previousPeak * (REVERSE_POWER[index] / 0.012));
            }
            String percentKey = "driving.speed-percent.B" + level;
            if (level <= 2 && config.contains(percentKey, true) && config.getDouble(percentKey) == level * 10) {
                config.set(percentKey, REVERSE_PERCENT[index]);
            }
        }
        config.set(POWER_PROFILE, 3);
        return true;
    }

    String label() {
        if (gear == EMERGENCY) {
            return "EB";
        }
        return gear == 0 ? "N" : (gear > 0 ? "P" : "B") + Math.abs(gear);
    }

    String displayLabel() {
        return holdEmergencyUntilNeutral && gear != EMERGENCY ? label() + " (EB 유지)" : label();
    }

    void reset() {
        gear = 0;
        holdEmergencyUntilNeutral = false;
        travelDirection = null;
        leadingEnd = null;
    }

    boolean shift(int step, MinecartMember<?> cab, Vector look) {
        int next = Math.clamp(gear + step, EMERGENCY, HIGHEST_POWER_GEAR);
        if (next == gear) {
            return false;
        }
        if (next == 0) {
            reset();
            return true;
        }

        MinecartGroup group = cab.getGroup();
        if (next == EMERGENCY) {
            reset();
            gear = next;
            holdEmergencyUntilNeutral = true;
            emergencyStop(group);
            return true;
        }
        // Only leaving neutral selects a propulsion direction. B gears reached from EB still hold the brake.
        if (gear == 0) {
            Vector tangent = railDirection(cab);
            if (tangent == null) {
                return false;
            }
            Vector horizontal = tangent.clone().setY(0);
            double alignment = (horizontal.lengthSquared() > DIRECTION_EPSILON ? horizontal : tangent).dot(look);
            int direction = (alignment < -DIRECTION_EPSILON ? -1 : 1) * Integer.signum(next);
            travelDirection = tangent.multiply(direction);
            leadingEnd = direction > 0 ? group.head() : group.tail();
        }
        gear = next;
        return true;
    }

    void tick(MinecartMember<?> cab, FileConfiguration config) {
        if (gear == 0) {
            return;
        }

        MinecartGroup group = cab.getGroup();
        if (holdEmergencyUntilNeutral) {
            emergencyStop(group);
            return;
        }
        if (group.getActions().isMovementControlled()) {
            return;
        }

        Vector tangent = railDirection(cab);
        if (tangent == null || group.stream().anyMatch(MinecartMember::isDerailed)) {
            reset();
            return;
        }

        int railSign;
        if (group.size() == 1) {
            railSign = tangent.dot(travelDirection) < 0 ? -1 : 1;
            travelDirection = tangent.clone().multiply(railSign);
        } else {
            if (leadingEnd != group.head() && leadingEnd != group.tail()) {
                reset();
                return;
            }
            railSign = leadingEnd == group.head() ? 1 : -1;
        }
        double fastest = 0.0;
        double motionAlongRail = 0.0;
        for (MinecartMember<?> cart : group) {
            Vector velocity = cart.getEntity().getVelocity();
            fastest = Math.max(fastest, velocity.length());
            // TrainCarts tracks the tangent separately for each cart around curves.
            motionAlongRail += velocity.dot(cart.getRailTracker().getMotionVector());
        }
        double limit = group.getProperties().getSpeedLimit() * gearSpeedFraction(config);
        if (!Double.isFinite(limit) || !Double.isFinite(fastest) || limit <= 0.0) {
            return;
        }

        double defaultTraction = gear > 0 ? POWER[gear - 1] : REVERSE_POWER[-gear - 1];
        double traction = positive(config.getDouble("driving.power." + label(), defaultTraction), defaultTraction);
        if (fastest > STOPPED_SPEED && motionAlongRail * railSign < 0) {
            // Opposing thrust carries the train to a stop before it starts in the selected direction.
            double nextSpeed = fastest - traction;
            if (nextSpeed <= STOPPED_SPEED) {
                group.stop(false);
            } else {
                scaleVelocity(group, nextSpeed / fastest);
            }
            return;
        }
        if (limit <= fastest) {
            return;
        }
        double nextSpeed = Math.min(limit, fastest + traction);
        if (fastest <= STOPPED_SPEED) {
            for (MinecartMember<?> cart : group) {
                cart.setForwardForce(railSign * nextSpeed);
            }
        } else {
            scaleVelocity(group, nextSpeed / fastest);
        }
    }

    private double gearSpeedFraction(FileConfiguration config) {
        if (gear == HIGHEST_POWER_GEAR) {
            return 1.0;
        }
        double fallback = gear > 0 ? FORWARD_PERCENT[gear - 1] : REVERSE_PERCENT[-gear - 1];
        double percent = config.getDouble("driving.speed-percent." + label(), fallback);
        return (Double.isFinite(percent) ? Math.clamp(percent, 0.0, 100.0) : fallback) / 100.0;
    }

    private static void scaleVelocity(MinecartGroup group, double factor) {
        for (MinecartMember<?> cart : group) {
            cart.getEntity().vel.multiply(factor);
        }
    }

    private static void emergencyStop(MinecartGroup group) {
        if (group.getActions().isMovementControlled()) {
            group.getActions().clear();
        }
        group.stop(false);
    }

    private static Vector railDirection(MinecartMember<?> cab) {
        if (cab.isDerailed()) {
            return null;
        }
        Vector motion = cab.getRailTracker().getMotionVector();
        return motion.lengthSquared() > DIRECTION_EPSILON ? motion.normalize() : null;
    }

    private static double positive(double value, double fallback) {
        return Double.isFinite(value) && value > 0 ? value : fallback;
    }
}
