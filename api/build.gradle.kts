plugins {
    application
}

val commercial = providers.gradleProperty("edition").orNull.equals("commercial", ignoreCase = true)
val useItextFacade = providers.gradleProperty("useItextFacade").orNull?.toBoolean() ?: commercial
if (commercial && !useItextFacade) {
    throw GradleException("Commercial edition requires -PuseItextFacade=true (iText-5.0.4 is AGPL)")
}

sourceSets["main"].java.srcDir(if (useItextFacade) "src/commercial/java" else "src/agpl/java")

dependencies {
    implementation(project(":common"))
    // in-memory files for ANAF's patched jars (included in both AGPL and commercial editions)
    implementation(project(":memio"))
    if (useItextFacade) {
        implementation(project(":itext-facade"))
        // MIT-licensed BouncyCastle for native PDFBox PAdES signing and signature verification
        implementation("org.bouncycastle:bcpkix-jdk18on:1.80")
        implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    } else {
        // ANAF's shared jars of the current manifest; the forms' jars are loaded per version from the mirror (FormRegistry)
        implementation(rootProject.extra["anafJars"] as FileCollection)
        // DUKIntegrator's signing (pdf.Sign) and PDF check (general.Integrator, pdf.VPdf)
        implementation(project(":gui"))
    }
    // Nothing else: the HTTP server, routing, multipart and HTTPS are the JDK's (com.sun.net.httpserver)

    // The archive's database (Archive): DuckDB with the native library of the machine the build runs on
    // (-PduckdbPlatform=linux_amd64|linux_arm64|macos_arm64|macos_amd64|windows_amd64 for another one)
    val os = System.getProperty("os.name").lowercase()
    val arch = if (System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }) "arm64" else "amd64"
    val duckdbPlatform = (findProperty("duckdbPlatform") ?: ((if (os.contains("mac")) "macos" else if (os.contains("win")) "windows" else "linux") + "_" + arch)).toString()
    implementation("org.duckdb:duckdb_jdbc:2.0.1.0:$duckdbPlatform")

    // the catalog (lib/catalog.xml) and the JSON writer for the answers
    implementation(project(":mirror"))
    // PDF reading/writing (Invoices, SmartPdf, McpServer) under Apache-2.0 instead of AGPL iText
    implementation("org.apache.pdfbox:pdfbox:3.0.4")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// DUKIntegrator's settings, read by the PDF check when the card folder has none (SignBackend.initParams)
tasks.processResources {
    if (commercial) {
        exclude("ajutor/**")
    } else {
        from(rootDir.resolve("DUKIntegrator/config/config.properties")) { into("duk") }
    }
}

tasks.test {
    useJUnitPlatform()
    workingDir = projectDir
    environment("ANAF_WORKDIR", layout.buildDirectory.dir("tmp/anaf-work").get().asFile.absolutePath)
    environment("ANAF_OUTPUT", layout.buildDirectory.dir("tmp/mcp-out").get().asFile.absolutePath)
}

application {
    mainClass.set("ro.incremental.anaf.declaratii.JobQueueServer")
    // Signing with a smart card reaches the JDK's PKCS#11 wrapper (pdf.Sign)
    applicationDefaultJvmArgs = listOf(
        "-Xms512m", "-Xmx1024m", "--enable-native-access=ALL-UNNAMED",
        "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED",
        "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED",
    )
}

tasks.register("stage") {
    dependsOn("installDist")
}

tasks.register<Exec>("dockerBuild") {
    dependsOn("installDist")
    group = "docker"
    description = "Builds the Docker image for easyforme-server"
    workingDir = rootDir
    commandLine("docker", "build", "-f", "docker/service.Dockerfile",
        "--build-arg", "MIRROR=" + (findProperty("mirrorImage") ?: "declaratii-anaf-mirror"), "-t", "easyforme-server", ".")
}

tasks.register<Exec>("dockerRun") {
    dependsOn("dockerBuild")
    group = "docker"
    description = "Runs the easyforme-server Docker container"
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


// SPV's token session reads the card's slots through the JDK's PKCS#11 wrapper (SpvSession)
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("--add-modules", "jdk.crypto.cryptoki",
        "--add-exports", "jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED"))
}
