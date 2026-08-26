package engine.strata.common.util.math;

import java.util.UUID;

/**
 * Game maths: interpolation, coordinate conversion, clamping, easing and the wrapping
 * variants that behave correctly either side of zero.
 *
 * <p>It deliberately shares its simple name with {@link java.lang.Math} and shadows it in
 * any file that imports this one, so the platform calls inside are written out in full.
 */
public class Math {

    // ==================== Constants ====================

    public static final double PI = java.lang.Math.PI;
    public static final double TAU = PI * 2.0;
    public static final float PI_F = (float) PI;
    public static final float TAU_F = (float) TAU;
    public static final double EPSILON = 1e-6;
    public static final float EPSILON_F = 1e-5f;

    // ==================== Interpolation ====================

    public static double lerp(double start, double end, double alpha) {
        return start + (end - start) * alpha;
    }

    public static float lerp(float start, float end, float alpha) {
        return start + (end - start) * alpha;
    }

    public static float fLerp(double start, double end, float alpha) {
        return (float) (start + (end - start) * alpha);
    }

    /** Interpolates degrees the short way round the circle, across the 360 wrap. */
    public static float lerpAngle(float start, float end, float alpha) {
        float delta = ((end - start) % 360 + 540) % 360 - 180;
        return start + delta * alpha;
    }

    /** Eases in and out; alpha is clamped, so values outside [0, 1] do not overshoot. */
    public static double smoothstep(double start, double end, double alpha) {
        alpha = clamp(alpha, 0.0, 1.0);
        double t = alpha * alpha * (3.0 - 2.0 * alpha);
        return lerp(start, end, t);
    }

    /** As {@link #smoothstep}, with a continuous second derivative at both ends. */
    public static double smootherstep(double start, double end, double alpha) {
        alpha = clamp(alpha, 0.0, 1.0);
        double t = alpha * alpha * alpha * (alpha * (alpha * 6.0 - 15.0) + 10.0);
        return lerp(start, end, t);
    }

    /** The alpha that would lerp start to end at {@code value}; zero for an empty range. */
    public static double inverseLerp(double start, double end, double value) {
        if (java.lang.Math.abs(end - start) < EPSILON) return 0.0;
        return (value - start) / (end - start);
    }

    // ==================== Clamping ====================

    public static double clamp(double value, double min, double max) {
        return java.lang.Math.max(min, java.lang.Math.min(max, value));
    }

    public static float clamp(float value, float min, float max) {
        return java.lang.Math.max(min, java.lang.Math.min(max, value));
    }

    public static int clamp(int value, int min, int max) {
        return java.lang.Math.max(min, java.lang.Math.min(max, value));
    }

    public static double clamp01(double value) {
        return clamp(value, 0.0, 1.0);
    }

    public static float clamp01(float value) {
        return clamp(value, 0.0f, 1.0f);
    }

    // ==================== Coordinate Conversion ====================

    /*
     * All four use floor semantics rather than truncation. Truncating divides the world at
     * zero instead of at every block boundary, which puts two blocks in one cell there and
     * is the classic source of an off-by-one seam in negative coordinates.
     */

    public static int worldToBlock(double worldCoord) {
        return (int) java.lang.Math.floor(worldCoord);
    }

    public static int blockToChunk(int blockCoord, int chunkSize) {
        return java.lang.Math.floorDiv(blockCoord, chunkSize);
    }

    /** The coordinate within its chunk, in {@code [0, chunkSize)}. */
    public static int blockToLocal(int blockCoord, int chunkSize) {
        return java.lang.Math.floorMod(blockCoord, chunkSize);
    }

    /** The block coordinate a chunk starts at. */
    public static int chunkToBlock(int chunkCoord, int chunkSize) {
        return chunkCoord * chunkSize;
    }

    // ==================== Angle Utilities ====================

    public static double toRadians(double degrees) {
        return degrees * PI / 180.0;
    }

    public static float toRadians(float degrees) {
        return degrees * PI_F / 180.0f;
    }

    public static double toDegrees(double radians) {
        return radians * 180.0 / PI;
    }

    public static float toDegrees(float radians) {
        return radians * 180.0f / PI_F;
    }

    /** Normalises degrees to {@code [0, 360)}. */
    public static float normalizeAngle(float angle) {
        angle = angle % 360.0f;
        if (angle < 0) angle += 360.0f;
        return angle;
    }

    /** Normalises degrees to {@code [-180, 180)}. */
    public static float normalizeAngleSigned(float angle) {
        angle = normalizeAngle(angle);
        if (angle >= 180.0f) angle -= 360.0f;
        return angle;
    }

    /** The shortest signed turn from one angle to another, in {@code [-180, 180)}. */
    public static float angleDifference(float angle1, float angle2) {
        float diff = normalizeAngleSigned(angle2 - angle1);
        return diff;
    }

    // ==================== Distance & Geometry ====================

