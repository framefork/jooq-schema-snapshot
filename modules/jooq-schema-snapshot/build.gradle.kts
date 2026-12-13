import org.framefork.build.GenerateNullMarkedPackageInfoTask

plugins {
    id("org.framefork.build.library-published")
}

dependencies {
    api(libs.jooq.meta)
    api(libs.schema.dump)

    // Only the container SPI (testcontainers.DialectTestcontainers) uses it; published as an optional dependency.
    compileOnly(libs.testcontainers.jdbc)

    testImplementation(libs.jooq.codegen)
    testImplementation(libs.testcontainers.jdbc)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

project.description = "Generate jOOQ code from a committed SQL schema snapshot: the dialect SPI, the snapshot file layout and the drift comparisons"

tasks.named<GenerateNullMarkedPackageInfoTask>("generateNullMarkedPackageInfo") {
    // FrameforkInMemoryXMLDatabase lives in jOOQ's package org.jooq.meta.xml (a split package, see its Javadoc). A generated
    // package-info there would put a second package-info.class of jOOQ's package into our jar, so the class carries @NullMarked itself.
    val generated = outputDirectory
    doLast {
        generated.get().dir("org/jooq").asFile.deleteRecursively()
    }
}

tasks.jar {
    manifest {
        // No module-info: the split package org.jooq.meta.xml is illegal on the module path, so codegen runs on the classpath.
        attributes("Automatic-Module-Name" to "org.framefork.jooq.schema.snapshot")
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
