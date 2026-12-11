rootProject.name = "declaratii-anaf"

val commercial = providers.gradleProperty("edition").orNull.equals("commercial", ignoreCase = true)

include("common", "itext-facade", "memio", "mirror", "api")
if (!commercial) {
    include("gui")
    project(":gui").projectDir = file("DUKIntegrator")
}
