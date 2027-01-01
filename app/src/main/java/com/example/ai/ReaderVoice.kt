package com.example.ai

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

sealed interface ReaderVoice {
    val id: String
    val displayName: String
    val subtitle: String

    data object SystemDefault : ReaderVoice {
        override val id: String = SYSTEM_DEFAULT_ID
        override val displayName: String = "System default"
        override val subtitle: String = "Uses your device's default speech voice"
    }

    data class SystemTts(
        val voiceName: String,
        override val displayName: String,
        val localeTag: String,
        val isNetworkRequired: Boolean,
        val isDefault: Boolean = false,
        override val subtitle: String,
    ) : ReaderVoice {
        override val id: String = "$SYSTEM_PREFIX$voiceName"
    }

    companion object {
        const val SYSTEM_PREFIX = "tts:"
        const val SYSTEM_DEFAULT_ID = "tts:default"
    }
}

sealed interface ParsedVoiceSelection {
    data object SystemDefault : ParsedVoiceSelection
    data class SystemTts(val voiceName: String) : ParsedVoiceSelection
}

/**
 * Pure Kotlin snapshot of an Android TTS [Voice] so filtering, sorting, and label formatting
 * stay 100% unit-testable offline without framework mocks.
 */
internal data class AndroidVoiceDescriptor(
    val name: String,
    val locale: Locale?,
    val quality: Int,
    val isNetworkRequired: Boolean,
    val isNotInstalled: Boolean,
    val isSystemDefault: Boolean = false,
)

object ReaderVoices {
    const val DEFAULT_VOICE_ID = ReaderVoice.SYSTEM_DEFAULT_ID

    fun normalizeVoiceId(raw: String?): String {
        return when (val parsed = parseVoiceId(raw)) {
            ParsedVoiceSelection.SystemDefault -> ReaderVoice.SYSTEM_DEFAULT_ID
            is ParsedVoiceSelection.SystemTts -> "${ReaderVoice.SYSTEM_PREFIX}${parsed.voiceName}"
        }
    }

