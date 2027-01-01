package com.example

import android.speech.tts.Voice
import com.example.ai.AndroidVoiceDescriptor
import com.example.ai.ParsedVoiceSelection
import com.example.ai.ReaderVoice
import com.example.ai.ReaderVoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ReaderVoiceTest {

    @Test
    fun defaultVoice_isSystemDefault() {
        assertEquals(ReaderVoice.SYSTEM_DEFAULT_ID, ReaderVoices.DEFAULT_VOICE_ID)
        assertEquals("tts:default", ReaderVoices.DEFAULT_VOICE_ID)
    }

    @Test
    fun parseVoiceId_migratesLegacyGeminiAndInvalidIdsToSystemDefault() {
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId(null))
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId(""))
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId("gemini:Kore"))
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId("gemini:Charon"))
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId("unknown-garbage"))
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId("tts:default"))
        assertEquals(ParsedVoiceSelection.SystemDefault, ReaderVoices.parseVoiceId("tts:   "))
        assertEquals(
            ParsedVoiceSelection.SystemTts("en-us-x-sfg-local"),
            ReaderVoices.parseVoiceId("tts:en-us-x-sfg-local"),
        )
    }

    @Test
    fun normalizeAndDisplayName_workForSystemVoices() {
        assertEquals("tts:default", ReaderVoices.normalizeVoiceId("gemini:Aoede"))
        assertEquals("System default", ReaderVoices.displayNameFor("tts:default"))
        assertEquals("System default", ReaderVoices.displayNameFor("gemini:Puck"))

        val fakeSystemVoice = ReaderVoice.SystemTts(
            voiceName = "en-us-x-sfg-local",
            displayName = "English (United States) · SFG",
            localeTag = "en-US",
            isNetworkRequired = false,
            subtitle = "Offline · High quality",
        )
        assertEquals(
            "English (United States) · SFG",
            ReaderVoices.displayNameFor("tts:en-us-x-sfg-local", listOf(fakeSystemVoice)),
        )
    }

    @Test
    fun fromVoiceDescriptors_filtersNotInstalledAndKeepsOtherLanguages() {
        val descriptors = listOf(
            AndroidVoiceDescriptor(
                name = "en-us-x-missing-local",
                locale = Locale.US,
                quality = Voice.QUALITY_HIGH,
                isNetworkRequired = false,
                isNotInstalled = true,
            ),
            AndroidVoiceDescriptor(
                name = "en-us-x-sfg-local",
                locale = Locale.US,
                quality = Voice.QUALITY_HIGH,
                isNetworkRequired = false,
                isNotInstalled = false,
                isSystemDefault = true,
            ),
            AndroidVoiceDescriptor(
                name = "en-us-x-tpd-network",
                locale = Locale.US,
                quality = Voice.QUALITY_VERY_HIGH,
                isNetworkRequired = true,
                isNotInstalled = false,
            ),
            AndroidVoiceDescriptor(
                name = "en-gb-x-rjs-local",
                locale = Locale.UK,
                quality = Voice.QUALITY_HIGH,
                isNetworkRequired = false,
                isNotInstalled = false,
            ),
            AndroidVoiceDescriptor(
                name = "fr-fr-x-vlf-local",
                locale = Locale.FRANCE,
                quality = Voice.QUALITY_NORMAL,
                isNetworkRequired = false,
                isNotInstalled = false,
            ),
        )

        val mapped = ReaderVoices.fromVoiceDescriptors(descriptors, defaultLocale = Locale.US)

        // Uninstalled voice excluded; French voice NOT dropped despite matching English voices.
        assertEquals(4, mapped.size)
        assertFalse(mapped.any { it.voiceName == "en-us-x-missing-local" })
        assertTrue(mapped.any { it.voiceName == "fr-fr-x-vlf-local" })

        // Default voice comes first, then other offline US/UK voices, and non-local languages last.
        assertEquals("en-us-x-sfg-local", mapped[0].voiceName)
        assertTrue(mapped[0].isDefault)
        assertEquals("en-us-x-tpd-network", mapped[1].voiceName)
        assertEquals("en-gb-x-rjs-local", mapped[2].voiceName)
        assertEquals("fr-fr-x-vlf-local", mapped[3].voiceName)

        // All labels are distinguishable.
        assertEquals(mapped.size, mapped.map { it.displayName }.distinct().size)
    }

    @Test
    fun fromVoiceDescriptors_fallsBackToAllWhenNoneMarkedInstalled() {
        val descriptors = listOf(
            AndroidVoiceDescriptor(
                name = "en-us-x-sfg-local",
                locale = Locale.US,
                quality = Voice.QUALITY_HIGH,
                isNetworkRequired = false,
                isNotInstalled = true,
            ),
        )
        val mapped = ReaderVoices.fromVoiceDescriptors(descriptors, defaultLocale = Locale.US)
        assertEquals(1, mapped.size)
        assertEquals("en-us-x-sfg-local", mapped.first().voiceName)
    }
}
