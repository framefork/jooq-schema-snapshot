package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.jooq.meta.xml.FrameforkInMemoryXMLDatabase;
import org.jooq.meta.xml.XMLDatabase;
import org.jooq.util.jaxb.tools.MiniJAXB;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrameforkInMemoryXMLDatabaseTest
{

    @TempDir
    Path tempDir;

    @Test
    void generatesFromTheInMemoryModelTheSameCodeAsXMLDatabaseFromAFile() throws Exception
    {
        InMemoryDatabase.LOADS.set(0);
        Path inMemory = tempDir.resolve("in-memory");
        // No xmlFile property: XMLDatabase would fail with "Must provide an xmlFile property" if it tried to load a file.
        JooqGeneration.generate(tempDir, InMemoryDatabase.class.getName(), inMemory, "dialect", "MYSQL");

        Path modelFile = tempDir.resolve("information_schema.xml");
        Files.writeString(modelFile, MiniJAXB.marshal(TestModels.orders()), StandardCharsets.UTF_8);
        Path fromFile = tempDir.resolve("from-file");
        JooqGeneration.generate(tempDir, XMLDatabase.class.getName(), fromFile, "dialect", "MYSQL", "xmlFile", modelFile.toString());

        assertThat(InMemoryDatabase.LOADS).hasValue(1);
        assertThat(inMemory.resolve("com/example/jooq/tables/Orders.java")).isRegularFile();
        assertThat(Files.readString(inMemory.resolve("com/example/jooq/Indexes.java"))).contains("ORDERS_STATUS");
        assertThat(Files.readString(inMemory.resolve("com/example/jooq/Keys.java"))).contains("KEY_ORDERS_PRIMARY");
        try (var files = Files.walk(fromFile)) {
            assertThat(files.filter(Files::isRegularFile).count()).isGreaterThanOrEqualTo(6);
        }
        assertThat(SourceTreeDiff.compare(inMemory, fromFile)).isEmpty();
    }

    @Test
    void givesSubclassesTheModelLoadedOnce()
    {
        ExposingDatabase database = new ExposingDatabase(TestModels::orders);

        InformationSchema first = database.model();

        assertThat(database.model()).isSameAs(first);
        assertThat(first.getTables()).hasSize(1);
        assertThat(database.loads).isEqualTo(1);
    }

    @Test
    void throwsTheFirstLoadFailureAgainOnEveryLaterAccess()
    {
        // Under jOOQ's onError=LOG the generation goes on after a failed load; the next access must not fall through to XMLDatabase's file loading.
        IllegalStateException failure = new IllegalStateException("schema.sql:3: cannot read this");
        ExposingDatabase database = new ExposingDatabase(() -> {
            throw failure;
        });

        assertThatThrownBy(database::model).isSameAs(failure);
        assertThatThrownBy(database::model).isSameAs(failure);
        assertThat(database.loads).isEqualTo(1);
    }

    /** Counts its loads and exposes {@link FrameforkInMemoryXMLDatabase#informationSchema()}. */
    static final class ExposingDatabase extends FrameforkInMemoryXMLDatabase
    {

        private final Supplier<InformationSchema> loader;
        int loads;

        ExposingDatabase(Supplier<InformationSchema> loader)
        {
            this.loader = loader;
        }

        @Override
        protected InformationSchema loadInformationSchema()
        {
            loads++;
            return loader.get();
        }

        InformationSchema model()
        {
            return informationSchema();
        }

    }

    /** Hands {@link TestModels#orders()} to jOOQ in memory. */
    public static class InMemoryDatabase extends FrameforkInMemoryXMLDatabase
    {

        static final AtomicInteger LOADS = new AtomicInteger();

        @Override
        protected InformationSchema loadInformationSchema()
        {
            LOADS.incrementAndGet();
            return TestModels.orders();
        }

    }

}
