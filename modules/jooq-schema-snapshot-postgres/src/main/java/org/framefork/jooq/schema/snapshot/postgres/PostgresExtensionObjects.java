package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.jspecify.annotations.Nullable;

/**
 * The objects that extensions own, which a snapshot leaves out unless the option {@value #OPTION} is {@code true}. By their OIDs, since a user's routine
 * can have the name of an extension's.
 */
record PostgresExtensionObjects(Set<Long> relations, Set<Long> types, Set<Long> routines)
{

    /** The dump option, and the database property of jOOQ's live side, that says whether a snapshot holds what extensions own. */
    static final String OPTION = "postgres.extensionObjects";

    /** The classes of objects that jOOQ reads, with the kind of each object that an extension owns. */
    private static final String OWNED = """
        SELECT objid, CASE classid WHEN 'pg_class'::regclass THEN 'relation' WHEN 'pg_type'::regclass THEN 'type' ELSE 'routine' END AS kind
        FROM pg_depend
        WHERE deptype = 'e' AND classid IN ('pg_class'::regclass, 'pg_type'::regclass, 'pg_proc'::regclass)
        """;

    /** The ones that a dump with these options leaves out. */
    static PostgresExtensionObjects leftOut(PostgresCatalog catalog, DumpOptions options) throws SQLException
    {
        List<Owned> owned = areIncluded(options.dialectOption(OPTION)) ? List.of() : catalog.all(OWNED, row -> new Owned(row.getString("kind"), row.getLong("objid")));
        return new PostgresExtensionObjects(oids(owned, "relation"), oids(owned, "type"), oids(owned, "routine"));
    }

    private record Owned(String kind, long oid)
    {
    }

    private static Set<Long> oids(List<Owned> owned, String kind)
    {
        return owned.stream().filter(object -> object.kind().equals(kind)).map(Owned::oid).collect(Collectors.toSet());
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
