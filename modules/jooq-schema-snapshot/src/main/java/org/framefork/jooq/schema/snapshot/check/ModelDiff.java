package org.framefork.jooq.schema.snapshot.check;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.framefork.jooq.schema.snapshot.InformationSchemaTables;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * How a reader's model differs from jOOQ's model of the live database, part by part as {@link InformationSchemaTables} splits them: the model half of
 * the reader drift check.
 *
 * @param differentParts the keys of the parts that differ or exist on one side only, sorted
 * @param readerXml the reader's side of every differing part it has, as jOOQ's XML
 * @param liveXml the live side of every differing part it has, as jOOQ's XML
 */
public record ModelDiff(List<String> differentParts, SortedMap<String, String> readerXml, SortedMap<String, String> liveXml)
{

    /** The directory under {@link #write}'s target with the reader's side. */
    public static final String READER = "reader";

    /** The directory under {@link #write}'s target with the live side. */
    public static final String LIVE = "live";

    public ModelDiff
    {
        differentParts = List.copyOf(differentParts);
        readerXml = Collections.unmodifiableSortedMap(new TreeMap<>(readerXml));
        liveXml = Collections.unmodifiableSortedMap(new TreeMap<>(liveXml));
    }

    /** Compares the two models part by part. */
    public static ModelDiff compare(InformationSchema reader, InformationSchema live)
    {
        SortedMap<String, String> readerParts = InformationSchemaTables.byTableXml(reader);
        SortedMap<String, String> liveParts = InformationSchemaTables.byTableXml(live);
        TreeSet<String> keys = new TreeSet<>(readerParts.keySet());
        keys.addAll(liveParts.keySet());
        List<String> different = keys.stream().filter(key -> !Objects.equals(readerParts.get(key), liveParts.get(key))).toList();
        SortedMap<String, String> readerXml = new TreeMap<>();
        SortedMap<String, String> liveXml = new TreeMap<>();
        for (String key : different) {
            String readerPart = readerParts.get(key);
            if (readerPart != null) {
                readerXml.put(key, readerPart);
            }
            String livePart = liveParts.get(key);
            if (livePart != null) {
                liveXml.put(key, livePart);
            }
        }
        return new ModelDiff(different, readerXml, liveXml);
    }

    public boolean isEmpty()
    {
        return differentParts.isEmpty();
    }

    /** Writes both sides of every differing part, as {@code <directory>/reader/<key>.xml} and {@code <directory>/live/<key>.xml}. */
    public void write(Path directory) throws IOException
    {
        write(directory.resolve(READER), readerXml);
        write(directory.resolve(LIVE), liveXml);
    }

    private static void write(Path directory, SortedMap<String, String> parts) throws IOException
    {
        if (parts.isEmpty()) {
            return;
        }
        Files.createDirectories(directory);
        for (var part : parts.entrySet()) {
            Files.writeString(directory.resolve(part.getKey() + ".xml"), part.getValue(), StandardCharsets.UTF_8);
        }
    }

}
