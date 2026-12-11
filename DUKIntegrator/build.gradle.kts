import java.net.URI

plugins {
    application
}

group = "com.dukintegrator"
version = "1.4.18.3.3"

// Each form's current validator and PDF creator: the GUI finds them on its classpath. Kept out of what other
// modules inherit, since the service loads every version from the mirror itself.
val anafForms: Configuration by configurations.creating

dependencies {
    implementation(project(":common"))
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

// -PanafBundleForms=false (the downloadable packages): no form jars inside, config/formulare.txt says where to
// fetch each one when it is first chosen (general.LazyForms)
val bundleForms = (findProperty("anafBundleForms") ?: "true").toString().toBoolean()
val formsInDist: FileCollection = if (bundleForms) anafForms else files()
tasks.named<JavaExec>("run") { classpath += formsInDist }
tasks.named<CreateStartScripts>("startScripts") { classpath = classpath!! + formsInDist }

// config/formulare.txt: FORM;versionJ;versionP;validatorPath;sha256;pdfPath;sha256, from ANAF's current manifest
// (update5/versiuni.xml) and the mirror's catalog
val lazyForms = tasks.register("lazyForms") {
    val manifest = rootDir.resolve("lib/static/10/Anaf/update5/versiuni.xml")
    val catalog = rootDir.resolve("lib/catalog.xml")
    val out = layout.buildDirectory.file("lazy/formulare.txt")
    inputs.files(manifest, catalog)
    outputs.file(out)
    doLast {
        val sha = Regex("""<file path="([^"]*)" sha256="([^"]*)"""").findAll(catalog.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
        val f = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val forms = f.newDocumentBuilder().parse(manifest).documentElement.getElementsByTagName("declaratii").item(0) as org.w3c.dom.Element
        fun text(e: org.w3c.dom.Element, tag: String) = e.getElementsByTagName(tag).item(0)?.textContent?.trim() ?: ""
        fun path(url: String) = URI(url.replace(" ", "%20")).path.trimStart('/').replace("%20", " ")
        val lines = mutableListOf("# FORM;versionJ;versionP;validator;sha256;pdf;sha256 (static.anaf.ro paths), from update5/versiuni.xml")
        val kids = forms.childNodes
        for (i in 0 until kids.length) {
            val e = kids.item(i) as? org.w3c.dom.Element ?: continue
            val j = path(text(e, "JURL")); val p = path(text(e, "PURL"))
            if (j.isEmpty()) continue
            lines += listOf(e.tagName, text(e, "versiuneJ"), text(e, "versiuneP"), j, sha[j] ?: "", p, sha[p] ?: "").joinToString(";")
        }
        out.get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
    }
}

distributions {
    main {
        contents {
            from(formsInDist) { into("lib") }
            if (!bundleForms) from(lazyForms) { into("config") }
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            from("config") { into("config") }
            from("dist") { into("dist") }
        }
    }
}

tasks.register("stage") {
    dependsOn("installDist")
}
