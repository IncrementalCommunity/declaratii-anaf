plugins {
    application
}

val jetty = "12.1.16"
val jersey = "4.0.3"

dependencies {
    // ANAF's validators and PDF creators of the current manifest, read from the mirror in ../lib
    implementation(rootProject.extra["anafJars"] as FileCollection)
    // in-memory files for ANAF's patched jars
    implementation(project(":memio"))
    // DUKIntegrator's signing (pdf.Sign) and PDF check (general.Integrator, pdf.VPdf)
    implementation(project(":gui"))

    implementation("org.eclipse.jetty:jetty-server:$jetty")
    implementation("org.eclipse.jetty.ee11:jetty-ee11-servlet:$jetty")
    implementation("jakarta.servlet:jakarta.servlet-api:6.1.0")
    implementation("org.glassfish.jersey.core:jersey-server:$jersey")
    implementation("org.glassfish.jersey.containers:jersey-container-servlet:$jersey")
    implementation("org.glassfish.jersey.inject:jersey-hk2:$jersey")
    implementation("org.glassfish.jersey.media:jersey-media-multipart:$jersey")
    // the catalog (lib/catalog.xml) and the JSON writer for the answers
    implementation(project(":mirror"))
    runtimeOnly("org.slf4j:slf4j-simple:2.0.20")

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

distributions {
    main {
        contents {
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            from("config") { into("config") }
            from("examples") { into("examples") }
            from("ajutor") { into("ajutor") }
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
