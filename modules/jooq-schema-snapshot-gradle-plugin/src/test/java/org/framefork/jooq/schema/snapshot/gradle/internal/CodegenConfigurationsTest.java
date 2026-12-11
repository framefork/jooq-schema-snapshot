package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.gradle.api.GradleException;
import org.jooq.meta.Patterns;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.OnError;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.SchemaMappingType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CodegenConfigurationsTest
{

    private static final String SNAPSHOT_DATABASE = "com.example.SnapshotDatabase";
    private static final String LIVE_DATABASE = "com.example.LiveDatabase";

    @TempDir
    Path dir;

    @Test
    void withoutAConsumerFileTheSnapshotSideIsThePluginsSettingsOnly() throws Exception
    {
        Path snapshot = dir.resolve("schema.sql");
        Configuration configuration = configurations(null).snapshotJava(snapshot, List.of("app", "reporting"), null, "com.example.jooq", dir.resolve("out"));

        assertThat(configuration.getJdbc()).isNull();
        assertThat(configuration.getLogging()).isEqualTo(Logging.WARN);
        assertThat(configuration.getOnError()).isEqualTo(OnError.FAIL);
        assertThat(configuration.getBasedir()).isEqualTo(dir.toString());
        // jOOQ's own default, a JavaGenerator subclass, which the plugin keeps.
        assertThat(configuration.getGenerator().getName()).isEqualTo("org.jooq.codegen.DefaultGenerator");
        Database database = configuration.getGenerator().getDatabase();
        assertThat(database.getName()).isEqualTo(SNAPSHOT_DATABASE);
        assertThat(database.getProperties()).extracting(Property::getKey, Property::getValue).containsExactly(tuple("scripts", snapshot.toAbsolutePath().toString()));
        assertThat(database.getSchemata()).extracting(SchemaMappingType::getInputSchema).containsExactly("app", "reporting");
        assertThat(configuration.getGenerator().getTarget().getPackageName()).isEqualTo("com.example.jooq");
        assertThat(configuration.getGenerator().getTarget().getDirectory()).isEqualTo(dir.resolve("out").toAbsolutePath().toString());
        assertThat(configuration.getGenerator().getTarget().isClean()).isTrue();
    }

    @Test
    void theConsumersSettingsStayAndThePluginOwnsTheDatabaseTheTargetAndTheConnection() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <logging>INFO</logging>
              <jdbc><url>jdbc:mysql://localhost/app</url></jdbc>
              <generator>
                <database>
                  <name>org.jooq.meta.xml.XMLDatabase</name>
                  <inputSchema>app</inputSchema>
                  <excludes>flyway_schema_history</excludes>
                  <properties><property><key>scripts</key><value>old.sql</value></property><property><key>other</key><value>kept</value></property></properties>
                  <forcedTypes><forcedType><name>BOOLEAN</name><includeTypes>(?i:tinyint\\(1\\))</includeTypes></forcedType></forcedTypes>
                </database>
                <target><packageName>ignored</packageName><directory>ignored</directory><clean>false</clean></target>
              </generator>
            </configuration>
            """);
        CodegenConfigurations configurations = configurations(file);

        Configuration snapshot = configurations.snapshotJava(dir.resolve("schema.sql"), List.of("other"), null, "com.example.jooq", dir.resolve("out"));
        assertThat(snapshot.getJdbc()).isNull();
        assertThat(snapshot.getLogging()).isEqualTo(Logging.INFO);
        Database database = snapshot.getGenerator().getDatabase();
        assertThat(database.getName()).isEqualTo(SNAPSHOT_DATABASE);
        assertThat(database.getInputSchema()).isEqualTo("app");
        assertThat(database.getSchemata()).as("the file names its schema, so the plugin's schemas do not apply").isEmpty();
        assertThat(database.getForcedTypes()).hasSize(1);
        assertThat(database.getProperties()).extracting(Property::getKey).containsExactly("other", "scripts", "defaultSchema");
        assertThat(snapshot.getGenerator().getTarget().getPackageName()).isEqualTo("com.example.jooq");
        assertThat(snapshot.getGenerator().getTarget().isClean()).isTrue();

        Configuration liveJava = configurations.liveJava(List.of("other"), "\\Qapp.left_out\\E", "com.example.jooq", dir.resolve("live"));
        assertThat(liveJava.getGenerator().getDatabase().getName()).isEqualTo(LIVE_DATABASE);
        assertThat(liveJava.getGenerator().getDatabase().getProperties()).extracting(Property::getKey).containsExactly("other");
        assertThat(liveJava.getGenerator().getDatabase().getExcludes()).isEqualTo("(?:\\Qapp.left_out\\E)|flyway_schema_history");
        assertThat(liveJava.getGenerator().getDatabase().getForcedTypes()).hasSize(1);
        assertThat(liveJava.getJdbc()).as("the caller hands over the connection").isNull();
    }

    @Test
    void excludesMayEndInACommentAsJooqReadsThem() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator>
                <database>
                  <excludes>
                    flyway_.*  # Flyway's own
                    | tmp_.*   # leftovers</excludes>
                </database>
              </generator>
            </configuration>
            """);

        String excludes = configurations(file).liveJava(List.of("app"), "(?-i:\\Qapp.left_out\\E)", "com.example.jooq", dir.resolve("live")).getGenerator().getDatabase().getExcludes();

        Pattern pattern = new Patterns().pattern(excludes);
        assertThat(List.of("flyway_schema_history", "TMP_orders", "app.left_out")).allMatch(name -> pattern.matcher(name).matches());
        assertThat(List.of("orders", "app.Left_Out", "app.left_outer")).noneMatch(name -> pattern.matcher(name).matches());
    }

    @Test
    void theLiveModelUsesNeutralSettingsAndOnlyTheDumpedObjects() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator>
                <database>
                  <excludes>orders</excludes>
                  <unsignedTypes>false</unsignedTypes>
                  <forcedTypes><forcedType><name>BOOLEAN</name><includeTypes>.*</includeTypes></forcedType></forcedTypes>
                </database>
              </generator>
            </configuration>
            """);

        Configuration model = configurations(file).liveModel(List.of("app"), "\\Qapp.left_out\\E", dir.resolve("xml"));

        assertThat(model.getGenerator().getName()).isEqualTo("org.jooq.codegen.XMLGenerator");
        Database database = model.getGenerator().getDatabase();
        assertThat(database.getName()).isEqualTo(LIVE_DATABASE);
        assertThat(database.isUnsignedTypes()).isTrue();
        assertThat(database.getIncludes()).isEqualTo(".*");
        assertThat(database.getExcludes()).as("the consumer's excludes filter the generated code, not the comparison").isEqualTo("\\Qapp.left_out\\E");
        assertThat(database.getForcedTypes()).isEmpty();
        assertThat(database.getSchemata()).extracting(SchemaMappingType::getInputSchema).containsExactly("app");
    }

    @Test
    void theSnapshotModelHasTheSettingsOfTheLiveModelOnTheSnapshotDatabaseAndExcludesNothing() throws Exception
    {
        CodegenConfigurations configurations = configurations(null);
        Path snapshot = dir.resolve("schema.sql");

        Configuration model = configurations.snapshotModel(snapshot, List.of("app"), null, dir.resolve("xml"));

        Database database = model.getGenerator().getDatabase();
        assertThat(database.getName()).isEqualTo(SNAPSHOT_DATABASE);
        assertThat(database.getProperties()).extracting(Property::getKey, Property::getValue).containsExactly(tuple("scripts", snapshot.toAbsolutePath().toString()));
        database.setName(LIVE_DATABASE);
        database.getProperties().clear();
        assertThat(model).isEqualTo(configurations.liveModel(List.of("app"), null, dir.resolve("xml")));
    }

    @Test
    void theSourcesOfViewsCanBeLeftOutOfTheGeneratedJavaWhateverTheConsumerSets() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator>
                <generate><sourcesOnViews>true</sourcesOnViews></generate>
              </generator>
            </configuration>
            """);

        for (CodegenConfigurations with : List.of(configurations(null), configurations(file))) {
            CodegenConfigurations without = with.withoutViewSources();
            assertThat(without.snapshotJava(dir.resolve("schema.sql"), List.of("app"), null, "com.example.jooq", dir.resolve("out")).getGenerator().getGenerate().isSourcesOnViews()).isFalse();
            assertThat(without.liveJava(List.of("app"), null, "com.example.jooq", dir.resolve("live")).getGenerator().getGenerate().isSourcesOnViews()).isFalse();
        }
        assertThat(configurations(file).liveJava(List.of("app"), null, "com.example.jooq", dir.resolve("live")).getGenerator().getGenerate().isSourcesOnViews()).isTrue();
    }

    @Test
    void theDialectOptionsReachBothLiveDatabasesAndNotTheSnapshotDatabase() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator>
                <database>
                  <properties><property><key>test.option</key><value>theirs</value></property><property><key>other</key><value>kept</value></property></properties>
                </database>
              </generator>
            </configuration>
            """);
        CodegenConfigurations configurations = new CodegenConfigurations(new TestDialect(), file, dir, DumpMode.SIGNATURES, Map.of("test.option", "ours"), true);

        assertThat(configurations.liveJava(List.of("app"), null, "com.example.jooq", dir.resolve("live")).getGenerator().getDatabase().getProperties())
            .extracting(Property::getKey, Property::getValue).containsExactly(tuple("other", "kept"), tuple("test.option", "ours"));
        assertThat(configurations.liveModel(List.of("app"), null, dir.resolve("xml")).getGenerator().getDatabase().getProperties())
            .extracting(Property::getKey, Property::getValue).containsExactly(tuple("test.option", "ours"));
        assertThat(configurations.snapshotJava(dir.resolve("schema.sql"), List.of("app"), null, "com.example.jooq", dir.resolve("out")).getGenerator().getDatabase().getProperties())
            .extracting(Property::getKey, Property::getValue).contains(tuple("test.option", "theirs"));
    }

    @Test
    @SuppressWarnings("deprecation")
    void theRoutineModeNoneLeavesRoutinesOutOfEveryConfiguration() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator>
                <database>
                  <includeRoutines>true</includeRoutines>
                  <tableValuedFunctions>true</tableValuedFunctions>
                </database>
              </generator>
            </configuration>
            """);

        assertThat(databases(new CodegenConfigurations(new TestDialect(), file, dir, DumpMode.NONE, Map.of(), true))).allSatisfy(database -> {
            assertThat(database.isIncludeRoutines()).isFalse();
            assertThat(database.isTableValuedFunctionsAsTables()).isFalse();
            assertThat(database.isTableValuedFunctions()).as("it would switch the functions back on").isNull();
        });
    }

    @Test
    void theConsumersOwnRoutineSettingsApplyToTheGeneratedCodeAndNotToTheModel() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator>
                <database>
                  <includeRoutines>false</includeRoutines>
                  <tableValuedFunctionsAsTables>false</tableValuedFunctionsAsTables>
                </database>
                <generate><routines>false</routines></generate>
              </generator>
            </configuration>
            """);
        CodegenConfigurations configurations = new CodegenConfigurations(new TestDialect(), file, dir, DumpMode.FULL, Map.of(), true);

        Configuration snapshot = configurations.snapshotJava(dir.resolve("schema.sql"), List.of("app"), null, "com.example.jooq", dir.resolve("out"));
        Configuration live = configurations.liveJava(List.of("app"), null, "com.example.jooq", dir.resolve("live"));
        assertThat(List.of(snapshot, live)).allSatisfy(configuration -> {
            assertThat(configuration.getGenerator().getDatabase().isIncludeRoutines()).isFalse();
            assertThat(configuration.getGenerator().getGenerate().isRoutines()).isFalse();
        });
        Configuration model = configurations.liveModel(List.of("app"), null, dir.resolve("xml"));
        assertThat(model.getGenerator().getDatabase().isIncludeRoutines()).isTrue();
        assertThat(model.getGenerator().getDatabase().isTableValuedFunctionsAsTables()).isTrue();
    }

    @Test
    void aGeneratorThatIsNoJavaGeneratorFails() throws Exception
    {
        Path file = consumerFile("""
            <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
              <generator><name>org.jooq.codegen.XMLGenerator</name></generator>
            </configuration>
            """);

        assertThatThrownBy(() -> configurations(file).snapshotJava(dir.resolve("schema.sql"), List.of(), null, "com.example.jooq", dir.resolve("out")))
            .isInstanceOf(GradleException.class)
            .hasMessageContaining("names the generator org.jooq.codegen.XMLGenerator, which is no org.jooq.codegen.JavaGenerator");
    }

    private List<Database> databases(CodegenConfigurations configurations) throws Exception
    {
        return List.of(
            configurations.snapshotJava(dir.resolve("schema.sql"), List.of("app"), null, "com.example.jooq", dir.resolve("out")).getGenerator().getDatabase(),
            configurations.liveJava(List.of("app"), null, "com.example.jooq", dir.resolve("live")).getGenerator().getDatabase(),
            configurations.snapshotModel(dir.resolve("schema.sql"), List.of("app"), null, dir.resolve("xml")).getGenerator().getDatabase(),
            configurations.liveModel(List.of("app"), null, dir.resolve("xml")).getGenerator().getDatabase());
    }

    private Path consumerFile(String content) throws Exception
    {
        return Files.writeString(dir.resolve("codegen.xml"), content);
    }

    @Test
    void theDefaultSchemaOfTheSnapshotIsTheOneSchemaUnlessTheConsumersPropertyNamesOne() throws Exception
    {
        assertThat(configurations(null).defaultSchema(List.of())).isNull();
        assertThat(configurations(null).defaultSchema(List.of("app"))).isEqualTo("app");
        assertThat(configurations(null).defaultSchema(List.of("app", "reporting"))).isNull();

        Path file = dir.resolve("codegen.xml");
        Files.writeString(file, """
            <configuration><generator><database><properties>
              <property><key>defaultSchema</key><value>theirs</value></property>
            </properties></database></generator></configuration>
            """);
        assertThat(configurations(file).defaultSchema(List.of("app"))).isEqualTo("theirs");
        assertThat(configurations(file).snapshotJava(dir.resolve("schema.sql"), List.of("app"), null, "com.example.jooq", dir.resolve("out")).getGenerator().getDatabase().getProperties())
            .extracting(Property::getKey, Property::getValue).contains(tuple("defaultSchema", "theirs")).doesNotContain(tuple("defaultSchema", "app"));
    }

    @Test
    void theGeneratedCodeHasNoViewsWhenThePluginOrTheConsumersPropertySaysSo() throws Exception
    {
        CodegenConfigurations off = new CodegenConfigurations(new TestDialect(), null, dir, DumpMode.SIGNATURES, Map.of(), false);
        assertThat(off.generatesViews()).isFalse();
        Database database = off.snapshotJava(dir.resolve("schema.sql"), List.of("app"), "left|out", "com.example.jooq", dir.resolve("out")).getGenerator().getDatabase();
        assertThat(database.getProperties()).extracting(Property::getKey, Property::getValue).contains(tuple("includeViews", "false"));
        assertThat(database.getExcludes()).isEqualTo("left|out");

        CodegenConfigurations on = configurations(null);
        assertThat(on.generatesViews()).isTrue();
        assertThat(on.snapshotJava(dir.resolve("schema.sql"), List.of("app"), null, "com.example.jooq", dir.resolve("out")).getGenerator().getDatabase().getProperties())
            .extracting(Property::getKey).containsExactly("scripts", "defaultSchema");

        Path file = dir.resolve("codegen.xml");
        Files.writeString(file, """
            <configuration><generator><database><properties>
              <property><key>includeViews</key><value>false</value></property>
            </properties></database></generator></configuration>
            """);
        assertThat(configurations(file).generatesViews()).isFalse();
    }

    private CodegenConfigurations configurations(Path consumerFile)
    {
        return new CodegenConfigurations(new TestDialect(), consumerFile, dir, DumpMode.SIGNATURES, Map.of(), true);
    }

    static class TestDialect implements SnapshotDialect
    {

        @Override
        public String id()
        {
            return "test";
        }

        @Override
        public String snapshotDatabaseClass()
        {
            return SNAPSHOT_DATABASE;
        }

        @Override
        public String liveDatabaseClass()
        {
            return LIVE_DATABASE;
        }

        @Override
        public String jdbcDriverClass()
        {
            return "com.example.Driver";
        }

        @Override
        public SnapshotReader reader()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public SchemaDumper dumper()
        {
            throw new UnsupportedOperationException();
        }

    }

}
