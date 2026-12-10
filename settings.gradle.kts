pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.framefork.build") version "0.6.0"
}

framefork {
    minJavaVersion = 21
    jdkVersion = 25
    jspecifyMode = true
    dependencyLocking = true
}

rootProject.name = "jooq-schema-snapshot"
