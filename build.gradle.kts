plugins { java }

group = "dev.sysguard"
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val minimumApi = providers.gradleProperty("minimumApi").get()
val latestApi = providers.gradleProperty("latestApi").get()

dependencies {
    compileOnly("io.papermc.paper:paper-api:$minimumApi")
    testImplementation("io.papermc.paper:paper-api:$minimumApi")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Bytecode Java 17: funciona en servidores antiguos y en los que exigen Java 25.
tasks.compileJava { options.release.set(17); options.encoding = "UTF-8" }
tasks.compileTestJava { options.release.set(17); options.encoding = "UTF-8" }
tasks.test { useJUnitPlatform() }

tasks.processResources {
    filteringCharset = "UTF-8"
    inputs.property("version", project.version)
    filesMatching("plugin.yml") { expand("version" to project.version) }
}

// Compila el mismo código contra la última API para detectar roturas pronto.
val latestClasspath: Configuration by configurations.creating {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
    }
}
dependencies { latestClasspath("io.papermc.paper:paper-api:$latestApi") }

val compileLatest by tasks.registering(JavaCompile::class) {
    source = sourceSets.main.get().java
    classpath = latestClasspath
    destinationDirectory.set(layout.buildDirectory.dir("latest-check"))
    options.release.set(25)
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:removal")
}
tasks.check { dependsOn(compileLatest) }
