package com.example.ai

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "GeminiTtsSynthesizer"
private const val TTS_MODEL_NAME = "gemini-3.1-flash-tts-preview"
private const val SYNTHESIS_TIMEOUT_MS = 35_000L
private const val DEFAULT_SAMPLE_RATE = 24_000
private const val DEFAULT_CHANNELS = 1
private const val DEFAULT_BITS_PER_SAMPLE = 16

private val RATE_REGEX = Regex("rate\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)
private val CHANNELS_REGEX = Regex("channels\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)

/**
 * Decoded 16-bit signed little-endian linear PCM payload ready for playback via AudioTrack.
 */
data class PcmAudio(
    val pcmBytes: ByteArray,
    val sampleRateHz: Int,
    val channelCount: Int = DEFAULT_CHANNELS,
    val bitsPerSample: Int = DEFAULT_BITS_PER_SAMPLE,
) {
    val bytesPerFrame: Int
        get() = (channelCount.coerceAtLeast(1) * (bitsPerSample.coerceAtLeast(8) / 8)).coerceAtLeast(2)

    val frameCount: Int
        get() = pcmBytes.size / bytesPerFrame

    val durationMs: Long
        get() {
            val rate = sampleRateHz.coerceAtLeast(1)
            return ((frameCount.toLong() * 1000L) / rate).coerceAtLeast(0L)
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PcmAudio) return false
        return sampleRateHz == other.sampleRateHz &&
            channelCount == other.channelCount &&
            bitsPerSample == other.bitsPerSample &&
            pcmBytes.contentEquals(other.pcmBytes)
    }

    override fun hashCode(): Int {
        var result = pcmBytes.contentHashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + channelCount
        result = 31 * result + bitsPerSample
        return result
    }
}

sealed interface GeminiTtsResult {
    data class Success(val audio: PcmAudio) : GeminiTtsResult
    data class Error(val message: String) : GeminiTtsResult
}

/**
 * Synthesizes speech using Firebase AI Logic (`gemini-3.1-flash-tts-preview`) with a selected
 * prebuilt Gemini voice. Models are initialized lazily per voice name so startup stays instant.
 */
class GeminiTtsSynthesizer(
    private val appContext: Context? = null,
) {
    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()

    @OptIn(PublicPreviewAPI::class)
    private fun modelForVoice(voiceName: String): GenerativeModel {
        val normalized = voiceName.trim().ifEmpty { ReaderVoices.DEFAULT_GEMINI_VOICE_NAME }
        return modelCache.getOrPut(normalized) {
            Firebase.ai.generativeModel(
                modelName = TTS_MODEL_NAME,
                generationConfig = generationConfig {
                    responseModalities = listOf(ResponseModality.AUDIO)
                    speechConfig = SpeechConfig(
                        voice = Voice(voiceName = normalized),
                    )
                },
            )
        }
    }

    suspend fun synthesize(text: String, voiceName: String): GeminiTtsResult {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return GeminiTtsResult.Error("Nothing to read aloud.")
        }

        if (appContext != null && ensureFirebaseAppInitialized(appContext) == null) {
            return GeminiTtsResult.Error(
                "Firebase isn't configured in this build. Please reinstall the latest build " +
                    "that includes google-services.json.",
            )
        }

        val prompt = buildTtsTranscriptPrompt(cleanText)
        return try {
            val response = withTimeout(SYNTHESIS_TIMEOUT_MS) {
                modelForVoice(voiceName).generateContent(prompt)
            }
            val audioPart = response.inlineDataParts.firstOrNull { part ->
                part.mimeType.lowercase(Locale.ROOT).startsWith("audio/") && part.inlineData.isNotEmpty()
            } ?: response.inlineDataParts.firstOrNull { it.inlineData.isNotEmpty() }

            if (audioPart == null) {
                return GeminiTtsResult.Error("Gemini didn't return any audio for this passage.")
            }

            val payload = ensurePcmPayload(audioPart.inlineData, audioPart.mimeType)
            if (payload.pcmBytes.isEmpty()) {
                GeminiTtsResult.Error("Gemini returned empty audio data.")
            } else {
                GeminiTtsResult.Success(payload)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini TTS timed out for voice=$voiceName", e)
            GeminiTtsResult.Error("Voice generation timed out. Check your connection and try again.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini TTS synthesis failed for voice=$voiceName", e)
            GeminiTtsResult.Error(e.localizedMessage ?: "Couldn't generate Gemini voice audio.")
        }
    }
}

/**
 * Formats a plain text passage with a clear transcript delimiter so Gemini 3.1 Flash TTS reads
 * only the article text verbatim without speaking instructions aloud.
 */
internal fun buildTtsTranscriptPrompt(text: String): String {
    val clean = text.trim()
    return "Read the following transcript aloud clearly and naturally, word for word, with no added commentary.\n\n" +
        "#### TRANSCRIPT\n$clean"
}

internal fun parsePcmSampleRate(mimeType: String?): Int {
    val match = mimeType?.let { RATE_REGEX.find(it) } ?: return DEFAULT_SAMPLE_RATE
    return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it in 8_000..96_000 }
        ?: DEFAULT_SAMPLE_RATE
}

