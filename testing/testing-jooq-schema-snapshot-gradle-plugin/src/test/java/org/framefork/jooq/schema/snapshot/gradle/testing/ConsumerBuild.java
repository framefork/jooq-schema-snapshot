package org.framefork.jooq.schema.snapshot.gradle.testing;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;

/**
 * A consumer build under test: a project directory with a settings file that resolves the plugin from the hermetic TestKit repository by its marker,
 * exactly as a consumer resolves it from Maven Central, and with that repository plus Maven Central for its dependencies.
 */
final class ConsumerBuild
{

    static final String REPOSITORY = Objects.requireNonNull(System.getProperty("testkit.repository"), "testkit.repository");
    static final String PLUGIN_VERSION = Objects.requireNonNull(System.getProperty("testkit.pluginVersion"), "testkit.pluginVersion");
    static final String JOOQ_VERSION = Objects.requireNonNull(System.getProperty("testkit.jooqVersion"), "testkit.jooqVersion");
    private static final Path TESTKIT_DIR = Path.of(Objects.requireNonNull(System.getProperty("testkit.dir"), "testkit.dir"));
    private static final Path GRADLE_HOME = Path.of(Objects.requireNonNull(System.getProperty("testkit.gradleHome"), "testkit.gradleHome"));

    /**
     * The URL of a mirror that the builds under test ask before Maven Central, for CI, where Maven Central answers some requests with 429. Unset or empty,
     * there is no mirror. The builds run in a Gradle user home of their own, so a mirror from an init script in {@code ~/.gradle/init.d} does not reach them.
     */
    private static final String CENTRAL_MIRROR_URL = Objects.requireNonNullElse(System.getenv("FRAMEFORK_MAVEN_CENTRAL_MIRROR_URL"), "");

    /** The MySQL image of the suite, pinned like the drift suite's. */
    static final String MYSQL_IMAGE = "mysql:8.4.10";

    /** The PostgreSQL image of the suite, pinned like the drift suite's. */
    static final String POSTGRES_IMAGE = "postgres:18.7";

    final Path dir;
    private final Map<String, String> environment = new HashMap<>();

    ConsumerBuild(Path dir)
    {
        this.dir = dir;
    }

    /** The repositories block of the settings' pluginManagement and of every build script. */
    static String repositories()
    {
        return """
                maven { url = uri("%s") }
            """.formatted(Path.of(REPOSITORY).toUri()) + mavenCentral();
    }

    /** Maven Central for a repositories block, after its mirror if the environment names one. */
    static String mavenCentral()
    {
        if (CENTRAL_MIRROR_URL.isEmpty()) {
            return "    mavenCentral()\n";
        }
        // Without allowInsecureContinueWhenDisabled, a repository that answers with an error, such as 429, fails the build before Gradle asks the next one.
        return """
                maven {
                    url = uri("%s")
                    mavenContent { releasesOnly() }
                    content { excludeGroupAndSubgroups("org.framefork.build") }
                    allowInsecureContinueWhenDisabled = true
                }
                mavenCentral { allowInsecureContinueWhenDisabled = true }
            """.formatted(CENTRAL_MIRROR_URL);
    }

    private static String gradlePluginPortal()
    {
        // The portal redirects to Maven Central for what it does not hold, so Maven Central's errors come from it too.
        return CENTRAL_MIRROR_URL.isEmpty()
            ? "        gradlePluginPortal()\n"
            : "        gradlePluginPortal { (this as MavenArtifactRepository).allowInsecureContinueWhenDisabled = true }\n";
    }

    /** The TestKit daemons' memory: every jOOQ version a test runs gets an isolated worker class loader of its own. */
    static final String GRADLE_PROPERTIES = "org.gradle.jvmargs=-Xmx1g -XX:MaxMetaspaceSize=1g\n";

    /** A settings file that resolves the plugin from the TestKit repository, plus {@code extra}, and the daemon's memory settings. */
    ConsumerBuild settings(String extra)
    {
        write("gradle.properties", GRADLE_PROPERTIES);
        return write("settings.gradle.kts", """
            pluginManagement {
                repositories {
            %s%s    }
            }

            rootProject.name = "consumer"
            %s
            """.formatted(repositories(), gradlePluginPortal(), extra));
    }

    /** A {@code java-library} build script with the plugin, jOOQ at {@code jooqVersion}, and {@code body} after it. */
    ConsumerBuild buildScript(String jooqVersion, String body)
    {
        return write("build.gradle.kts", """
            plugins {
                `java-library`
                id("org.framefork.jooq-schema-snapshot") version "%s"
            }

            group = "com.example"

            repositories {
            %s}

            dependencies {
                api("org.jooq:jooq:%s")
            }

            %s
            """.formatted(PLUGIN_VERSION, repositories(), jooqVersion, body));
    }

