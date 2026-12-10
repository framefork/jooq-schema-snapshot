package org.framefork.jooq.schema.snapshot;

import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;

/** Finds {@link SnapshotDialect}s on the classpath through {@link ServiceLoader}. */
public final class SnapshotDialects
{

    private SnapshotDialects()
    {
    }

    /** The dialect of this id, from the thread's context class loader, or from this class's loader when there is none. */
    public static SnapshotDialect find(String id)
    {
        return find(id, defaultClassLoader());
    }

    /**
     * The dialect of this id among the dialects {@code classLoader} sees.
     *
     * @throws IllegalArgumentException when no dialect has this id; the message lists the ids found
     * @throws IllegalStateException when two dialects claim the id
     */
    public static SnapshotDialect find(String id, ClassLoader classLoader)
    {
        Map<String, SnapshotDialect> dialects = all(classLoader);
        SnapshotDialect dialect = dialects.get(id);
        if (dialect == null) {
            throw new IllegalArgumentException("No jOOQ schema snapshot dialect '" + id + "' on the classpath; "
                + (dialects.isEmpty() ? "there is none" : "found " + String.join(", ", dialects.keySet()))
                + ". A dialect comes in its own artifact, such as org.framefork:jooq-schema-snapshot-" + id + ".");
        }
        return dialect;
    }

    /**
     * Every dialect {@code classLoader} sees, by id.
     *
     * @throws IllegalStateException when two dialects claim the same id
     */
    public static Map<String, SnapshotDialect> all(ClassLoader classLoader)
    {
        Map<String, SnapshotDialect> result = new TreeMap<>();
        for (SnapshotDialect dialect : ServiceLoader.load(SnapshotDialect.class, classLoader)) {
            SnapshotDialect previous = result.putIfAbsent(dialect.id(), dialect);
            if (previous != null && previous.getClass() != dialect.getClass()) {
                throw new IllegalStateException("Two jOOQ schema snapshot dialects claim the id '" + dialect.id() + "': "
                    + String.join(" and ", List.of(previous.getClass().getName(), dialect.getClass().getName())));
            }
        }
        return result;
    }

    private static ClassLoader defaultClassLoader()
    {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        return context != null ? context : SnapshotDialects.class.getClassLoader();
    }

}
