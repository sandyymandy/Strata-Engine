package probe;

/** A target the probe's config plugin refuses, though a mixin is declared against it. */
public class Vetoed {

    public String greet() {
        return "original";
    }
}
