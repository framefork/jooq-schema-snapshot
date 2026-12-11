package org.framefork.jooq.schema.snapshot.mysql;

import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The lengths of the {@code text} types. Their storage has a fixed number of bytes, and MySQL reports a length in characters, as many as fit when each
 * takes the fewest bytes the character set allows.
 */
final class MySqlTextTypes
{

    /** The fewest bytes of a character, in the character sets where it is more than one. */
    private static final Map<String, Integer> BYTES_PER_CHARACTER = Map.of("ucs2", 2, "utf16", 2, "utf16le", 2, "utf32", 4);

    private MySqlTextTypes()
    {
    }

    /** Whether the lengths of the {@code text} types differ in this character set from what they are in most others. */
    static boolean affectsLength(@Nullable String characterSet)
    {
        return characterSet != null && BYTES_PER_CHARACTER.containsKey(characterSet.toLowerCase(Locale.ROOT));
    }

    /**
     * The length of a {@code tinytext}, {@code text}, {@code mediumtext} or {@code longtext} as jOOQ reads it, -1 when it does not fit into an int.
     *
     * @param characterSet null for one with characters of one byte
     */
    static int length(String type, @Nullable String characterSet)
    {
        long bytes = switch (type) {
            case "tinytext" -> 0xFFL;
            case "text" -> 0xFFFFL;
            case "mediumtext" -> 0xFFFFFFL;
            case "longtext" -> 0xFFFFFFFFL;
            default -> throw new IllegalArgumentException("not a text type: " + type);
        };
        return (int) (characterSet == null ? bytes : bytes / BYTES_PER_CHARACTER.getOrDefault(characterSet.toLowerCase(Locale.ROOT), 1));
    }
}
