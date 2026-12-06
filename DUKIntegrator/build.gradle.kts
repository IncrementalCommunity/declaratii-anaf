plugins {
    application
}

group = "com.dukintegrator"
version = "1.4.18.3.3"

dependencies {
    // ANAF's jars of the current manifest (DecValidation, DecPdf, iText, BouncyCastle, validators), from ../lib
    implementation(rootProject.extra["anafJars"] as FileCollection)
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

distributions {
    main {
        contents {
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            from("config") { into("config") }
            from("dist") { into("dist") }
        }
    }
}

tasks.register("stage") {
    dependsOn("installDist")
}
