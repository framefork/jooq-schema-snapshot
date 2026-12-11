package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.PatternSyntaxException;
import org.junit.jupiter.api.Test;

class DumpOptionsTest
{

    @Test
    void defaultsIncludeEveryObjectWithAHeaderAboveEveryView()
    {
        DumpOptions options = DumpOptions.defaults();

        assertThat(options.schemas()).isEmpty();
        assertThat(options.viewColumnHeader()).isEqualTo(ViewColumnHeader.Mode.ALWAYS);
        assertThat(options.routines()).isEqualTo(DumpMode.SIGNATURES);
        assertThat(options.views()).isEqualTo(DumpMode.SIGNATURES);
        assertThat(options.dialectOptions()).isEmpty();
        assertThat(options.selects("app", "orders")).isTrue();
    }

    @Test
    void appliesTheExcludesAfterTheIncludesToTheWholeQualifiedName()
    {
        DumpOptions options = DumpOptions.builder()
            .schemas("app", "reporting")
            .includes("app\\..*", "reporting\\.report_.*")
            .excludes("app\\.flyway_schema_history")
            .build();

        assertThat(options.selects("app", "orders")).isTrue();
        assertThat(options.selects("app", "flyway_schema_history")).isFalse();
        assertThat(options.selects("reporting", "report_daily")).isTrue();
        assertThat(options.selects("reporting", "daily")).isFalse();
        // matches(), not find(): a pattern must cover the whole name.
        assertThat(DumpOptions.builder().includes("orders").build().selects("app", "orders")).isFalse();
    }

    @Test
    void hasValueSemantics()
    {
        DumpOptions options = DumpOptions.builder().schemas("app").excludes("app\\.x").dialectOption("mysql.stripTableOptions", "true").build();

        assertThat(options).isEqualTo(DumpOptions.builder().schemas("app").excludes("app\\.x").dialectOption("mysql.stripTableOptions", "true").build());
        assertThat(options).hasSameHashCodeAs(DumpOptions.builder().schemas("app").excludes("app\\.x").dialectOption("mysql.stripTableOptions", "true").build());
        assertThat(options).isNotEqualTo(DumpOptions.builder().schemas("app").build());
        assertThat(options.toString()).contains("schemas=[app]", "excludes=[app\\.x]");
    }

    @Test
    void theModesOfRoutinesAndViewsArePartOfTheValue()
    {
        DumpOptions options = DumpOptions.builder().routines(DumpMode.NONE).views(DumpMode.FULL).build();

        assertThat(options.routines()).isEqualTo(DumpMode.NONE);
        assertThat(options.views()).isEqualTo(DumpMode.FULL);
        assertThat(options).isEqualTo(DumpOptions.builder().routines(DumpMode.NONE).views(DumpMode.FULL).build());
        assertThat(options).isNotEqualTo(DumpOptions.builder().routines(DumpMode.NONE).build());
        assertThat(options).isNotEqualTo(DumpOptions.builder().views(DumpMode.FULL).build());
        assertThat(options.toString()).contains("routines=NONE", "views=FULL");
        assertThat(new DumpOptions(List.of(), List.of(), List.of(), ViewColumnHeader.Mode.ALWAYS, Map.of())).as("the constructor has the defaults").isEqualTo(DumpOptions.defaults());
    }

    @Test
    void theHeaderModeNeverGivesFullViewsAndContradictsSignatures()
    {
        assertThat(DumpOptions.builder().viewColumnHeader(ViewColumnHeader.Mode.NEVER).build().views()).isEqualTo(DumpMode.FULL);
        assertThat(new DumpOptions(List.of(), List.of(), List.of(), ViewColumnHeader.Mode.NEVER, Map.of()).views()).isEqualTo(DumpMode.FULL);
        assertThat(DumpOptions.builder().viewColumnHeader(ViewColumnHeader.Mode.NEVER).views(DumpMode.NONE).build().views()).isEqualTo(DumpMode.NONE);
        assertThat(DumpOptions.builder().viewColumnHeader(ViewColumnHeader.Mode.WHEN_NEEDED).build().views()).isEqualTo(DumpMode.SIGNATURES);
        assertThatThrownBy(() -> DumpOptions.builder().views(DumpMode.SIGNATURES).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Use another header mode, or the view mode full or none");
    }

    @Test
    void readsTheModesFromTheirNamesInBuildScripts()
    {
        assertThat(DumpMode.values()).allSatisfy(mode -> assertThat(DumpMode.fromId(mode.id())).isEqualTo(mode));
        assertThat(DumpMode.fromId("Signatures")).isEqualTo(DumpMode.SIGNATURES);
        assertThatThrownBy(() -> DumpMode.fromId("false")).isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown dump mode 'false'; use none, signatures or full");
    }

    @Test
    void rejectsAnInvalidPatternWhenBuilt()
    {
        assertThatThrownBy(() -> DumpOptions.builder().excludes("app\\.(").build()).isInstanceOf(PatternSyntaxException.class);
    }

    @Test
    void failsOnADialectOptionTheDumperDoesNotKnow()
    {
        DumpOptions options = DumpOptions.builder().dialectOption("mysql.stripTableOptions", "true").dialectOption("mysql.typo", "x").build();

        assertThat(options.dialectOption("mysql.stripTableOptions")).isEqualTo("true");
        assertThat(options.dialectOption("mysql.other")).isNull();
        assertThatThrownBy(() -> options.requireKnownDialectOptions("mysql", Set.of("mysql.stripTableOptions")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Unknown dump options for the mysql dialect: mysql.typo; it knows mysql.stripTableOptions");
    }

}
