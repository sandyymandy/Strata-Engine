package probe;

/**
 * A class that keeps everything to itself: package-private, final, with a private final
 * field and a private method. What an access widener has to open, in one place.
 */
final class Restricted {

    private final int limit = 3;

    private int limit() {
        return limit;
    }
}
