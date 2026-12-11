package org.framefork.jooq.schema.snapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The comment lines above a {@code CREATE VIEW} that declare the view's column types, which the database derives from the select and no DDL syntax
 * states:
 *
 * <p>For example, in the MySQL dialect's syntax:
 *
 * <pre>
 * -- @column `id` bigint unsigned NOT NULL
 * -- @column `total` decimal(12,2) DEFAULT NULL
 * CREATE … VIEW `app`.`order_totals` AS select …;
 * </pre>
 *
 * <p>One line per column, in the view's column order. The marker is the same for every dialect; the payload after it is the dialect's own column
 * definition syntax, which its dumper writes and its reader reads. A plain comment keeps the file valid SQL that any client loads unchanged.
 */
public final class ViewColumnHeader
{

    /** The line prefix that marks a view column declaration. */
    public static final String MARKER = "-- @column ";

    private ViewColumnHeader()
    {
    }

    /** Whether the line declares a view column. */
    public static boolean isHeaderLine(String line)
    {
        return line.startsWith(MARKER);
    }

    /** The header line of a payload in the dialect's syntax. */
    public static String line(String payload)
    {
        if (payload.indexOf('\n') >= 0 || payload.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("A view column header payload must fit on one line: " + payload);
        }
        return MARKER + payload;
    }

    /**
     * The payload of a header line, the part after {@link #MARKER}.
     *
     * @throws IllegalArgumentException when the line is no header line
     */
    public static String payload(String line)
    {
        if (!isHeaderLine(line)) {
            throw new IllegalArgumentException("Not a view column header line: " + line);
        }
        return line.substring(MARKER.length());
    }

    /**
     * Separates the header lines among the comment lines above a statement from the other comments.
     *
     * @param commentLines the comment lines above a statement, in file order
     */
    public static Split split(List<String> commentLines)
    {
        List<String> payloads = new ArrayList<>();
        List<Integer> indexes = new ArrayList<>();
        List<String> otherComments = new ArrayList<>();
        for (int i = 0; i < commentLines.size(); i++) {
            String line = commentLines.get(i);
            if (isHeaderLine(line)) {
                payloads.add(payload(line));
                indexes.add(i);
            } else {
                otherComments.add(line);
            }
        }
        return new Split(payloads, indexes, otherComments);
    }

    /**
     * The comment lines above a statement, separated.
     *
     * @param payloads the payloads of the header lines, in file order
     * @param indexes where each payload's line is among the comment lines, for an error that names the line
     * @param otherComments every other comment line, in file order
     */
    public record Split(List<String> payloads, List<Integer> indexes, List<String> otherComments)
    {

        public Split
        {
            payloads = List.copyOf(payloads);
            indexes = List.copyOf(indexes);
            otherComments = List.copyOf(otherComments);
        }

        public boolean hasHeader()
        {
            return !payloads.isEmpty();
        }

    }

    /** Which views a dumper writes a header above. With the view mode {@link DumpMode#SIGNATURES} it writes one above every view. */
    public enum Mode
    {
        /** Every view. The default: the file states every view's column types for review. */
        ALWAYS("always"),
        /** Only the views whose column types the dialect's reader cannot derive from the select alone, which keeps the file shorter. */
        WHEN_NEEDED("when-needed"),
        /** No view. The reader then fails on a view it cannot type, so this suits schemas without such views. Contradicts {@link DumpMode#SIGNATURES} for views. */
        NEVER("never"),
        ;

        private final String id;

        Mode(String id)
        {
            this.id = id;
        }

        /** The mode's name in build scripts: {@code always}, {@code when-needed} or {@code never}. */
        public String id()
        {
            return id;
        }

        /**
         * The mode of an {@link #id()}, ignoring case.
         *
         * @throws IllegalArgumentException for an unknown id
         */
        public static Mode fromId(String id)
        {
            for (Mode mode : values()) {
                if (mode.id.equals(id.toLowerCase(Locale.ROOT))) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("Unknown view column header mode '" + id + "'; use always, when-needed or never");
        }

    }

}
