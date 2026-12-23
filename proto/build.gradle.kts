import org.gradle.internal.os.OperatingSystem

description = "The protocol's messages in Java, for the SDK's own use"

val protobuf = "4.37.1"

dependencies { api("com.google.protobuf:protobuf-java:$protobuf") }

// protoc runs on the machine that builds. Windows on arm64 runs the x86_64 one.
val protoc by configurations.creating
val os = OperatingSystem.current()
val arm = System.getProperty("os.arch") == "aarch64"
val build =
    when {
        os.isWindows -> "windows-x86_64"
        os.isMacOsX -> if (arm) "osx-aarch_64" else "osx-x86_64"
        else -> if (arm) "linux-aarch_64" else "linux-x86_64"
    }

// google/protobuf/*.proto, which the definitions import, are in protobuf's jar.
val wellKnown by configurations.creating { isTransitive = false }

dependencies {
    protoc("com.google.protobuf:protoc:$protobuf:$build@exe")
    wellKnown("com.google.protobuf:protobuf-java:$protobuf")
}

// The definitions in src/main/proto stay as orcher-io/protos has them. Where
// their Java goes is said here.
val definitions by tasks.registering(Copy::class) {
    from("src/main/proto")
    from({ wellKnown.map(::zipTree) }) { include("google/protobuf/*.proto") }
    into(layout.buildDirectory.dir("proto"))
    filter { line ->
        Regex("package orcher\\.(\\w+)\\.v1;").matchEntire(line)?.let {
            "$line option java_multiple_files = true; " +
                "option java_package = \"io.orcher.internal.proto.${it.groupValues[1]}\";"
        } ?: line
    }
}

abstract class GenerateProto @Inject constructor(private val processes: ExecOperations, private val files: FileSystemOperations) :
    DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val protoc: ConfigurableFileCollection

    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val definitions: DirectoryProperty

    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val out = output.get().asFile
        files.delete { delete(out) }
        out.mkdirs()
        // Gradle's cache keeps downloads without the right to run them.
        val program = temporaryDir.resolve("protoc.exe")
        protoc.singleFile.copyTo(program, overwrite = true)
        program.setExecutable(true)
        val from = definitions.get().asFile
        processes.exec {
            commandLine(
                listOf(program.path, "-I", from.path, "--java_out=${out.path}") +
                    from.list()!!.filter { it.endsWith(".proto") }.sorted(),
            )
        }
    }
}

val generateProto by tasks.registering(GenerateProto::class) {
    protoc.from(configurations.named("protoc"))
    definitions.fileProvider(tasks.named<Copy>("definitions").map { it.destinationDir })
    output = layout.buildDirectory.dir("generated/proto")
}

sourceSets.main { java.srcDir(generateProto) }

tasks.compileJava {
    // Generated code is not held to this repository's rules.
    options.compilerArgs.removeAll(listOf("-Xlint:all,-processing", "-Werror"))
    options.compilerArgs.add("-Xlint:none")
}

spotless { java { target("src/*/java/**/*.java") } }
