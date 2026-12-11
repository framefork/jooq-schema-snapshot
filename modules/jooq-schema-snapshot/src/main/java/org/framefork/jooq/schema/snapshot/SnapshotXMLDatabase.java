package org.framefork.jooq.schema.snapshot;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jooq.DSLContext;
import org.jooq.FilePattern;
import org.jooq.SQLDialect;
import org.jooq.Source;
import org.jooq.impl.DSL;
import org.jooq.meta.SchemaDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.meta.xml.FrameforkInMemoryXMLDatabase;
import org.jooq.tools.JooqLogger;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * The base of every dialect's jOOQ {@code Database} that generates from a snapshot: it reads the files of the {@code scripts} property with the
 * dialect's {@link SnapshotReader} and hands the model to jOOQ's {@code XMLDatabase} in memory, with no XML file.
 *
 * <p>The {@code scripts} property has the name and meaning of jOOQ's {@code DDLDatabase} property: a file, a directory (every {@code .sql} file directly
 * in it) or a pattern, resolved against jOOQ's basedir. The reader's warnings go to jOOQ's log at {@code INFO}, or at {@code WARN} for a file that the
 * dialect's dumper does not write; a reader error fails the generation
 * with the file and line, unless the generator's {@code onError} says otherwise. A view whose column types the reader cannot tell fails the generation
 * only when jOOQ would generate it: its includes and excludes select it, and the property {@value #INCLUDE_VIEWS_PROPERTY} is not {@code false}. Nothing else counts as
 * leaving the view out: no programmatic filter of jOOQ's, and no generator flags such as {@code tables} and {@code records}. No {@code dialect} property is needed: {@link #dialect()} gives it.
 */
public abstract class SnapshotXMLDatabase extends FrameforkInMemoryXMLDatabase
{

    /** The property that names the snapshot files. */
    public static final String SCRIPTS_PROPERTY = "scripts";

    /** The property that leaves every view out of the generated code when it is {@code false}. The default is {@code true}. */
    public static final String INCLUDE_VIEWS_PROPERTY = "includeViews";

    /** The property that names the schema of an object for which the files give none, if the dialect's reader takes one. */
    public static final String DEFAULT_SCHEMA_PROPERTY = "defaultSchema";

    private static final JooqLogger log = JooqLogger.getLogger(SnapshotXMLDatabase.class);

    /** The views of the model without column types. Set when the model is loaded. */
    private List<UntypedView> untypedViews = List.of();

    /** Whether a file of the model is the output of another tool. Set when the model is loaded. */
    private boolean foreign;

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
        PartialSnapshotReadResult read;
        try {
            read = reader().readPartially(files, getProperties().getProperty(DEFAULT_SCHEMA_PROPERTY));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the jOOQ schema snapshot " + files, e);
        }
        for (String warning : read.result().warnings()) {
            if (read.foreign()) {
                log.warn("jOOQ schema snapshot", warning);
            } else {
                log.info("jOOQ schema snapshot", warning);
            }
        }
        untypedViews = read.untypedViews();
        foreign = read.foreign();
        return read.result().informationSchema();
    }

    /** @throws SnapshotException when the snapshot holds none of the schemas to generate, where jOOQ would generate nothing without failing */
    @Override
    protected List<SchemaDefinition> getSchemata0()
    {
        List<SchemaDefinition> schemata = super.getSchemata0();
        // Empty while jOOQ asks for the schemas because the configuration names none.
        List<String> wanted = getInputSchemata();
        List<String> held = schemata.stream().map(SchemaDefinition::getName).toList();
        if (!wanted.isEmpty() && wanted.stream().noneMatch(held::contains)) {
            throw new SnapshotException("The schema snapshot holds none of the schemas to generate, " + wanted + ". It holds " + held + ". Schema names are case-sensitive."
                + (foreign ? " The file itself names them, and that goes before the configuration. To give the generated code another schema name, set jOOQ's inputSchema to the name in the file"
                    + " and its outputSchema to the other one." : ""));
        }
        return schemata;
    }

    /**
     * The tables and views, without the views when {@link #INCLUDE_VIEWS_PROPERTY} is {@code false}.
     *
     * @throws SnapshotException when jOOQ would generate a view without column types. jOOQ logs an exception from a place that reads the columns and
     *     goes on with a view without columns.
     */
    @Override
    protected List<TableDefinition> getTables0()
    {
        List<TableDefinition> tables = super.getTables0();
        if (!includeViews()) {
            return tables.stream().filter(table -> !table.isView() && !table.isMaterializedView()).toList();
        }
        if (untypedViews.isEmpty()) {
            return tables;
        }
        // Without jOOQ's programmatic filters: JavaGenerator's filter of ambiguous class names remembers what it saw, and would drop every table when
        // jOOQ filters this method's result.
        Set<String> generated = new HashSet<>();
        for (TableDefinition table : filterExcludeInclude(tables, getExcludes(), getIncludes(), List.of())) {
            generated.add(table.getSchema().getInputName() + "." + table.getInputName());
        }
        List<UntypedView> wanted = untypedViews.stream().filter(view -> generated.contains(view.qualifiedName())).toList();
        if (!wanted.isEmpty()) {
            throw new SnapshotException(PartialSnapshotReadResult.message(wanted));
        }
        return tables;
    }

    private boolean includeViews()
    {
        String value = getProperties().getProperty(INCLUDE_VIEWS_PROPERTY, "true").strip();
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new SnapshotException("The property '" + INCLUDE_VIEWS_PROPERTY + "' of " + getClass().getName() + " is " + value + "; set true or false");
        };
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
