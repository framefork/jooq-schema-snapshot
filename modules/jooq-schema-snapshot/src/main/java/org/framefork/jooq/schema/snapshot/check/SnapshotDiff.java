package org.framefork.jooq.schema.snapshot.check;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;

/**
 * How a committed snapshot differs from a fresh dump, object by object: the stale-snapshot check. Objects are named {@code <schema>.<name>}, through
 * the dialect reader's {@link SnapshotReader#statements} splitter, and compared with their comment lines. An object with several statements, such as
 * a table followed by its indexes or comments, is compared as all of them together.
 *
 * @param changed objects in both files whose statements differ
 * @param missing objects the fresh dump has and the committed file lacks
 * @param removed objects the committed file has and the fresh dump no longer produces
 */
public record SnapshotDiff(List<String> changed, List<String> missing, List<String> removed)
{

    public SnapshotDiff
    {
        changed = List.copyOf(changed);
        missing = List.copyOf(missing);
        removed = List.copyOf(removed);
    }

    /**
     * Compares the committed file with the fresh dump.
     *
     * @param fileName names the files in the reader's errors
     * @return empty when the files are identical; otherwise the objects that differ, none when only the order or the spacing does. A file the reader
     *     cannot split counts as one changed object, {@code (the whole file: <the reader's error>)}.
     */
    public static Optional<SnapshotDiff> compare(SnapshotReader reader, String fileName, String committed, String expected)
    {
        if (committed.equals(expected)) {
            return Optional.empty();
        }
        Map<String, String> committedObjects = objects(reader, fileName, committed);
        Map<String, String> expectedObjects = objects(reader, fileName, expected);
        TreeSet<String> changed = new TreeSet<>();
        TreeSet<String> missing = new TreeSet<>();
        TreeSet<String> removed = new TreeSet<>();
        expectedObjects.forEach((name, text) -> {
            if (!committedObjects.containsKey(name)) {
                missing.add(name);
            } else if (!Objects.equals(committedObjects.get(name), text)) {
                changed.add(name);
            }
        });
        committedObjects.keySet().stream().filter(name -> !expectedObjects.containsKey(name)).forEach(removed::add);
        return Optional.of(new SnapshotDiff(List.copyOf(changed), List.copyOf(missing), List.copyOf(removed)));
    }

    /** Whether the files hold the same objects with the same statements, in another order or with other spacing between them. */
    public boolean reorderedOnly()
    {
        return changed.isEmpty() && missing.isEmpty() && removed.isEmpty();
    }

    /** The file's statements by qualified name, the texts of one name joined in file order; a file the reader cannot split is one object. */
    private static Map<String, String> objects(SnapshotReader reader, String fileName, String content)
    {
        Map<String, String> result = new LinkedHashMap<>();
        try {
            for (SnapshotStatement statement : reader.statements(fileName, content)) {
                result.merge(statement.qualifiedName(), statement.text(), (earlier, later) -> earlier + "\n" + later);
            }
        } catch (SnapshotException e) {
            result.clear();
            result.put("(the whole file: " + e.getMessage() + ")", content);
        }
        return result;
    }

}
