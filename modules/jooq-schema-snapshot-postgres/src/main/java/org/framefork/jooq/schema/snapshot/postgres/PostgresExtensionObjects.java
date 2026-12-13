package org.framefork.jooq.schema.snapshot.postgres;

import org.jspecify.annotations.Nullable;

/** The objects that extensions own, which a snapshot leaves out unless the option {@value #OPTION} is {@code true}. */
final class PostgresExtensionObjects
{

    /** The dump option, and the database property of jOOQ's live side, that says whether a snapshot holds what extensions own. */
    static final String OPTION = "postgres.extensionObjects";

    private PostgresExtensionObjects()
    {
    }

    /**
     * Whether a snapshot holds them.
     *
     * @param value the value of {@link #OPTION}, or null when it is not set
     */
    static boolean areIncluded(@Nullable String value)
    {
        return switch (value) {
            case null -> false;
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("The option " + OPTION + " is either true or false, not '" + value + "'");
        };
    }
}
