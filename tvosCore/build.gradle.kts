// Tivio tvOS core: compiles the UI-free logic of :composeApp for Apple TV.
//
// Compose UI has no tvOS target, so the Apple TV app is a SwiftUI app. This module
// reuses the shared Kotlin logic (add-ons, catalogs, sync, Trakt, ...) without copying
// it: it points at composeApp's source folders and leaves out every file that needs
// Compose UI or another library that has no tvOS build. composeApp itself stays
// untouched, which keeps upstream (NuvioMobile) merges easy.

import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

// Compose Resources has no tvOS build. This task turns composeApp's strings.xml files into
//  - Kotlin accessors (Res.string.x / Res.plurals.x / Res.drawable.x) matching the generated
//    Compose API, so shared code that calls getString(Res.string.x) compiles unchanged, and
//  - Apple .strings tables (one per language) that the tvOS app bundles; getString() reads
//    them through NSBundle, and the SwiftUI side can use the same translations.
abstract class GenerateTvosResourcesTask : DefaultTask() {
    @get:InputDirectory
    abstract val resourcesDir: DirectoryProperty

    @get:OutputDirectory
    abstract val kotlinOutputDir: DirectoryProperty

    @get:OutputDirectory
    abstract val stringsOutputDir: DirectoryProperty

    private fun appleLocale(qualifier: String): String? = when {
        qualifier.isEmpty() -> "en"
        qualifier == "b+zh+Hant" -> "zh-Hant"
        qualifier == "zh" -> "zh-Hans"
        qualifier == "in" || qualifier == "iw" -> null // legacy aliases of id / he
        qualifier.contains("-r") -> qualifier.replace("-r", "-")
        else -> qualifier
    }

    // Android resource string -> plain text.
    private fun unescape(raw: String): String {
        var s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length - 1)
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    else -> out.append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun appleEscape(s: String) = s
        .replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")

    @TaskAction
    fun generate() {
        val root = resourcesDir.get().asFile
        val factory = DocumentBuilderFactory.newInstance()
        val stringNames = sortedSetOf<String>()
        val pluralNames = sortedSetOf<String>()
        val stringsOut = stringsOutputDir.get().asFile.apply { deleteRecursively(); mkdirs() }

        root.listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!.sortedBy { it.name }.forEach { dir ->
            val locale = appleLocale(dir.name.removePrefix("values").removePrefix("-")) ?: return@forEach
            val entries = linkedMapOf<String, String>()
            dir.listFiles { f -> f.extension == "xml" }!!.sortedBy { it.name }.forEach { xml ->
                val doc = factory.newDocumentBuilder().parse(xml)
                val strings = doc.getElementsByTagName("string")
                for (i in 0 until strings.length) {
                    val e = strings.item(i) as Element
                    val name = e.getAttribute("name")
                    entries[name] = unescape(e.textContent)
                    if (locale == "en") stringNames += name
                }
                val plurals = doc.getElementsByTagName("plurals")
                for (i in 0 until plurals.length) {
                    val p = plurals.item(i) as Element
                    val name = p.getAttribute("name")
                    if (locale == "en") pluralNames += name
                    val items = p.getElementsByTagName("item")
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        entries["$name##${item.getAttribute("quantity")}"] = unescape(item.textContent)
                    }
                }
            }
            val lproj = stringsOut.resolve("$locale.lproj").apply { mkdirs() }
            lproj.resolve("NuvioCompose.strings").writeText(
                entries.entries.joinToString("\n") { (k, v) -> "\"${appleEscape(k)}\" = \"${appleEscape(v)}\";" } + "\n",
                Charsets.UTF_8,
            )
        }

        val drawables = root.resolve("drawable").listFiles()
            ?.map { it.nameWithoutExtension.replace(Regex("[^A-Za-z0-9_]"), "_") to it.name }?.sortedBy { it.first }.orEmpty()

