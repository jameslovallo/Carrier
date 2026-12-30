package com.example.ai

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Streams synthesized [PcmAudio] chunks from [GeminiTtsSynthesizer] through [AudioTrack] with
 * concurrent next-chunk prefetching, pause/resume support, and frame-locked word highlighting.
 */
internal class GeminiAudioPlayer(
    private val synthesizer: GeminiTtsSynthesizer,
) {
    interface Listener {
        fun onPlaybackStarted(firstWord: SpeechWordRange?)
        fun onWordChanged(word: SpeechWordRange)
        fun onCompleted()
        fun onError(message: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var playbackJob: Job? = null
    private val activeTrackRef = AtomicReference<AudioTrack?>(null)
    private val isPaused = AtomicBoolean(false)

    @Volatile
    private var pausedAtFrameOffset: Int = 0

    @Volatile
    private var activeRunId: Long = 0L

    fun startChunks(
        voiceName: String,
        chunks: List<Pair<Int, String>>,
        listener: Listener,
    ) {
        stop()
        if (chunks.isEmpty()) {
            listener.onCompleted()
            return
        }

        val runId = ++activeRunId
        isPaused.set(false)
        pausedAtFrameOffset = 0

        playbackJob = scope.launch {
            var nextDeferred: Deferred<GeminiTtsResult>? = null
            try {
                // Kick off synthesis for chunk 0 immediately.
                nextDeferred = async { synthesizer.synthesize(chunks[0].second, voiceName) }
                var startedOnce = false

                for (index in chunks.indices) {
                    ensureActive()
                    val (startOffset, chunkText) = chunks[index]
                    val result = (nextDeferred ?: async { synthesizer.synthesize(chunkText, voiceName) }).await()
                    nextDeferred = null

                    if (runId != activeRunId) return@launch

                    when (result) {
                        is GeminiTtsResult.Error -> {
                            withContext(Dispatchers.Main.immediate) {
                                if (runId == activeRunId) listener.onError(result.message)
                            }
                            return@launch
                        }

                        is GeminiTtsResult.Success -> {
                            // Prefetch the next chunk while playing the current chunk for smooth transitions.
                            if (index + 1 < chunks.size) {
                                val nextText = chunks[index + 1].second
                                nextDeferred = async { synthesizer.synthesize(nextText, voiceName) }
                            }

                            val words = SpeechChunkPlanner.wordRanges(chunkText, startOffset)
                            val wordThresholds = buildWordFrameThresholds(
                                chunkText = chunkText,
                                words = words,
                                totalFrames = result.audio.frameCount,
                            )

                            if (!startedOnce) {
                                startedOnce = true
                                withContext(Dispatchers.Main.immediate) {
                                    if (runId == activeRunId) listener.onPlaybackStarted(words.firstOrNull())
                                }
                            } else if (words.isNotEmpty()) {
                                withContext(Dispatchers.Main.immediate) {
                                    if (runId == activeRunId) listener.onWordChanged(words.first())
                                }
                            }

                            playPcmBlocking(
                                runId = runId,
                                audio = result.audio,
                                words = words,
                                wordFrameThresholds = wordThresholds,
                                listener = listener,
                            )
                        }
                    }
                }

                if (runId == activeRunId) {
                    withContext(Dispatchers.Main.immediate) {
                        if (runId == activeRunId) listener.onCompleted()
                    }
                }
            } catch (e: CancellationException) {
                nextDeferred?.cancel()
                throw e
            } catch (e: Exception) {
                nextDeferred?.cancel()
                if (runId == activeRunId) {
                    withContext(Dispatchers.Main.immediate) {
                        if (runId == activeRunId) {
                            listener.onError(e.localizedMessage ?: "Couldn't play Gemini voice audio.")
                        }
                    }
                }
            } finally {
                nextDeferred?.cancel()
                releaseActiveTrack()
            }
        }
    }

    fun pause() {
        isPaused.set(true)
        val track = activeTrackRef.get() ?: return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                pausedAtFrameOffset = track.playbackHeadPosition
                track.pause()
            }
        }
    }

    fun resume(): Boolean {
        isPaused.set(false)
        val track = activeTrackRef.get() ?: return false
        return runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PAUSED) {
                track.play()
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun stop() {
        activeRunId++
        isPaused.set(false)
        val job = playbackJob
        playbackJob = null
        releaseActiveTrack()
        job?.cancel()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private suspend fun playPcmBlocking(
        runId: Long,
        audio: PcmAudio,
        words: List<SpeechWordRange>,
        wordFrameThresholds: IntArray,
        listener: Listener,
    ) {
        val channelMask = if (audio.channelCount == 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val encoding = if (audio.bitsPerSample == 8) {
            AudioFormat.ENCODING_PCM_8BIT
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }

        val minBuffer = AudioTrack.getMinBufferSize(audio.sampleRateHz, channelMask, encoding)
            .coerceAtLeast(audio.bytesPerFrame * 256)
        val bufferSize = maxOf(minBuffer, audio.sampleRateHz * audio.bytesPerFrame / 2)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(audio.sampleRateHz)
                    .setChannelMask(channelMask)
                    .setEncoding(encoding)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .build()

        activeTrackRef.set(track)
        try {
            if (!isPaused.get()) {
                track.play()
            }

            var bytesWritten = 0
            val totalBytes = audio.pcmBytes.size
            val totalFrames = audio.frameCount
            var lastReportedWordIndex = 0
            val writeStep = (audio.bytesPerFrame * 2048).coerceAtLeast(1024)

            val progressScope = currentCoroutineContext()
            while (progressScope.isActive && runId == activeRunId &&
                (bytesWritten < totalBytes || track.playbackHeadPosition < totalFrames)
            ) {
                if (isPaused.get()) {
                    delay(40L)
                    continue
                }

                if (bytesWritten < totalBytes) {
                    val remaining = totalBytes - bytesWritten
                    val toWrite = remaining.coerceAtMost(writeStep)
                    val written = track.write(audio.pcmBytes, bytesWritten, toWrite, AudioTrack.WRITE_NON_BLOCKING)
                    if (written > 0) {
                        bytesWritten += written
                    } else if (written < 0) {
                        throw IllegalStateException("AudioTrack write failed ($written)")
                    }
                }

                val currentFrame = track.playbackHeadPosition
                while (lastReportedWordIndex + 1 < wordFrameThresholds.size &&
                    currentFrame >= wordFrameThresholds[lastReportedWordIndex + 1]
                ) {
                    lastReportedWordIndex++
                    val word = words[lastReportedWordIndex]
                    withContext(Dispatchers.Main.immediate) {
                        if (runId == activeRunId && !isPaused.get()) {
                            listener.onWordChanged(word)
                        }
                    }
                }

                if (bytesWritten >= totalBytes) {
                    delay(30L)
                } else if (writtenNeedsWait(bytesWritten, totalBytes)) {
                    delay(18L)
                }
            }
        } finally {
            activeTrackRef.compareAndSet(track, null)
            runCatching {
                track.pause()
                track.flush()
                track.stop()
            }
            runCatching { track.release() }
        }
    }

    private fun writtenNeedsWait(bytesWritten: Int, totalBytes: Int): Boolean = bytesWritten < totalBytes

    private fun releaseActiveTrack() {
        val track = activeTrackRef.getAndSet(null) ?: return
        runCatching {
            track.pause()
            track.flush()
            track.stop()
        }
        runCatching { track.release() }
    }
}

/**
 * Computes frame-index start positions for each word inside a synthesized chunk by normalizing
 * length- and punctuation-weighted word durations to the chunk's actual PCM frame count.
 */
internal fun buildWordFrameThresholds(
    chunkText: String,
    words: List<SpeechWordRange>,
    totalFrames: Int,
): IntArray {
    if (words.isEmpty()) return IntArray(0)
    if (totalFrames <= 0) return IntArray(words.size) { 0 }

    val baseOffset = words.first().start
    val weights = DoubleArray(words.size) { index ->
        val range = words[index]
        val localStart = (range.start - baseOffset).coerceIn(0, chunkText.length)
        val localEnd = (range.end - baseOffset).coerceIn(localStart, chunkText.length)
        val wordText = chunkText.substring(localStart, localEnd)
        SpeechChunkPlanner.estimateWordDurationMs(wordText).toDouble()
    }
    val totalWeight = weights.sum().coerceAtLeast(1.0)
    val thresholds = IntArray(words.size)
    var cumulative = 0.0
    for (i in words.indices) {
        thresholds[i] = ((cumulative / totalWeight) * totalFrames).toInt().coerceIn(0, totalFrames)
        cumulative += weights[i]
    }
    return thresholds
}
