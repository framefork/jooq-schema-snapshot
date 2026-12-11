package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.jspecify.annotations.Nullable;

/** Which objects a dump holds, and which ones it leaves out. */
final class DumpedObjects
{

    private DumpedObjects()
    {
    }

    /** The qualified names of the objects in the dump, without the statements that belong to no object of a schema. */
    static SortedSet<String> names(List<SnapshotStatement> statements)
    {
        return statements.stream()
            .filter(statement -> statement.schema() != null)
            .map(SnapshotStatement::qualifiedName)
            .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * A regular expression of the objects of the dumped schemas that the options leave out, which jOOQ's live side of the drift check leaves out as
     * well, or {@code null} when there are none. It does not look into the dump, whose names may hold a routine's argument types. Nor does it cover
     * routines left out by their mode: jOOQ has a switch of its own for them, where a pattern would also hit a table of the same name.
     * Names match with their case, which jOOQ's patterns ignore by default and the dump's do not.
     */
    static @Nullable String leftOut(SnapshotDialect dialect, Connection connection, DumpOptions options) throws SQLException
    {
        TreeSet<String> names = new TreeSet<>();
        if (!options.includes().isEmpty() || !options.excludes().isEmpty()) {
            dialect.objectNames(connection, options.schemas()).stream().filter(name -> !selects(options, name)).forEach(names::add);
        }
        if (options.views() == DumpMode.NONE) {
            names.addAll(dialect.viewNames(connection, options.schemas()));
        }
        return pattern(names);
    }

    /** A regular expression of the views of the dumped schemas, or {@code null} when there are none. */
    static @Nullable String views(SnapshotDialect dialect, Connection connection, DumpOptions options) throws SQLException
    {
        return pattern(dialect.viewNames(connection, options.schemas()));
    }

    /** A regular expression of the objects with these qualified names, or {@code null} when there are none. */
    static @Nullable String pattern(SortedSet<String> names)
    {
        return names.isEmpty() ? null : names.stream().map(name -> "(?-i:" + Pattern.quote(name) + ")").collect(Collectors.joining("|"));
    }

    private static boolean selects(DumpOptions options, String qualifiedName)
    {
        // The patterns match the whole qualified name, so it does not matter which dot of a quoted name separates the schema.
        int dot = qualifiedName.indexOf('.');
        return options.selects(qualifiedName.substring(0, dot), qualifiedName.substring(dot + 1));
    }

}
