package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotFileTest
{

    @Test
    void readsUtf8WithoutAByteOrderMarkAndFailsOnAnythingElse(@TempDir Path dir) throws IOException
    {
        Path file = dir.resolve("schema.sql");
        Files.writeString(file, "\uFEFFžluť\n");
        assertThat(SnapshotFile.read(file)).isEqualTo("žluť\n");

        Files.write(file, new byte[] {'a', (byte) 0xFF});
        assertThatThrownBy(() -> SnapshotFile.read(file)).isInstanceOf(SnapshotException.class).hasMessageStartingWith("schema.sql is not valid UTF-8. ");
    }

    @Test
    void ordersTablesBeforeViewsEachBySchemaThenName()
    {
        List<SnapshotObject> objects = List.of(
            SnapshotObject.view("app", "order_totals", List.of(), "CREATE VIEW `app`.`order_totals` AS select 1"),
            SnapshotObject.table("reporting", "daily", "CREATE TABLE `reporting`.`daily` (`id` int)"),
            SnapshotObject.table("app", "orders", "CREATE TABLE `app`.`orders` (`id` int)"),
            SnapshotObject.view("app", "active_orders", List.of(), "CREATE VIEW `app`.`active_orders` AS select 1"),
            SnapshotObject.table("app", "order_items", "CREATE TABLE `app`.`order_items` (`id` int)"),
            SnapshotObject.view("analytics", "z_last", List.of(), "CREATE VIEW `analytics`.`z_last` AS select 1"));

        List<String> expected = List.of("app.order_items", "app.orders", "reporting.daily", "analytics.z_last", "app.active_orders", "app.order_totals");
        Random random = new Random(42);
        for (int i = 0; i < 10; i++) {
            List<SnapshotObject> shuffled = new ArrayList<>(objects);
            Collections.shuffle(shuffled, random);
            assertThat(SnapshotFile.sorted(shuffled)).extracting(o -> o.schema() + "." + o.name()).containsExactlyElementsOf(expected);
            assertThat(SnapshotFile.join(shuffled)).isEqualTo(SnapshotFile.join(objects));
        }
    }

    @Test
    void ordersEveryKindInLoadOrder()
    {
        List<SnapshotObject> objects = new ArrayList<>();
        for (SnapshotObject.Kind kind : SnapshotObject.Kind.values()) {
            if (kind == SnapshotObject.Kind.SCHEMA) {
                objects.add(SnapshotObject.of(kind, "app", "app", "COMMENT ON SCHEMA app"));
                continue;
            }
            objects.add(SnapshotObject.of(kind, "app", "b_" + kind.name().toLowerCase(java.util.Locale.ROOT), "CREATE " + kind + " b"));
            objects.add(SnapshotObject.of(kind, "app", "a_" + kind.name().toLowerCase(java.util.Locale.ROOT), "CREATE " + kind + " a"));
        }
        Collections.shuffle(objects, new Random(7));

        assertThat(SnapshotObject.Kind.values()).containsExactly(SnapshotObject.Kind.SCHEMA, SnapshotObject.Kind.TYPE, SnapshotObject.Kind.DOMAIN, SnapshotObject.Kind.SEQUENCE,
            SnapshotObject.Kind.TABLE, SnapshotObject.Kind.FUNCTION, SnapshotObject.Kind.PROCEDURE, SnapshotObject.Kind.VIEW, SnapshotObject.Kind.MATERIALIZED_VIEW);
        assertThat(SnapshotFile.sorted(objects)).extracting(SnapshotObject::name).containsExactly(
            "app", "a_type", "b_type", "a_domain", "b_domain", "a_sequence", "b_sequence", "a_table", "b_table", "a_function", "b_function", "a_procedure", "b_procedure", "a_view", "b_view", "a_materialized_view", "b_materialized_view");
    }

    @Test
    void failsOnAnObjectOfAnyKindThatIsThereTwice()
    {
        assertThatThrownBy(() -> SnapshotFile.join(List.of(
            SnapshotObject.of(SnapshotObject.Kind.MATERIALIZED_VIEW, "app", "totals", "CREATE MATERIALIZED VIEW a"),
            SnapshotObject.of(SnapshotObject.Kind.MATERIALIZED_VIEW, "app", "totals", "CREATE MATERIALIZED VIEW b"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The materialized view app.totals is in the snapshot twice");
        assertThat(SnapshotFile.join(List.of(
            SnapshotObject.of(SnapshotObject.Kind.TYPE, "app", "status", "CREATE TYPE a"),
            SnapshotObject.of(SnapshotObject.Kind.DOMAIN, "app", "status", "CREATE DOMAIN b"))))
            .isEqualTo("CREATE TYPE a;\n\nCREATE DOMAIN b;\n");
    }

    @Test
    void joinsWithHeadersTerminatorsABlankLineBetweenObjectsAndALineBreakAtTheEnd()
    {
        String joined = SnapshotFile.join(List.of(
            SnapshotObject.view("app", "order_totals", List.of("-- @column `id` int NOT NULL", "-- @column `total` int DEFAULT NULL"),
                "CREATE VIEW `app`.`order_totals` AS select 1"),
            SnapshotObject.table("app", "orders", "CREATE TABLE `app`.`orders` (\n  `id` int NOT NULL\n)")));

        assertThat(joined).isEqualTo("""
            CREATE TABLE `app`.`orders` (
              `id` int NOT NULL
            );

            -- @column `id` int NOT NULL
            -- @column `total` int DEFAULT NULL
            CREATE VIEW `app`.`order_totals` AS select 1;
            """);
    }

    @Test
    void theArgumentTypesInTheNameTellOverloadsApart()
    {
        assertThat(SnapshotFile.join(List.of(
            SnapshotObject.of(SnapshotObject.Kind.FUNCTION, "app", "add(text)", "CREATE FUNCTION b"),
            SnapshotObject.of(SnapshotObject.Kind.FUNCTION, "app", "add(integer)", "CREATE FUNCTION a"))))
            .isEqualTo("CREATE FUNCTION a;\n\nCREATE FUNCTION b;\n");
    }

    @Test
    void aSchemaIsNamedByItself()
    {
        assertThatThrownBy(() -> SnapshotObject.of(SnapshotObject.Kind.SCHEMA, "app", "orders", "COMMENT ON SCHEMA app"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("orders");
    }

    @Test
    void joinsNothingIntoAnEmptyFile()
    {
        assertThat(SnapshotFile.join(List.of())).isEmpty();
    }

    @Test
    void ordersByCodePointNotByUtf16Unit()
    {
        // U+FFFD sorts before U+1F600 by code point, but after its first UTF-16 unit (0xD83D) by String.compareTo.
        String replacement = "�";
        String emoji = "😀";
        assertThat(replacement.compareTo(emoji)).isPositive();

        assertThat(SnapshotFile.sorted(List.of(SnapshotObject.table("app", emoji, "CREATE TABLE b"), SnapshotObject.table("app", replacement, "CREATE TABLE a"))))
            .extracting(SnapshotObject::name)
            .containsExactly(replacement, emoji);
        assertThat(SnapshotFile.compareCodePoints("ab", "abc")).isNegative();
        assertThat(SnapshotFile.compareCodePoints("abc", "abc")).isZero();
    }

    @Test
    void failsOnAnObjectThatIsThereTwice()
    {
        assertThatThrownBy(() -> SnapshotFile.join(List.of(SnapshotObject.table("app", "orders", "CREATE TABLE a"), SnapshotObject.table("app", "orders", "CREATE TABLE b"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The table app.orders is in the snapshot twice");
    }

    @Test
    void aTableAndAViewMayShareANameAcrossKinds()
    {
        assertThat(SnapshotFile.join(List.of(SnapshotObject.table("app", "orders", "CREATE TABLE a"), SnapshotObject.view("app", "orders", List.of(), "CREATE VIEW b"))))
            .isEqualTo("CREATE TABLE a;\n\nCREATE VIEW b;\n");
    }

    @Test
    void rejectsAStatementWithItsTerminatorAndAMultiLineHeader()
    {
        assertThatThrownBy(() -> SnapshotObject.table("app", "orders", "CREATE TABLE a;"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("must not end with ';'");
        assertThatThrownBy(() -> SnapshotObject.view("app", "v", List.of("-- @column `a` int\n-- @column `b` int"), "CREATE VIEW v"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("spans more than one line");
    }

}
