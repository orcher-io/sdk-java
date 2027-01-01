// A program as a user would build it, on the packages in ../build/staging. It
// uses an old protobuf of its own, which must not clash with the SDK's.
plugins { java }

repositories {
    maven {
        url = uri("../build/staging")
        content { includeGroup("io.orcher") }
    }
    mavenCentral()
}

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }

// The version that the packages were built with.
val orcher =
    providers.fileContents(layout.projectDirectory.file("../gradle.properties")).asText.get().lines()
        .first { it.startsWith("version=") }
        .removePrefix("version=")
        .substringBefore(' ')

dependencies {
    implementation("io.orcher:orcher-sdk:$orcher")
    annotationProcessor("io.orcher:orcher-processor:$orcher")
    implementation("com.google.protobuf:protobuf-java:3.25.8")

    testImplementation("io.orcher:orcher-opentelemetry:$orcher")
    testImplementation("io.orcher:orcher-testing:$orcher")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach { options.compilerArgs.addAll(listOf("-Xlint:all,-processing", "-Werror")) }

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Runs the sample against an engine.
tasks.register<JavaExec>("run") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "sample.Orders"
}
