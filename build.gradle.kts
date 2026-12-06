import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

// lib/ is a mirror of static.anaf.ro (see the mirror module: updateFromANAF, verifyAnafMirror, importAnafHistory).
// The api and gui modules compile against the jars of the current DUKIntegrator manifest in it.

/** static.anaf.ro/<path> -> <path>, or null for any other host. */
fun anafPath(url: String): String? {
    val uri = runCatching { java.net.URI(url.trim().replace(" ", "%20").replace('\\', '/')) }.getOrNull() ?: return null
    if (!uri.host.equals("static.anaf.ro", ignoreCase = true)) return null
    return uri.path?.trimStart('/')?.takeIf { it.isNotEmpty() && !it.endsWith("/") && !it.contains("..") }
}

/** The shared libraries and each form's validator and PDF creator listed by update5/versiuni.xml, as mirrored in lib/. */
fun anafCurrentJars(): List<File> {
    val lib = rootDir.resolve("lib")
    val manifest = lib.resolve("static/10/Anaf/update5/versiuni.xml")
    if (!manifest.isFile) return emptyList()
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val root = factory.newDocumentBuilder().parse(manifest).documentElement
    fun kids(e: Element) = (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>()
    fun child(e: Element, name: String) = kids(e).firstOrNull { it.tagName == name }
    val urls = mutableListOf<String>()
    child(root, "integrator")?.let { integrator ->
        listOf("iJars", "sJars", "dJars").forEach { group -> child(integrator, group)?.let { g -> kids(g).forEach { urls += it.textContent } } }
    }
    child(root, "declaratii")?.let { forms ->
        kids(forms).forEach { form -> listOf("JURL", "PURL").forEach { tag -> child(form, tag)?.let { urls += it.textContent } } }
    }
    return urls.mapNotNull { anafPath(it) }.map { lib.resolve(it) }.filter { it.isFile }
}

extra["anafJars"] = files(provider { anafCurrentJars() })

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
