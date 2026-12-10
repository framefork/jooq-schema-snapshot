package org.jooq.meta.xml;

import java.sql.SQLException;
import java.util.List;
import org.jooq.meta.DefaultRelations;
import org.jooq.meta.IndexDefinition;
import org.jooq.meta.PackageDefinition;
import org.jooq.meta.RoutineDefinition;
import org.jooq.meta.SchemaDefinition;
import org.jooq.meta.SequenceDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.meta.UDTDefinition;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * An {@link XMLDatabase} that takes its information_schema model from {@link #loadInformationSchema()} in memory, instead of reading an
 * {@code xmlFile}. It is part of jooq-schema-snapshot, not of jOOQ.
 *
 * <p>{@code XMLDatabase} keeps its model in the package-private field {@code info} and loads it from the {@code xmlFile} property only while that field
 * is {@code null}. Overriding the protected {@code get*0()} methods alone is not enough, because jOOQ's {@code XML*Definition} classes read columns,
 * attributes and parameters through final package-private helpers of {@code XMLDatabase} that read the field. So this class lives in jOOQ's package
 * and sets the field before the first protected entry point that reads it runs; with the field set, no file is read and no {@code xmlFile} is needed.
 *
 * <p>The cost is a split package: this jar puts a class into a package jooq-meta owns. That works on the classpath, where jOOQ's code generator runs,
 * with this class and jooq-meta loaded by the same class loader. It does not work on the module path. If a jOOQ release renames the field, this class
 * fails to compile against it, rather than failing at runtime.
 */
@NullMarked
public abstract class FrameforkInMemoryXMLDatabase extends XMLDatabase
{

    /** The first failure of {@link #loadInformationSchema()}, thrown again on every later access to the model. */
    private @Nullable RuntimeException loadFailure;

    /** The model to generate from. Called once, before the first read of the model; the database's properties are available. */
    protected abstract InformationSchema loadInformationSchema();

    /**
     * The model, loaded on first use. Dialect subclasses build their enums and domains from it, in {@code getEnums0()} and {@code getDomains0()}.
     *
     * @throws RuntimeException the failure of {@link #loadInformationSchema()}, on this and every later call
     */
    protected final InformationSchema informationSchema()
    {
        ensureLoaded();
        return info;
    }

    /**
     * Sets the model before {@code XMLDatabase} reads it. A failed load is remembered and thrown again: with jOOQ's {@code onError} set to log
     * instead of fail, the generation goes on, and the next access must report the same failure, not {@code XMLDatabase}'s own
     * "Must provide an xmlFile property".
     */
    private void ensureLoaded()
    {
        if (loadFailure != null) {
            throw loadFailure;
        }
        if (info == null) {
            try {
                info = loadInformationSchema();
            } catch (RuntimeException e) {
                loadFailure = e;
                throw e;
            }
        }
    }

    @Override
    protected List<IndexDefinition> getIndexes0() throws SQLException
    {
        ensureLoaded();
        return super.getIndexes0();
    }

    @Override
    protected void loadPrimaryKeys(DefaultRelations relations)
    {
        ensureLoaded();
        super.loadPrimaryKeys(relations);
    }

    @Override
    protected void loadUniqueKeys(DefaultRelations relations)
    {
        ensureLoaded();
        super.loadUniqueKeys(relations);
    }

    @Override
    protected void loadForeignKeys(DefaultRelations relations)
    {
        ensureLoaded();
        super.loadForeignKeys(relations);
    }

    @Override
    protected void loadCheckConstraints(DefaultRelations relations)
    {
        ensureLoaded();
        super.loadCheckConstraints(relations);
    }

    @Override
    protected List<SchemaDefinition> getSchemata0()
    {
        ensureLoaded();
        return super.getSchemata0();
    }

    @Override
    protected List<SequenceDefinition> getSequences0()
    {
        ensureLoaded();
        return super.getSequences0();
    }

    @Override
    protected List<TableDefinition> getTables0()
    {
        ensureLoaded();
        return super.getTables0();
    }

    @Override
    protected List<UDTDefinition> getUDTs0()
    {
        ensureLoaded();
        return super.getUDTs0();
    }

    @Override
    protected List<RoutineDefinition> getRoutines0()
    {
        ensureLoaded();
        return super.getRoutines0();
    }

    @Override
    protected List<PackageDefinition> getPackages0()
    {
        ensureLoaded();
        return super.getPackages0();
    }

}
