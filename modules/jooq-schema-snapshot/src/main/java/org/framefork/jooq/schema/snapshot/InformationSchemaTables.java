package org.framefork.jooq.schema.snapshot;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.jooq.util.jaxb.tools.MiniJAXB;
import org.jooq.util.xml.jaxb.CheckConstraint;
import org.jooq.util.xml.jaxb.DomainConstraint;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Parameter;
import org.jooq.util.xml.jaxb.Routine;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableConstraint;
import org.jooq.util.xml.jaxb.TableConstraintType;

/**
 * Splits a jOOQ information_schema model into one model per table or view, so two models of the same schema, such as a {@link SnapshotReader}'s and
 * a live {@code XMLGenerator} export, can be compared table by table and a difference named by its table.
 *
 * <p>Objects that belong to no table go into parts of their own, keyed by the constants of this class, one part per kind of object. A part is
 * present only when the model holds such objects, so a model without them splits into the table parts and {@link #SCHEMATA} only.
 */
public final class InformationSchemaTables
{

    /** The key of the part that holds the catalogs and schemata. Always present. */
    public static final String SCHEMATA = "_schemata";

    /** The key of the part that holds the sequences. */
    public static final String SEQUENCES = "_sequences";

    /** The key of the part that holds the user-defined types, their attributes and their direct supertypes. */
    public static final String TYPES = "_types";

    /** The key of the part that holds the domains, their constraints and the check constraints of those. */
    public static final String DOMAINS = "_domains";

    /** The key of the part that holds the element types of array columns and parameters. */
    public static final String ELEMENT_TYPES = "_element_types";

    /**
     * The key of the part that holds the functions and procedures with their parameters, ordered by specific schema and specific name, so the order in
     * which a database lists overloads is no difference.
     */
    public static final String ROUTINES = "_routines";

    /** The key of the part that holds the triggers. */
    public static final String TRIGGERS = "_triggers";

    /** The key of the part that holds the synonyms. */
    public static final String SYNONYMS = "_synonyms";

    private static final Comparator<String> NULLS_FIRST = Comparator.nullsFirst(Comparator.naturalOrder());

    private InformationSchemaTables()
    {
    }

