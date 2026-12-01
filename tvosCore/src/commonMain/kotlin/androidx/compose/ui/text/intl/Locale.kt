// tvOS stand-in for Compose's Locale: only what shared formatting code reads.
package androidx.compose.ui.text.intl

internal expect fun currentLanguageTag(): String

class Locale(languageTag: String) {
    private val parts = languageTag.replace('_', '-').split('-')

    val language: String = parts.firstOrNull().orEmpty().lowercase()
    val region: String = parts.drop(1).firstOrNull { it.length == 2 || it.length == 3 && it.all(Char::isDigit) }
        ?.uppercase().orEmpty()
    val script: String = parts.drop(1).firstOrNull { it.length == 4 }
        ?.replaceFirstChar { it.uppercase() }.orEmpty()

    fun toLanguageTag(): String = listOf(language, script, region).filter { it.isNotEmpty() }.joinToString("-")

    override fun equals(other: Any?) = other is Locale && other.toLanguageTag() == toLanguageTag()
    override fun hashCode() = toLanguageTag().hashCode()
    override fun toString() = toLanguageTag()

    companion object {
        val current: Locale get() = Locale(currentLanguageTag())
    }
}
