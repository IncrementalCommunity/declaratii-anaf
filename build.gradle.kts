import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

// lib/ is a mirror of static.anaf.ro (see the mirror module: updateFromANAF, verifyAnafMirror, importAnafHistory).
// The api and gui modules compile against the shared jars of the current DUKIntegrator manifest in it.

/** static.anaf.ro/<path> -> <path>, or null for any other host. */
fun anafPath(url: String): String? {
    val uri = runCatching { java.net.URI(url.trim().replace(" ", "%20").replace('\\', '/')) }.getOrNull() ?: return null
    if (!uri.host.equals("static.anaf.ro", ignoreCase = true)) return null
    return uri.path?.trimStart('/')?.takeIf { it.isNotEmpty() && !it.endsWith("/") && !it.contains("..") }
}

/**
 * The jars update5/versiuni.xml lists, as mirrored in lib/: the shared libraries (iJars, sJars), or with forms=true
 * each form's current validator and PDF creator (JURL, PURL).
 */
fun anafCurrentJars(forms: Boolean = false): List<File> {
    val lib = rootDir.resolve("lib")
    val manifest = lib.resolve("static/10/Anaf/update5/versiuni.xml")
    if (!manifest.isFile) return emptyList()
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val root = factory.newDocumentBuilder().parse(manifest).documentElement
    fun kids(e: Element) = (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>()
    fun child(e: Element, name: String) = kids(e).firstOrNull { it.tagName == name }
    val urls = mutableListOf<String>()
    if (!forms) child(root, "integrator")?.let { integrator ->
        // dJars (Download.jar, ANAF's updater) is not needed: the mirror replaces it
        listOf("iJars", "sJars").forEach { group -> child(integrator, group)?.let { g -> kids(g).forEach { urls += it.textContent } } }
    }
    if (forms) child(root, "declaratii")?.let { list ->
        kids(list).forEach { form -> listOf("JURL", "PURL").forEach { tag -> child(form, tag)?.let { urls += it.textContent } } }
    }
    return urls.mapNotNull { anafPath(it) }.map { lib.resolve(it) }.filter { it.isFile }
}

// ANAF's shared jars (DecValidation, DecPdf, Validator) are used as patched copies whose file access goes through
// memio, so validation and PDF creation can run on in-memory files. The mirror itself is never changed.
val sharedAnafJars = listOf("DecValidation.jar", "DecPdf.jar", "Validator.jar")
val patchedDir = layout.buildDirectory.dir("anaf-patched")

evaluationDependsOn(":memio")
val patchAnafShared = tasks.register<JavaExec>("patchAnafShared") {
    group = "anaf"
    description = "Writes patched copies of ANAF's shared jars (file access through memio) to build/anaf-patched"
    val originals = provider { anafCurrentJars().filter { it.name in sharedAnafJars } }
    inputs.files(originals)
    outputs.dir(patchedDir)
    classpath = project(":memio").extensions.getByType<SourceSetContainer>()["main"].runtimeClasspath
    mainClass.set("ro.incremental.anaf.memio.PatchJars")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(patchedDir.get().asFile.absolutePath) + originals.get().map { it.absolutePath }
    })
}

// The shared libraries (DecValidation, DecPdf, iText, BouncyCastle...): on every classpath. The service loads each
// form version from the mirror in its own class loader, so only the desktop GUI needs the forms' jars (anafFormJars).
extra["anafJars"] = files(provider {
    anafCurrentJars().map { if (it.name in sharedAnafJars) patchedDir.get().file(it.name).asFile else it }
}).builtBy(patchAnafShared)
extra["anafFormJars"] = files(provider { anafCurrentJars(forms = true) })

subprojects {
    repositories {
        mavenCentral()
    }
    apply(plugin = "java")
    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }
    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
    }
}
