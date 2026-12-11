package org.framefork.jooq.schema.snapshot.postgres;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.jooq.util.xml.jaxb.Attribute;
import org.jooq.util.xml.jaxb.CheckConstraint;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.ForeignKeyRule;
import org.jooq.util.xml.jaxb.IdentityGeneration;
import org.jooq.util.xml.jaxb.Index;
import org.jooq.util.xml.jaxb.IndexColumnUsage;
import org.jooq.util.xml.jaxb.KeyColumnUsage;
import org.jooq.util.xml.jaxb.ReferentialConstraint;
import org.jooq.util.xml.jaxb.Schema;
import org.jooq.util.xml.jaxb.Sequence;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableConstraint;
import org.jooq.util.xml.jaxb.TableConstraintType;
import org.jooq.util.xml.jaxb.TableType;
import org.jooq.util.xml.jaxb.UserDefinedType;
import org.jooq.util.xml.jaxb.View;
import org.jspecify.annotations.Nullable;

/**
 * Builds jOOQ's information_schema model from the parsed files, with what jOOQ's {@code PostgresDatabase} does to a live schema: it makes identities of
 * serial columns, hides their sequences, and leaves out some indexes and foreign keys.
 *
 * <p>The names of constraints are unique per table in PostgreSQL, and jOOQ's {@code XMLDatabase} looks them up per catalog and schema. So the model has the
 * table's name as the catalog of every constraint. Nothing else reads the catalog.
 */
final class PostgresModelBuilder
{

