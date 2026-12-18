package org.framefork.jooq.schema.snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * Dumps a live database schema into the dialect's canonical snapshot SQL. A public API: it works without any build tool, with any JDBC connection;
 * the caller brings the connection and the JDBC driver.
 */
public interface SchemaDumper
{

    /**
     * The snapshot content: deterministic (the same schema gives the same bytes), normalized, schema-qualified, laid out as {@link SnapshotFile} describes.
     *
     * <p>The dump holds the objects {@link DumpOptions#selects} takes, the routines as {@link DumpOptions#routines()} says and the views as
     * {@link DumpOptions#views()} says.
     *
     * @throws IllegalArgumentException when {@link DumpOptions#dialectOptions()} holds a key this dialect does not know
     */
    String dump(Connection connection, DumpOptions options) throws SQLException;

    /**
     * Writes {@link #dump(Connection, DumpOptions)} into {@code file}, through a sibling {@code .<name>.partial} file moved over it once complete,
     * so a failed dump never leaves half a file and never touches the existing one. Missing parent directories are created.
     */
    default void dump(Connection connection, DumpOptions options, Path file) throws SQLException, IOException
    {
        String content = dump(connection, options);
        Path target = file.toAbsolutePath();
        Path partial = target.resolveSibling("." + target.getFileName() + ".partial");
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try {
            Files.writeString(partial, content, StandardCharsets.UTF_8);
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    /** The schemas to dump when {@link DumpOptions#schemas()} names none, such as the connection's current catalog or schema. */
    List<String> defaultSchemas(Connection connection) throws SQLException;

}
