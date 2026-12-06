plugins {
    application
}

dependencies {
    implementation("org.json:json:20260814")
}

application {
    mainClass.set("ro.incremental.anaf.mirror.Main")
}

fun mirrorTask(name: String, command: String, text: String) = tasks.register<JavaExec>(name) {
    group = "anaf"
    description = text
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ro.incremental.anaf.mirror.Main")
    workingDir = rootDir
    args(command, rootDir.absolutePath)
    if (command == "sync" && project.hasProperty("anafRecheck")) args("--recheck")
}

mirrorTask("updateFromANAF", "sync",
    "Mirrors static.anaf.ro (DUKIntegrator manifests, every numbered version folder, declaration pages and the files they link) into lib/; -PanafRecheck re-checks historical files too")
mirrorTask("verifyAnafMirror", "verify", "Checks every file in lib/ against the sha256 recorded in lib/catalog.json")
mirrorTask("importAnafHistory", "import-history",
    "Keeps in lib/history the jars of the old flat lib/ folder (git history and working tree) that the mirror does not hold")
