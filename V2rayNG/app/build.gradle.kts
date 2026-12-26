plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.jaredsburrows.license")
}

// Cassanova: -PcassanovaSlim=true makes a slim release build (R8 code/resource shrinking and only
// the Indonesian and English translations). CI passes it only when building Amier VPN Lite, in a
// separate Gradle run, so the full edition is built exactly as before.
val cassanovaSlim = (project.findProperty("cassanovaSlim") as String?)?.trim()?.toBoolean() == true

// Cassanova build number (CI run number, from -PcassanovaBuild); 0 for local builds.
val cassanovaBuildNumber = (project.findProperty("cassanovaBuild") as String?)?.trim()?.toIntOrNull() ?: 0

android {
    namespace = "com.v2ray.ang"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.fenixvpn.app"
        minSdk = 24
        targetSdk = 37
        // Cassanova versioning: own version name, and a version code that grows with every CI build
        // (1000 + build number, above v2rayNG's 755 so older Cassanova builds update in place).
        versionCode = 1000 + cassanovaBuildNumber
        versionName = "1.1.1"

        val abiFilterList = (properties["ABI_FILTERS"] as? String)?.split(';')
        splits {
            abi {
                isEnable = true
                reset()
                if (!abiFilterList.isNullOrEmpty()) {
                    include(*abiFilterList.toTypedArray())
                } else {
                    include(
                        "arm64-v8a",
                        "armeabi-v7a",
                        "x86_64",
                        "x86"
                    )
                }
                // Cassanova: also a universal APK when ABI_FILTERS limits the split ABIs.
                isUniversalApk = !cassanovaSlim
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Key for locked configs (cslock://), 64 hex chars from -PcassanovaLockKey (set by CI from
        // the signing secrets). Masked byte-wise (see ConfigLock.maskByte) so it is not a plain
        // hex string in the APK. Empty when not given: locking is then disabled.
        val lockKeyHex = (project.findProperty("cassanovaLockKey") as String?).orEmpty().trim()
        val maskedLockKey = if (lockKeyHex.matches(Regex("^[0-9a-fA-F]{64}$"))) {
            lockKeyHex.chunked(2).mapIndexed { i, b ->
                ((b.toInt(16) xor (0xA5 + i * 7)) and 0xff).toString(16).padStart(2, '0')
            }.joinToString("")
        } else {
            ""
        }
        buildConfigField("String", "LOCK_KEY", "\"$maskedLockKey\"")
        buildConfigField("int", "CASSANOVA_BUILD", "$cassanovaBuildNumber")
        buildConfigField("boolean", "LITE", "false")
        buildConfigField("boolean", "SSH_ONLY", "false")
        // Cassanova: launcher shortcuts (res/xml/shortcuts.xml) must name this app's package.
        resValue("string", "shortcut_target_package", "com.fenixvpn.app")
    }

    buildTypes {
        release {
            isMinifyEnabled = cassanovaSlim
            isShrinkResources = cassanovaSlim
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("fdroid") {
            dimension = "distribution"
            applicationIdSuffix = ".fdroid"
            resValue("string", "shortcut_target_package", "com.fenixvpn.app.fdroid")
            buildConfigField("String", "DISTRIBUTION", "\"F-Droid\"")
        }
        create("playstore") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"Play Store\"")
        }
        // Cassanova: "Amier VPN Lite" - VLESS/VMess/Trojan/Hysteria2 only (see handler/Edition.kt).
        create("lite") {
            dimension = "distribution"
            applicationIdSuffix = ".lite"
            resValue("string", "shortcut_target_package", "com.fenixvpn.app.lite")
            buildConfigField("String", "DISTRIBUTION", "\"Lite\"")
            buildConfigField("boolean", "LITE", "true")
        }
        // FenixVPN SSH: solo SSH (payload/SSL/WebSocket + udpgw). Sin Xray, Hysteria2 ni SlowDNS.
        create("ssh") {
            dimension = "distribution"
            applicationIdSuffix = ".ssh"
            resValue("string", "shortcut_target_package", "com.fenixvpn.app.ssh")
            buildConfigField("String", "DISTRIBUTION", "\"SSH\"")
            buildConfigField("boolean", "LITE", "true")
            buildConfigField("boolean", "SSH_ONLY", "true")
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("libs")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    applicationVariants.all {
        val variant = this
        val isFdroid = variant.productFlavors.any { it.name == "fdroid" }
        if (isFdroid) {
            val versionCodes =
                mapOf(
                    "armeabi-v7a" to 2, "arm64-v8a" to 1, "x86" to 4, "x86_64" to 3, "universal" to 0
                )

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = output.getFilter("ABI") ?: "universal"
                    output.outputFileName = "FenixVPN_${variant.versionName}-b${cassanovaBuildNumber}-fdroid_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (100 * variant.versionCode + versionCodes[abi]!!).plus(5000000)
                    } else {
                        return@forEach
                    }
                }
        } else {
            val isLite = variant.productFlavors.any { it.name == "lite" }
            val isSsh = variant.productFlavors.any { it.name == "ssh" }
            val versionCodes =
                mapOf("armeabi-v7a" to 4, "arm64-v8a" to 4, "x86" to 4, "x86_64" to 4, "universal" to 4)

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = if (output.getFilter("ABI") != null)
                        output.getFilter("ABI")
                    else
                        "universal"

                    val edition = if (isSsh) "FenixVPN_SSH" else if (isLite) "FenixVPN_Lite" else "FenixVPN"
                    output.outputFileName = "${edition}_${variant.versionName}-b${cassanovaBuildNumber}_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (1000000 * versionCodes[abi]!!).plus(variant.versionCode)
                    } else {
                        return@forEach
                    }
                }
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
        resValues = true
    }

    androidResources {
        generateLocaleConfig = true
        // FenixVPN Lite: sin geoip.dat/geosite.dat (ver handler/LiteGeo.kt).
        if (cassanovaSlim) ignoreAssetsPatterns += listOf("!geoip.dat", "!geosite.dat", "!geoip-only-cn-private.dat")
        localeFilters += if (cassanovaSlim) listOf("en", "es") else listOf(
            "en",
            "es",
            "zh-rCN",
            "zh-rTW",
            "vi",
            "ru",
            "fa",
            "ar",
            "az",
            "bn",
            "bqi-rIR",
            "in"
        )
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // Treat Jupiter discovery warnings as failures: JUnit 4 failed on an invalid @Test
            // method, such as one that returns a value, while Jupiter only warns and skips it.
            // The key is @API(status = EXPERIMENTAL) in JUnit 6; after a JUnit upgrade, check
            // that a temporary `@Test fun probe() = 1` still fails the unit test task.
            it.systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
        }
    }

}