    /**
     * Parses a persisted voice identifier. Legacy cloud AI voice IDs ("gemini:...") or blank
     * strings transparently fall back to [ParsedVoiceSelection.SystemDefault].
     */
    fun parseVoiceId(raw: String?): ParsedVoiceSelection {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == ReaderVoice.SYSTEM_DEFAULT_ID) {
            return ParsedVoiceSelection.SystemDefault
        }
        if (trimmed.startsWith(ReaderVoice.SYSTEM_PREFIX)) {
            val name = trimmed.removePrefix(ReaderVoice.SYSTEM_PREFIX).trim()
            return if (name.isNotEmpty() && !name.equals("default", ignoreCase = true)) {
                ParsedVoiceSelection.SystemTts(name)
            } else {
                ParsedVoiceSelection.SystemDefault
            }
        }
        return ParsedVoiceSelection.SystemDefault
    }

    fun displayNameFor(
        voiceId: String,
        systemVoices: List<ReaderVoice.SystemTts> = emptyList(),
    ): String {
        return when (val parsed = parseVoiceId(voiceId)) {
            ParsedVoiceSelection.SystemDefault -> ReaderVoice.SystemDefault.displayName
            is ParsedVoiceSelection.SystemTts -> {
                systemVoices.firstOrNull { it.voiceName == parsed.voiceName }?.displayName
                    ?: formatSystemVoiceName(parsed.voiceName, locale = null)
            }
        }
    }

    fun formatSystemVoiceName(
        rawName: String,
        locale: Locale?,
        fallbackIndex: Int? = null,
    ): String {
        val localeLabel = locale?.getDisplayName(Locale.getDefault())?.takeIf { it.isNotBlank() }
        val token = extractVoiceIdentifier(rawName)
        return when {
            localeLabel != null && token != null -> "$localeLabel · $token"
            localeLabel != null && fallbackIndex != null -> "$localeLabel ($fallbackIndex)"
            localeLabel != null -> localeLabel
            token != null -> token
            else -> rawName.replace('_', ' ').replace('-', ' ').trim()
        }
    }

    /**
     * Extracts a compact, human-readable voice code from common OEM/Google TTS names,
     * e.g. `"en-us-x-sfg-local"` -> `"SFG"`, `"en-GB-default"` -> `null`.
     */
    internal fun extractVoiceIdentifier(rawName: String): String? {
        val ignored = setOf(
            "local", "network", "default", "embedded", "high", "low", "medium",
            "enhanced", "compact", "x", "tts", "voice", "samsung", "google", "male", "female",
        )
        val parts = rawName
            .split('-', '_', '.', '#')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.lowercase(Locale.ROOT) in ignored }
        if (parts.isEmpty()) return null

        val last = parts.last()
        // If there are only locale segments (e.g., "en", "US"), don't repeat the country code.
        if (parts.size <= 2 && last.length == 2 && parts.first().length == 2) {
            return null
        }
        return last
            .takeIf { it.length in 1..14 && it.any(Char::isLetterOrDigit) }
            ?.let { code ->
                if (code.length <= 4) code.uppercase(Locale.ROOT)
                else code.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }
    }

    /**
     * Converts Android TTS [Voice] instances into clean, deduplicated, reliably ordered UI options:
     * - Filters out voices flagged as not installed (unless none are installed).
     * - Includes all installed languages rather than truncating or hiding non-primary locales.
     * - Orders the system default first, then the device language/country, offline before online,
     *   and highest quality first.
     */
    fun fromAndroidVoices(
        voices: Collection<Voice>,
        defaultVoiceName: String? = null,
        defaultLocale: Locale = Locale.getDefault(),
    ): List<ReaderVoice.SystemTts> {
        val descriptors = voices.map { voice ->
            val notInstalled = runCatching {
                voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
            }.getOrDefault(false)
            AndroidVoiceDescriptor(
                name = voice.name,
                locale = voice.locale,
                quality = voice.quality,
                isNetworkRequired = voice.isNetworkConnectionRequired,
                isNotInstalled = notInstalled,
                isSystemDefault = defaultVoiceName != null && voice.name == defaultVoiceName,
            )
        }
        return fromVoiceDescriptors(descriptors, defaultLocale)
    }

    internal fun fromVoiceDescriptors(
        descriptors: Collection<AndroidVoiceDescriptor>,
        defaultLocale: Locale = Locale.getDefault(),
    ): List<ReaderVoice.SystemTts> {
        val distinct = descriptors
            .filter { it.name.isNotBlank() }
            .distinctBy { it.name }
        if (distinct.isEmpty()) return emptyList()

        val installed = distinct.filterNot { it.isNotInstalled }
        val pool = if (installed.isNotEmpty()) installed else distinct

        val language = defaultLocale.language
        val country = defaultLocale.country
        val displayLocale = Locale.getDefault()

        val sorted = pool.sortedWith(
            compareByDescending<AndroidVoiceDescriptor> { it.isSystemDefault }
                .thenByDescending { it.locale?.language.equals(language, ignoreCase = true) }
                .thenByDescending {
                    it.locale?.language.equals(language, ignoreCase = true) &&
                        it.locale?.country.equals(country, ignoreCase = true)
                }
                .thenBy { it.isNetworkRequired }
                .thenByDescending { it.quality }
                .thenBy {
                    it.locale?.getDisplayName(displayLocale)?.lowercase(Locale.ROOT).orEmpty()
                }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )

        // Ensure two distinct voices in the same locale always receive distinguishable titles.
        val provisional = sorted.map { desc ->
            desc to formatSystemVoiceName(rawName = desc.name, locale = desc.locale)
        }
        val nameCounts = provisional.groupingBy { it.second }.eachCount()
        val seenByName = mutableMapOf<String, Int>()

        return provisional.map { (desc, baseTitle) ->
            val finalTitle = if ((nameCounts[baseTitle] ?: 0) > 1) {
                val index = (seenByName[baseTitle] ?: 0) + 1
                seenByName[baseTitle] = index
                "$baseTitle ($index)"
            } else {
                baseTitle
            }

            val qualityLabel = when {
                desc.quality >= Voice.QUALITY_VERY_HIGH -> "Very high"
                desc.quality >= Voice.QUALITY_HIGH -> "High"
                desc.quality >= Voice.QUALITY_NORMAL -> "Normal"
                else -> "Standard"
            }
            val modeLabel = if (desc.isNetworkRequired) "Online" else "Offline"
            val subtitle = if (desc.isSystemDefault) {
                "Default · $modeLabel · $qualityLabel quality"
            } else {
                "$modeLabel · $qualityLabel quality"
            }

            ReaderVoice.SystemTts(
                voiceName = desc.name,
                displayName = finalTitle,
                localeTag = desc.locale?.toLanguageTag().orEmpty(),
                isNetworkRequired = desc.isNetworkRequired,
                isDefault = desc.isSystemDefault,
                subtitle = subtitle,
            )
        }
    }
}
