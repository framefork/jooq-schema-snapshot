package org.framefork.jooq.schema.snapshot.gradle;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DialectDefaultsTest
{

    private static final PluginProperties VERSIONS = new PluginProperties("1", "2", "3", "4", "5", "6");

    @Test
    void anotherDialectBringsNothing()
    {
        assertThat(DialectDefaults.of("postgresql", VERSIONS)).isEmpty();
    }
}
