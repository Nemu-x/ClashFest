import org.gradle.api.GradleException

plugins {
    kotlin("android")
    id("kotlinx-serialization")
    id("com.android.application")
}

dependencies {
    compileOnly(project(":hideapi"))

    implementation(project(":core"))
    implementation(project(":service"))
    implementation(project(":design"))
    implementation(project(":common"))

    implementation(libs.kotlin.coroutine)
    implementation(libs.kotlin.serialization.json)
    implementation(libs.androidx.core)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.coordinator)
    implementation(libs.androidx.recyclerview)
    implementation(libs.google.material)
    implementation(libs.androidx.activity.ktx)

    // QR scanner: CameraX preview + ZXing decoder (no ML Kit, no Play services).
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Companion remote-control (clashctl): agent server, controller client, TLS, QR.
    implementation(libs.nanohttpd)
    implementation(libs.okhttp)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.zxing.core)

    testImplementation("junit:junit:4.13.2")
    testImplementation(kotlin("test"))
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

// Distribution switches, read from -P / gradle.properties so a store build does not need a
// flavour of its own. Defaults keep the GitHub release behaviour.
//   clashfest.selfUpdate=false  — no GitHub update check / APK download (F-Droid policy);
//                                 also drops REQUEST_INSTALL_PACKAGES and the update
//                                 components from the release manifest (src/fdroid overlay).
val selfUpdateEnabled = (findProperty("clashfest.selfUpdate") as? String)?.toBoolean() ?: true

android {
    // The APK carries no geodata: the core downloads a database when a profile first needs it
    // (cfa/native/geofetch). Working copies of older checkouts still have the files that the build
    // used to put into src/main/assets; keep them out.
    androidResources {
        ignoreAssetsPatterns += listOf("*.metadb", "*.mmdb", "geoip.dat", "geosite.dat")
    }

    defaultConfig {
        buildConfigField("boolean", "SELF_UPDATE", selfUpdateEnabled.toString())
    }

    if (!selfUpdateEnabled) {
        sourceSets.getByName("release") {
            manifest.srcFile("src/fdroid/AndroidManifest.xml")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            // BouncyCastle ships these in all three (bcpkix/bcutil/bcprov) multi-release jars.
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "META-INF/BCKEY.SF"
            excludes += "META-INF/BCKEY.DSA"
            // Picnic (post-quantum signature) constant tables, ~1.1 MB. We only use
            // BouncyCastle to mint the Companion X.509 certificate.
            excludes += "org/bouncycastle/pqc/crypto/picnic/**"
        }
        jniLibs {
            // Compressed native libs, extracted at install. With minSdk 23 AGP stores them
            // uncompressed by default (loaded straight from the APK), which made the APKs on
            // GitHub and F-Droid twice the size (libclash.so 26 -> 79 MB in the arm64 APK).
            useLegacyPackaging = true
        }
    }
}

tasks.getByName("clean", type = Delete::class) {
    delete(file("release"))
}
