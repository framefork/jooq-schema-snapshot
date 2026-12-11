package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpringConfigFileTest
{

    @TempDir
    Path dir;

    private final List<String> warnings = new ArrayList<>();

    @Test
    void readsAListUnderNestedKeys() throws IOException
    {
        assertThat(yaml("""
            spring:
              application:
                name: app
              flyway:
                locations:
                  - classpath:db/migration
                  - filesystem:db/extra
            """)).containsExactly("classpath:db/migration", "filesystem:db/extra");
    }

    @Test
    void readsDottedKeysAndAFlowList() throws IOException
    {
        assertThat(yaml("spring.flyway.locations: [ 'classpath:a', \"classpath:b\" ]\n")).containsExactly("classpath:a", "classpath:b");
        assertThat(yaml("spring.flyway:\n  locations: classpath:a\n")).containsExactly("classpath:a");
    }

    @Test
    void readsTheLongExtensionOfYaml() throws IOException
    {
        assertThat(read("application.yaml", "spring.flyway.locations: classpath:a\n")).containsExactly("classpath:a");
    }

    @Test
    void readsACommaSeparatedString() throws IOException
    {
        assertThat(yaml("spring:\n  flyway:\n    locations: classpath:a, classpath:b\n")).containsExactly("classpath:a", "classpath:b");
        assertThat(properties("spring.flyway.locations=classpath:a, \\\n  classpath:b\n")).containsExactly("classpath:a", "classpath:b");
    }

    @Test
    void readsIndexedKeysInTheOrderOfTheirIndexes() throws IOException
    {
        StringBuilder content = new StringBuilder();
        List<String> expected = new ArrayList<>();
        for (int i = 10; i >= 0; i--) {
            content.append("spring.flyway.locations[").append(i).append("]=classpath:l").append(i).append('\n');
            expected.add(0, "classpath:l" + i);
        }

        assertThat(properties(content.toString())).isEqualTo(expected);
        assertThat(yaml("spring.flyway:\n  locations[0]: classpath:a\n  locations[1]: classpath:b\n")).containsExactly("classpath:a", "classpath:b");
    }

    @Test
    void readsKeysInAnyCaseAsSpringDoes() throws IOException
    {
        assertThat(properties("Spring.Flyway.Locations=classpath:a\n")).containsExactly("classpath:a");
    }

    @Test
    void followsYamlAnchorsAndMerges() throws IOException
    {
        assertThat(yaml("""
            common: &common
              locations: [classpath:a]
            spring:
              flyway:
                <<: *common
            """)).containsExactly("classpath:a");
    }

    @Test
    void withoutASettingThereAreNoLocations() throws IOException
    {
        assertThat(yaml("spring:\n  flyway:\n    table: history\n")).isEmpty();
        assertThat(yaml("")).isEmpty();
        assertThat(properties("# nothing\n")).isEmpty();
    }

    @Test
    void theLastDocumentThatSetsTheLocationsReplacesThem() throws IOException
    {
        assertThat(yaml("""
            spring.flyway.locations: [classpath:a, classpath:b]
            ---
            spring.flyway.locations: [classpath:c]
            ---
            server.port: 8080
            """)).containsExactly("classpath:c");
        assertThat(properties("spring.flyway.locations=classpath:a\n#---\nspring.flyway.locations=classpath:b\n!---\nserver.port=1\n")).containsExactly("classpath:b");
        assertThat(warnings).isEmpty();
    }

    @Test
    void aSeparatorBetweenCommentsIsAComment() throws IOException
    {
        // The last one wins within one document as well, but a condition after a comment does not start a document of its own.
        assertThat(properties("spring.flyway.locations=classpath:a\n# comment\n#---\n# comment\nserver.port=1\n")).containsExactly("classpath:a");
        assertThat(properties("spring.flyway.locations=classpath:a\n# comment\n#---\nspring.config.activate.on-profile=dev\n")).isEmpty();
    }

    @Test
    void aDocumentOfAProfileIsIgnoredWithAWarning() throws IOException
    {
        assertThat(yaml("""
            spring.flyway.locations: [classpath:a]
            ---
            spring:
              config:
                activate:
                  on-profile: dev
              flyway:
                locations: ['${unreadable}']
            """)).containsExactly("classpath:a");
        assertThat(properties("spring.flyway.locations=classpath:a\n#---\nspring.config.activate.on-cloud-platform=kubernetes\nspring.flyway.locations=classpath:b\n"))
            .containsExactly("classpath:a");
        assertThat(yaml("spring.flyway.locations: [classpath:a]\n---\nspring:\n  profiles: dev\n  flyway.locations: classpath:b\n")).containsExactly("classpath:a");

        assertThat(warnings).hasSize(3).allSatisfy(warning -> assertThat(warning).contains("spring.flyway.locations", dir.toString(), "only under a condition"));
    }

    @Test
    void aDocumentOfAProfileThatSetsNoLocationsNeedsNoWarning() throws IOException
    {
        assertThat(yaml("spring.flyway.locations: classpath:a\n---\nspring.config.activate.on-profile: dev\nserver.port: 1\n")).containsExactly("classpath:a");
        // Not a condition, only a choice of profiles.
        assertThat(yaml("spring.profiles.active: dev\nspring.flyway.locations: classpath:a\n")).containsExactly("classpath:a");

        assertThat(warnings).isEmpty();
    }

    @Test
    void failsOnAnythingThatIsNoListOfLocations()
    {
        for (String content : List.of(
            "spring.flyway.locations:\n",
            "spring.flyway.locations: []\n",
            "spring.flyway.locations: 'classpath:a,'\n",
            "spring.flyway.locations: {a: b}\n",
            "spring.flyway.locations: [{a: b}]\n",
            "spring.flyway.locations[1]: classpath:a\n",
            "spring.flyway.locations[0]: classpath:a\nspring.flyway.locations: classpath:b\n")) {
            assertThatThrownBy(() -> yaml(content)).as(content).isInstanceOf(GradleException.class).hasMessageContaining("spring.flyway.locations in " + dir);
        }
    }

    @Test
    void failsOnAFileItCannotRead()
    {
        assertThatThrownBy(() -> yaml("spring: [")).isInstanceOf(GradleException.class).hasMessageStartingWith("Could not read " + dir.resolve("application.yml") + " as YAML");
        assertThatThrownBy(() -> properties("a=\\uXYZ\n")).isInstanceOf(GradleException.class).hasMessageContaining(dir.resolve("application.properties").toString());
        assertThatThrownBy(() -> read("application.json", "{}")).isInstanceOf(GradleException.class)
            .hasMessage("locationsFromSpringConfig names " + dir.resolve("application.json") + ", which is not a .yml, .yaml or .properties file.");
    }

    @Test
    void anErrorSaysWhereItIsAndNothingOfTheContentBecauseThatCanBeASecret()
    {
        Path yml = dir.resolve("application.yml");
        assertNoSecret(() -> yaml("user: app\npassword: @SECRET\n"), "Could not read " + yml + " as YAML: line 2, column 11.");
        assertNoSecret(() -> yaml("password: \"SECRET\nuser: app\n"), "Could not read " + yml + " as YAML: line 3, column 1.");
        assertNoSecret(() -> yaml("password: SECRET: x\n"), "Could not read " + yml + " as YAML: line 1, column 17.");
        assertNoSecret(() -> yaml("SECRET: 1\nSECRET: 2\n"), "Could not read " + yml + " as YAML: line 2, column 1.");
        assertNoSecret(() -> yaml("password: !SECRET x\n"), "Could not read " + yml + " as YAML: line 1, column 11.");
        assertNoSecret(() -> yaml("password: *SECRET\n"), "Could not read " + yml + " as YAML");
        assertNoSecret(() -> yaml("password: !!int SECRET\n"), "Could not read " + yml + " as YAML");
        assertNoSecret(() -> yaml("password: !!timestamp SECRET\n"), "Could not read " + yml + " as YAML");
        assertNoSecret(() -> yaml("password: SECRET\u0001\n"), "Could not read " + yml + " as YAML");
        assertNoSecret(() -> yaml("spring.flyway.locations[0]: a\nspring.flyway.locations.password: SECRET\n"), "spring.flyway.locations in " + yml + " is neither");
        assertNoSecret(() -> yaml("a: &a [*a, SECRET]\n"), "Could not read " + yml + " as YAML");
        assertNoSecret(() -> properties("password=SECRET\\uXYZ\n"), "Could not read " + dir.resolve("application.properties") + " as a properties file.");
    }

    private static void assertNoSecret(ThrowingCallable read, String message)
    {
        assertThatThrownBy(read).isInstanceOf(GradleException.class).hasMessageStartingWith(message).hasNoCause()
            .satisfies(failure -> assertThat(failure.getSuppressed()).isEmpty())
            .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("SECRET"));
    }

    @Test
    void ignoresAByteOrderMark() throws IOException
    {
        assertThat(yaml("\uFEFFspring.flyway.locations: classpath:a\n")).containsExactly("classpath:a");
        assertThat(properties("\uFEFFspring.flyway.locations=classpath:a\n")).containsExactly("classpath:a");
    }

    private List<String> yaml(String content) throws IOException
    {
        return read("application.yml", content);
    }

    private List<String> properties(String content) throws IOException
    {
        return read("application.properties", content);
    }

    private List<String> read(String name, String content) throws IOException
    {
        Path file = Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
        return SpringConfigFile.flywayLocations(file, warnings::add);
    }

}
