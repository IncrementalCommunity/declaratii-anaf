plugins {
    application
}

dependencies {
    // ANAF's validators and PDF creators of the current manifest, read from the mirror in ../lib
    implementation(rootProject.extra["anafJars"] as FileCollection)
    // in-memory files for ANAF's patched jars
    implementation(project(":memio"))
    // DUKIntegrator's signing (pdf.Sign) and PDF check (general.Integrator, pdf.VPdf)
    implementation(project(":gui"))
    // Nothing else: the HTTP server, routing, multipart and HTTPS are the JDK's (com.sun.net.httpserver)

    // the catalog (lib/catalog.xml) and the JSON writer for the answers
    implementation(project(":mirror"))

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    workingDir = projectDir
    environment("ANAF_WORKDIR", layout.buildDirectory.dir("tmp/anaf-work").get().asFile.absolutePath)
}

application {
    mainClass.set("ro.incremental.anaf.declaratii.JobQueueServer")
    // Signing with a smart card reaches the JDK's PKCS#11 wrapper (pdf.Sign)
    applicationDefaultJvmArgs = listOf(
        "-Xms512m", "-Xmx1024m",
        "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED",
        "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED",
    )
}

// bin/batch: validate (and make or sign the PDF of) every declaration in a folder, for cron jobs
val batchScripts = tasks.register<CreateStartScripts>("batchStartScripts") {
    applicationName = "batch"
    mainClass.set("ro.incremental.anaf.declaratii.Batch")
    outputDir = layout.buildDirectory.dir("batch-scripts").get().asFile
    classpath = tasks.named<CreateStartScripts>("startScripts").get().classpath
    defaultJvmOpts = application.applicationDefaultJvmArgs
}
distributions {
    main {
        contents {
            from(batchScripts) { into("bin") }
        }
    }
}

tasks.register("stage") {
    dependsOn("installDist")
}

tasks.register<Exec>("dockerBuild") {
    dependsOn("installDist")
    group = "docker"
    description = "Builds the Docker image for declaratii-anaf"
    workingDir = rootDir
    commandLine("docker", "build", "-f", "docker/service.Dockerfile",
        "--build-arg", "MIRROR=" + (findProperty("mirrorImage") ?: "declaratii-anaf-mirror"), "-t", "declaratii-anaf", ".")
}

tasks.register<Exec>("dockerRun") {
    dependsOn("dockerBuild")
    group = "docker"
    description = "Runs the declaratii-anaf Docker container"
    commandLine("docker", "compose", "up", "-d")
}

// A Java 25 runtime with only the JDK modules the service and ANAF's jars use (docker/runtime-modules.txt):
// ./gradlew :api:jlinkRuntime, then JAVA_HOME=api/build/jre api/build/install/api/bin/api
tasks.register<Exec>("jlinkRuntime") {
    group = "distribution"
    description = "Builds api/build/jre, a trimmed Java runtime for the service"
    val modules = rootDir.resolve("docker/runtime-modules.txt")
    val output = layout.buildDirectory.dir("jre").get().asFile
    inputs.file(modules)
    outputs.dir(output)
    val jlink = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
        .map { it.metadata.installationPath.file("bin/jlink").asFile.absolutePath }
    doFirst { delete(output) }
    commandLine(jlink.get(), "--add-modules", modules.readText().trim(), "--include-locales=en,ro",
        "--strip-debug", "--no-header-files", "--no-man-pages", "--compress", "zip-9", "--output", output.absolutePath)
}

