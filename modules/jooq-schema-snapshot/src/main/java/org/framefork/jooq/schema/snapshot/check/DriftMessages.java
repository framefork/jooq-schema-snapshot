package org.framefork.jooq.schema.snapshot.check;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The failure messages of the drift check, kept in one place so every build tool reports the same text.
 *
 * <ul>
 *   <li>{@link #staleSnapshot}: the committed snapshot differs from a fresh dump. Exporting the snapshot again fixes it.</li>
 *   <li>{@link #readerDrift}: the dialect's reader reads the fresh dump differently from how jOOQ reads the live database, in the model, in the
 *       generated Java, or both. Exporting again does not fix it; the reader has to change.</li>
 * </ul>
 */
public final class DriftMessages
{

    /** The sides the reader drift check writes under its directory, in the order the message lists them. */
    public static final List<String> READER_CHECK_SIDES = List.of("model/" + ModelDiff.READER, "model/" + ModelDiff.LIVE, "java/reader", "java/live");

    /** The issue tracker a reader drift is reported to. */
    public static final String ISSUES_URL = "https://github.com/framefork/jooq-schema-snapshot/issues";

    private static final int LISTED_FILES = 20;

    private DriftMessages()
    {
    }

    /**
     * The committed snapshot does not match a fresh dump.
     *
     * @param diff what differs
     * @param migrationsConfigured whether the dump ran migrations first, which changes how the message names the schema
     * @param exportCommand the command that writes the snapshot again
     * @param committedFile the committed snapshot, as the user should see its path
     * @param expectedFile the fresh dump, as the user should see its path
     */
    public static String staleSnapshot(SnapshotDiff diff, boolean migrationsConfigured, String exportCommand, String committedFile, String expectedFile)
    {
        StringBuilder message = new StringBuilder("The committed jOOQ schema snapshot does not match ")
            .append(migrationsConfigured ? "the schema the migrations produce" : "the database schema")
            .append(".\n");
        if (!diff.changed().isEmpty()) {
            message.append("  changed: ").append(String.join(", ", diff.changed())).append('\n');
        }
        if (!diff.missing().isEmpty()) {
            message.append("  missing: ").append(String.join(", ", diff.missing())).append('\n');
        }
        if (!diff.removed().isEmpty()) {
            message.append("  not produced any more: ").append(String.join(", ", diff.removed())).append('\n');
        }
        if (diff.reorderedOnly()) {
            message.append("  the same objects, in another order or with other spacing\n");
        }
        return message.append("Run:  ").append(exportCommand).append('\n')
            .append("and commit ").append(committedFile).append(". The expected file is ").append(expectedFile).append('.')
            .toString();
    }

    /**
     * The committed file is in a format that the dumper does not write, so it can be read but not compared.
     *
     * @param format what the file is, see {@link org.framefork.jooq.schema.snapshot.SnapshotReader#foreignFormat}
     * @param exportCommand the command that writes the snapshot
     * @param committedFile the committed file, as the user should see its path
     */
    public static String foreignFormat(String format, String exportCommand, String committedFile)
    {
        return committedFile + " is " + format + ", which verifyJooqSnapshot cannot compare with the database.\n"
            + "Run " + exportCommand + " to replace it with a snapshot, or set jooqSchemaSnapshot { verify { addToCheck = false } }.";
    }

    /**
     * The reader reads the fresh dump differently from how jOOQ reads the live database.
     *
     * @param dialectId the dialect whose reader drifted
     * @param differentModelParts the {@link ModelDiff#differentParts()}, empty when the models match
     * @param differentJavaFiles the {@link SourceTreeDiff} result, empty when the generated Java matches
     * @param readerCheckDirectory the directory with both sides, as the user should see its path
     * @param writtenSides which of {@link #READER_CHECK_SIDES} the check wrote, see {@link #writtenSides}
     */
    public static String readerDrift(String dialectId, List<String> differentModelParts, List<String> differentJavaFiles, String readerCheckDirectory, List<String> writtenSides)
    {
        StringBuilder what = new StringBuilder("The ").append(dialectId).append(" snapshot reader reads the dumped schema differently from how jOOQ reads the live database.");
        if (!differentModelParts.isEmpty()) {
            what.append("\n  model: ").append(String.join(", ", differentModelParts));
        }
        if (!differentJavaFiles.isEmpty()) {
            what.append("\n  generated Java: ").append(String.join(", ", differentJavaFiles.subList(0, Math.min(LISTED_FILES, differentJavaFiles.size()))));
            if (differentJavaFiles.size() > LISTED_FILES) {
                what.append(", and ").append(differentJavaFiles.size() - LISTED_FILES).append(" more");
            }
        }
        return readerDriftError(what.toString(), readerCheckDirectory, writtenSides);
    }

    /**
     * The reader drift check could not compare the two sides, such as when the reader fails on the fresh dump.
     *
     * @param what what went wrong
     * @param readerCheckDirectory the directory with the sides written so far, as the user should see its path
     * @param writtenSides which of {@link #READER_CHECK_SIDES} the check wrote before it stopped
     */
    public static String readerDriftError(String what, String readerCheckDirectory, List<String> writtenSides)
    {
        StringBuilder message = new StringBuilder("The reader rules have drifted. ").append(what).append('\n')
            .append("This is not fixed by exporting the snapshot again. A jOOQ or database upgrade, or a schema construct the reader does not know yet,\n")
            .append("changed what jOOQ reads, and the reader has to follow. Please report it at ").append(ISSUES_URL).append(" with both sides attached.\n");
        if (writtenSides.isEmpty()) {
            message.append("The check stopped before it wrote either side.");
        } else {
            message.append("Written in ").append(readerCheckDirectory).append("/: ").append(String.join(", ", writtenSides));
        }
        return message.toString();
    }

    /** Which of {@link #READER_CHECK_SIDES} exist as directories under {@code readerCheckDirectory}. */
    public static List<String> writtenSides(Path readerCheckDirectory)
    {
        return READER_CHECK_SIDES.stream().filter(side -> Files.isDirectory(readerCheckDirectory.resolve(side))).toList();
    }

}
