package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class ViewColumnHeaderTest
{

    @Test
    void theMarkerIsTheSameForEveryDialect()
    {
        assertThat(ViewColumnHeader.MARKER).isEqualTo("-- @column ");
    }

    @Test
    void writesAndParsesALine()
    {
        String line = ViewColumnHeader.line("`id` bigint unsigned NOT NULL");

        assertThat(line).isEqualTo("-- @column `id` bigint unsigned NOT NULL");
        assertThat(ViewColumnHeader.isHeaderLine(line)).isTrue();
        assertThat(ViewColumnHeader.payload(line)).isEqualTo("`id` bigint unsigned NOT NULL");
    }

    @Test
    void otherCommentsAreNoHeaderLines()
    {
        assertThat(ViewColumnHeader.isHeaderLine("-- a comment")).isFalse();
        assertThat(ViewColumnHeader.isHeaderLine("-- @columns `id` int")).isFalse();
        assertThat(ViewColumnHeader.isHeaderLine("--@column `id` int")).isFalse();
        assertThat(ViewColumnHeader.isHeaderLine("-- @column")).isFalse();
        assertThatThrownBy(() -> ViewColumnHeader.payload("-- a comment")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAPayloadOnMoreThanOneLine()
    {
        assertThatThrownBy(() -> ViewColumnHeader.line("`a` int\n`b` int")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void splitsHeaderLinesFromOtherComments()
    {
        ViewColumnHeader.Split split = ViewColumnHeader.split(List.of(
            "-- the totals per order",
            "-- @column `id` bigint NOT NULL",
            "-- @column `total` decimal(12,2) DEFAULT NULL",
            "-- maintained by hand"));

        assertThat(split.hasHeader()).isTrue();
        assertThat(split.payloads()).containsExactly("`id` bigint NOT NULL", "`total` decimal(12,2) DEFAULT NULL");
        assertThat(split.indexes()).containsExactly(1, 2);
        assertThat(split.otherComments()).containsExactly("-- the totals per order", "-- maintained by hand");
    }

    @Test
    void splitsCommentsWithoutHeader()
    {
        ViewColumnHeader.Split split = ViewColumnHeader.split(List.of("-- just a comment"));

        assertThat(split.hasHeader()).isFalse();
        assertThat(split.otherComments()).containsExactly("-- just a comment");
    }

    @Test
    void parsesModesByTheirBuildScriptId()
    {
        assertThat(ViewColumnHeader.Mode.fromId("always")).isEqualTo(ViewColumnHeader.Mode.ALWAYS);
        assertThat(ViewColumnHeader.Mode.fromId("when-needed")).isEqualTo(ViewColumnHeader.Mode.WHEN_NEEDED);
        assertThat(ViewColumnHeader.Mode.fromId("NEVER")).isEqualTo(ViewColumnHeader.Mode.NEVER);
        assertThat(ViewColumnHeader.Mode.WHEN_NEEDED.id()).isEqualTo("when-needed");
        assertThatThrownBy(() -> ViewColumnHeader.Mode.fromId("sometimes"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Unknown view column header mode 'sometimes'; use always, when-needed or never");
    }

}
