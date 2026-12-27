plugins { id("com.android.application") version "8.10.1" }
android {
    namespace = "com.pixelgig.pixfiles.storage"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.pixelgig.pixfiles.storage"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation("androidx.documentfile:documentfile:1.0.1")
    
}