        val pkgDir = kotlinOutputDir.get().asFile.apply { deleteRecursively() }
            .resolve("nuvio/composeapp/generated/resources").apply { mkdirs() }
        val header = "// Generated by :tvosCore:generateTvosResources. Do not edit.\n" +
            "@file:Suppress(\"unused\")\n\npackage nuvio.composeapp.generated.resources\n\n" +
            "import org.jetbrains.compose.resources.DrawableResource\n" +
            "import org.jetbrains.compose.resources.PluralStringResource\n" +
            "import org.jetbrains.compose.resources.StringResource\n\n"
        pkgDir.resolve("Res.kt").writeText(
            header + "object Res {\n    object string\n    object plurals\n    object drawable\n    object font\n}\n"
        )
        // Split accessors over several files to keep single-file compilation cheap.
        stringNames.chunked(800).forEachIndexed { index, chunk ->
            pkgDir.resolve("String$index.kt").writeText(header + chunk.joinToString("\n") { name ->
                "val Res.string.$name: StringResource get() = StringResource(\"$name\")"
            } + "\n")
        }
        pkgDir.resolve("Plurals.kt").writeText(header + pluralNames.joinToString("\n") { name ->
            "val Res.plurals.$name: PluralStringResource get() = PluralStringResource(\"$name\")"
        } + "\n")
        pkgDir.resolve("Drawable.kt").writeText(header + drawables.joinToString("\n") { (name, file) ->
            "val Res.drawable.$name: DrawableResource get() = DrawableResource(\"drawable/$file\")"
        } + "\n")
    }
}

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinxSerialization)
}

val composeAppDir = rootProject.file("composeApp")
val isMacHost = System.getProperty("os.name").startsWith("Mac")
val composeAppGeneratedConfigDir = composeAppDir.resolve("build/generated/runtime-config/kotlin")

// Imports that mean "this file needs UI or a library without a tvOS build".
// compose.runtime stays allowed: it has tvOS builds and logic classes use its state types.
val excludedImportPrefixes = listOf(
    "androidx.compose.ui",
    "androidx.compose.foundation",
    "androidx.compose.material",
    "androidx.compose.animation",
    "androidx.lifecycle.compose",
    "androidx.lifecycle.viewmodel.compose",
    "androidx.navigation3",
    "androidx.savedstate.compose",
    "org.jetbrains.compose",
    "coil3",
    "dev.chrisbanes.haze",
    "sh.calvin.reorderable",
    "com.materialkolor",
    "nuvio.composeapp.generated.resources",
    "com.dokar.quickjs",
    "com.nuvio.app.nativebridge",
) + if (isMacHost) emptyList() else listOf(
    // cinterop needs the Apple toolchain; off macOS we only type-check the rest.
    "com.nuvio.app.features.plugins.cryptointerop",
)

// Imports under the prefixes above that tvosCore provides itself (src/commonMain/kotlin shims
// and the generated Res accessors). A file that only needs these stays in the build.
val shimmedImports = setOf(
    "org.jetbrains.compose.resources.StringResource",
    "org.jetbrains.compose.resources.PluralStringResource",
    "org.jetbrains.compose.resources.DrawableResource",
    "org.jetbrains.compose.resources.getString",
    "org.jetbrains.compose.resources.getPluralString",
    "org.jetbrains.compose.resources.ExperimentalResourceApi",
    "org.jetbrains.compose.resources.stringResource",
    "org.jetbrains.compose.resources.pluralStringResource",
    "androidx.compose.ui.Modifier",
    "androidx.lifecycle.compose.collectAsStateWithLifecycle",
    "coil3.intercept.Interceptor",
    "coil3.request.ImageRequest",
    "coil3.request.ImageResult",
    "coil3.request.ErrorResult",
    "coil3.request.SuccessResult",
    "coil3.network.HttpException",
    "androidx.compose.ui.graphics.Color",
    "androidx.compose.ui.graphics.toArgb",
    "androidx.compose.ui.graphics.luminance",
    "androidx.compose.ui.graphics.lerp",
    "androidx.compose.ui.graphics.isSpecified",
    "androidx.compose.ui.graphics.isUnspecified",
    "androidx.compose.ui.graphics.takeOrElse",
    "androidx.compose.ui.unit.Dp",
    "androidx.compose.ui.unit.dp",
    "androidx.compose.ui.unit.IntSize",
    "androidx.compose.ui.geometry.Offset",
    "androidx.compose.ui.geometry.Size",
    "androidx.compose.ui.geometry.Rect",
    "androidx.compose.ui.text.intl.Locale",
)
val shimmedImportPrefixes = listOf("nuvio.composeapp.generated.resources")

