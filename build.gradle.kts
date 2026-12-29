import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.api.attributes.java.TargetJvmVersion
import org.gradle.api.component.SoftwareComponentFactory

plugins {
    id("com.diffplug.spotless") version "8.12.0" apply false
    id("com.gradleup.shadow") version "9.6.1" apply false
}

subprojects {
    group = "io.orcher"

    apply(plugin = "java-library")
    apply(plugin = "com.diffplug.spotless")

    repositories { mavenCentral() }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:6.1.3"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        // The oldest Java the SDK runs on, whichever one builds it.
        options.release = 21
        options.encoding = "UTF-8"
        // "processing" warns of every annotation that no processor takes.
        options.compilerArgs.addAll(listOf("-Xlint:all,-processing", "-Werror"))
    }

    configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        java { googleJavaFormat("1.35.0").aosp() }
    }
}

// What users add to their builds. The rest is for this repository only.
val published =
    mapOf(
        "sdk" to "io.orcher.sdk",
        "testing" to "io.orcher.testing",
        "opentelemetry" to "io.orcher.opentelemetry",
        "processor" to "io.orcher.processor",
    )

// Where the core library runs, by the name io.orcher.internal.Platform gives it,
// and the library's file there. Each is a package of its own.
val platforms by extra(
    listOf("linux-x86_64", "linux-aarch64", "linux-x86_64-musl", "linux-aarch64-musl").associateWith { "liborcher_core.so" } +
        listOf("macos-x86_64", "macos-aarch64").associateWith { "liborcher_core.dylib" } +
        listOf("windows-x86_64", "windows-aarch64").associateWith { "orcher_core.dll" },
)

configure(subprojects.filter { it.name in published }) {
    apply(plugin = "maven-publish")

    configure<JavaPluginExtension> {
        withSourcesJar()
        withJavadocJar()
    }

    tasks.withType<Jar>().configureEach {
        manifest { attributes("Automatic-Module-Name" to published.getValue(project.name)) }
        from(rootProject.file("LICENSE")) { into("META-INF") }
    }

    tasks.withType<Javadoc>().configureEach {
        exclude("io/orcher/internal/**")
        (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
    }

    configure<PublishingExtension> {
        publications.create<MavenPublication>("maven") { artifactId = "orcher-${project.name}" }
    }
}

configure(subprojects.filter { it.name in published || it.name == "native" }) {
    apply(plugin = "maven-publish")
    apply(plugin = "signing")

    configure<PublishingExtension> {
        publications.withType<MavenPublication>().configureEach {
            pom {
                name = provider { artifactId }
                description = provider { project.description }
                url = "https://github.com/orcher-io/sdk-java"
                licenses {
                    license {
                        name = "Apache-2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                developers {
                    developer {
                        name = "ORCHER"
                        organization = "ORCHER"
                        organizationUrl = "https://github.com/orcher-io"
                    }
                }
                scm {
                    connection = "scm:git:https://github.com/orcher-io/sdk-java.git"
                    developerConnection = "scm:git:ssh://git@github.com/orcher-io/sdk-java.git"
                    url = "https://github.com/orcher-io/sdk-java"
                }
            }
        }
        // Where packaging-test and scripts/publish.sh take the packages from.
        repositories.maven {
            name = "staging"
            url = uri(rootProject.layout.buildDirectory.dir("staging"))
        }
    }

    // Maven Central takes only signed packages. Elsewhere they need no key.
    val key = providers.environmentVariable("SIGNING_KEY").orNull
    if (!key.isNullOrEmpty()) {
        configure<SigningExtension> {
            useInMemoryPgpKeys(key, providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull)
            sign(extensions.getByType<PublishingExtension>().publications)
        }
    }
}

interface Components {
    @get:Inject val factory: SoftwareComponentFactory
}

// The published SDK holds protobuf under a name of its own, so a program can use
// any version of protobuf, or none. Inside this repository it stays as it is.
configure(listOf(project(":sdk"), project(":testing"))) {
    apply(plugin = "com.gradleup.shadow")

    val bundled = configurations.create("bundled")
    tasks.named<Jar>("jar") { archiveClassifier = "plain" }
    val shaded =
        tasks.named<ShadowJar>("shadowJar") {
            archiveClassifier = ""
            configurations = listOf(bundled)
            relocate("com.google.protobuf", "io.orcher.internal.protobuf")
            exclude("META-INF/maven/**", "google/protobuf/**")
        }

    // What a project that uses the package gets: the jar above, and only the
    // libraries that are not in it.
    val publishedLibraries = configurations.create("publishedLibraries") { isCanBeConsumed = false }
    val component = objects.newInstance<Components>().factory.adhoc("published")
    components.add(component)
    for ((scope, usage) in mapOf("compile" to Usage.JAVA_API, "runtime" to Usage.JAVA_RUNTIME)) {
        val elements =
            configurations.create("published" + scope.replaceFirstChar(Char::uppercase)) {
                isCanBeResolved = false
                extendsFrom(publishedLibraries)
                attributes {
                    attribute(Usage.USAGE_ATTRIBUTE, objects.named(usage))
                    attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
                    attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
                    attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
                    attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
                }
                outgoing.artifact(shaded)
                // Its own name, which also keeps projects here from taking it
                // in place of the classes as they are.
                outgoing.capability("io.orcher:orcher-${project.name}:${project.version}")
            }
        component.addVariantsFromConfiguration(elements) { mapToMavenScope(scope) }
    }
    for (documents in listOf("sourcesElements", "javadocElements")) {
        component.addVariantsFromConfiguration(configurations[documents]) { mapToMavenScope("runtime") }
    }
    extensions.getByType<PublishingExtension>().publications.named<MavenPublication>("maven") { from(component) }
}

configure(listOf(project(":processor"), project(":opentelemetry"))) {
    extensions.getByType<PublishingExtension>().publications.named<MavenPublication>("maven") { from(components["java"]) }
}