    public static double distanceSquared(double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        return dx * dx + dy * dy;
    }

    public static double distance(double x1, double y1, double x2, double y2) {
        return java.lang.Math.sqrt(distanceSquared(x1, y1, x2, y2));
    }

    public static double distanceSquared(double x1, double y1, double z1,
                                         double x2, double y2, double z2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        return dx * dx + dy * dy + dz * dz;
    }

    public static double distance(double x1, double y1, double z1,
                                  double x2, double y2, double z2) {
        return java.lang.Math.sqrt(distanceSquared(x1, y1, z1, x2, y2, z2));
    }

    public static int manhattanDistance(int x1, int y1, int x2, int y2) {
        return java.lang.Math.abs(x2 - x1) + java.lang.Math.abs(y2 - y1);
    }

    public static int manhattanDistance(int x1, int y1, int z1, int x2, int y2, int z2) {
        return java.lang.Math.abs(x2 - x1) +
                java.lang.Math.abs(y2 - y1) +
                java.lang.Math.abs(z2 - z1);
    }

    // ==================== Comparison Utilities ====================

    /** Equal to within {@link #EPSILON}. */
    public static boolean approximately(double a, double b) {
        return java.lang.Math.abs(a - b) < EPSILON;
    }

    /** Equal to within {@link #EPSILON_F}. */
    public static boolean approximately(float a, float b) {
        return java.lang.Math.abs(a - b) < EPSILON_F;
    }

    public static boolean isZero(double value) {
        return java.lang.Math.abs(value) < EPSILON;
    }

    public static boolean isZero(float value) {
        return java.lang.Math.abs(value) < EPSILON_F;
    }

    // ==================== Rounding & Snapping ====================

    public static int round(double value) {
        return (int) java.lang.Math.round(value);
    }

    public static int round(float value) {
        return java.lang.Math.round(value);
    }

    public static int floor(double value) {
        return (int) java.lang.Math.floor(value);
    }

    public static int floor(float value) {
        return (int) java.lang.Math.floor(value);
    }

    public static int ceil(double value) {
        return (int) java.lang.Math.ceil(value);
    }

    public static int ceil(float value) {
        return (int) java.lang.Math.ceil(value);
    }

    /** Rounds to the nearest multiple of {@code step}. */
    public static double snap(double value, double step) {
        return java.lang.Math.round(value / step) * step;
    }

    /** Rounds to the nearest multiple of {@code step}. */
    public static float snap(float value, float step) {
        return java.lang.Math.round(value / step) * step;
    }

    // ==================== Sign & Absolute Value ====================

    /** {@code -1}, {@code 0} or {@code 1}. */
    public static int sign(double value) {
        if (value > 0) return 1;
        if (value < 0) return -1;
        return 0;
    }

    /** {@code -1}, {@code 0} or {@code 1}. */
    public static int sign(float value) {
        if (value > 0) return 1;
        if (value < 0) return -1;
        return 0;
    }

    /** {@code -1}, {@code 0} or {@code 1}. */
    public static int sign(int value) {
        if (value > 0) return 1;
        if (value < 0) return -1;
        return 0;
    }

    public static double abs(double value) {
        return java.lang.Math.abs(value);
    }

    public static float abs(float value) {
        return java.lang.Math.abs(value);
    }

    public static int abs(int value) {
        return java.lang.Math.abs(value);
    }

    // ==================== Min/Max ====================

    public static double min(double a, double b) {
        return java.lang.Math.min(a, b);
    }

    public static double min(double a, double b, double c) {
        return java.lang.Math.min(a, java.lang.Math.min(b, c));
    }

    public static double max(double a, double b) {
        return java.lang.Math.max(a, b);
    }

    public static double max(double a, double b, double c) {
        return java.lang.Math.max(a, java.lang.Math.max(b, c));
    }

    // ==================== Power & Roots ====================

    public static double pow(double value, double power) {
        return java.lang.Math.pow(value, power);
    }

    public static double sqrt(double value) {
        return java.lang.Math.sqrt(value);
    }

    public static float sqrt(float value) {
        return (float) java.lang.Math.sqrt(value);
    }

    /**
     * One Newton step off the classic bit-hack seed: roughly 0.2% error, which is fine for
     * normalising a direction and not for anything measured.
     */
    public static float fastInvSqrt(float value) {
        float half = 0.5f * value;
        int i = Float.floatToIntBits(value);
        i = 0x5f3759df - (i >> 1);
        value = Float.intBitsToFloat(i);
        value = value * (1.5f - half * value * value);
        return value;
    }

    public static double square(double value) {
        return value * value;
    }

    public static float square(float value) {
        return value * value;
    }

    // ==================== Trigonometry ====================

    public static double sin(double radians) {
        return java.lang.Math.sin(radians);
    }

    public static float sin(float radians) {
        return (float) java.lang.Math.sin(radians);
    }

    public static double cos(double radians) {
        return java.lang.Math.cos(radians);
    }

