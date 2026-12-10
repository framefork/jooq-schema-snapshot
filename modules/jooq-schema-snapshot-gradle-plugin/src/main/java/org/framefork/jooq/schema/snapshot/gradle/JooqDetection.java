package org.framefork.jooq.schema.snapshot.gradle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.ModuleVersionIdentifier;
import org.gradle.api.artifacts.result.DependencyResult;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.jspecify.annotations.Nullable;

/**
 * The jOOQ the generated code compiles against: the one {@code jooq} module of an {@code org.jooq} group (the open-source edition, or a commercial
 * edition's group) in a resolved {@code compileClasspath}.
 *
 * @param group the module's group, {@code org.jooq} when none was found
 * @param version the module's version, {@code null} when none was found
 * @param description names where it was looked for, in messages
 */
record JooqDetection(String group, @Nullable String version, String description)
{

    static final String DEFAULT_GROUP = "org.jooq";

    /** Walks the resolved graph from its root. */
    static JooqDetection detect(ResolvedComponentResult root, String description)
    {
        List<Module> modules = new ArrayList<>();
        Deque<ResolvedComponentResult> queue = new ArrayDeque<>();
        Set<ResolvedComponentResult> seen = new HashSet<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            ResolvedComponentResult component = queue.poll();
            if (!seen.add(component)) {
                continue;
            }
            ModuleVersionIdentifier module = component.getModuleVersion();
            if (module != null) {
                modules.add(new Module(module.getGroup(), module.getName(), module.getVersion()));
            }
            for (DependencyResult dependency : component.getDependencies()) {
                if (dependency instanceof ResolvedDependencyResult resolved) {
                    queue.add(resolved.getSelected());
                }
            }
        }
        return detect(modules, description);
    }

    /**
     * The one {@code jooq} module of a jOOQ group among the modules.
     *
     * @throws GradleException when there are several
     */
    static JooqDetection detect(Collection<Module> modules, String description)
    {
        Set<Module> found = new TreeSet<>(Comparator.comparing(Module::toString));
        for (Module module : modules) {
            if ("jooq".equals(module.name()) && isJooqGroup(module.group())) {
                found.add(module);
            }
        }
        if (found.size() > 1) {
            throw new GradleException("jooqSchemaSnapshot found several jOOQ runtimes on " + description + ": "
                + String.join(", ", found.stream().map(Module::toString).toList()) + ". Set jooqSchemaSnapshot { jooqGroup } and { jooqVersion }.");
        }
        if (found.isEmpty()) {
            return new JooqDetection(DEFAULT_GROUP, null, description);
        }
        Module jooq = found.iterator().next();
        return new JooqDetection(jooq.group(), jooq.version(), description);
    }

    /** The version, or a failure that says how to provide it. */
    String requireVersion()
    {
        String detected = version;
        if (detected == null) {
            throw new GradleException("jooqSchemaSnapshot found no org.jooq:jooq on " + description + ". Add the jOOQ the generated code compiles against,"
                + " such as api(\"org.jooq:jooq\"), or set jooqSchemaSnapshot { jooqVersion }.");
        }
        return detected;
    }

    /** A resolved module, {@code group:name:version}. */
    record Module(String group, String name, String version)
    {

        @Override
        public String toString()
        {
            return group + ":" + name + ":" + version;
        }

    }

    /** {@code org.jooq} and the groups of jOOQ's commercial editions. */
    static boolean isJooqGroup(String group)
    {
        return group.equals("org.jooq") || group.equals("org.jooq.pro") || group.startsWith("org.jooq.pro-java-") || group.startsWith("org.jooq.trial");
    }

}
