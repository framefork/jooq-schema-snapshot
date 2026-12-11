package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.gradle.api.GradleException;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.reader.UnicodeReader;

/**
 * Reads {@code spring.flyway.locations} from one Spring Boot configuration file, as Spring Boot does: keys nested or dotted, in any case and with
 * dashes; a list, indexed keys or a comma-separated string; several documents in a file, the last one winning. Anything that Spring takes from
 * elsewhere, such as an imported file, a profile or the environment, is not read.
 *
 * <p>The file can hold secrets, and a build log is no place for them. So no error shows anything of the file except the key and the value of the
 * locations, and a parser's exception is never a cause, because its message quotes the file.
 */
final class SpringConfigFile
{

    private static final String LOCATIONS = "spring.flyway.locations";
    private static final Pattern INDEXED_LOCATION = Pattern.compile(Pattern.quote(LOCATIONS) + "\\[(\\d{1,9})]");

    private SpringConfigFile()
    {
    }

    /**
     * The locations as written in the file, empty when it sets none.
     *
     * @param warnings gets a message when a document that applies only under a condition sets locations, which are then ignored
     */
    static List<String> flywayLocations(Path file, Consumer<String> warnings) throws IOException
    {
        List<String> locations = List.of();
        for (Map<String, String> document : documents(file)) {
            if (document.keySet().stream().noneMatch(SpringConfigFile::isLocations)) {
                continue;
            }
            if (document.keySet().stream().anyMatch(SpringConfigFile::isCondition)) {
                warnings.accept("Ignoring " + LOCATIONS + " of a document in " + file + " that applies only under a condition, such as a profile.");
            } else {
                locations = locations(file, document);
            }
        }
        return locations;
    }

    private static boolean isLocations(String key)
    {
        return key.equals(LOCATIONS) || key.startsWith(LOCATIONS + "[") || key.startsWith(LOCATIONS + ".");
    }

    /** {@code spring.profiles} is how Spring Boot before 2.4 makes a document depend on a profile. */
    private static boolean isCondition(String key)
    {
        return key.startsWith("spring.config.activate.") || key.equals("spring.profiles") || key.startsWith("spring.profiles[");
    }

    private static List<String> locations(Path file, Map<String, String> document)
    {
        String single = null;
        TreeMap<Integer, String> indexed = new TreeMap<>();
        for (Map.Entry<String, String> property : document.entrySet()) {
            Matcher index = INDEXED_LOCATION.matcher(property.getKey());
            if (property.getKey().equals(LOCATIONS)) {
                single = property.getValue();
            } else if (index.matches()) {
                indexed.put(Integer.valueOf(index.group(1)), property.getValue());
            } else if (isLocations(property.getKey())) {
                throw new GradleException(LOCATIONS + " in " + file + " is neither a string nor a list of strings.");
            }
        }
        if (!indexed.isEmpty() && (single != null || indexed.lastKey() != indexed.size() - 1)) {
            throw new GradleException(LOCATIONS + " in " + file + (single != null ? " is both a string and a list." : " is a list with a missing index."));
        }
        List<String> locations = single != null ? List.of(single.split(",", -1)) : List.copyOf(indexed.values());
        locations = locations.stream().map(String::trim).toList();
        if (locations.contains("")) {
            throw new GradleException(LOCATIONS + " in " + file + " has an empty location.");
        }
        return locations;
    }

    /** The file's documents, each as its properties with {@link #normalized} keys. */
    private static List<Map<String, String>> documents(Path file) throws IOException
    {
        String name = String.valueOf(file.getFileName()).toLowerCase(Locale.ROOT);
        if (name.endsWith(".yml") || name.endsWith(".yaml")) {
            return yamlDocuments(file);
        }
        if (name.endsWith(".properties")) {
            return propertiesDocuments(file);
        }
        throw new GradleException("locationsFromSpringConfig names " + file + ", which is not a .yml, .yaml or .properties file.");
    }

    private static List<Map<String, String>> yamlDocuments(Path file) throws IOException
    {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        List<Map<String, String>> documents = new ArrayList<>();
        try (InputStream in = Files.newInputStream(file)) {
            for (Object document : new Yaml(new SafeConstructor(options)).loadAll(new UnicodeReader(in))) {
                if (document instanceof Map<?, ?> map) {
                    Map<String, String> properties = new LinkedHashMap<>();
                    flatten("", map, properties);
                    documents.add(properties);
                }
            }
        } catch (RuntimeException | StackOverflowError e) {
            // Any of them, because SnakeYAML also lets a NumberFormatException out, and an alias inside its own anchor never ends.
            Mark mark = e instanceof MarkedYAMLException marked ? marked.getProblemMark() : null;
            throw new GradleException("Could not read " + file + " as YAML" + (mark != null ? ": line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1) : "") + ".");
        }
        return documents;
    }

    private static void flatten(String path, @Nullable Object value, Map<String, String> properties)
    {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, nested) -> flatten(path.isEmpty() ? String.valueOf(key) : path + "." + key, nested, properties));
        } else if (value instanceof List<?> list && !list.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                flatten(path + "[" + i + "]", list.get(i), properties);
            }
        } else {
            properties.put(normalized(path), value == null || value instanceof List<?> ? "" : value.toString());
        }
    }

    private static List<Map<String, String>> propertiesDocuments(Path file) throws IOException
    {
        // The encoding of java.util.Properties, in which every file is readable.
        List<String> lines = Files.readAllLines(file, StandardCharsets.ISO_8859_1);
        if (!lines.isEmpty()) {
            // A byte order mark.
            lines.set(0, lines.get(0).replaceFirst("^\u00EF\u00BB\u00BF", ""));
        }
        List<Map<String, String>> documents = new ArrayList<>();
        StringBuilder document = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (isSeparator(lines, i)) {
                documents.add(properties(file, document.toString()));
                document.setLength(0);
            } else {
                document.append(line).append('\n');
            }
        }
        documents.add(properties(file, document.toString()));
        return documents;
    }

    /** {@code #---} or {@code !---} on a line of its own, and not next to a comment. Spring Boot differs on unusual separators, such as indented ones. */
    private static boolean isSeparator(List<String> lines, int index)
    {
        String line = lines.get(index).stripTrailing();
        if (!line.equals("#---") && !line.equals("!---")) {
            return false;
        }
        String comment = line.substring(0, 1);
        return (index == 0 || !lines.get(index - 1).startsWith(comment)) && (index == lines.size() - 1 || !lines.get(index + 1).startsWith(comment));
    }

    private static Map<String, String> properties(Path file, String document) throws IOException
    {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(document));
        } catch (IllegalArgumentException e) {
            throw new GradleException("Could not read " + file + " as a properties file.");
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        properties.forEach((key, value) -> normalized.put(normalized(key.toString()), value.toString()));
        return normalized;
    }

    /** The key in the form in which Spring Boot compares keys: lower case, without dashes and underscores. */
    private static String normalized(String key)
    {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

}
