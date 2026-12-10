package org.framefork.jooq.schema.snapshot.gradle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.framefork.jooq.schema.snapshot.gradle.JooqDetection.Module;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;

class JooqDetectionTest
{

    private static final String WHERE = "the compileClasspath of project ':app'";

    @Test
    void findsTheOpenSourceRuntime()
    {
        JooqDetection detection = JooqDetection.detect(List.of(
            new Module("org.jooq", "jooq-meta", "3.21.10"),
            new Module("org.jooq", "jooq", "3.21.9"),
            new Module("com.example", "jooq", "1.0"),
            new Module("io.r2dbc", "r2dbc-spi", "1.0.0.RELEASE")), WHERE);

        assertThat(detection.group()).isEqualTo("org.jooq");
        assertThat(detection.requireVersion()).isEqualTo("3.21.9");
    }

    @Test
    void findsACommercialEdition()
    {
        JooqDetection detection = JooqDetection.detect(List.of(new Module("org.jooq.pro-java-21", "jooq", "3.21.10")), WHERE);

        assertThat(detection.group()).isEqualTo("org.jooq.pro-java-21");
        assertThat(detection.requireVersion()).isEqualTo("3.21.10");
    }

    @Test
    void withoutARuntimeTheGroupDefaultsAndTheVersionFailsWithAHint()
    {
        JooqDetection detection = JooqDetection.detect(List.of(new Module("org.jooq", "jooq-meta", "3.21.10")), WHERE);

        assertThat(detection.group()).isEqualTo("org.jooq");
        assertThatThrownBy(detection::requireVersion)
            .isInstanceOf(GradleException.class)
            .hasMessage("jooqSchemaSnapshot found no org.jooq:jooq on " + WHERE + ". Add the jOOQ the generated code compiles against,"
                + " such as api(\"org.jooq:jooq\"), or set jooqSchemaSnapshot { jooqVersion }.");
    }

    @Test
    void twoRuntimesFail()
    {
        assertThatThrownBy(() -> JooqDetection.detect(List.of(new Module("org.jooq", "jooq", "3.21.10"), new Module("org.jooq.pro", "jooq", "3.21.10")), WHERE))
            .isInstanceOf(GradleException.class)
            .hasMessage("jooqSchemaSnapshot found several jOOQ runtimes on " + WHERE + ": org.jooq.pro:jooq:3.21.10, org.jooq:jooq:3.21.10."
                + " Set jooqSchemaSnapshot { jooqGroup } and { jooqVersion }.");
    }

}
