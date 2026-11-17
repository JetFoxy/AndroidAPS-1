plugins {
    id("kmp-android-library")
    // Declared now, used from P2 on: the plugin class and driver wire in through Metro.
    alias(libs.plugins.metro)
}

kotlin {
    android {
        namespace = "app.aaps.plugins.source.sibionics"
    }

    // P1 carries the ported JugglucoNG corpus: pure Kotlin, but it leans on java.io (Data
    // streams, RandomAccessFile), which the kmp-android-library targets only allow on the
    // JVM family. It lives in jvmSharedMain, shared by androidMain and jvmMain, exactly like
    // :implementation's JVM-only sources. The ios klibs stay empty until P2 wires the
    // android-only BG source plugin.
    applyDefaultHierarchyTemplate()

    sourceSets {
        val jvmSharedMain = create("jvmSharedMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }

        jvmTest {
            dependencies {
                implementation(kotlin("test"))
                // The ported JugglucoNG tests are JUnit4 (org.junit.Assert/Test) verbatim, so the
                // vintage engine bridges them onto the JUnit Platform this convention configures.
                implementation(libs.junit.junit)
                runtimeOnly(libs.org.junit.vintage.engine)
                runtimeOnly(libs.org.junit.platform.launcher)
            }
        }
    }
}
