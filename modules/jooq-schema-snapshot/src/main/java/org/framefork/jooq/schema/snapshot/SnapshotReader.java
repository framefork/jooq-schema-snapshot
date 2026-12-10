package org.framefork.jooq.schema.snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;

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
     * Splits one file into its statements without parsing them beyond the object name. The stale-snapshot check names changed objects with it.
     *
     * @param fileName names the file in errors
     * @throws SnapshotException when the file cannot be split
     */
    List<SnapshotStatement> statements(String fileName, String content);

}
