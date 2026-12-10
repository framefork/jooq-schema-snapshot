package org.framefork.jooq.schema.snapshot.check;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.junit.jupiter.api.Test;

class SnapshotDiffTest
{

    private static final SnapshotReader READER = new BlankLineReader();

    @Test
    void identicalFilesDoNotDiffer()
    {
        String file = "app orders (id)\n\napp order_items (id)\n";

        assertThat(SnapshotDiff.compare(READER, "schema.sql", file, file)).isEmpty();
    }

    @Test
    void namesTheChangedMissingAndRemovedObjects()
    {
        String committed = "app orders (id)\n\napp order_items (id)\n\napp legacy (id)\n";
        String expected = "app orders (id, status)\n\napp order_items (id)\n\napp customers (id)\n\napp addresses (id)\n";

        SnapshotDiff diff = SnapshotDiff.compare(READER, "schema.sql", committed, expected).orElseThrow();

        assertThat(diff.changed()).containsExactly("app.orders");
        assertThat(diff.missing()).containsExactly("app.addresses", "app.customers");
        assertThat(diff.removed()).containsExactly("app.legacy");
        assertThat(diff.reorderedOnly()).isFalse();
    }

    @Test
    void theSameObjectsInAnotherOrderDifferOnlyInOrder()
    {
        SnapshotDiff diff = SnapshotDiff.compare(READER, "schema.sql", "app a (id)\n\napp b (id)\n", "app b (id)\n\napp a (id)\n").orElseThrow();

        assertThat(diff.reorderedOnly()).isTrue();
    }

    @Test
    void comparesAllStatementsOfAnObjectNotOnlyItsLast()
    {
        // An object with several statements, such as a table followed by its index: a change in the first one is a change of the object.
        String committed = "app orders (id)\n\napp orders index (status)\n";
        String expected = "app orders (id, status)\n\napp orders index (status)\n";

        SnapshotDiff diff = SnapshotDiff.compare(READER, "schema.sql", committed, expected).orElseThrow();

        assertThat(diff.changed()).containsExactly("app.orders");
        assertThat(diff.reorderedOnly()).isFalse();
    }

    @Test
    void namesAStatementWithoutSchemaByItsBareName()
    {
        assertThat(new SnapshotStatement(null, "app", "USE app", 1).qualifiedName()).isEqualTo("app");
        assertThat(new SnapshotStatement("app", "orders", "CREATE TABLE orders", 1).qualifiedName()).isEqualTo("app.orders");
    }

    @Test
    void aFileTheReaderCannotSplitIsOneChangedObject()
    {
        SnapshotDiff diff = SnapshotDiff.compare(READER, "schema.sql", "<<<<<<< HEAD\n", "app orders (id)\n").orElseThrow();

        assertThat(diff.changed()).isEmpty();
        assertThat(diff.missing()).containsExactly("app.orders");
        assertThat(diff.removed()).containsExactly("(the whole file: schema.sql:1: cannot split <<<<<<< HEAD)");
    }

    /** Splits at blank lines; each statement is {@code <schema> <name> …}. */
    private static final class BlankLineReader implements SnapshotReader
    {

        @Override
        public SnapshotReadResult read(Collection<Path> filesOrDirectories)
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SnapshotStatement> statements(String fileName, String content)
        {
            List<SnapshotStatement> result = new ArrayList<>();
            int line = 1;
            for (String text : content.strip().split("\n\n")) {
                String[] words = text.split(" ", 3);
                if (words.length < 3) {
                    throw new SnapshotException(fileName + ":" + line + ": cannot split " + text);
                }
                result.add(new SnapshotStatement(words[0], words[1], text, line));
                line += text.split("\n").length + 1;
            }
            return result;
        }

    }

}
