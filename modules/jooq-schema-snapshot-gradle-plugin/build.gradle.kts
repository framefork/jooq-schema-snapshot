plugins {
    // TODO: replace these three, the POM block and the staging repository with the org.framefork.build.gradle-plugin-published convention once
    //  framefork-gradle-plugins releases it. The library-published convention cannot publish a Gradle plugin: java-gradle-plugin adds its own
    //  pluginMaven and marker publications, and the convention sets no POM on the markers, which Maven Central requires.
    id("org.framefork.build.library-internal")
    `java-gradle-plugin`
    `maven-publish`
}

project.description = "The Gradle plugin of jooq-schema-snapshot: dumps a database schema into a committed SQL snapshot, verifies it, and generates jOOQ code from it"

dependencies {
    // Nothing of these is on the plugin's runtime classpath. The work actions run in an isolated class loader with the consumer's jOOQ, the dialect
    // artifact (which brings this repository's core module), Flyway, SnakeYAML, Testcontainers and the JDBC driver, all resolved per build (jooqSchemaSnapshot*Classpath).
    compileOnly(project(":jooq-schema-snapshot"))
    compileOnly(libs.jooq.codegen)
    compileOnly(libs.testcontainers.jdbc)
    compileOnly(libs.flyway.core)
    compileOnly(libs.snakeyaml)

    // The unit tests of the pure parts (such as jOOQ detection and codegen configuration merging) run on the floor versions; the TestKit suite in
    // testing/testing-jooq-schema-snapshot-gradle-plugin covers the plugin end to end.
    testImplementation(project(":jooq-schema-snapshot"))
    testImplementation(libs.jooq.codegen)
    testImplementation(libs.snakeyaml)
    testImplementation(libs.assertj.core)
}

gradlePlugin {
    plugins {
        register("jooqSchemaSnapshot") {
            id = "org.framefork.jooq-schema-snapshot"
            implementationClass = "org.framefork.jooq.schema.snapshot.gradle.JooqSchemaSnapshotPlugin"
            displayName = "jOOQ Schema Snapshot"
            description = project.description
        }
    }
}

java {
    withJavadocJar()
    withSourcesJar()
}

// The versions the plugin adds to the worker classpath by default: its own (for the dialect artifact) and the tooling it is tested with.
val pluginProperties = tasks.register<WriteProperties>("generatePluginProperties") {
    destinationFile = layout.buildDirectory.file("generated/plugin-properties/org/framefork/jooq/schema/snapshot/gradle/jooq-schema-snapshot-plugin.properties")
    property("version", project.version.toString())
    property("flywayVersion", libs.versions.flyway.get())
    property("mysqlConnectorVersion", libs.versions.mysql.connector.j.get())
    property("postgresqlVersion", libs.versions.postgresql.get())
    property("snakeyamlVersion", libs.versions.snakeyaml.get())
    property("testcontainersVersion", libs.versions.testcontainers.get())
}

sourceSets.main {
    resources.srcDir(pluginProperties.map { layout.buildDirectory.dir("generated/plugin-properties").get() })
}

tasks.validatePlugins {
    enableStricterValidation = true
}

tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "org.framefork.jooq.schema.snapshot.gradle")
    }
}

publishing {
    // java-gradle-plugin publishes the pluginMaven publication and one marker per plugin id; Maven Central needs the full POM on each of them.
    publications.withType<MavenPublication>().configureEach {
        pom {
            name = "${project.group}:${project.name}"
            description = project.description
            url = "https://github.com/framefork/jooq-schema-snapshot"
            inceptionYear = "2024"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://spdx.org/licenses/Apache-2.0.html"
                }
            }
            organization {
                name = "Framefork"
                url = "https://github.com/framefork"
            }
            developers {
                developer {
                    id = "fprochazka"
                    name = "Filip Procházka"
                    email = "mr@fprochazka.cz"
                    url = "https://filip-prochazka.com/"
                }
            }
            scm {
                connection = "scm:git:https://github.com/framefork/jooq-schema-snapshot.git"
                developerConnection = "scm:git:ssh://github.com/framefork/jooq-schema-snapshot.git"
                url = "https://github.com/framefork/jooq-schema-snapshot"
            }
            issueManagement {
                system = "GitHub"
                url = "https://github.com/framefork/jooq-schema-snapshot/issues"
            }
        }
    }

    repositories {
        maven {
            name = "staging"
            url = uri(rootProject.layout.buildDirectory.dir("staging-deploy"))
        }
        // The hermetic repository the TestKit suite resolves the plugin marker from (testing/testing-jooq-schema-snapshot-gradle-plugin).
        maven {
            name = "testkit"
            // In the TestKit module's build directory, not the root project's, whose clean would race with the publishing in a `clean build`.
            url = uri(rootProject.layout.projectDirectory.dir("testing/testing-jooq-schema-snapshot-gradle-plugin/build/testkit-repository"))
        }
    }
}

// The TestKit module's clean deletes the repository; in a `clean build` it runs first. Matched by name: when configureEach runs, the task's
// repository may not be set yet.
tasks.withType<PublishToMavenRepository>().matching { it.name.endsWith("ToTestkitRepository") }.configureEach {
    mustRunAfter(":testing-jooq-schema-snapshot-gradle-plugin:clean")
}

tasks.withType<PublishToMavenRepository>().configureEach {
    if (repository?.name == "staging") {
        dependsOn(":cleanAllPublications")
    }
}
