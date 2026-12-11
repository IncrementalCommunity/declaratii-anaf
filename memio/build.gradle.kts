// In-memory files for ANAF's validators and PDF creators, and the bytecode rewrite that routes their file access
// there. No run-time dependencies of its own: the patched ANAF jars and the service's class loader both use it.

plugins {
    java
}

val commercial = providers.gradleProperty("edition").orNull.equals("commercial", ignoreCase = true)
val useItextFacade = providers.gradleProperty("useItextFacade").orNull?.toBoolean() ?: commercial

dependencies {
    // iText 5.0.4 in default AGPL builds, or clean-room :itext-facade when commercial / -PuseItextFacade=true
    if (useItextFacade) {
        compileOnly(project(":itext-facade"))
    } else {
        compileOnly(files(rootDir.resolve("lib/static/10/Anaf/update5/ii/iText-5.0.4.jar")))
    }
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
