plugins {
    application
}

group = "com.dukintegrator"
version = "1.4.18.3.3"

// Each form's current validator and PDF creator: the GUI finds them on its classpath. Kept out of what other
// modules inherit, since the service loads every version from the mirror itself.
val anafForms: Configuration by configurations.creating

dependencies {
    // ANAF's shared jars of the current manifest (DecValidation, DecPdf, iText, BouncyCastle), from ../lib
    implementation(rootProject.extra["anafJars"] as FileCollection)
    anafForms(rootProject.extra["anafFormJars"] as FileCollection)
    // in-memory files for ANAF's patched jars
    implementation(project(":memio"))
}

application {
    mainClass.set("general.Main")
    // Signing with a smart card reaches the JDK's PKCS#11 wrapper (pdf.Sign)
    applicationDefaultJvmArgs = listOf(
        "-Xms512m", "-Xmx1024m",
        "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED",
        "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED",
    )
}

tasks.named<JavaExec>("run") { classpath += anafForms }
tasks.named<CreateStartScripts>("startScripts") { classpath = classpath!! + anafForms }

distributions {
    main {
        contents {
            from(anafForms) { into("lib") }
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            from("config") { into("config") }
            from("dist") { into("dist") }
        }
    }
}

tasks.register("stage") {
    dependsOn("installDist")
}
