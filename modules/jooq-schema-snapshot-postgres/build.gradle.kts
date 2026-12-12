plugins {
    id("org.framefork.build.library-published")
}

dependencies {
    api(project(":jooq-schema-snapshot"))

    // Only PostgresTestcontainers uses it, and only when a build starts a container; published as an optional dependency.
    compileOnly(libs.testcontainers.postgresql)

    testImplementation(libs.jooq.codegen)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

project.description = "The PostgreSQL dialect of jooq-schema-snapshot: schema dumper, snapshot reader and the PostgresSnapshotDatabase for jOOQ's code generator"

tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "org.framefork.jooq.schema.snapshot.postgres")
    }
}

publishing {
    repositories {
        // The hermetic repository the Gradle plugin's TestKit suite resolves the plugin and the dialect from (testing/testing-jooq-schema-snapshot-gradle-plugin).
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