    /** {@code lower(column_default) LIKE 'nextval(''%_seq''::regclass)'}, where the {@code _} stands for any character. */
    private static final Pattern SERIAL_DEFAULT = Pattern.compile("nextval\\('.*.seq'::regclass\\)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);

    private final ParsedSchema parsed;
    private final PostgresSnapshotModel model = new PostgresSnapshotModel();
    private final List<String> warnings = new ArrayList<>();
    private final Map<String, Set<String>> constraintNamesBySchema = new HashMap<>();

    PostgresModelBuilder(ParsedSchema parsed)
    {
        this.parsed = parsed;
    }

    /** Every list of the model in the order in which jOOQ reads the objects from a live database, where it generates them in that order. */
    SnapshotReadResult build()
    {
        addSchemas();
        addEnums();
        addComposites();
        addDomains();
        for (ParsedSchema.Table table : parsed.tables.values()) {
            addTable(table);
        }
        addIndexes();
        addSequences();
        return new SnapshotReadResult(model, warnings);
    }

    private void addSchemas()
    {
        SortedMap<String, String> comments = new TreeMap<>(parsed.schemas);
        parsed.tables.keySet().forEach(table -> comments.putIfAbsent(table.schema(), ""));
        parsed.sequences.keySet().forEach(sequence -> comments.putIfAbsent(sequence.schema(), ""));
        parsed.enums.keySet().forEach(type -> comments.putIfAbsent(type.schema(), ""));
        parsed.composites.keySet().forEach(type -> comments.putIfAbsent(type.schema(), ""));
        // A schema of nothing but domains that are not generated is none of the generated ones.
        parsed.domains.keySet().stream().filter(this::isGenerated).forEach(domain -> comments.putIfAbsent(domain.schema(), ""));
        comments.forEach((name, comment) -> model.getSchemata().add(new Schema().withCatalogName("").withSchemaName(name).withComment(comment)));
    }

    private boolean isGenerated(PostgresName domain)
    {
        return !parsed.notGenerated.contains(domain);
    }

    private void addComment(PostgresName name, @Nullable String comment)
    {
        if (comment != null) {
            model.comments().add(new PostgresSnapshotModel.Comment(name.schema(), name.name(), comment));
        }
    }

    private void addEnums()
    {
        parsed.enums.forEach((name, type) -> {
            addComment(name, type.comment);
            if (!type.labels.isEmpty()) {
                model.enumTypes().add(new PostgresSnapshotModel.EnumType(name, type.comment, type.labels));
            }
        });
    }

    private void addComposites()
    {
        parsed.composites.forEach((name, type) -> {
            addComment(name, type.comment);
            model.getUserDefinedTypes().add(new UserDefinedType().withUserDefinedTypeSchema(name.schema()).withUserDefinedTypeName(name.name()).withComment(type.comment));
            List<PostgresSnapshotModel.CompositeAttribute> attributes = new ArrayList<>();
            for (ParsedSchema.Attribute attribute : type.attributes) {
                attributes.add(attribute(name, attribute, attributes.size() + 1, type.attributeComments.get(attribute.name())));
            }
            attributes.forEach(attribute -> model.getAttributes().add(attribute.attribute()));
            model.compositeTypes().add(new PostgresSnapshotModel.CompositeType(name, attributes));
        });
    }

    /** As {@code PostgresUDTDefinition} reads an attribute, which is not how {@code PostgresTableDefinition} reads a column of the same type. */
    private PostgresSnapshotModel.CompositeAttribute attribute(PostgresName composite, ParsedSchema.Attribute attribute, int position, @Nullable String comment)
    {
        PostgresType type = withNameOfArray(attribute.type());
        ParsedSchema.Domain domain = domain(type);
        PostgresType base = domain == null ? type : domain.base;
        Attribute result = new Attribute().withUdtSchema(composite.schema()).withUdtName(composite.name()).withAttributeName(attribute.name()).withOrdinalPosition(position)
            .withAttributeUdtSchema(type.schema()).withAttributeUdtName(type.name()).withComment(comment)
            .withCharacterMaximumLength(base.isArray() ? 0 : base.length()).withNumericPrecision(base.numericPrecision()).withNumericScale(base.isArray() ? 0 : base.scale());
        if (domain != null) {
            result.withDataType(base.plainDataType());
        } else {
            // It does not read the fields of an interval.
            result.withDataType(type.intervalFields() != null && !type.isArray() ? type.plainDataType() : type.dataType());
        }
        return new PostgresSnapshotModel.CompositeAttribute(result, domain == null || !domain.notNull);
    }

    private void addDomains()
    {
        parsed.domains.forEach((name, domain) -> {
            if (isGenerated(name)) {
                addComment(name, domain.comment);
                model.domainTypes().add(domainType(name, domain));
            }
        });
    }

    /**
     * As {@code PostgresDatabase.getDomains0()} reads a domain: the name of the type at the end of the chain of domains, but the length of the first one,
     * and the domain's own checks, once per combination of constraints of the domains it is based on. jOOQ does not sort the checks, see
     * {@link PostgresLiveDatabase}.
     */
    private PostgresSnapshotModel.DomainType domainType(PostgresName name, ParsedSchema.Domain domain)
    {
        Set<ParsedSchema.Domain> chain = new HashSet<>();
        chain.add(domain);
        int repeats = 1;
        PostgresType last = domain.base;
        for (ParsedSchema.Domain next = domain(last); next != null; next = domain(last)) {
            if (!chain.add(next)) {
                throw new PostgresDdlException(domain.location + ": the domain " + name + " is based on itself");
            }
            repeats *= Math.max(1, next.checks.size() + (next.notNull ? 1 : 0));
            last = next.base;
        }
        List<String> checks = new ArrayList<>();
        for (int i = 0; i < repeats; i++) {
            checks.addAll(domain.checks);
        }
        Collections.sort(checks);
        PostgresType base = domain.base;
        return new PostgresSnapshotModel.DomainType(name, last.isArray() ? "_" + withNameOfArray(last).name() : last.name(),
            base.isArray() ? 0 : base.length(), base.isArray() ? 0 : base.precision(), base.isArray() ? 0 : base.scale(), !domain.notNull, domain.defaultValue, checks);
    }

    /** The domain that a type is, or null. */
    private ParsedSchema.@Nullable Domain domain(PostgresType type)
    {
        return type.isArray() || type.isBuiltIn() ? null : parsed.domains.get(new PostgresName(type.schema(), type.name()));
    }

    /** The type with the name jOOQ has for the elements of an array: the name of the array's type without its first character. */
    private PostgresType withNameOfArray(PostgresType type)
    {
        String arrayType = type.isArray() && !type.isBuiltIn() ? parsed.arrayTypes.get(new PostgresName(type.schema(), type.name())) : null;
        return arrayType == null ? type : type.withName(arrayType.substring(1));
    }

    private void addTable(ParsedSchema.Table table)
    {
        model.getTables().add(new Table().withTableSchema(table.name.schema()).withTableName(table.name.name())
            .withTableType(switch (table.kind) {
                case TABLE -> TableType.BASE_TABLE;
                case VIEW -> TableType.VIEW;
                case MATERIALIZED_VIEW -> TableType.MATERIALIZED_VIEW;
            }).withComment(table.comment));
        if (table.select != null) {
            // PostgresDatabase.sources()
            model.getViews().add(new View().withTableSchema(table.name.schema()).withTableName(table.name.name())
                .withViewDefinition((table.kind == ParsedSchema.RelationKind.VIEW ? "CREATE VIEW \"" : "CREATE MATERIALIZED VIEW \"") + table.name.name() + "\" AS " + table.select + ";"));
        }
        addComment(table.name, table.comment);
        for (int i = 0; i < table.columns.size(); i++) {
            model.getColumns().add(column(table, table.columns.get(i), i + 1));
        }
        for (ParsedSchema.Key key : table.keys) {
            addConstraint(table, key.name(), key.primary() ? TableConstraintType.PRIMARY_KEY : TableConstraintType.UNIQUE);
            addKeyColumns(table, key.name(), key.columns(), List.of());
        }
        for (ParsedSchema.ForeignKey foreignKey : sortedByName(table.foreignKeys)) {
            addForeignKey(table, foreignKey);
        }
        for (ParsedSchema.Check check : table.checks) {
            addConstraint(table, check.name(), TableConstraintType.CHECK);
            // PostgresDatabase.checks() removes the word wherever it stands, and leaves NOT VALID and the like in.
            model.getCheckConstraints().add(new CheckConstraint().withConstraintCatalog(table.name.name()).withConstraintSchema(table.name.schema())
                .withConstraintName(check.name()).withCheckClause(check.definition().replace("CHECK ", "")));
        }
    }

    private Column column(ParsedSchema.Table table, ParsedSchema.Column column, int position)
    {
        PostgresType type = withNameOfArray(column.type());
        ParsedSchema.Domain domain = domain(type);
        Column result = new Column().withTableSchema(table.name.schema()).withTableName(table.name.name()).withColumnName(column.name())
            .withDataType(type.dataType()).withCharacterMaximumLength(type.length()).withNumericPrecision(type.precision()).withNumericScale(type.scale())
            .withUdtSchema(type.schema()).withUdtName(type.name())
            .withOrdinalPosition(position).withIsNullable(!column.notNull() && (domain == null || !domain.notNull)).withComment(table.columnComments.get(column.name()));
        if (table.kind == ParsedSchema.RelationKind.MATERIALIZED_VIEW) {
            asInMaterializedView(result, domain == null ? type : withNameOfArray(domain.base), domain != null);
        } else if (domain != null && domain.base.isArray()) {
            // jOOQ removes the first character of the domain's name, which it takes for an array type's.
            result.withDataType(type.name().substring(1) + " ARRAY");
        } else if (domain != null) {
            PostgresType base = domain.base;
            result.withDataType(base.dataType()).withCharacterMaximumLength(base.length()).withNumericPrecision(base.precision()).withNumericScale(base.scale());
        }
        if (column.identity() != null) {
            result.withIsIdentity(true).withIdentityGeneration(column.identity() == ParsedSchema.Identity.ALWAYS ? IdentityGeneration.ALWAYS : IdentityGeneration.BY_DEFAULT);
        } else if (column.defaultValue() != null && SERIAL_DEFAULT.matcher(column.defaultValue()).matches() && !table.hasIdentityColumn()) {
            result.withIsIdentity(true).withIdentityGeneration(IdentityGeneration.BY_DEFAULT);
        } else {
            result.withColumnDefault(column.defaultValue());
        }
        if (column.generated() != null) {
            result.withIsGenerated(true).withGenerationExpression(column.generated().expression()).withGenerationOption(column.generated().option());
        }
        return result;
    }

    /**
     * The type of a column as {@code PostgresMaterializedViewDefinition} reads it: a domain's base type in place of the domain, arrays with one dimension,
     * and neither the precision of a time nor the fields of an interval.
     */
    private static void asInMaterializedView(Column column, PostgresType type, boolean ofDomain)
    {
        String dataType;
        if (type.isArray()) {
            dataType = type.name() + " ARRAY";
        } else {
            dataType = !ofDomain && type.isGeometry() ? type.name() : type.plainDataType();
        }
        column.withDataType(dataType).withUdtSchema(type.schema()).withUdtName(type.name())
            .withCharacterMaximumLength(type.isArray() ? 0 : type.length()).withNumericPrecision(type.numericPrecision()).withNumericScale(type.isArray() ? 0 : type.scale());
    }

    private void addConstraint(ParsedSchema.Table table, String name, TableConstraintType type)
    {
        model.getTableConstraints().add(new TableConstraint().withConstraintCatalog(table.name.name()).withConstraintSchema(table.name.schema()).withConstraintName(name)
            .withConstraintType(type).withTableSchema(table.name.schema()).withTableName(table.name.name()));
    }

    /** @param positions where each column's referenced column is in the referenced key, starting with 1; empty for a key */
    private void addKeyColumns(ParsedSchema.Table table, String constraint, List<String> columns, List<Integer> positions)
    {
        for (int i = 0; i < columns.size(); i++) {
            model.getKeyColumnUsages().add(new KeyColumnUsage().withConstraintCatalog(table.name.name()).withConstraintSchema(table.name.schema()).withConstraintName(constraint)
                .withTableSchema(table.name.schema()).withTableName(table.name.name()).withColumnName(columns.get(i)).withOrdinalPosition(i + 1)
                .withPositionInUniqueConstraint(positions.isEmpty() ? null : positions.get(i)));
        }
    }

    private void addForeignKey(ParsedSchema.Table table, ParsedSchema.ForeignKey foreignKey)
    {
        ParsedSchema.Table referenced = parsed.tables.get(foreignKey.referencedTable());
        if (referenced != null) {
            failUnlessReferenceable(referenced, foreignKey, table.referencedIndexes.get(foreignKey.name()));
        }
        ReferencedKey referencedKey = referenced == null ? null : referencedKey(referenced, foreignKey, table.referencedIndexes.get(foreignKey.name()));
        if (referenced == null || referencedKey == null) {
            warnings.add(table.name + ": foreign key " + foreignKey.name() + " references " + foreignKey.referencedTable() + foreignKey.referencedColumns()
                + ", which is no primary key or unique constraint in the files; left out");
            return;
        }
        ParsedSchema.Key key = referencedKey.key();
        addConstraint(table, foreignKey.name(), TableConstraintType.FOREIGN_KEY);
        List<String> columns = new ArrayList<>(foreignKey.columns());
        List<Integer> positions = new ArrayList<>(foreignKey.referencedColumns().stream().map(column -> key.columns().indexOf(column) + 1).toList());
        if (referencedKey.byIndex()) {
            // jOOQ then has every column but the first one twice, in the Java too.
            for (int i = columns.size() - 1; i > 0; i--) {
                columns.add(i, columns.get(i));
                positions.add(i, positions.get(i));
            }
        }
        addKeyColumns(table, foreignKey.name(), columns, positions);
        model.getReferentialConstraints().add(new ReferentialConstraint()
            .withConstraintCatalog(table.name.name()).withConstraintSchema(table.name.schema()).withConstraintName(foreignKey.name())
            .withUniqueConstraintCatalog(referenced.name.name()).withUniqueConstraintSchema(referenced.name.schema()).withUniqueConstraintName(key.name())
            .withDeleteRule(referencedKey.byIndex() ? null : foreignKey.onDelete()).withUpdateRule(referencedKey.byIndex() ? null : foreignKey.onUpdate()));
    }

    /**
     * Fails on a foreign key that PostgreSQL would not have let anybody create, such as one that a merge of two snapshots left behind.
     *
     * @param indexName the name of the index the foreign key uses, or null when at most one covers its columns
     */
    private static void failUnlessReferenceable(ParsedSchema.Table referenced, ParsedSchema.ForeignKey foreignKey, @Nullable String indexName)
    {
        for (String column : foreignKey.referencedColumns()) {
            if (!referenced.hasColumn(column)) {
                throw new PostgresDdlException(foreignKey.location() + ": the foreign key " + foreignKey.name() + " references the column " + column + ", which " + referenced.name + " does not have");
            }
        }
        Set<String> columns = new HashSet<>(foreignKey.referencedColumns());
        boolean unique = referenced.keys.stream().anyMatch(key -> columns.equals(new HashSet<>(key.columns())))
            || referenced.indexes.stream().anyMatch(index -> index.unique() && columns.equals(index.parts().stream().map(ParsedSchema.IndexPart::column).collect(Collectors.toSet())));
        if (!unique) {
            throw new PostgresDdlException(foreignKey.location() + ": the foreign key " + foreignKey.name() + " references " + foreignKey.referencedColumns()
                + ", which are the columns of no key and no unique index of " + referenced.name);
        }
        if (indexName != null && referenced.keys.stream().noneMatch(key -> key.name().equals(indexName)) && referenced.indexes.stream().noneMatch(index -> index.name().equals(indexName))) {
            throw new PostgresDdlException(foreignKey.location() + ": the header of the foreign key " + foreignKey.name() + " names the index " + indexName + ", which " + referenced.name + " does not have");
        }
    }

    /**
     * The key that jOOQ lets a foreign key reference.
     *
     * @param byIndex whether jOOQ found it through a unique index of the same columns; it then does not read what the foreign key does on delete or update
     */
    private record ReferencedKey(ParsedSchema.Key key, boolean byIndex)
    {
    }

    /**
     * The key that a foreign key references, or null when jOOQ finds none.
     *
     * @param indexName the name of the index the foreign key uses, or null when at most one covers its columns
     */
    private @Nullable ReferencedKey referencedKey(ParsedSchema.Table referenced, ParsedSchema.ForeignKey foreignKey, @Nullable String indexName)
    {
        Set<String> columns = new HashSet<>(foreignKey.referencedColumns());
        List<ParsedSchema.Key> keys = referenced.keys.stream().filter(key -> columns.equals(new HashSet<>(key.columns()))).toList();
        if (indexName == null) {
            return keys.isEmpty() ? null : new ReferencedKey(keys.getFirst(), false);
        }
        for (ParsedSchema.Key key : keys) {
            if (key.name().equals(indexName)) {
                return new ReferencedKey(key, false);
            }
        }
        // PostgresDatabase.loadForeignKeys(): a foreign key that uses a unique index without a constraint gets the key with the same columns.
        for (ParsedSchema.Index index : generatedIndexes(referenced)) {
            if (index.name().equals(indexName)) {
                List<@Nullable String> indexed = index.parts().stream().<@Nullable String>map(ParsedSchema.IndexPart::column).toList();
                return keys.stream().filter(key -> key.columns().equals(indexed)).findFirst().map(key -> new ReferencedKey(key, true)).orElse(null);
            }
        }
        return null;
    }

    private void addIndexes()
    {
        for (ParsedSchema.Table table : parsed.tables.values()) {
            for (ParsedSchema.Index index : generatedIndexes(table)) {
                model.getIndexes().add(new Index().withIndexSchema(table.name.schema()).withIndexName(index.name())
                    .withTableSchema(table.name.schema()).withTableName(table.name.name()).withIsUnique(index.unique()));
                for (int i = 0; i < index.parts().size(); i++) {
                    ParsedSchema.IndexPart part = index.parts().get(i);
                    model.getIndexColumnUsages().add(new IndexColumnUsage().withIndexSchema(table.name.schema()).withIndexName(index.name())
                        .withTableSchema(table.name.schema()).withTableName(table.name.name())
                        .withColumnName(part.column()).withOrdinalPosition(i + 1).withIsDescending(part.descending()));
                }
            }
        }
    }

    /**
     * The table's indexes that {@code PostgresDatabase.getIndexes0()} does not leave out. It leaves out one over an expression, one that includes columns,
     * and one that has the name of any constraint in the schema.
     */
    private List<ParsedSchema.Index> generatedIndexes(ParsedSchema.Table table)
    {
        Set<String> constraints = constraintNames(table.name.schema());
        return table.indexes.stream()
            .filter(index -> !index.included() && !constraints.contains(index.name()))
            .filter(index -> index.parts().stream().allMatch(part -> part.column() != null && table.hasColumn(part.column())))
            .sorted((a, b) -> a.name().compareTo(b.name()))
            .toList();
    }

    private Set<String> constraintNames(String schema)
    {
        return constraintNamesBySchema.computeIfAbsent(schema, name -> {
            Set<String> names = new HashSet<>();
            for (ParsedSchema.Table table : parsed.tables.values()) {
                if (table.name.schema().equals(name)) {
                    table.keys.forEach(key -> names.add(key.name()));
                    table.foreignKeys.forEach(foreignKey -> names.add(foreignKey.name()));
                    table.checks.forEach(check -> names.add(check.name()));
                    names.addAll(table.exclusions);
                }
            }
            parsed.domains.forEach((domainName, domain) -> {
                if (domainName.schema().equals(name)) {
                    names.addAll(domain.constraints);
                }
            });
            return names;
        });
    }

    private void addSequences()
    {
        Set<PostgresName> hidden = hiddenSequences();
        parsed.sequences.forEach((name, sequence) -> {
            if (hidden.contains(name)) {
                return;
            }
            int precision = switch (sequence.type) {
                case "smallint" -> 16;
                case "integer" -> 32;
                default -> 64;
            };
            addComment(name, sequence.comment);
            // PostgresDatabase.sequences() reads no value where it is one of these defaults.
            BigInteger defaultMaximum = BigInteger.TWO.pow(precision - 1).subtract(BigInteger.ONE);
            model.getSequences().add(new Sequence().withSequenceSchema(name.schema()).withSequenceName(name.name()).withComment(sequence.comment)
                .withDataType(sequence.type).withCharacterMaximumLength(0).withNumericPrecision(precision).withNumericScale(0)
                .withStartValue(unless(sequence.start, BigInteger.ONE)).withIncrement(unless(sequence.increment, BigInteger.ONE))
                .withMinimumValue(unless(sequence.minimum, BigInteger.ONE)).withMaximumValue(unless(sequence.maximum, defaultMaximum))
                .withCycleOption(sequence.cycle));
        });
    }

    private static @Nullable BigInteger unless(BigInteger value, BigInteger defaultValue)
    {
        return value.equals(defaultValue) ? null : value;
    }

    /** The sequences that jOOQ hides, see {@link SerialSequence}. */
    private Set<PostgresName> hiddenSequences()
    {
        Set<PostgresName> hidden = new HashSet<>();
        for (ParsedSchema.Table table : parsed.tables.values()) {
            for (ParsedSchema.Column column : table.columns) {
                if (column.defaultValue() != null) {
                    SerialSequence.hiddenBy(table.name, column.name(), column.defaultValue()).ifPresent(hidden::add);
                }
            }
        }
        return hidden;
    }

    private static List<ParsedSchema.ForeignKey> sortedByName(List<ParsedSchema.ForeignKey> foreignKeys)
    {
        return foreignKeys.stream().sorted((a, b) -> a.name().compareTo(b.name())).toList();
    }
}
