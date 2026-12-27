plugins {
 id("com.google.devtools.ksp") version "2.1.21-2.0.1"
 id("com.android.application") version "8.10.1"
 id("org.jetbrains.kotlin.android") version "2.1.21"
 id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}
android {
 compileOptions {sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17}
 namespace="dev.fast.files"
 compileSdk=36
 defaultConfig {
  applicationId=if (project.hasProperty("modularTest")) "com.pixelgig.pixfiles.test" else "com.pixelgig.pixfiles"
  manifestPlaceholders["appLabel"] = if (project.hasProperty("modularTest")) "PixFiles Test" else "PixFiles"
  minSdk=30
  targetSdk=36
  versionCode=4
  versionName="0.4"
  ndk { abiFilters += "arm64-v8a" }
 }
 buildTypes { create("preview") { initWith(getByName("release")); signingConfig=signingConfigs.getByName("debug"); matchingFallbacks += "release" } }
 buildFeatures { compose=true; aidl=true }
 sourceSets["main"].apply {
  java.srcDir("build/generated/native/kotlin")
  jniLibs.srcDir("build/generated/native/libs")
 }
}
dependencies {
 implementation("androidx.documentfile:documentfile:1.0.1")
 implementation("androidx.room:room-runtime:2.7.2")
 implementation("androidx.room:room-ktx:2.7.2")
 ksp("androidx.room:room-compiler:2.7.2")
 implementation("androidx.datastore:datastore-preferences:1.1.7")
 implementation(platform("androidx.compose:compose-bom:2025.05.01"))
 implementation("androidx.compose.material3:material3")
 implementation("androidx.activity:activity-compose:1.10.1")
 implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
 implementation("net.java.dev.jna:jna:5.17.0@aar")
 implementation("dev.rikka.shizuku:api:13.1.5")
 implementation("dev.rikka.shizuku:provider:13.1.5")
 implementation("io.coil-kt:coil-compose:2.7.0")
}
val nativeBuild by tasks.registering(Exec::class) {
 workingDir(rootDir)
 commandLine("bash","native.sh")
 inputs.dir("../rust_core/src")
 inputs.file("../rust_core/Cargo.toml")
 inputs.files("../rust_core/Cargo.lock", "../native.sh")
 outputs.dir("build/generated/native")
}
tasks.named("preBuild"){ dependsOn(nativeBuild) }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
