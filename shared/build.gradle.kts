plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    // Nový KMP plugin registruje lint úlohy jen s com.android.lint (dřív :shared:lintAnalyzeDebug).
    alias(libs.plugins.android.lint)
    alias(libs.plugins.sqldelight)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    // jvmAndroidMain: sdílený source set zadání 03 (zálohy, loga) a 04 (podpis receptů)
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("jvmAndroid") {
                withJvm()
                // withAndroidTarget() zná jen starý androidTarget(); nový KMP Android plugin (AGP 9)
                // má jiný typ targetu, proto výběr podle platformy.
                withCompilations { it.target.platformType == org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.androidJvm }
            }
        }
    }
    android {
        namespace = "cz.cartkit.shared"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 29
        // Přibalená sada receptů v src/androidMain/assets je bez log obchodů.
        androidResources { enable = true }
        // Host test spouští i sdílené testy z commonTest.
        withHostTest {}
    }
    jvm()
    jvm {
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
        mainRun { mainClass.set("cz.cartkit.shared.flyer.SmokeKt") }
    }
    jvmToolchain(21)
    compilerOptions {
        optIn.addAll("kotlin.uuid.ExperimentalUuidApi", "kotlin.time.ExperimentalTime")
    }
    sourceSets {
        named("jvmAndroidMain") {
            dependencies {
                api(libs.zxing.core)
                implementation(libs.okhttp)
                implementation(libs.coroutines.core)
                implementation(libs.bcprov)
            }
        }
        jvmTest.get().resources.srcDir("src/androidMain/assets")
        commonMain.dependencies { implementation(libs.sql.runtime) }
        commonMain.dependencies {
            implementation(libs.serialization.json)
            implementation(libs.coroutines.core)
        }
        androidMain.dependencies { implementation(libs.sql.android) }
        commonTest.dependencies { implementation(kotlin("test")) }
        matching { it.name == "jvmTest" || it.name == "androidHostTest" }.configureEach {
            dependencies {
                implementation(kotlin("test-testng"))
                implementation(libs.testng)
            }
        }
        jvmTest.dependencies { implementation(libs.sql.jvm) }
    }
}

tasks.withType<Test>().configureEach { useTestNG() }

sqldelight {
    databases {
        create("NakupyDatabase") {
            packageName.set("cz.cartkit.shared.db")
            schemaOutputDirectory.set(file("src/commonMain/sqldelight"))
            verifyMigrations.set(true)
        }
    }
}
