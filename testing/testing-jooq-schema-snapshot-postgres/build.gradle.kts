plugins {
    id("org.framefork.build.library-internal")
}

dependencies {
    testImplementation(project(":jooq-schema-snapshot-postgres"))
    testImplementation(libs.jooq.codegen)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.postgresql)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
