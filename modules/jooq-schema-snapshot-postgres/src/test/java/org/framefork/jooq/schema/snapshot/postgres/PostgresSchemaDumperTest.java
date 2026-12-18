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
