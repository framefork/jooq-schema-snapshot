package org.framefork.jooq.schema.snapshot;

import java.io.Serial;

/**
 * A snapshot file a {@link SnapshotReader} cannot read faithfully. The message names the file, and the line where there is one, as {@code file:line: …}.
 * Every dialect's reader error extends it, so a build tool catches one type for every dialect.
 */
public class SnapshotException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    public SnapshotException(String message)
    {
        super(message);
    }

    public SnapshotException(String message, Throwable cause)
    {
        super(message, cause);
    }

}
