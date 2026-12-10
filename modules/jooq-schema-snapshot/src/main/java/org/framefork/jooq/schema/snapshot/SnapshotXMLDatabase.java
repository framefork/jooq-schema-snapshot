package org.framefork.jooq.schema.snapshot;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jooq.DSLContext;
import org.jooq.FilePattern;
import org.jooq.SQLDialect;
import org.jooq.Source;
import org.jooq.impl.DSL;
import org.jooq.meta.xml.FrameforkInMemoryXMLDatabase;
import org.jooq.tools.JooqLogger;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * The base of every dialect's jOOQ {@code Database} that generates from a snapshot: it reads the files of the {@code scripts} property with the
 * dialect's {@link SnapshotReader} and hands the model to jOOQ's {@code XMLDatabase} in memory, with no XML file.
 *
 * <p>The {@code scripts} property has the name and meaning of jOOQ's {@code DDLDatabase} property: a file, a directory (every {@code .sql} file directly
 * in it) or a pattern, resolved against jOOQ's basedir. The reader's warnings go to jOOQ's log at {@code INFO}; a reader error fails the generation
 * with the file and line, unless the generator's {@code onError} says otherwise. No {@code dialect} property is needed: {@link #dialect()} gives it.
 */
public abstract class SnapshotXMLDatabase extends FrameforkInMemoryXMLDatabase
{

    /** The property that names the snapshot files. */
    public static final String SCRIPTS_PROPERTY = "scripts";

    private static final JooqLogger log = JooqLogger.getLogger(SnapshotXMLDatabase.class);

    /** The reader of the dialect's snapshot SQL. */
    protected abstract SnapshotReader reader();

    /** The SQL dialect the generated code targets; its family drives jOOQ's type mapping and naming. */
    protected abstract SQLDialect dialect();

    @Override
    protected DSLContext create0()
    {
        return DSL.using(dialect().family());
    }

    @Override
    protected InformationSchema loadInformationSchema()
    {
        List<Path> files = scriptFiles();
        SnapshotReadResult result;
        try {
            result = reader().read(files);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the jOOQ schema snapshot " + files, e);
        }
        for (String warning : result.warnings()) {
            log.info("jOOQ schema snapshot", warning);
        }
        return result.informationSchema();
    }

    /** The files and directories the {@code scripts} property names. */
    protected List<Path> scriptFiles()
    {
        String scripts = getProperties().getProperty(SCRIPTS_PROPERTY);
        if (scripts == null || scripts.isBlank()) {
            throw new SnapshotException(getClass().getName() + " needs the property '" + SCRIPTS_PROPERTY + "': the snapshot .sql file, a directory of them, or a pattern");
        }
        Path basedir = Path.of(getBasedir());
        try {
            Path direct = basedir.resolve(scripts.strip());
            if (Files.exists(direct)) {
                return List.of(direct);
            }
        } catch (InvalidPathException e) {
            // A pattern such as src/**/*.sql, which FilePattern resolves below.
        }
        List<Path> files = new ArrayList<>();
        for (Source source : new FilePattern().basedir(basedir.toFile()).pattern(scripts.strip()).collect()) {
            File file = source.file();
            if (file == null) {
                throw new SnapshotException("The '" + SCRIPTS_PROPERTY + "' pattern " + scripts + " matches " + source + ", which is no file");
            }
            files.add(file.toPath());
        }
        if (files.isEmpty()) {
            throw new SnapshotException("The '" + SCRIPTS_PROPERTY + "' property " + scripts + " matches no file, resolved against " + basedir);
        }
        return files;
    }

}
