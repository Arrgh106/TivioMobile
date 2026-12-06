package com.nuvio.app.branding

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guards the Tivio branding of the UI strings.
 *
 * The build step `brandComposeResources` (composeApp/build.gradle.kts) replaces the word
 * "Nuvio" with "Tivio" line by line, except in the strings listed in
 * branding/tivio/strings-keep.txt. This test applies the same rule to the source XML and
 * checks that no other form of the name survives (lowercase URLs such as nuvio.tv,
 * declined forms such as "Nuvia", or text glued to the name such as "Nuvioを").
 */
class BrandedStringResourcesTest {
    private val resourcesDir = File("src/commonMain/composeResources")
    private val keepFile = File("../branding/tivio/strings-keep.txt")
    private val stringName = Regex("""<(?:string|plurals)\s+name="([^"]+)"""")
    private val nameAttribute = Regex("""name="[^"]*"""")
    // Same rule as the build step in composeApp/build.gradle.kts.
    private val brandWord = Regex("""(?<![A-Za-z0-9_])Nuvio(?![A-Za-z0-9_])""")

    private fun keepNames(): Set<String> =
        keepFile.readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun stringFiles(): List<File> =
        resourcesDir.listFiles { file -> file.isDirectory && file.name.startsWith("values") }
            .orEmpty()
            .flatMap { dir -> dir.listFiles { file -> file.extension == "xml" }.orEmpty().toList() }
            .sortedBy { it.path }

    @Test
    fun `branded strings contain no Nuvio outside the keep list`() {
        val keep = keepNames()
        val files = stringFiles()
        assertTrue(files.size > 10, "expected the composeResources string files, found ${files.size}")

        val leftovers = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                val name = stringName.find(line)?.groupValues?.get(1)
                if (name != null && name in keep) return@mapIndexedNotNull null
                val branded = brandWord.replace(line, "Tivio").replace(nameAttribute, "")
                if (branded.contains("nuvi", ignoreCase = true)) {
                    "${file.parentFile.name}/${file.name}:${index + 1}: ${line.trim().take(160)}"
                } else {
                    null
                }
            }
        }

        assertTrue(leftovers.isEmpty(), "Unbranded \"Nuvio\" in UI strings:\n" + leftovers.joinToString("\n"))
    }

    @Test
    fun `keep list only names existing English strings`() {
        val english = File(resourcesDir, "values/strings.xml").readText()
        val missing = keepNames().filterNot { """name="$it"""" in english }
        assertTrue(missing.isEmpty(), "Keep list names unknown strings: $missing")
    }
}