// FenixVPN Lite: sin SlowDNS, así que su motor (libdnstt) no va en el APK. SSH (libcassh) se queda.
androidComponents {
    onVariants(selector().withFlavor("distribution" to "lite")) { variant ->
        variant.packaging.jniLibs.excludes.addAll(listOf("**/libdnstt.so"))
    }
    // FenixVPN SSH: tampoco lleva SlowDNS (libdnstt); Xray no se agrega (ver dependencias).
    onVariants(selector().withFlavor("distribution" to "ssh")) { variant ->
        variant.packaging.jniLibs.excludes.addAll(listOf("**/libdnstt.so", "**/libgojni.so"))
    }
}

dependencies {
    // Core Libraries
    // Xray (libv2ray.aar) en todas menos FenixVPN SSH, que usa src/ssh/java/libv2ray (reemplazo sin Xray).
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
    "playstoreImplementation"(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    "liteImplementation"(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    "fdroidImplementation"(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))

    // AndroidX Core Libraries
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Compose Libraries
    implementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coil.compose)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // Data and Storage Libraries
    implementation(libs.mmkv.static)
    implementation(libs.gson)
    implementation(libs.okhttp)

    // SSH tunnel (SSH / SlowDNS profiles)
    implementation(libs.jsch)

    // Reactive and Utility Libraries
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // QR Code: CameraX + ZXing
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.compose)
    implementation(libs.core) // zxing core

    // AndroidX Lifecycle and Architecture Components
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.runtime.ktx)

    // Background Task Libraries
    implementation(libs.work.runtime.ktx)
    implementation(libs.work.multiprocess)

    // Reorderable list
    implementation(libs.reorderable)

    // Testing Libraries
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
