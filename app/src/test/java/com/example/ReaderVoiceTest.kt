package com.example

import com.example.ai.ParsedVoiceSelection
import com.example.ai.ReaderVoice
import com.example.ai.ReaderVoices
import com.example.ai.SpeechChunkPlanner
import com.example.ai.buildTtsTranscriptPrompt
import com.example.ai.buildWordFrameThresholds
import com.example.ai.ensurePcmPayload
import com.example.ai.parsePcmChannels
import com.example.ai.parsePcmSampleRate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ReaderVoiceTest {

    @Test
    fun defaultVoice_isGeminiKore() {
        assertEquals("gemini:Kore", ReaderVoices.DEFAULT_VOICE_ID)
        assertTrue(ReaderVoices.geminiVoices.first().isDefault)
        assertEquals("Kore", ReaderVoices.geminiVoices.first().voiceName)
    }

    @Test
    fun parseVoiceId_handlesGeminiSystemAndInvalidInputs() {
        assertEquals(
            ParsedVoiceSelection.Gemini("Kore"),
            ReaderVoices.parseVoiceId(null),
        )
        assertEquals(
            ParsedVoiceSelection.Gemini("Kore"),
            ReaderVoices.parseVoiceId(""),
        )
        assertEquals(
            ParsedVoiceSelection.Gemini("Charon"),
            ReaderVoices.parseVoiceId("gemini:charon"),
        )
        assertEquals(
            ParsedVoiceSelection.Gemini("Kore"),
            ReaderVoices.parseVoiceId("gemini:NonExistentVoice"),
        )
        assertEquals(
            ParsedVoiceSelection.SystemDefault,
            ReaderVoices.parseVoiceId(ReaderVoice.SYSTEM_DEFAULT_ID),
        )
        assertEquals(
            ParsedVoiceSelection.SystemTts("en-us-x-sfg-local"),
            ReaderVoices.parseVoiceId("tts:en-us-x-sfg-local"),
        )
        assertEquals(
            ParsedVoiceSelection.SystemDefault,
            ReaderVoices.parseVoiceId("tts:   "),
        )
        assertEquals(
            ParsedVoiceSelection.Gemini("Zephyr"),
            ReaderVoices.parseVoiceId("Zephyr"),
        )
        assertEquals(
            ParsedVoiceSelection.Gemini("Kore"),
            ReaderVoices.parseVoiceId("unknown-garbage"),
        )
    }

    @Test
    fun normalizeAndDisplayName_workForAllVoiceTypes() {
        assertEquals("gemini:Aoede", ReaderVoices.normalizeVoiceId("gemini:aoede"))
        assertEquals("Aoede", ReaderVoices.displayNameFor("gemini:Aoede"))
        assertTrue(ReaderVoices.isGeminiVoice("gemini:Puck"))
        assertFalse(ReaderVoices.isGeminiVoice("tts:default"))
        assertEquals("System default", ReaderVoices.displayNameFor("tts:default"))

        val fakeSystemVoice = ReaderVoice.SystemTts(
            voiceName = "en-us-x-sfg-local",
            displayName = "English (United States) 1",
            localeTag = "en-US",
            isNetworkRequired = false,
            subtitle = "Offline · High quality",
        )
        assertEquals(
            "English (United States) 1",
            ReaderVoices.displayNameFor("tts:en-us-x-sfg-local", listOf(fakeSystemVoice)),
        )
    }

    @Test
    fun parsePcmMimeMetadata_extractsRateAndChannels() {
        assertEquals(24_000, parsePcmSampleRate("audio/l16; rate=24000; channels=1"))
        assertEquals(16_000, parsePcmSampleRate("audio/pcm;rate=16000"))
        assertEquals(24_000, parsePcmSampleRate("audio/wav"))
        assertEquals(24_000, parsePcmSampleRate(null))

        assertEquals(1, parsePcmChannels("audio/l16; rate=24000; channels=1"))
        assertEquals(2, parsePcmChannels("audio/l16; rate=24000; channels=2"))
        assertEquals(1, parsePcmChannels("audio/wav"))
    }

    @Test
    fun ensurePcmPayload_stripsRiffWaveHeaderAndReadsFormat() {
        val pcmSamples = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val wav = buildTestWav(
            pcm = pcmSamples,
            sampleRate = 24_000,
            channels = 1,
            bitsPerSample = 16,
        )

        val decoded = ensurePcmPayload(wav, "audio/wav")
        assertEquals(24_000, decoded.sampleRateHz)
        assertEquals(1, decoded.channelCount)
        assertEquals(16, decoded.bitsPerSample)
        assertArrayEquals(pcmSamples, decoded.pcmBytes)
        assertEquals(4, decoded.frameCount)
    }

    @Test
    fun ensurePcmPayload_handlesRawPcmBytesDirectly() {
        val raw = byteArrayOf(10, 20, 30, 40)
        val decoded = ensurePcmPayload(raw, "audio/l16; rate=16000; channels=1")
        assertEquals(16_000, decoded.sampleRateHz)
        assertEquals(1, decoded.channelCount)
        assertArrayEquals(raw, decoded.pcmBytes)
    }

    @Test
    fun buildTtsTranscriptPrompt_includesDelimiterAndVerbatimText() {
        val prompt = buildTtsTranscriptPrompt("  Hello world.  ")
        assertTrue(prompt.contains("#### TRANSCRIPT"))
        assertTrue(prompt.endsWith("Hello world."))
    }

    @Test
    fun buildWordFrameThresholds_areMonotonicAndWithinBounds() {
        val text = "Hello, this is a simple test."
        val words = SpeechChunkPlanner.wordRanges(text, baseOffset = 10)
        val thresholds = buildWordFrameThresholds(text, words, totalFrames = 24_000)

        assertEquals(words.size, thresholds.size)
        assertEquals(0, thresholds.first())
        for (i in 1 until thresholds.size) {
            assertTrue(thresholds[i] >= thresholds[i - 1])
            assertTrue(thresholds[i] <= 24_000)
        }
    }

    private fun buildTestWav(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ): ByteArray {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val totalSize = 44 + pcm.size
        val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(totalSize - 8)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1) // PCM
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign)
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(pcm.size)
        buffer.put(pcm)
        return buffer.array()
    }
}
