package com.example.ai

import android.speech.tts.Voice
import java.util.Locale

sealed interface ReaderVoice {
    val id: String
    val displayName: String
    val subtitle: String

    data class Gemini(
        val voiceName: String,
        override val displayName: String,
        override val subtitle: String,
        val isDefault: Boolean = false,
    ) : ReaderVoice {
        override val id: String = "$GEMINI_PREFIX$voiceName"
    }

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
        override val subtitle: String,
    ) : ReaderVoice {
        override val id: String = "$SYSTEM_PREFIX$voiceName"
    }

    companion object {
        const val GEMINI_PREFIX = "gemini:"
        const val SYSTEM_PREFIX = "tts:"
        const val SYSTEM_DEFAULT_ID = "tts:default"
    }
}

sealed interface ParsedVoiceSelection {
    data class Gemini(val voiceName: String) : ParsedVoiceSelection
    data object SystemDefault : ParsedVoiceSelection
    data class SystemTts(val voiceName: String) : ParsedVoiceSelection
}

object ReaderVoices {
    /**
     * Default Gemini voice used for Gemini TTS and live audio models.
     */
    const val DEFAULT_GEMINI_VOICE_NAME = "Kore"
    const val DEFAULT_VOICE_ID = "${ReaderVoice.GEMINI_PREFIX}$DEFAULT_GEMINI_VOICE_NAME"

    val geminiVoices: List<ReaderVoice.Gemini> = listOf(
        ReaderVoice.Gemini(
            voiceName = "Kore",
            displayName = "Kore",
            subtitle = "Firm & clear · Gemini default",
            isDefault = true,
        ),
        ReaderVoice.Gemini(
            voiceName = "Zephyr",
            displayName = "Zephyr",
            subtitle = "Bright & cheerful",
        ),
        ReaderVoice.Gemini(
            voiceName = "Puck",
            displayName = "Puck",
            subtitle = "Upbeat & lively",
        ),
        ReaderVoice.Gemini(
            voiceName = "Charon",
            displayName = "Charon",
            subtitle = "Calm & informative",
        ),
        ReaderVoice.Gemini(
            voiceName = "Aoede",
            displayName = "Aoede",
            subtitle = "Relaxed & natural",
        ),
        ReaderVoice.Gemini(
            voiceName = "Fenrir",
            displayName = "Fenrir",
            subtitle = "Dynamic & energetic",
        ),
        ReaderVoice.Gemini(
            voiceName = "Leda",
            displayName = "Leda",
            subtitle = "Gentle & youthful",
        ),
        ReaderVoice.Gemini(
            voiceName = "Orus",
            displayName = "Orus",
            subtitle = "Steady & confident",
        ),
        ReaderVoice.Gemini(
            voiceName = "Callirhoe",
            displayName = "Callirhoe",
            subtitle = "Easygoing & smooth",
        ),
        ReaderVoice.Gemini(
            voiceName = "Enceladus",
            displayName = "Enceladus",
            subtitle = "Soft & warm",
        ),
        ReaderVoice.Gemini(
            voiceName = "Iapetus",
            displayName = "Iapetus",
            subtitle = "Clear & articulate",
        ),
        ReaderVoice.Gemini(
            voiceName = "Umbriel",
            displayName = "Umbriel",
            subtitle = "Calm & unhurried",
        ),
    )

    private val geminiVoiceMap: Map<String, ReaderVoice.Gemini> =
        geminiVoices.associateBy { it.voiceName.lowercase(Locale.ROOT) }

    fun normalizeVoiceId(raw: String?): String {
        return when (val parsed = parseVoiceId(raw)) {
            is ParsedVoiceSelection.Gemini -> "${ReaderVoice.GEMINI_PREFIX}${parsed.voiceName}"
            ParsedVoiceSelection.SystemDefault -> ReaderVoice.SYSTEM_DEFAULT_ID
            is ParsedVoiceSelection.SystemTts -> "${ReaderVoice.SYSTEM_PREFIX}${parsed.voiceName}"
        }
    }