    /**
     * One model per table or view, keyed {@code <schema>.<table>}, with its columns, constraints, indexes and view definition, plus {@link #SCHEMATA}
     * and a part for each other kind of object the model holds.
     *
     * <p>What belongs to no part is left out: check constraints, referential constraints, key and index column usages whose table or domain is not in
     * the model. A dialect whose snapshot covers more of these has to add a part for them here first.
     *
     * <p>Check constraints are matched to their owner by schema and constraint name. A database that allows a table's check constraint and a domain's
     * check constraint of the same name in one schema (PostgreSQL does) gets both check constraints of that name in both the table's part and
     * {@link #DOMAINS}. A comparison still finds every difference, since both sides are split the same way, but it names it in both parts. A dialect
     * with such a database should match check constraints by more than their name before it relies on the part names.
     */
    public static SortedMap<String, InformationSchema> byTable(InformationSchema info)
    {
        SortedMap<String, InformationSchema> result = new TreeMap<>();
        for (Table table : info.getTables()) {
            String schema = table.getTableSchema();
            String name = table.getTableName();
            // Foreign key and check constraints are listed by constraint name; their table comes from the table constraint.
            List<TableConstraint> constraints = info.getTableConstraints().stream().filter(c -> is(schema, name, c.getTableSchema(), c.getTableName())).toList();
            List<String> ownedConstraints = constraints.stream()
                .filter(c -> c.getConstraintType() == TableConstraintType.FOREIGN_KEY || c.getConstraintType() == TableConstraintType.CHECK)
                .map(TableConstraint::getConstraintName)
                .toList();
            InformationSchema part = new InformationSchema();
            part.getTables().add(table);
            part.getViews().addAll(info.getViews().stream().filter(v -> is(schema, name, v.getTableSchema(), v.getTableName())).toList());
            part.getColumns().addAll(info.getColumns().stream().filter(c -> is(schema, name, c.getTableSchema(), c.getTableName())).toList());
            part.getTableConstraints().addAll(constraints);
            part.getKeyColumnUsages().addAll(info.getKeyColumnUsages().stream().filter(k -> is(schema, name, k.getTableSchema(), k.getTableName())).toList());
            part.getReferentialConstraints().addAll(info.getReferentialConstraints().stream()
                .filter(r -> Objects.equals(r.getConstraintSchema(), schema) && ownedConstraints.contains(r.getConstraintName())).toList());
            part.getCheckConstraints().addAll(info.getCheckConstraints().stream()
                .filter(c -> Objects.equals(c.getConstraintSchema(), schema) && ownedConstraints.contains(c.getConstraintName())).toList());
            part.getIndexes().addAll(info.getIndexes().stream().filter(i -> is(schema, name, i.getTableSchema(), i.getTableName())).toList());
            part.getIndexColumnUsages().addAll(info.getIndexColumnUsages().stream().filter(i -> is(schema, name, i.getTableSchema(), i.getTableName())).toList());
            result.put(schema + "." + name, part);
        }

        InformationSchema schemata = new InformationSchema();
        schemata.getCatalogs().addAll(info.getCatalogs());
        schemata.getSchemata().addAll(info.getSchemata());
        result.put(SCHEMATA, schemata);

        if (!info.getSequences().isEmpty()) {
            InformationSchema sequences = new InformationSchema();
            sequences.getSequences().addAll(info.getSequences());
            result.put(SEQUENCES, sequences);
        }
        if (!info.getUserDefinedTypes().isEmpty() || !info.getAttributes().isEmpty() || !info.getDirectSupertypes().isEmpty()) {
            InformationSchema types = new InformationSchema();
            types.getUserDefinedTypes().addAll(info.getUserDefinedTypes());
            types.getAttributes().addAll(info.getAttributes());
            types.getDirectSupertypes().addAll(info.getDirectSupertypes());
            result.put(TYPES, types);
        }
        if (!info.getDomains().isEmpty() || !info.getDomainConstraints().isEmpty()) {
            InformationSchema domains = new InformationSchema();
            domains.getDomains().addAll(info.getDomains());
            domains.getDomainConstraints().addAll(info.getDomainConstraints());
            domains.getCheckConstraints().addAll(info.getCheckConstraints().stream().filter(c -> isDomainConstraint(c, info.getDomainConstraints())).toList());
            result.put(DOMAINS, domains);
        }
        if (!info.getElementTypes().isEmpty()) {
            InformationSchema elementTypes = new InformationSchema();
            elementTypes.getElementTypes().addAll(info.getElementTypes());
            result.put(ELEMENT_TYPES, elementTypes);
        }
        if (!info.getRoutines().isEmpty() || !info.getParameters().isEmpty()) {
            InformationSchema routines = new InformationSchema();
            routines.getRoutines().addAll(info.getRoutines().stream()
                .sorted(Comparator.comparing(Routine::getSpecificSchema, NULLS_FIRST).thenComparing(Routine::getSpecificName, NULLS_FIRST)).toList());
            routines.getParameters().addAll(info.getParameters().stream()
                .sorted(Comparator.comparing(Parameter::getSpecificSchema, NULLS_FIRST).thenComparing(Parameter::getSpecificName, NULLS_FIRST)
                    .thenComparingInt(Parameter::getOrdinalPosition)).toList());
            result.put(ROUTINES, routines);
        }
        if (!info.getTriggers().isEmpty()) {
            InformationSchema triggers = new InformationSchema();
            triggers.getTriggers().addAll(info.getTriggers());
            result.put(TRIGGERS, triggers);
        }
        if (!info.getSynonyms().isEmpty()) {
            InformationSchema synonyms = new InformationSchema();
            synonyms.getSynonyms().addAll(info.getSynonyms());
            result.put(SYNONYMS, synonyms);
        }
        return result;
    }

    /** {@link #byTable} with every part marshalled to jOOQ's XML, the form to compare or to write next to each other for a diff. */
    public static SortedMap<String, String> byTableXml(InformationSchema info)
    {
        SortedMap<String, String> result = new TreeMap<>();
        byTable(info).forEach((key, part) -> result.put(key, MiniJAXB.marshal(part)));
        return result;
    }

    private static boolean is(String schema, String name, String otherSchema, String otherName)
    {
        return schema.equals(otherSchema) && name.equals(otherName);
    }

    private static boolean isDomainConstraint(CheckConstraint check, List<DomainConstraint> domainConstraints)
    {
        return domainConstraints.stream().anyMatch(d -> Objects.equals(d.getConstraintSchema(), check.getConstraintSchema()) && Objects.equals(d.getConstraintName(), check.getConstraintName()));
    }

}
