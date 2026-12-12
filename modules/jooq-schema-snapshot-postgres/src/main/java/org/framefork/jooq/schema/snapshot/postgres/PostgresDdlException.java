package org.framefork.jooq.schema.snapshot.postgres;

import java.io.Serial;
import org.framefork.jooq.schema.snapshot.SnapshotException;

/** A schema file {@link PostgresDdlReader} cannot read faithfully; the message names the file, and the line where there is one. */
public class PostgresDdlException extends SnapshotException
{

    @Serial
    private static final long serialVersionUID = 1L;

    public PostgresDdlException(String message)
    {
        super(message);
    }

    public PostgresDdlException(String message, Throwable cause)
    {
        super(message, cause);
    }
}
