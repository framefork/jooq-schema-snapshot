package org.framefork.jooq.schema.snapshot.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.junit.jupiter.api.Test;

class PostgresSchemaDumperTest
{

    @Test
    void aBuiltInTypeIsTheOnePostgresPrintsWithTheDimensionsOfAnArray()
    {
        assertThat(PostgresSchemaDumper.type("numeric(5,2)", null, 0)).isEqualTo("numeric(5,2)");
        assertThat(PostgresSchemaDumper.type("character varying(5)[]", null, 1)).isEqualTo("character varying(5)[]");
        assertThat(PostgresSchemaDumper.type("timestamp(2) without time zone[]", null, 3)).isEqualTo("timestamp(2) without time zone[][][]");
    }

    @Test
    void anyOtherTypeGetsItsSchema()
    {
        assertThat(PostgresSchemaDumper.type("state", "app.state", 0)).isEqualTo("app.state");
        assertThat(PostgresSchemaDumper.type("app.state[]", "app.state", 2)).isEqualTo("app.state[][]");
        assertThat(PostgresSchemaDumper.type("geometry(Point,4326)", "extensions.geometry", 0)).isEqualTo("extensions.geometry(Point,4326)");
        assertThat(PostgresSchemaDumper.type("geometry(Point,4326)[]", "extensions.geometry", 1)).isEqualTo("extensions.geometry(Point,4326)[]");
        assertThat(PostgresSchemaDumper.type("\"My (Type)\"", "app.\"My (Type)\"", 0)).isEqualTo("app.\"My (Type)\"");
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
