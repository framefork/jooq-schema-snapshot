package org.framefork.jooq.schema.snapshot.check;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DriftMessagesTest
{

    @Test
    void staleSnapshotNamesTheObjectsAndTheExportCommand()
    {
        SnapshotDiff diff = new SnapshotDiff(List.of("app.orders"), List.of("app.customers"), List.of("app.legacy"));

        assertThat(DriftMessages.staleSnapshot(diff, true, "./gradlew :db:exportJooqSnapshot", "db/src/main/jooq/schema.sql", "db/build/jooq-schema-snapshot/schema.sql"))
            .isEqualTo("""
                The committed jOOQ schema snapshot does not match the schema the migrations produce.
                  changed: app.orders
                  missing: app.customers
                  not produced any more: app.legacy
                Run:  ./gradlew :db:exportJooqSnapshot
                and commit db/src/main/jooq/schema.sql. The expected file is db/build/jooq-schema-snapshot/schema.sql.""");
    }

    @Test
    void staleSnapshotWithoutMigrationsSaysTheDatabaseSchemaAndNamesAReorder()
    {
        SnapshotDiff diff = new SnapshotDiff(List.of(), List.of(), List.of());

        assertThat(DriftMessages.staleSnapshot(diff, false, "export", "schema.sql", "expected.sql"))
            .startsWith("The committed jOOQ schema snapshot does not match the database schema.\n")
            .contains("  the same objects, in another order or with other spacing\n");
    }

    @Test
    void readerDriftListsTheModelPartsAndTheFirstJavaFilesAndSaysExportingDoesNotHelp()
    {
        List<String> javaFiles = IntStream.rangeClosed(1, 22).mapToObj(i -> "F" + i + ".java").toList();

        String message = DriftMessages.readerDrift("mysql", List.of("app.orders"), javaFiles, "build/jooq-schema-snapshot/reader-check", List.of("model/reader", "model/live", "java/reader", "java/live"));

        assertThat(message)
            .startsWith("The reader rules have drifted. The mysql snapshot reader reads the dumped schema differently from how jOOQ reads the live database.\n")
            .contains("\n  model: app.orders\n")
            .contains("  generated Java: F1.java, F2.java")
            .contains("F20.java, and 2 more\n")
            .doesNotContain("F21.java")
            .contains("This is not fixed by exporting the snapshot again.")
            .contains(DriftMessages.ISSUES_URL)
            .endsWith("Written in build/jooq-schema-snapshot/reader-check/: model/reader, model/live, java/reader, java/live");
    }

    @Test
    void readerDriftErrorSaysWhenNoSideWasWritten()
    {
        assertThat(DriftMessages.readerDriftError("The reader cannot read the dumped schema: schema.sql:3: boom", "reader-check", List.of()))
            .startsWith("The reader rules have drifted. The reader cannot read the dumped schema: schema.sql:3: boom\n")
            .endsWith("The check stopped before it wrote either side.");
    }

}