    public static float cos(float radians) {
        return (float) java.lang.Math.cos(radians);
    }

    public static double tan(double radians) {
        return java.lang.Math.tan(radians);
    }

    public static double asin(double value) {
        return java.lang.Math.asin(value);
    }

    public static double acos(double value) {
        return java.lang.Math.acos(value);
    }

    public static double atan(double value) {
        return java.lang.Math.atan(value);
    }

    public static double atan2(double y, double x) {
        return java.lang.Math.atan2(y, x);
    }

    // ==================== Wrapping & Modulo ====================

    public static int floorDiv(int x, int y) {
        return java.lang.Math.floorDiv(x, y);
    }

    public static long floorDiv(long x, long y) {
        return java.lang.Math.floorDiv(x, y);
    }

    /** Takes the divisor's sign, so the result is in {@code [0, |y|)}. */
    public static int floorMod(int x, int y) {
        return java.lang.Math.floorMod(x, y);
    }

    /** Takes the divisor's sign, so the result is in {@code [0, |y|)}. */
    public static long floorMod(long x, long y) {
        return java.lang.Math.floorMod(x, y);
    }

    /** Wraps into {@code [min, max)}, for any number of ranges out. */
    public static double wrap(double value, double min, double max) {
        double range = max - min;
        return value - range * java.lang.Math.floor((value - min) / range);
    }

    /** Wraps into {@code [min, max)}, for any number of ranges out. */
    public static float wrap(float value, float min, float max) {
        float range = max - min;
        return value - range * (float) java.lang.Math.floor((value - min) / range);
    }

    /** Wraps into {@code [min, max)}, for any number of ranges out. */
    public static int wrap(int value, int min, int max) {
        int range = max - min;
        return value - range * java.lang.Math.floorDiv(value - min, range);
    }

    /** Always non-negative, unlike {@code %}. */
    public static int mod(int value, int modulus) {
        return java.lang.Math.floorMod(value, modulus);
    }

    /** Always non-negative, unlike {@code %}. */
    public static long mod(long value, long modulus) {
        return java.lang.Math.floorMod(value, modulus);
    }

    // ==================== Easing Functions ====================

    public static double easeInQuad(double t) {
        return t * t;
    }

    public static double easeOutQuad(double t) {
        return t * (2.0 - t);
    }

    public static double easeInOutQuad(double t) {
        return t < 0.5 ? 2.0 * t * t : -1.0 + (4.0 - 2.0 * t) * t;
    }

    public static double easeInCubic(double t) {
        return t * t * t;
    }

    public static double easeOutCubic(double t) {
        double f = t - 1.0;
        return f * f * f + 1.0;
    }

    public static double easeInOutCubic(double t) {
        return t < 0.5 ? 4.0 * t * t * t : (t - 1.0) * (2.0 * t - 2.0) * (2.0 * t - 2.0) + 1.0;
    }

    // ==================== Random Utilities ====================

    /** A random UUID carrying the version-4 and variant bits, from the world's own source. */
    public static UUID randomUuid(Random random) {
        long l = random.nextLong() & -61441L | 16384L;
        long m = random.nextLong() & 4611686018427387903L | Long.MIN_VALUE;
        return new UUID(l, m);
    }

    /** As above, from a platform generator. */
    public static UUID randomUuid(java.util.Random random) {
        long l = random.nextLong() & -61441L | 16384L;
        long m = random.nextLong() & 4611686018427387903L | Long.MIN_VALUE;
        return new UUID(l, m);
    }

    // ==================== Miscellaneous ====================

    public static boolean isPowerOfTwo(int value) {
        return value > 0 && (value & (value - 1)) == 0;
    }

    /** The next power of two at or above {@code value}; one for anything non-positive. */
    public static int nextPowerOfTwo(int value) {
        if (value <= 0) return 1;
        value--;
        value |= value >> 1;
        value |= value >> 2;
        value |= value >> 4;
        value |= value >> 8;
        value |= value >> 16;
        return value + 1;
    }

    /** The fractional part, taken by floor, so it is non-negative below zero too. */
    public static double fract(double value) {
        return value - java.lang.Math.floor(value);
    }

    /** The fractional part, taken by floor, so it is non-negative below zero too. */
    public static float fract(float value) {
        return value - (float) java.lang.Math.floor(value);
    }

    /** Rescales from one range to another, unclamped. */
    public static double map(double value, double fromMin, double fromMax,
                             double toMin, double toMax) {
        return toMin + (value - fromMin) * (toMax - toMin) / (fromMax - fromMin);
    }

    /** Rescales from one range to another, unclamped. */
    public static float map(float value, float fromMin, float fromMax,
                            float toMin, float toMax) {
        return toMin + (value - fromMin) * (toMax - toMin) / (fromMax - fromMin);
    }

    public static float signum(float angleDiff) {
        return java.lang.Math.signum(angleDiff);
    }
}
