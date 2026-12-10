plugins {
    id("org.framefork.build.library-published")
}

dependencies {
    api(project(":jooq-schema-snapshot"))

    // Only MySqlTestcontainers uses it, and only when a build starts a container; published as an optional dependency.
    compileOnly(libs.testcontainers.mysql)

    testImplementation(libs.jooq.codegen)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

project.description = "The MySQL dialect of jooq-schema-snapshot: schema dumper, snapshot reader and the MySqlSnapshotDatabase for jOOQ's code generator"

tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "org.framefork.jooq.schema.snapshot.mysql")
    }
}
