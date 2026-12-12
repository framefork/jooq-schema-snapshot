package org.framefork.jooq.schema.snapshot.postgres;

import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.jooq.Name;
import org.jooq.Record5;
import org.jooq.ResultQuery;
import org.jooq.Select;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.jooq.meta.Definition;
import org.jooq.meta.DomainDefinition;
import org.jooq.meta.EnumDefinition;
import org.jooq.meta.RoutineDefinition;
import org.jooq.meta.SequenceDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.meta.UDTDefinition;
import org.jooq.meta.postgres.PostgresDatabase;
import org.jooq.meta.postgres.PostgresRoutineDefinition;
import org.jooq.meta.postgres.PostgresTableValuedFunction;
import org.jspecify.annotations.Nullable;

/**
 * jOOQ's {@code PostgresDatabase} as the live side of the drift check: the same code for the same schema, whenever it runs.
 *
 * <p>jOOQ reads the checks of a domain in the order of a column that is always null, so PostgreSQL can return them in any order. This class sorts them,
 * as the reader does. The order has no other effect than the one in the generated code.
 *
 * <p>jOOQ finds what a comment is on by its name, and of several comments of one name, such as the ones of overloaded functions, it takes the last one. It
 * does not sort these, so this class sorts them by their text, as {@link PostgresSnapshotDatabase} does. jOOQ's own class can generate another one of them.
 * jOOQ also generates the comment of a base type for a function of its name. The dump has no base types, so this class leaves the comment out.
 *
 * <p>It leaves out what extensions own, as the dump does, unless jOOQ's database property {@value PostgresExtensionObjects#OPTION} is {@code true}.
 *
 * <p>Of several functions of one name that return rows, jOOQ generates the first one as a table, and warns about the others. This class leaves these out, so
 * that the snapshot does not have to say in which order they come.
 */
public class PostgresLiveDatabase extends PostgresDatabase
{

    /** By their schemas and names. */
    private static final String RELATIONS = """
        SELECT n.nspname::text, c.relname::text
        FROM pg_depend d
        JOIN pg_class c ON c.oid = d.objid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE d.deptype = 'e' AND d.classid = 'pg_class'::regclass
        """;

    private static final String TYPES = """
        SELECT n.nspname::text, t.typname::text
        FROM pg_depend d
        JOIN pg_type t ON t.oid = d.objid
        JOIN pg_namespace n ON n.oid = t.typnamespace
        WHERE d.deptype = 'e' AND d.classid = 'pg_type'::regclass
        """;

    private static final String ROUTINES = """
        SELECT n.nspname::text, p.oid::int8
        FROM pg_depend d
        JOIN pg_proc p ON p.oid = d.objid
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE d.deptype = 'e' AND d.classid = 'pg_proc'::regclass
        """;

    /** The comments in the columns of jOOQ's query for comments. */
    private static final String NO_COMMENT_OF_AN_EXTENSION = """
        (schema_name, table_name, remarks) NOT IN (
            SELECT n.nspname, o.name, t.description
            FROM pg_depend d
            JOIN pg_description t ON t.classoid = d.classid AND t.objoid = d.objid AND t.objsubid = 0
            JOIN (
                SELECT 'pg_class'::regclass AS class, oid, relname AS name, relnamespace AS namespace FROM pg_class
                UNION ALL
                SELECT 'pg_type'::regclass, oid, typname, typnamespace FROM pg_type
                UNION ALL
                SELECT 'pg_proc'::regclass, oid, proname, pronamespace FROM pg_proc
            ) o ON o.class = d.classid AND o.oid = d.objid
            JOIN pg_namespace n ON n.oid = o.namespace
            WHERE d.deptype = 'e'
        )
        """;

    private static final String NO_COMMENT_OF_A_BASE_TYPE = """
        (schema_name, table_name, remarks) NOT IN (
            SELECT n.nspname, t.typname, d.description
            FROM pg_type t
            JOIN pg_namespace n ON n.oid = t.typnamespace
            JOIN pg_description d ON d.classoid = 'pg_type'::regclass AND d.objoid = t.oid AND d.objsubid = 0
            WHERE t.typtype = 'b'
        )
        """;

    private @Nullable OwnedByExtension ownedByExtension;

    /** What extensions own: relations and types by their names, of which there is one each per schema, and routines by their OIDs. Empty when it is generated. */
    private record OwnedByExtension(Set<PostgresName> relations, Set<PostgresName> types, Set<Long> routines)
    {
    }

    private OwnedByExtension ownedByExtension()
    {
        OwnedByExtension result = ownedByExtension;
        if (result == null) {
            result = generatesExtensionObjects() ? new OwnedByExtension(Set.of(), Set.of(), Set.of())
                : new OwnedByExtension(names(RELATIONS), names(TYPES), routines());
            ownedByExtension = result;
        }
        return result;
    }

