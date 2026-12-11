package org.framefork.jooq.schema.snapshot.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.junit.jupiter.api.Test;

class PostgresSchemaDumperTest
{

    @Test
    void aBuiltInTypeIsTheOnePostgresPrintsWithTheDimensionsOfAnArray()
    {
        assertThat(PostgresTypeDumper.type("numeric(5,2)", null, 0)).isEqualTo("numeric(5,2)");
        assertThat(PostgresTypeDumper.type("character varying(5)[]", null, 1)).isEqualTo("character varying(5)[]");
        assertThat(PostgresTypeDumper.type("timestamp(2) without time zone[]", null, 3)).isEqualTo("timestamp(2) without time zone[][][]");
    }

    @Test
    void anyOtherTypeGetsItsSchema()
    {
        assertThat(PostgresTypeDumper.type("state", "app.state", 0)).isEqualTo("app.state");
        assertThat(PostgresTypeDumper.type("app.state[]", "app.state", 2)).isEqualTo("app.state[][]");
        assertThat(PostgresTypeDumper.type("geometry(Point,4326)", "extensions.geometry", 0)).isEqualTo("extensions.geometry(Point,4326)");
        assertThat(PostgresTypeDumper.type("geometry(Point,4326)[]", "extensions.geometry", 1)).isEqualTo("extensions.geometry(Point,4326)[]");
        assertThat(PostgresTypeDumper.type("\"My (Type)\"", "app.\"My (Type)\"", 0)).isEqualTo("app.\"My (Type)\"");
    }

    @Test
    void aForeignKeyNamesTheSchemaOfTheTableItReferences()
    {
        assertThat(PostgresSchemaDumper.qualifyReferencedTable("FOREIGN KEY (a) REFERENCES t(id) ON DELETE CASCADE", "t", "public.t"))
            .isEqualTo("FOREIGN KEY (a) REFERENCES public.t(id) ON DELETE CASCADE");
        assertThat(PostgresSchemaDumper.qualifyReferencedTable("FOREIGN KEY (a) REFERENCES app.\"T (x\"(id)", "app.\"T (x\"", "app.\"T (x\""))
            .isEqualTo("FOREIGN KEY (a) REFERENCES app.\"T (x\"(id)");
        assertThatThrownBy(() -> PostgresSchemaDumper.qualifyReferencedTable("FOREIGN KEY (a) REFERENCES u(id)", "t", "public.t")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aViewColumnWithALineBreakInItsNameIsNoHeaderLine() throws SQLException
    {
        assertThat(PostgresSchemaDumper.viewColumnHeader("app.v", "\"a b\"", "integer")).isEqualTo("-- @column \"a b\" integer");
        assertThatThrownBy(() -> PostgresSchemaDumper.viewColumnHeader("app.v", "\"a\nb\"", "integer")).isInstanceOf(SQLException.class)
            .hasMessageStartingWith("The view app.v has a column").hasMessageEndingWith("Exclude the view from the dump, or set the view mode none");
    }

    @Test
    void theCodeOfARoutineIsWhatFollowsItsSignature()
    {
        assertThat(PostgresRoutineDumper.code("CREATE OR REPLACE FUNCTION f(a text DEFAULT 'x)\n RETURNS int\n LANGUAGE y')\n RETURNS text\n LANGUAGE sql\nAS $function$x$function$\n",
            "a text DEFAULT 'x)\n RETURNS int\n LANGUAGE y'", "text", null)).isEqualTo(" LANGUAGE sql\nAS $function$x$function$");
        assertThat(PostgresRoutineDumper.code("CREATE OR REPLACE PROCEDURE f()\n LANGUAGE sql\nBEGIN ATOMIC\n SELECT '/*$body$*/';\nEND\n", "", null, "BEGIN ATOMIC\n SELECT '/*$body$*/';\nEND"))
            .isEqualTo(" LANGUAGE sql\n/*$body1$*/\nBEGIN ATOMIC\n SELECT '/*$body$*/';\nEND\n/*$body1$*/");
        assertThatThrownBy(() -> PostgresRoutineDumper.code("CREATE OR REPLACE PROCEDURE f()\n LANGUAGE sql\n", "a int", null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLiteralReadsBackAsItsValue()
    {
        for (String value : new String[] {"", "it's", "C:\\path", "two\nlines", "two\r\nlines, C:\\r and it's"}) {
            String literal = PostgresSchemaDumper.literal(value);

            assertThat(new PostgresTokens(literal).string()).isEqualTo(value);
            assertThat(literal).doesNotContain("\r");
        }
        assertThat(PostgresSchemaDumper.literal("it's C:\\path")).isEqualTo("'it''s C:\\path'");
    }

    @Test
    void theOptionForExtensionsIsTrueOrFalse()
    {
        assertThat(PostgresExtensionObjects.areIncluded(null)).isFalse();
        assertThat(PostgresExtensionObjects.areIncluded("false")).isFalse();
        assertThat(PostgresExtensionObjects.areIncluded("true")).isTrue();
        for (String value : new String[] {"", "TRUE", "yes", " true"}) {
            assertThatThrownBy(() -> PostgresExtensionObjects.areIncluded(value)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The option postgres.extensionObjects is either true or false, not '" + value + "'");
        }
    }

    @Test
    void aFieldThatJooqNoLongerHasFailsWithAWayOut()
    {
        assertThatThrownBy(() -> PostgresLiveDatabase.oid(new WithSpecificName("f_12"), WithSpecificName.class, "renamed")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("no OID in the field renamed of " + WithSpecificName.class.getName()).hasMessageContaining("postgres.extensionObjects to true");
        assertThatThrownBy(() -> PostgresLiveDatabase.oid(new WithSpecificName("f_x"), WithSpecificName.class, "specificName")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("postgres.extensionObjects");
        assertThat(PostgresLiveDatabase.oid(new WithSpecificName("a_b_12"), WithSpecificName.class, "specificName")).isEqualTo(12);
    }

    private record WithSpecificName(String specificName)
    {
    }

    @Test
    void anUnknownDialectOptionFails()
    {
        Connection unused = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
            throw new AssertionError("The dumper used the connection");
        });

        assertThatThrownBy(() -> new PostgresSchemaDumper().dump(unused, DumpOptions.builder().dialectOption("postgres.nonsense", "true").build()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("postgres.nonsense");
    }
}
