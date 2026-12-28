import cgbuildlogic.abstractModule

// The clipboard and drags over the Natives repository's `desktop` library. Included only with
// -PcrystalNativesDir=<checkout>, which settings.gradle.kts reads.
plugins {
    `java-library`
}

group = providers.gradleProperty("modGroup").orElse("com.crystalgraphics").get()
version = providers.gradleProperty("modVersion").orElse("1.0.0").get()
base { archivesName.set("crystalgraphics-desktop-host") }

abstractModule("com/crystalgraphics/jvmdg/desktophost")

repositories {
    mavenCentral()
}

dependencies {
    compileOnly(project(":platform"))
    implementation(project(":desktop"))
}
