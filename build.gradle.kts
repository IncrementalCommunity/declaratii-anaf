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

/** path -> sha256, as lib/catalog.xml records them. */
val catalogSha: Map<String, String> by lazy {
    val f = rootDir.resolve("lib/catalog.xml")
    if (!f.isFile) emptyMap() else Regex("""<file path="([^"]*)" sha256="([^"]*)"""").findAll(f.readText())
        .associate { it.groupValues[1] to it.groupValues[2] }
}

/**
 * lib/<path>, fetched from static.anaf.ro when missing (a fresh clone has only the catalog: the build needs just the
 * manifest and the shared jars, not the whole mirror). Jars are checked against the catalog's sha256.
 */
fun ensureAnaf(path: String, verify: Boolean = true): File {
    val target = rootDir.resolve("lib/$path")
    if (target.isFile) return target
    target.parentFile.mkdirs()
    val tmp = File(target.parentFile, target.name + ".part")
    val client = java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build()
    val req = java.net.http.HttpRequest.newBuilder(java.net.URI("https://static.anaf.ro/" + path.replace(" ", "%20"))).build()
    val resp = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofFile(tmp.toPath()))
    if (resp.statusCode() != 200) { tmp.delete(); throw GradleException("static.anaf.ro: ${resp.statusCode()} for $path") }
    val expected = catalogSha[path]
    if (verify && expected != null) {
        val got = java.security.MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        if (!got.equals(expected, ignoreCase = true)) { tmp.delete(); throw GradleException("$path differs from lib/catalog.xml (run ./gradlew updateFromANAF)") }
    }
    tmp.renameTo(target)
    logger.lifecycle("fetched from static.anaf.ro: $path")
    return target
}

val commercial = providers.gradleProperty("edition").orNull.equals("commercial", ignoreCase = true)
val useItextFacade = providers.gradleProperty("useItextFacade").orNull?.toBoolean() ?: commercial
if (commercial && !useItextFacade) {
    throw GradleException("Commercial edition requires -PuseItextFacade=true (iText-5.0.4 is AGPL)")
}

/**
 * The jars update5/versiuni.xml lists, as mirrored in lib/: the shared libraries (iJars, sJars), or with forms=true
 * each form's current validator and PDF creator (JURL, PURL).
 */
fun anafCurrentJars(forms: Boolean = false): List<File> {
    val lib = rootDir.resolve("lib")
    val manifest = ensureAnaf("static/10/Anaf/update5/versiuni.xml", verify = false)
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
    val paths = urls.mapNotNull { anafPath(it) }
    // the shared jars are needed to build; a form's jars only when they are already here (the GUI fetches the rest)
    return if (forms) paths.map { lib.resolve(it) }.filter { it.isFile } else paths.map { ensureAnaf(it) }
}

if (!commercial) {
    // memio compiles against ANAF's iText unless -PuseItextFacade=true (memio/build.gradle.kts)
    if (!useItextFacade) {
        ensureAnaf("static/10/Anaf/update5/ii/iText-5.0.4.jar")
    }

    // ANAF's shared jars (DecValidation, DecPdf, Validator) are used as patched copies whose file access goes through
    // memio, so validation and PDF creation can run on in-memory files. The mirror itself is never changed.
    // -PanafMemio=false builds without it: ANAF's jars exactly as published, every request in a private folder on disk
    // (the memio jar stays on the class path, unused, because the signing code names its classes).
    val memioEnabled = (findProperty("anafMemio") ?: "true").toString() != "false"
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
        anafCurrentJars().map { if (memioEnabled && it.name in sharedAnafJars) patchedDir.get().file(it.name).asFile else it }
    }).builtBy(if (memioEnabled) listOf(patchAnafShared) else emptyList<Any>())
    extra["anafFormJars"] = files(provider { anafCurrentJars(forms = true) })
}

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

// Downloadable packages for the machine the build runs on (the release workflow runs it on Windows, macOS and
// Linux): each one a folder with its own trimmed Java runtime, launchers and no ANAF form jars (lazy).
//   ./gradlew portable -PanafBundleForms=false [-PreleaseVersion=2.0.0]
//   build/portable/declaratii-anaf-<version>-<os>-<arch>.zip|tar.gz   service and batch
//   build/portable/DUKIntegrator-<version>-<os>-<arch>.zip|tar.gz     the desktop GUI
val osName = System.getProperty("os.name").lowercase()
val osId = when { osName.contains("win") -> "windows"; osName.contains("mac") -> "macos"; else -> "linux" }
val archId = when (System.getProperty("os.arch").lowercase()) { "aarch64", "arm64" -> "arm64"; "amd64", "x86_64" -> "x64"; else -> System.getProperty("os.arch") }
version = "2.0.0"
val releaseVersion = (findProperty("releaseVersion") ?: "2.0.0").toString()
val portableDir = layout.buildDirectory.dir("portable")