    ConsumerBuild write(String relativePath, String content)
    {
        try {
            Path file = dir.resolve(relativePath);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    /** Copies a test resource under {@code /consumer/} to the relative path. */
    ConsumerBuild copy(String resource, String relativePath)
    {
        return write(relativePath, resource(resource));
    }

    /** The content of a test resource under {@code /consumer/}. */
    static String resource(String resource)
    {
        try (InputStream in = Objects.requireNonNull(ConsumerBuild.class.getResourceAsStream("/consumer/" + resource), resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Copies the drift-dialect fixture project, which the drift tests add to the worker classpath. */
    ConsumerBuild copyDriftDialect()
    {
        for (String file : List.of(
            "src/main/java/com/example/drift/ModelDriftDialect.java",
            "src/main/java/com/example/drift/JavaDriftDialect.java",
            "src/main/java/com/example/drift/NoEnumsSnapshotDatabase.java",
            "src/main/java/com/example/drift/ExportedModelDialect.java",
            "src/main/java/com/example/drift/ExportedModelDriftDialect.java",
            "src/main/java/com/example/drift/ExportedModelTestcontainers.java",
            "src/main/java/com/example/drift/ExportedModelDriftTestcontainers.java",
            "src/main/java/com/example/drift/ModelDriftTestcontainers.java",
            "src/main/java/com/example/drift/ViewDialects.java",
            "src/main/java/com/example/drift/ViewDialectsTestcontainers.java",
            "src/main/java/com/example/drift/JavaDriftTestcontainers.java",
            "src/main/resources/META-INF/services/org.framefork.jooq.schema.snapshot.SnapshotDialect",
            "src/main/resources/META-INF/services/org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers")) {
            copy("drift-dialect/" + file, "drift-dialect/" + file);
        }
        return write("drift-dialect/build.gradle.kts", """
            plugins {
                `java-library`
            }

            repositories {
            %s}

            dependencies {
                implementation("org.framefork:jooq-schema-snapshot-mysql:%s")
                compileOnly("org.testcontainers:testcontainers-mysql:2.0.5")
            }
            """.formatted(repositories(), PLUGIN_VERSION));
    }

    String read(String relativePath)
    {
        try {
            return Files.readString(dir.resolve(relativePath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    boolean exists(String relativePath)
    {
        return Files.exists(dir.resolve(relativePath));
    }

    /** Runs the build with this environment variable on top of the test's own environment. */
    ConsumerBuild environment(String name, String value)
    {
        if (environment.isEmpty()) {
            environment.putAll(System.getenv());
        }
        environment.put(name, value);
        return this;
    }

    BuildResult build(String... arguments)
    {
        return runner(arguments).build();
    }

    BuildResult buildAndFail(String... arguments)
    {
        return runner(arguments).buildAndFail();
    }

    /**
     * Runs the build as a user does, with the Gradle that runs this test in a process of its own, and without the daemon, so no process is left. Shares
     * the Gradle user home of the TestKit builds, so what they downloaded is not downloaded again.
     */
    ProcessResult buildInProcessOfItsOwn(String... arguments) throws IOException, InterruptedException
    {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        List<String> command = new ArrayList<>(List.of(GRADLE_HOME.resolve(windows ? "bin/gradle.bat" : "bin/gradle").toString(), "--no-daemon", "--gradle-user-home", TESTKIT_DIR.toString()));
        command.addAll(List.of(arguments));
        Path output = dir.resolve("process-output.txt");
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().putAll(environment);
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        Process process = builder.start();
        try {
            if (!process.waitFor(5, TimeUnit.MINUTES)) {
                throw new IllegalStateException("The build did not end:\n" + Files.readString(output));
            }
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
        return new ProcessResult(process.exitValue(), Files.readString(output));
    }

    /** What a build in a process of its own ended with. */
    record ProcessResult(int exitCode, String output)
    {
    }

    private GradleRunner runner(String... arguments)
    {
        List<String> all = new ArrayList<>(List.of(arguments));
        all.add("--stacktrace");
        GradleRunner runner = GradleRunner.create()
            .withProjectDir(dir.toFile())
            .withTestKitDir(TESTKIT_DIR.toFile())
            .withArguments(all)
            .forwardOutput();
        if (!environment.isEmpty()) {
            runner.withEnvironment(environment);
        }
        return runner;
    }

}
