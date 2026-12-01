package androidx.compose.ui.text.intl

import org.jetbrains.compose.resources.tivioLanguageOverride
import platform.Foundation.NSLocale
import platform.Foundation.preferredLanguages

internal actual fun currentLanguageTag(): String =
    tivioLanguageOverride
        ?: (NSLocale.preferredLanguages.firstOrNull() as? String)
        ?: "en"
