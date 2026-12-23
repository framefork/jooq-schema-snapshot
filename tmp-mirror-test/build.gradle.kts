plugins { java }
dependencies { implementation("org.slf4j:slf4j-api:2.0.17") }
tasks.register("resolve") { doLast { println("RESOLVED " + configurations.runtimeClasspath.get().files.map { it.name }) } }