evaluationDependsOn(":api")
val portableRuntime = tasks.register<Exec>("portableRuntime") {
    group = "distribution"
    description = "A trimmed Java 25 runtime for the packages (docker/runtime-modules.txt, plus Windows' certificate store)"
    val modules = rootDir.resolve("docker/runtime-modules.txt")
    val output = layout.buildDirectory.dir("portable/runtime").get().asFile
    inputs.file(modules)
    outputs.dir(output)
    val jlink = project(":api").extensions.getByType<JavaToolchainService>()
        .launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
        .map { it.metadata.installationPath.file("bin/jlink" + if (osId == "windows") ".exe" else "").asFile.absolutePath }
    val list = modules.readText().trim() + if (osId == "windows") ",jdk.crypto.mscapi" else ""
    doFirst { delete(output) }
    commandLine(jlink.get(), "--add-modules", list, "--include-locales=en,ro",
        "--strip-debug", "--no-header-files", "--no-man-pages", "--compress", "zip-9", "--output", output.absolutePath)
}

fun registerPackage(name: String, installTask: String, installDir: () -> File, launchers: List<String>, extra: CopySpec.() -> Unit) {
    val stage = tasks.register<Sync>("stage$name") {
        dependsOn(installTask, portableRuntime)
        into(layout.buildDirectory.dir("portable/stage/$name"))
        doFirst { delete(destinationDir) }   // jlink's legal/ files are read-only: copying over them fails
        from(provider { installDir() }) { exclude("bin/**") }
        from(portableRuntime) { into("runtime") }
        from("packaging") {
            include(launchers)
            filePermissions { unix("rwxr-xr-x") }
        }
        extra()
    }
    val base = "$name-$releaseVersion-$osId-$archId"
    if (osId == "linux") {
        tasks.register<Tar>("package$name") {
            group = "distribution"
            from(stage) { into(base) }
            useFileSystemPermissions()   // launchers and runtime/bin stay executable
            archiveFileName.set("$base.tar.gz")
            compression = Compression.GZIP
            destinationDirectory.set(portableDir)
        }
    } else {
        tasks.register<Zip>("package$name") {
            group = "distribution"
            from(stage) { into(base) }
            useFileSystemPermissions()   // launchers and runtime/bin stay executable
            archiveFileName.set("$base.zip")
            destinationDirectory.set(portableDir)
        }
    }
}

