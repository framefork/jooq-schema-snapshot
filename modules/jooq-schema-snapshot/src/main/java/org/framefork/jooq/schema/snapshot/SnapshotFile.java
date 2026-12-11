package org.framefork.jooq.schema.snapshot;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The layout every dialect's snapshot file shares, so every snapshot has the same shape whichever dialect dumped it.
 *
 * <ul>
 *   <li>the objects ordered by {@link SnapshotObject.Kind}, in its declaration order (schemas, types, domains, sequences, tables, functions,
 *       procedures, views, materialized views),
 *       then by schema, then by name, in Unicode code point order, so the order depends on no database collation;</li>
 *   <li>each object as its header lines, then its statement followed by {@code ;};</li>
 *   <li>a blank line between objects, and a line break at the end of the file.</li>
 * </ul>
 *
 * <p>For example, as the MySQL dialect writes a table and a view:
 *
 * <pre>
 * CREATE TABLE `app`.`orders` (…) ENGINE=InnoDB;
 *
 * -- @column `id` bigint unsigned NOT NULL
 * CREATE … VIEW `app`.`order_totals` AS select …;
 * </pre>
 */
public final class SnapshotFile
{

    /** What ends every statement. */
    public static final String TERMINATOR = ";";

    /** What separates two objects: a blank line. */
    public static final String SEPARATOR = "\n\n";

    private static final String BYTE_ORDER_MARK = "\uFEFF";

    /** By {@link SnapshotObject.Kind} in declaration order, then by schema and then name, in Unicode code point order. */
    public static final Comparator<SnapshotObject> ORDER = Comparator.comparing(SnapshotObject::kind)
        .thenComparing(SnapshotObject::schema, SnapshotFile::compareCodePoints)
        .thenComparing(SnapshotObject::name, SnapshotFile::compareCodePoints);

    private SnapshotFile()
    {
    }

    /**
     * The snapshot file's content, the objects in {@link #ORDER} whatever order they come in.
     *
     * @return the content, or the empty string when there are no objects
     * @throws IllegalArgumentException when two objects of the same kind have the same schema and name; objects of different kinds may share a name
     */
    public static String join(Collection<SnapshotObject> objects)
    {
        List<SnapshotObject> sorted = sorted(objects);
        Set<String> seen = new HashSet<>();
        List<String> parts = new ArrayList<>(sorted.size());
        for (SnapshotObject object : sorted) {
            if (!seen.add(object.kind() + " " + object.schema() + "." + object.name())) {
                throw new IllegalArgumentException("The " + object.kind().name().toLowerCase(Locale.ROOT).replace('_', ' ') + " " + object.schema() + "." + object.name() + " is in the snapshot twice");
            }
            StringBuilder part = new StringBuilder();
            for (String line : object.headerLines()) {
                part.append(line).append('\n');
            }
            part.append(object.statement()).append(TERMINATOR);
            parts.add(part.toString());
        }
        return parts.isEmpty() ? "" : String.join(SEPARATOR, parts) + "\n";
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

    /** The objects in {@link #ORDER}. */
    public static List<SnapshotObject> sorted(Collection<SnapshotObject> objects)
    {
        return objects.stream().sorted(ORDER).toList();
    }

    /** Compares by Unicode code point, where {@link String#compareTo} compares UTF-16 units, which orders some characters differently. */
    static int compareCodePoints(String left, String right)
    {
        int i = 0;
        int j = 0;
        while (i < left.length() && j < right.length()) {
            int a = left.codePointAt(i);
            int b = right.codePointAt(j);
            if (a != b) {
                return Integer.compare(a, b);
            }
            i += Character.charCount(a);
            j += Character.charCount(b);
        }
        return Integer.compare(left.length() - i, right.length() - j);
    }

}
