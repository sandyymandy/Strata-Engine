package engine.strata.common.network;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ChatTest
// ===============================================================

/**
 * What a line of text is allowed to be.
 *
 * <p>Length is the easy half. The half that matters is that a client cannot put a line in
 * everyone else's chat attributed to somebody who never typed it.
 */
final class ChatTest {

    /**
     * The attack this exists for. A renderer draws what it is given and a newline is a
     * line break, so an unstripped line would appear as two &mdash; the second of them
     * wearing another player's name.
     */
    @Test
    void aNewlineCannotBeUsedToForgeALine() {
        String forged = Chat.sanitise("hello\n<Somebody> I never said this");

        assertFalse(forged.contains("\n"), "a line break survived: " + forged);
        assertEquals("hello<Somebody> I never said this", forged);
    }

    @Test
    void carriageReturnsAndTabsGoToo() {
        assertEquals("ab", Chat.sanitise("a\r\tb"));
    }

    /**
     * Reserved now because taking it back later would be a protocol change. Only the
     * escape goes; nothing parses what follows it yet, so the {@code c} stays.
     */
    @Test
    void theFormattingEscapeIsReserved() {
        assertEquals("cred", Chat.sanitise("§cred"));
    }

    @Test
    void aLineIsCutToLength() {
        String overlong = "x".repeat(Chat.MAX_LENGTH * 2);

        assertEquals(Chat.MAX_LENGTH, Chat.sanitise(overlong).length());
    }

    @Test
    void surroundingSpaceIsNotAMessage() {
        assertEquals("hi", Chat.sanitise("   hi   "));
        assertTrue(Chat.sanitise("    ").isEmpty());
    }

    @Test
    void nothingIsNotAnError() {
        assertEquals("", Chat.sanitise(null));
    }

    @Test
    void ordinaryTextIsLeftAlone() {
        assertEquals("hello there, world! 123", Chat.sanitise("hello there, world! 123"));
    }
}
