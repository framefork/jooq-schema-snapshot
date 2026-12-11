package org.framefork.jooq.schema.snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Reads a dialect's snapshot SQL into jOOQ's information_schema model, without a database. */
public interface SnapshotReader
{

    /**
     * Reads the given files, and every {@code .sql} file directly in the given directories, as one schema.
     *
     * @throws SnapshotException when the files hold something the reader cannot read faithfully; the message names the file and line
     */
    SnapshotReadResult read(Collection<Path> filesOrDirectories) throws IOException;

    /**
     * Reads the files as {@link #read} does, but reports a view whose column types it cannot tell in place of failing on it. Everything else that
     * {@link #read} fails on fails here too. The default calls {@link #read}, so it reports no such view.
     *
     * @param defaultSchema the schema of an object for which the files give none, or {@code null} to fail on such an object. The default method
     *     ignores it.
     */
    default PartialSnapshotReadResult readPartially(Collection<Path> filesOrDirectories, @Nullable String defaultSchema) throws IOException
    {
        return new PartialSnapshotReadResult(read(filesOrDirectories), List.of());
    }

    /**
     * Splits one file into its statements without parsing them beyond the object name. The stale-snapshot check names changed objects with it.
     *
     * @param fileName names the file in errors
     * @throws SnapshotException when the file cannot be split
     */
    List<SnapshotStatement> statements(String fileName, String content);

    /**
     * What the content is when the reader reads it and the dialect's dumper does not write it, as words for a message, such as
     * {@code mysqldump output}, or {@code null}. The stale-snapshot check cannot compare such a file, and says so in place of calling every object
     * changed. The default is {@code null}.
     *
     * @param fileName names the file in errors
     */
    default @Nullable String foreignFormat(String fileName, String content)
    {
        return null;
    }

}
