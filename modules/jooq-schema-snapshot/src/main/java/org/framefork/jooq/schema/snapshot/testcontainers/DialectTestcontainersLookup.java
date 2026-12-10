package org.framefork.jooq.schema.snapshot.testcontainers;

import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;

/** Finds {@link DialectTestcontainers} on the classpath through {@link ServiceLoader}, as {@link org.framefork.jooq.schema.snapshot.SnapshotDialects} finds dialects. */
public final class DialectTestcontainersLookup
{

    private DialectTestcontainersLookup()
    {
    }

    /** The container factory of this dialect, from the thread's context class loader, or from this class's loader when there is none. */
    public static DialectTestcontainers find(String dialectId)
    {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        return find(dialectId, context != null ? context : DialectTestcontainersLookup.class.getClassLoader());
    }

    /**
     * The container factory of this dialect among those {@code classLoader} sees.
     *
     * @throws IllegalArgumentException when no factory serves the dialect; the message lists the dialects served
     * @throws IllegalStateException when two factories serve the dialect
     */
    public static DialectTestcontainers find(String dialectId, ClassLoader classLoader)
    {
        Map<String, DialectTestcontainers> factories = all(classLoader);
        DialectTestcontainers factory = factories.get(dialectId);
        if (factory == null) {
            throw new IllegalArgumentException("No Testcontainers support for the jOOQ schema snapshot dialect '" + dialectId + "' on the classpath; "
                + (factories.isEmpty() ? "there is none" : "found it for " + String.join(", ", factories.keySet()))
                + ". It comes with the dialect's artifact, such as org.framefork:jooq-schema-snapshot-" + dialectId + ", which needs Testcontainers next to it.");
        }
        return factory;
    }

    /**
     * Every container factory {@code classLoader} sees, by dialect id.
     *
     * @throws IllegalStateException when two factories serve the same dialect
     */
    public static Map<String, DialectTestcontainers> all(ClassLoader classLoader)
    {
        Map<String, DialectTestcontainers> result = new TreeMap<>();
        for (DialectTestcontainers factory : ServiceLoader.load(DialectTestcontainers.class, classLoader)) {
            DialectTestcontainers previous = result.putIfAbsent(factory.dialectId(), factory);
            if (previous != null && previous.getClass() != factory.getClass()) {
                throw new IllegalStateException("Two Testcontainers factories serve the jOOQ schema snapshot dialect '" + factory.dialectId() + "': "
                    + String.join(" and ", List.of(previous.getClass().getName(), factory.getClass().getName())));
            }
        }
        return result;
    }

}
