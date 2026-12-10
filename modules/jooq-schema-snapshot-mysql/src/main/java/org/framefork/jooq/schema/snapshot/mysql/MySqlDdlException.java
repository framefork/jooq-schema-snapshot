package org.framefork.jooq.schema.snapshot.mysql;

import java.io.Serial;
import org.framefork.jooq.schema.snapshot.SnapshotException;

/** A schema file {@link MySqlDdlReader} cannot read faithfully; the message names the file, and the line where there is one. */
public class MySqlDdlException extends SnapshotException
{

    @Serial
    private static final long serialVersionUID = 1L;

    public MySqlDdlException(String message)
    {
        super(message);
    }

    public MySqlDdlException(String message, Throwable cause)
    {
        super(message, cause);
    }
}
