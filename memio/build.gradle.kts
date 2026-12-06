// In-memory files for ANAF's validators and PDF creators, and the bytecode rewrite that routes their file access
// there. No run-time dependencies of its own: the patched ANAF jars and the service's class loader both use it.

plugins {
    java
}

dependencies {
    // iText 5.0.4 as ANAF ships it; present at run time beside ANAF's jars
    compileOnly(files(rootDir.resolve("lib/static/10/Anaf/update5/ii/iText-5.0.4.jar")))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
