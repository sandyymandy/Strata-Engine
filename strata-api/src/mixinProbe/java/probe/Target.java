package probe;

/**
 * The class the probe mixin targets. Its only job is to return a value the test can
 * distinguish from the mixed one.
 */
public class Target {

    public String greet() {
        return "original";
    }
}