    private boolean generatesExtensionObjects()
    {
        return PostgresExtensionObjects.areIncluded(getProperties().getProperty(PostgresExtensionObjects.OPTION));
    }

    private Set<PostgresName> names(String sql)
    {
        return Set.copyOf(create().fetch(sql).map(row -> new PostgresName(row.get(0, String.class), row.get(1, String.class))));
    }

    /** The ones in the schemas that jOOQ reads, or there would always be the ones of plpgsql in pg_catalog, and jOOQ's private field would always be read. */
    private Set<Long> routines()
    {
        return create().fetch(ROUTINES).stream().filter(row -> getInputSchemata().contains(row.get(0, String.class))).map(row -> row.get(1, Long.class)).collect(Collectors.toSet());
    }

    /** The private field of jOOQ's classes that ends with the OID of the routine, for which they have no method. */
    String specificNameField()
    {
        return "specificName";
    }

    private static PostgresName name(Definition definition)
    {
        return new PostgresName(definition.getSchema().getName(), definition.getName());
    }

    /**
     * The OID at the end of a private field of a jOOQ definition.
     *
     * @throws IllegalStateException when this version of jOOQ does not have the field, or something else in it
     */
    static long oid(Object definition, Class<?> owner, String fieldName)
    {
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            String value = String.valueOf(field.get(definition));
            return Long.parseLong(value.substring(value.lastIndexOf('_') + 1));
        } catch (ReflectiveOperationException | InaccessibleObjectException | NumberFormatException e) {
            throw new IllegalStateException("Cannot tell which routines an extension owns: this version of jOOQ has no OID in the field " + fieldName + " of " + owner.getName()
                + ". Use another version of jOOQ, or set the option " + PostgresExtensionObjects.OPTION + " to true, which generates what extensions own", e);
        }
    }

    @Override
    protected List<RoutineDefinition> getRoutines0() throws SQLException
    {
        List<RoutineDefinition> routines = super.getRoutines0();
        if (!ownedByExtension().routines().isEmpty()) {
            routines.removeIf(routine -> ownedByExtension().routines().contains(oid(routine, PostgresRoutineDefinition.class, specificNameField())));
        }
        return routines;
    }

    @Override
    protected List<SequenceDefinition> getSequences0() throws SQLException
    {
        List<SequenceDefinition> sequences = super.getSequences0();
        sequences.removeIf(sequence -> ownedByExtension().relations().contains(name(sequence)));
        return sequences;
    }

    @Override
    protected List<EnumDefinition> getEnums0() throws SQLException
    {
        List<EnumDefinition> enums = super.getEnums0();
        enums.removeIf(type -> ownedByExtension().types().contains(name(type)));
        return enums;
    }

    @Override
    protected List<UDTDefinition> getUDTs0() throws SQLException
    {
        List<UDTDefinition> types = super.getUDTs0();
        types.removeIf(type -> ownedByExtension().types().contains(name(type)));
        return types;
    }

    @Override
    protected List<TableDefinition> getTables0() throws SQLException
    {
        List<TableDefinition> tables = super.getTables0();
        // First, since jOOQ would generate the function of an extension and not the user's of the same name.
        tables.removeIf(table -> table instanceof PostgresTableValuedFunction
            ? !ownedByExtension().routines().isEmpty() && ownedByExtension().routines().contains(oid(table, PostgresTableValuedFunction.class, specificNameField()))
            : ownedByExtension().relations().contains(name(table)));
        Set<Name> functions = new HashSet<>();
        tables.removeIf(table -> table.isTableValuedFunction() && !functions.add(table.getQualifiedInputNamePart()));
        return tables;
    }

    @Override
    protected List<DomainDefinition> getDomains0() throws SQLException
    {
        List<DomainDefinition> domains = super.getDomains0();
        domains.removeIf(domain -> ownedByExtension().types().contains(name(domain)));
        domains.forEach(domain -> Collections.sort(domain.getCheckClauses()));
        return domains;
    }

    @Override
    public ResultQuery<Record5<String, String, String, String, String>> comments(List<String> schemas)
    {
        Table<Record5<String, String, String, String, String>> comments = ((Select<Record5<String, String, String, String, String>>) super.comments(schemas)).asTable("sorted_comments");
        return create().selectFrom(comments).where(DSL.condition(NO_COMMENT_OF_A_BASE_TYPE)).and(generatesExtensionObjects() ? DSL.noCondition() : DSL.condition(NO_COMMENT_OF_AN_EXTENSION)).orderBy(DSL.field(DSL.name("schema_name")), DSL.field(DSL.name("table_name")), DSL.field("remarks COLLATE \"C\""));
    }
}
