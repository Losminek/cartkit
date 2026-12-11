import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Stejný kontrakt pro vydání i pro parser latest.json (P2).
val cartkitVersion = providers.gradleProperty("cartkitVersion").getOrElse("1.0.2")
val versionParts = Regex("""(0|[1-9][0-9]{0,4})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)""")
    .matchEntire(cartkitVersion)?.groupValues?.drop(1)?.map(String::toInt)
    ?: throw GradleException("cartkitVersion musí být X.Y.Z bez úvodních nul, Y a Z v rozsahu 0–99.")
val cartkitVersionCode = versionParts.let { (major, minor, patch) ->
    require(major <= 20_000 && major + minor + patch > 0) { "cartkitVersion musí být kladná, major nejvýše 20000." }
    major * 10_000 + minor * 100 + patch
}
val cartkitWebBase = providers.gradleProperty("cartkitWebBase").get()
require(Regex("""https://[a-z0-9.-]+/cartkit""").matches(cartkitWebBase)) { "Neplatný cartkitWebBase." }

android {
    namespace = "cz.cartkit.app"
    // Compose 1.13 vyžaduje platformu 37.1 (minCompileMinorSdk=1).
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    packaging {
        // bcprov-jdk18on a jspecify nesou stejný OSGi manifest pro multi-release JAR; za běhu se nepoužívá.
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }
    defaultConfig {
        applicationId = "cz.cartkit.app"
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = cartkitVersionCode
        versionName = cartkitVersion
        buildConfigField("String", "CARTKIT_WEB_BASE", "\"$cartkitWebBase\"")
        buildConfigField("String", "CARTKIT_REPO_URL", "\"https://github.com/Losminek/cartkit\"")
        // D36 (Q4): bez x86, méně nativních knihoven v APK.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".dev" // D4
            versionNameSuffix = "-debug"
        }
        create("dev") {
            initWith(getByName("debug"))
            versionNameSuffix = "-dev"
            matchingFallbacks += "debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { generateLocaleConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
kotlin { jvmToolchain(21) }

// An explicit cs match keeps [cs, en-US] in Czech after activity recreation.
@CacheableTask
abstract class CzechLocaleStrings : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        check(outputDir.get().asFile.deleteRecursively())
        val parser = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val output = parser.newDocument()
        val resources = output.createElement("resources")
        output.appendChild(resources)
        val kinds = setOf("string", "plurals", "string-array")
        for (file in sources.files.sortedBy { it.name }) {
            val entries = parser.parse(file).documentElement.childNodes
            for (index in 0 until entries.length) {
                val entry = entries.item(index) as? Element ?: continue
                if (entry.tagName in kinds && entry.getAttribute("translatable") != "false") {
                    resources.appendChild(output.importNode(entry, true))
                }
            }
        }
        val target = outputDir.file("values-cs/strings.xml").get().asFile
        target.parentFile.mkdirs()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        }.transform(DOMSource(output), StreamResult(target))
    }
}

androidComponents {
    onVariants { variant ->
        val name = "generate${variant.name.replaceFirstChar(Char::uppercase)}CzechLocaleStrings"
        val task = tasks.register<CzechLocaleStrings>(name) {
            sources.from(fileTree("src/main/res/values") { include("*.xml") })
        }
        variant.sources.res?.addGeneratedSourceDirectory(task, CzechLocaleStrings::outputDir)
    }
}

kotlin.compilerOptions.optIn.addAll("kotlin.uuid.ExperimentalUuidApi", "kotlin.time.ExperimentalTime")
tasks.withType<Test>().configureEach {
    useTestNG()
    dependsOn("generateDebugCzechLocaleStrings")
    inputs.dir(layout.buildDirectory.dir("generated/res/generateDebugCzechLocaleStrings"))
    inputs.dir("src/main/assets/licenses")
    inputs.dir("src/main/res/values")
    inputs.dir("src/main/res/values-en")
    inputs.dir("src/dev/res/values")
}

dependencies {
    implementation(libs.androidx.browser)
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.cpp)
    implementation(libs.tesseract4android) // D19, D36
    testImplementation(kotlin("test-testng"))
    testImplementation(libs.testng)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.runner)
    implementation(project(":shared"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    // Keep the receiver class visible to lint for the manifest merger removal.
    implementation(libs.profileinstaller)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.datastore.preferences)
    implementation(libs.coroutines.core)
    implementation(libs.glance.appwidget)
    implementation(libs.work.runtime.ktx)
}