    fun parseVoiceId(raw: String?): ParsedVoiceSelection {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return ParsedVoiceSelection.Gemini(DEFAULT_GEMINI_VOICE_NAME)
        }
        if (trimmed == ReaderVoice.SYSTEM_DEFAULT_ID) {
            return ParsedVoiceSelection.SystemDefault
        }
        if (trimmed.startsWith(ReaderVoice.GEMINI_PREFIX)) {
            val name = trimmed.removePrefix(ReaderVoice.GEMINI_PREFIX).trim()
            val match = geminiVoiceMap[name.lowercase(Locale.ROOT)]
            return ParsedVoiceSelection.Gemini(match?.voiceName ?: DEFAULT_GEMINI_VOICE_NAME)
        }
        if (trimmed.startsWith(ReaderVoice.SYSTEM_PREFIX)) {
            val name = trimmed.removePrefix(ReaderVoice.SYSTEM_PREFIX).trim()
            return if (name.isNotEmpty()) {
                ParsedVoiceSelection.SystemTts(name)
            } else {
                ParsedVoiceSelection.SystemDefault
            }
        }
        val bareGemini = geminiVoiceMap[trimmed.lowercase(Locale.ROOT)]
        return if (bareGemini != null) {
            ParsedVoiceSelection.Gemini(bareGemini.voiceName)
        } else {
            ParsedVoiceSelection.Gemini(DEFAULT_GEMINI_VOICE_NAME)
        }
    }

    fun displayNameFor(
        voiceId: String,
        systemVoices: List<ReaderVoice.SystemTts> = emptyList(),
    ): String {
        return when (val parsed = parseVoiceId(voiceId)) {
            is ParsedVoiceSelection.Gemini -> geminiVoiceMap[parsed.voiceName.lowercase(Locale.ROOT)]?.displayName
                ?: DEFAULT_GEMINI_VOICE_NAME
            ParsedVoiceSelection.SystemDefault -> ReaderVoice.SystemDefault.displayName
            is ParsedVoiceSelection.SystemTts -> {
                systemVoices.firstOrNull { it.voiceName == parsed.voiceName }?.displayName
                    ?: formatSystemVoiceName(parsed.voiceName, locale = null, index = null)
            }
        }
    }

    fun isGeminiVoice(voiceId: String): Boolean = parseVoiceId(voiceId) is ParsedVoiceSelection.Gemini

    fun formatSystemVoiceName(
        rawName: String,
        locale: Locale?,
        index: Int?,
    ): String {
        val localeLabel = locale?.getDisplayName(Locale.getDefault())?.takeIf { it.isNotBlank() }
        val suffix = rawName
            .substringAfterLast('-')
            .substringAfterLast('_')
            .takeIf { it.isNotBlank() && it.length <= 14 && !it.equals("local", ignoreCase = true) && !it.equals("network", ignoreCase = true) }
        return when {
            localeLabel != null && index != null -> "$localeLabel $index"
            localeLabel != null && suffix != null -> "$localeLabel · ${suffix.uppercase(Locale.ROOT)}"
            localeLabel != null -> localeLabel
            else -> rawName.replace('_', ' ').replace('-', ' ').trim()
        }
    }

    /**
     * Converts Android TTS [Voice] instances into clean, sorted UI options, favoring the device's
     * active language, local offline voices, and higher synthesis quality.
     */
    fun fromAndroidVoices(
        voices: Collection<Voice>,
        defaultLocale: Locale = Locale.getDefault(),
        maxVoices: Int = 24,
    ): List<ReaderVoice.SystemTts> {
        val language = defaultLocale.language
        val sorted = voices
            .distinctBy { it.name }
            .sortedWith(
                compareByDescending<Voice> { it.locale?.language.equals(language, ignoreCase = true) }
                    .thenByDescending {
                        it.locale?.country.equals(defaultLocale.country, ignoreCase = true)
                    }
                    .thenBy { it.isNetworkConnectionRequired }
                    .thenByDescending { it.quality }
                    .thenBy { it.name }
            )

        // Keep device-language voices first; include other languages only if few local matches exist.
        val matchingLanguage = sorted.filter { it.locale?.language.equals(language, ignoreCase = true) }
        val candidatePool = if (matchingLanguage.size >= 4) {
            matchingLanguage.take(maxVoices)
        } else {
            sorted.take(maxVoices)
        }

        val countByLocale = mutableMapOf<String, Int>()
        return candidatePool.map { voice ->
            val locale = voice.locale
            val localeKey = locale?.toLanguageTag().orEmpty()
            val nextIndex = (countByLocale[localeKey] ?: 0) + 1
            countByLocale[localeKey] = nextIndex

            val displayName = formatSystemVoiceName(
                rawName = voice.name,
                locale = locale,
                index = nextIndex,
            )
            val qualityLabel = when {
                voice.quality >= Voice.QUALITY_VERY_HIGH -> "Very high"
                voice.quality >= Voice.QUALITY_HIGH -> "High"
                else -> "Standard"
            }
            val modeLabel = if (voice.isNetworkConnectionRequired) "Online" else "Offline"
            ReaderVoice.SystemTts(
                voiceName = voice.name,
                displayName = displayName,
                localeTag = localeKey,
                isNetworkRequired = voice.isNetworkConnectionRequired,
                subtitle = "$modeLabel · $qualityLabel quality",
            )
        }
    }
}
