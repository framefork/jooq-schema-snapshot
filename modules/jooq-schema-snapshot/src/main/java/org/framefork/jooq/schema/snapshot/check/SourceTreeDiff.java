package org.framefork.jooq.schema.snapshot.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Compares two generated source trees file by file: the Java half of the reader drift check. */
public final class SourceTreeDiff
{

    private SourceTreeDiff()
    {
    }

    /**
     * The files that differ between the two trees, or exist in only one of them.
     *
     * @param left a directory, or a path that does not exist, which counts as an empty tree
     * @param right a directory, or a path that does not exist, which counts as an empty tree
     * @return the paths relative to the trees, with {@code /} as the separator, sorted
     */
    public static List<String> compare(Path left, Path right) throws IOException
    {
        Set<String> leftFiles = relativeFiles(left);
        Set<String> rightFiles = relativeFiles(right);
        TreeSet<String> all = new TreeSet<>(leftFiles);
        all.addAll(rightFiles);
        TreeSet<String> different = new TreeSet<>();
        for (String file : all) {
            if (!leftFiles.contains(file) || !rightFiles.contains(file) || Files.mismatch(left.resolve(file), right.resolve(file)) != -1) {
                different.add(file);
            }
        }
        return List.copyOf(different);
    }

    private static Set<String> relativeFiles(Path directory) throws IOException
    {
        if (!Files.isDirectory(directory)) {
            return Set.of();
        }
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile)
                .map(file -> directory.relativize(file).toString().replace(directory.getFileSystem().getSeparator(), "/"))
                .collect(Collectors.toSet());
        }
    }

}