fun needsUnavailableApi(imported: String): Boolean =
    excludedImportPrefixes.any { prefix -> imported == prefix || imported.startsWith("$prefix.") } &&
        imported !in shimmedImports &&
        shimmedImportPrefixes.none { prefix -> imported == prefix || imported.startsWith("$prefix.") }

val importRegex = Regex("""^import\s+([\w.]+)""", RegexOption.MULTILINE)

// Files that compile only together with excluded UI code. Grown from compiler output;
// one path per line, relative to composeApp/src, '#' starts a comment.
val manualExcludes: Set<String> = project.file("excluded-sources.txt")
    .takeIf { it.isFile }
    ?.readLines()
    ?.map { it.substringBefore('#').trim().replace('\\', '/') }
    ?.filter { it.isNotEmpty() }
    ?.toSet()
    .orEmpty()

fun excludedFilesIn(sourceSetName: String): List<String> {
    val root = composeAppDir.resolve("src/$sourceSetName/kotlin")
    if (!root.isDirectory) return emptyList()
    return root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .filter { file ->
            val relative = file.relativeTo(root).invariantSeparatorsPath
            "$sourceSetName/kotlin/$relative" in manualExcludes ||
                importRegex.findAll(file.readText()).any { match -> needsUnavailableApi(match.groupValues[1]) }
        }
        .map { it.relativeTo(root).invariantSeparatorsPath }
        .toList()
}

val generateTvosResources = tasks.register<GenerateTvosResourcesTask>("generateTvosResources") {
    resourcesDir.set(composeAppDir.resolve("src/commonMain/composeResources"))
    kotlinOutputDir.set(layout.buildDirectory.dir("generated/tivio-res/kotlin"))
    stringsOutputDir.set(layout.buildDirectory.dir("generated/tivio-res/strings"))
}

kotlin {
    val xcf = XCFramework("TivioCore")
    val tvosTargets = listOf(tvosArm64(), tvosSimulatorArm64())

    tvosTargets.forEach { target ->
        if (isMacHost) target.compilations.getByName("main") {
            cinterops {
                create("commoncrypto") {
                    defFile(composeAppDir.resolve("src/nativeInterop/cinterop/commoncrypto.def"))
                    compilerOpts("-I${composeAppDir.resolve("src/nativeInterop/cinterop")}")
                }
            }
        }
        target.binaries.framework {
            baseName = "TivioCore"
            isStatic = true
            freeCompilerArgs += listOf("-Xbinary=bundleId=io.github.arrgh106.tivio.core")
            xcf.add(this)
        }
    }

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
        optIn.addAll(
            "kotlin.time.ExperimentalTime",
            "kotlinx.cinterop.ExperimentalForeignApi",
            "kotlinx.cinterop.BetaInteropApi",
        )
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(composeAppDir.resolve("src/commonMain/kotlin"))
            kotlin.srcDir(composeAppGeneratedConfigDir)
            kotlin.srcDir(generateTvosResources.map { it.kotlinOutputDir })
            kotlin.exclude(excludedFilesIn("commonMain"))
            dependencies {
                implementation(libs.compose.runtime)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.atomicfu)
                implementation(libs.kermit)
                implementation(libs.supabase.postgrest)
                implementation(libs.supabase.auth)
                implementation(libs.supabase.functions)
                implementation(libs.supabase.storage)
                implementation(libs.supabase.realtime)
                implementation(libs.ksoup)
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel:${libs.versions.androidx.lifecycle.get()}")
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime:${libs.versions.androidx.lifecycle.get()}")
            }
        }
        tvosMain {
            // Reuse the iOS actuals; UIKit/Foundation APIs mostly exist on tvOS too.
            kotlin.srcDir(composeAppDir.resolve("src/iosMain/kotlin"))
            kotlin.srcDir(composeAppDir.resolve("src/iosAppStore/kotlin"))
            kotlin.exclude(excludedFilesIn("iosMain") + excludedFilesIn("iosAppStore"))
            // Own actuals for things iOS does with APIs tvOS lacks.
            kotlin.srcDir(project.file("src/tvosMain/kotlin"))
            dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }
    }
}

tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") }.configureEach {
    dependsOn(":composeApp:generateRuntimeConfigs", generateTvosResources)
}
