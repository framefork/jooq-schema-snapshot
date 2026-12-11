package org.framefork.jooq.schema.snapshot;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * What {@link SnapshotReader#readPartially} read.
 *
 * @param result the model and the warnings; an untyped view is in the model without columns
 * @param untypedViews the views whose column types the reader could not tell, in the order of the files
 * @param foreign whether a file is in a format that the dialect's dumper does not write, see {@link SnapshotReader#foreignFormat}. The warnings then tell
 *     what the generated code lacks, so they go to the log as warnings.
 */
public record PartialSnapshotReadResult(SnapshotReadResult result, List<UntypedView> untypedViews, boolean foreign)
{

    /** The result of a read whose files are all in the format of the dialect's dumper. */
    public PartialSnapshotReadResult(SnapshotReadResult result, List<UntypedView> untypedViews)
    {
        this(result, untypedViews, false);
    }

    public PartialSnapshotReadResult
    {
        Objects.requireNonNull(result, "result");
        untypedViews = List.copyOf(untypedViews);
    }

    /** The message of a generation that would need the column types of these views, with the ways out. */
    static String message(List<UntypedView> views)
    {
        return views.stream()
            .map(view -> "  " + view.qualifiedName() + " (" + view.location() + "): " + view.reason() + "\n")
            .collect(Collectors.joining("", "jOOQ would generate classes of views whose column types the schema snapshot does not tell:\n", ""))
            + "Do one of these:\n"
            + "  - Leave the views out: name them in <excludes> of the jOOQ configuration.\n"
            + "  - Generate no views: set jooqSchemaSnapshot { generateViews = false }. With jOOQ's own plugins, set the database property "
            + SnapshotXMLDatabase.INCLUDE_VIEWS_PROPERTY + " to false.\n"
            + "  - Add the column types: one line \"" + ViewColumnHeader.MARKER + "<column definition>\" per column above each CREATE VIEW.\n"
            + "  - Run exportJooqSnapshot. It writes a snapshot with the column types from a database, unless its view header mode is never.";
    }

}
