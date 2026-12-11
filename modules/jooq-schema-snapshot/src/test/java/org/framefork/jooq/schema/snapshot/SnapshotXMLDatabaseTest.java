package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.jooq.SQLDialect;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotXMLDatabaseTest
{

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception
    {
        FakeReader.READ.clear();
        Files.createDirectories(tempDir.resolve("src/main/jooq"));
        Files.writeString(tempDir.resolve("src/main/jooq/schema.sql"), "-- read by FakeReader\n");
    }

    @Test
    void readsTheScriptsFileThroughTheDialectsReaderAndGeneratesWhatTheInMemoryModelGenerates() throws Exception
    {
        Path generated = tempDir.resolve("generated");
        JooqGeneration.generate(tempDir, FakeSnapshotDatabase.class.getName(), generated, "scripts", "src/main/jooq/schema.sql");

        assertThat(FakeReader.READ).containsExactly(List.of(tempDir.resolve("src/main/jooq/schema.sql")));
        Path inMemory = tempDir.resolve("in-memory");
        JooqGeneration.generate(tempDir, FrameforkInMemoryXMLDatabaseTest.InMemoryDatabase.class.getName(), inMemory, "dialect", "MYSQL");
        assertThat(SourceTreeDiff.compare(generated, inMemory)).isEmpty();
    }

    @Test
    void passesADirectoryToTheReader() throws Exception
    {
        JooqGeneration.generate(tempDir, FakeSnapshotDatabase.class.getName(), tempDir.resolve("generated"), "scripts", "src/main/jooq");

        assertThat(FakeReader.READ).containsExactly(List.of(tempDir.resolve("src/main/jooq")));
    }

    @Test
    void resolvesAPatternToItsFiles() throws Exception
    {
        JooqGeneration.generate(tempDir, FakeSnapshotDatabase.class.getName(), tempDir.resolve("generated"), "scripts", "src/**/*.sql");

        assertThat(FakeReader.READ).hasSize(1);
        assertThat(FakeReader.READ.getFirst()).singleElement().satisfies(file -> assertThat(file.toRealPath()).isEqualTo(tempDir.resolve("src/main/jooq/schema.sql").toRealPath()));
    }

    @Test
    void failsWithoutTheScriptsProperty()
    {
        assertThatThrownBy(() -> JooqGeneration.generate(tempDir, FakeSnapshotDatabase.class.getName(), tempDir.resolve("generated")))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageContaining("needs the property 'scripts'");
    }

    @Test
    void failsWhenTheScriptsMatchNoFile()
    {
        assertThatThrownBy(() -> JooqGeneration.generate(tempDir, FakeSnapshotDatabase.class.getName(), tempDir.resolve("generated"), "scripts", "src/**/*.missing"))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageContaining("matches no file");
    }

    @Test
    void aReaderErrorFailsTheGeneration() throws Exception
    {
        Files.writeString(tempDir.resolve("src/main/jooq/schema.sql"), "FAIL\n");

        assertThatThrownBy(() -> JooqGeneration.generate(tempDir, FakeSnapshotDatabase.class.getName(), tempDir.resolve("generated"), "scripts", "src/main/jooq/schema.sql"))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessage("schema.sql:1: the fake reader fails on FAIL");
    }

    @Test
    void aReaderThatCannotTellTheTypesOfAViewFailsTheGeneration()
    {
        assertThatThrownBy(() -> JooqGeneration.generate(tempDir, UntypedViewDatabase.class.getName(), tempDir.resolve("generated"), "scripts", "src/main/jooq/schema.sql"))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageStartingWith("jOOQ would generate classes of views whose column types the schema snapshot does not tell:\n  app.recent (schema.sql:3): it is new\nDo one of these:\n");
    }

    @Test
    void aViewWithoutColumnTypesDoesNotKeepTheTablesFromBeingGeneratedWhenThereAreNoViews() throws Exception
    {
        Path generated = tempDir.resolve("generated");
        JooqGeneration.generate(tempDir, UntypedViewDatabase.class.getName(), generated, "scripts", "src/main/jooq/schema.sql", "includeViews", "false");

        assertThat(generated.resolve("com/example/jooq/tables/Orders.java")).exists();
        assertThat(generated.resolve("com/example/jooq/tables/Recent.java")).doesNotExist();
    }

    @Test
    void theDefaultPartialReadIsTheFullRead() throws Exception
    {
        PartialSnapshotReadResult read = new FakeReader().readPartially(List.of(tempDir), "app");

        assertThat(read.untypedViews()).isEmpty();
        assertThat(read.result().warnings()).containsExactly("a warning");
    }

    /** {@link FakeSnapshotDatabase} with the view {@code app.recent}, whose column types its reader cannot tell. */
    public static class UntypedViewDatabase extends FakeSnapshotDatabase
    {

        @Override
        protected SnapshotReader reader()
        {
            return new FakeReader()
            {
                @Override
                public PartialSnapshotReadResult readPartially(Collection<Path> filesOrDirectories, @Nullable String defaultSchema)
                {
                    InformationSchema model = TestModels.orders();
                    model.getTables().add(new Table().withTableSchema("app").withTableName("recent").withTableType(TableType.VIEW));
                    return new PartialSnapshotReadResult(new SnapshotReadResult(model, List.of()), List.of(new UntypedView("app", "recent", "schema.sql:3", "it is new")));
                }
            };
        }

    }

    /** A dialect database whose reader returns {@link TestModels#orders()} for any file, unless the file starts with FAIL. */
    public static class FakeSnapshotDatabase extends SnapshotXMLDatabase
    {

        @Override
        protected SnapshotReader reader()
        {
            return new FakeReader();
        }

        @Override
        protected SQLDialect dialect()
        {
            return SQLDialect.MYSQL;
        }

    }

    static class FakeReader implements SnapshotReader
    {

        static final List<List<Path>> READ = new CopyOnWriteArrayList<>();

        @Override
        public SnapshotReadResult read(Collection<Path> filesOrDirectories) throws java.io.IOException
        {
            READ.add(List.copyOf(filesOrDirectories));
            for (Path path : filesOrDirectories) {
                if (Files.isRegularFile(path) && Files.readString(path).startsWith("FAIL")) {
                    throw new SnapshotException(path.getFileName() + ":1: the fake reader fails on FAIL");
                }
            }
            return new SnapshotReadResult(TestModels.orders(), List.of("a warning"));
        }

        @Override
        public List<SnapshotStatement> statements(String fileName, String content)
        {
            return List.of();
        }

    }

}
