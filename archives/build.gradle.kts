plugins { id("com.android.application") version "8.10.1" }
android {
    namespace = "com.pixelgig.pixfiles.archives"
    compileSdk = 36
    defaultConfig {
        applicationId = if (project.hasProperty("modularTest")) "com.pixelgig.pixfiles.test.archives" else "com.pixelgig.pixfiles.archives"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/INDEX.LIST") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation("androidx.core:core:1.15.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
}
