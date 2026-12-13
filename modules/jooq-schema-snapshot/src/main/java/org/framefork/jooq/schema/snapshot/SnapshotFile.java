package org.framefork.jooq.schema.snapshot;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads a snapshot file. schema-dump's {@code SchemaRenderer} lays the file out, the same for every dialect: the objects ordered by kind (schemas,
 * types, domains, sequences, tables, functions, procedures, views, materialized views), then by schema, then by name, in Unicode code point order;
 * each object as its header lines, then its statement followed by {@code ;}; a blank line between objects, and a line break at the end of the file.
 */
public final class SnapshotFile
{

    private static final String BYTE_ORDER_MARK = "\uFEFF";

    private SnapshotFile()
    {
    }

    /**
     * The file's content, without a byte order mark.
     *
     * @throws SnapshotException when the file is not valid UTF-8
     */
    public static String read(Path file) throws IOException
    {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            throw new SnapshotException(file.getFileName() + " is not valid UTF-8. A file from mysqldump can hold binary values or another character set:"
                + " dump with --no-data (or with --hex-blob, if you need rows) and --default-character-set=utf8mb4.", e);
        }
        return content.startsWith(BYTE_ORDER_MARK) ? content.substring(BYTE_ORDER_MARK.length()) : content;
    }

}