internal fun parsePcmChannels(mimeType: String?): Int {
    val match = mimeType?.let { CHANNELS_REGEX.find(it) } ?: return DEFAULT_CHANNELS
    return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..2 }
        ?: DEFAULT_CHANNELS
}

/**
 * Extracts raw little-endian PCM bytes and format metadata from either a RIFF/WAVE container
 * (returned by unary `generateContent`) or raw `audio/l16` PCM bytes.
 */
internal fun ensurePcmPayload(audioBytes: ByteArray, mimeType: String?): PcmAudio {
    if (audioBytes.size >= 12 &&
        audioBytes[0] == 'R'.code.toByte() &&
        audioBytes[1] == 'I'.code.toByte() &&
        audioBytes[2] == 'F'.code.toByte() &&
        audioBytes[3] == 'F'.code.toByte() &&
        audioBytes[8] == 'W'.code.toByte() &&
        audioBytes[9] == 'A'.code.toByte() &&
        audioBytes[10] == 'V'.code.toByte() &&
        audioBytes[11] == 'E'.code.toByte()
    ) {
        var sampleRate = DEFAULT_SAMPLE_RATE
        var channels = DEFAULT_CHANNELS
        var bitsPerSample = DEFAULT_BITS_PER_SAMPLE
        var offset = 12
        val buffer = ByteBuffer.wrap(audioBytes).order(ByteOrder.LITTLE_ENDIAN)

        while (offset + 8 <= audioBytes.size) {
            val chunkId = String(audioBytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buffer.getInt(offset + 4)
            if (chunkSize < 0) break
            val dataStart = offset + 8
            val available = audioBytes.size - dataStart
            val clampedSize = chunkSize.coerceAtMost(available)

            when (chunkId) {
                "fmt " -> {
                    if (clampedSize >= 16) {
                        channels = buffer.getShort(dataStart + 2).toInt().and(0xFFFF)
                            .coerceIn(1, 2)
                        sampleRate = buffer.getInt(dataStart + 4).takeIf { it in 8_000..96_000 }
                            ?: DEFAULT_SAMPLE_RATE
                        bitsPerSample = buffer.getShort(dataStart + 14).toInt().and(0xFFFF)
                            .takeIf { it == 8 || it == 16 }
                            ?: DEFAULT_BITS_PER_SAMPLE
                    }
                }
                "data" -> {
                    val pcm = audioBytes.copyOfRange(dataStart, dataStart + clampedSize)
                    return PcmAudio(
                        pcmBytes = pcm,
                        sampleRateHz = sampleRate,
                        channelCount = channels,
                        bitsPerSample = bitsPerSample,
                    )
                }
            }

            // WAV chunks are padded to an even byte boundary.
            val padded = if (chunkSize % 2 == 1) chunkSize + 1 else chunkSize
            val nextOffset = dataStart.toLong() + padded.toLong()
            if (nextOffset <= offset || nextOffset > audioBytes.size) break
            offset = nextOffset.toInt()
        }
    }

    return PcmAudio(
        pcmBytes = audioBytes,
        sampleRateHz = parsePcmSampleRate(mimeType),
        channelCount = parsePcmChannels(mimeType),
        bitsPerSample = DEFAULT_BITS_PER_SAMPLE,
    )
}