val exe = if (osId == "windows") listOf(".cmd") else listOf("")
if (commercial) {
    val licensePath = findProperty("commercialLicenseFile")?.toString()
    registerPackage("easyforme-commercial", ":api:installDist", { project(":api").layout.buildDirectory.dir("install/api").get().asFile },
        exe.map { "declaratii-anaf$it" }) {
        from("lib/catalog.xml") { into("anaf") }
        if (licensePath != null) from(licensePath) else from("LICENSING.md")
    }
    tasks.register("portable") {
        group = "distribution"
        description = "Commercial edition portable package (zero AGPL modules or ANAF jars), in build/portable"
        dependsOn("packageeasyforme-commercial")
    }
} else {
    registerPackage("declaratii-anaf", ":api:installDist", { project(":api").layout.buildDirectory.dir("install/api").get().asFile },
        exe.map { "declaratii-anaf$it" }) {
        // the catalog: a lazy mirror in a per-user cache (FormRegistry.findMirror); the card configs for signing
        from("lib/catalog.xml") { into("anaf") }
        from("DUKIntegrator/config") { include("*.cfg"); into("config") }
        from("LICENSE")
    }
    registerPackage("DUKIntegrator", ":gui:installDist", { project(":gui").layout.buildDirectory.dir("install/gui").get().asFile },
        exe.map { "DUKIntegrator$it" } + (if (osId == "macos") listOf("DUKIntegrator.command") else emptyList())) {
        from("LICENSE")
    }

    tasks.register("portable") {
        group = "distribution"
        description = "Both downloadable packages for this machine, in build/portable"
        dependsOn("packagedeclaratii-anaf", "packageDUKIntegrator")
        doFirst {
            if ((findProperty("anafBundleForms") ?: "true").toString().toBoolean()) {
                logger.warn("portable: run with -PanafBundleForms=false, so the GUI package fetches its forms instead of bundling them")
            }
        }
    }

    // easyforme.app, the desktop application (DUKIntegrator's window plus the service, the tray, MCP, the web forms
    // and the watched folder), made with jpackage from the same trimmed runtime (unsigned):
    //   ./gradlew appPackage -PanafBundleForms=false [-PreleaseVersion=2.0.0]
    //   macOS:   build/app/easyforme.app-macos-<arch>.dmg
    //   Windows: build/app/easyforme.app-windows-x64.msi
    //   Linux:   build/app/easyforme.app-linux-<amd64|arm64>.deb
    // Started with -Dduk.installed=true: config and downloaded validators live in the user's folder (AppDirs).
    // jpackage appends ".app" automatically on macOS, so use "easyforme" there to produce easyforme.app.
    val appName = if (osId == "macos") "easyforme" else "easyforme.app"
    val appVersion = releaseVersion.takeIf { it.matches(Regex("""[1-9]\d*(\.\d+){0,2}""")) } ?: "2.0.0"
    val appDir = layout.buildDirectory.dir("app")
    // The desktop application: the service's jars (which include the GUI), DUKIntegrator's config with the lazy forms
    // list, and the catalog for the lazy mirror. Main class: Desktop (window + service + tray + MCP).
    val appInput = tasks.register<Sync>("appInput") {
        dependsOn(":gui:installDist", ":api:installDist")
        into(layout.buildDirectory.dir("app/input"))
        from(provider { project(":api").layout.buildDirectory.dir("install/api/lib").get().asFile })
        from(provider { project(":gui").layout.buildDirectory.dir("install/gui/config").get().asFile }) { into("config") }
        from("lib/catalog.xml") { into("anaf") }
        from("LICENSE")
    }

    fun jpackage(type: String, extra: List<String> = emptyList()) = tasks.register<Exec>("jpackage" + type.replace("-", "").replaceFirstChar { it.uppercase() }) {
        group = "distribution"
        dependsOn(appInput, portableRuntime)
        val tool = project(":api").extensions.getByType<JavaToolchainService>()
            .launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
            .map { it.metadata.installationPath.file("bin/jpackage" + if (osId == "windows") ".exe" else "").asFile.absolutePath }
        val out = appDir.get().dir(type).asFile
        doFirst { delete(out) }
        executable = tool.get()
        argumentProviders.add(CommandLineArgumentProvider {
            val mainJar = "api.jar"
            listOf("--type", type, "--name", appName, "--app-version", appVersion,
                "--vendor", "Incremental Community", "--description", "easyforme.app: DUKIntegrator, validare, PDF, semnare si asistent pentru declaratiile ANAF",
                "--copyright", "ANAF; Incremental Community (AGPL)",
                "--input", appInput.get().destinationDir.absolutePath, "--main-jar", mainJar, "--main-class", "ro.incremental.anaf.declaratii.Desktop",
                "--runtime-image", portableRuntime.get().outputs.files.singleFile.absolutePath,
                "--java-options", "-Xms512m -Xmx1024m -Dduk.installed=true --enable-native-access=ALL-UNNAMED " +
                    "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11.wrapper=ALL-UNNAMED " +
                    "--add-exports=jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED",
                // the app's icon, the same small "e" as in the tray (packaging/icons, drawn at every size)
                "--icon", rootDir.resolve("packaging/icons/easyforme." + (if (osId == "macos") "icns" else if (osId == "windows") "ico" else "png")).absolutePath,
                "--dest", out.absolutePath) + extra
        })
    }

    val packageTask = when (osId) {
        "macos" -> jpackage("dmg", listOf("--mac-package-identifier", "ro.easyforme.app", "--mac-package-name", "easyforme"))
        "windows" -> {
            jpackage("app-image")
            jpackage("msi", listOf("--win-menu", "--win-shortcut", "--win-per-user-install", "--win-dir-chooser",
                "--win-upgrade-uuid", "6f1b8c3e-2d4a-4f7e-9a51-7c0e3b2d9f10"))
        }
        else -> jpackage("deb", listOf("--linux-shortcut", "--linux-menu-group", "Office", "--linux-package-name", "easyforme.app",
            "--linux-app-category", "office"))
    }

    val dmgWithArch = tasks.register<Copy>("dmgWithArch") {
        onlyIf { osId == "macos" }
        dependsOn(packageTask)
        from(appDir.map { it.dir("dmg") }) { include("*.dmg") }
        rename { "easyforme.app-macos-$archId.dmg" }
        into(appDir)
    }

    val msiDist = tasks.register<Copy>("msiDist") {
        onlyIf { osId == "windows" }
        dependsOn(packageTask)
        from(appDir.map { it.dir("msi") }) { include("*.msi") }
        rename { "easyforme.app-windows-$archId.msi" }
        into(appDir)
    }

    val linuxArch = if (archId == "arm64") "arm64" else "amd64"
    val debDist = tasks.register<Copy>("debDist") {
        onlyIf { osId == "linux" }
        dependsOn(packageTask)
        from(appDir.map { it.dir("deb") }) { include("*.deb") }
        rename { "easyforme.app-linux-$linuxArch.deb" }
        into(appDir)
    }

    tasks.register("appPackage") {
        group = "distribution"
        description = "The GUI as an application for this machine (dmg, msi, or deb), in build/app"
        dependsOn(when (osId) { "windows" -> listOf(msiDist); "macos" -> listOf(dmgWithArch); else -> listOf(debDist) })
    }
}
