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

    static final class FakeReader implements SnapshotReader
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
