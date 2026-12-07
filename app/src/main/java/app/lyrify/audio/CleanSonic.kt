/*
 * Copyright (C) 2016 The Android Open Source Project
 * Copyright (C) 2010 Bill Cox, Sonic Library
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified by the KJB contributors (2026): Media3 1.11.1's androidx.media3.common.audio.Sonic and SonicAudioProcessor
 * (https://github.com/androidx/media), cut down to 16-bit PCM and written in Kotlin. The one change in behaviour is
 * CleanSonic.queueEndOfStream: with pitch and rate untouched, the frames still held go out as they are, with no
 * silence padded after them.
 */
@file:OptIn(UnstableApi::class)

package app.lyrify.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The player's speed stage (Media3's SonicAudioProcessor, 16-bit PCM only), for [app.lyrify.player.KjbAudioProcessorChain].
 * It sounds the same as Media3's while it plays. It differs when the sink drains it: that happens at every speed change
 * (each Camp drift correction starting or ending, a drag on the Speed sheet) and at gapless joins. Media3 pads the drain
 * with silence and blends the last frames into it, which is heard as a 2 to 7 ms dropout and a click.
 * [CleanSonic.queueEndOfStream] sends the frames still held out as they are, so the stream after the change follows on
 * with no break. A pitch shift keeps Media3's drain, so its tail stays at the same pitch.
 */
class CleanSonicProcessor : AudioProcessor {
    private var pendingOutputSampleRate = SAMPLE_RATE_NO_CHANGE
    private var speed = 1f
    private var pitch = 1f
    private var pendingInputAudioFormat = AudioFormat.NOT_SET
    private var pendingOutputAudioFormat = AudioFormat.NOT_SET
    private var inputAudioFormat = AudioFormat.NOT_SET
    private var outputAudioFormat = AudioFormat.NOT_SET
    private var pendingSonicRecreation = false
    private var sonic: CleanSonic? = null
    private var buffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputBytes = 0L
    private var outputBytes = 0L
    private var inputEnded = false

    /** Takes effect at the next [flush], as Media3's. */
    fun setSpeed(speed: Float) {
        require(speed > 0f)
        if (this.speed != speed) {
            this.speed = speed
            pendingSonicRecreation = true
        }
    }

    fun setPitch(pitch: Float) {
        require(pitch > 0f)
        if (this.pitch != pitch) {
            this.pitch = pitch
            pendingSonicRecreation = true
        }
    }

    /** The media time [playoutDuration] (µs) of output stands for, as Media3's. */
    fun getMediaDuration(playoutDuration: Long): Long =
        if (outputBytes >= MIN_BYTES_FOR_DURATION_SCALING_CALCULATION) {
            val processedInputBytes = inputBytes - checkNotNull(sonic).pendingInputBytes
            if (outputAudioFormat.sampleRate == inputAudioFormat.sampleRate) {
                Util.scaleLargeTimestamp(playoutDuration, processedInputBytes, outputBytes)
            } else {
                Util.scaleLargeTimestamp(
                    playoutDuration,
                    processedInputBytes * outputAudioFormat.sampleRate,
                    outputBytes * inputAudioFormat.sampleRate,
                )
            }
        } else {
            (speed.toDouble() * playoutDuration).toLong()
        }

    fun getPlayoutDuration(mediaDuration: Long): Long =
        if (outputBytes >= MIN_BYTES_FOR_DURATION_SCALING_CALCULATION) {
            val processedInputBytes = inputBytes - checkNotNull(sonic).pendingInputBytes
            if (outputAudioFormat.sampleRate == inputAudioFormat.sampleRate) {
                Util.scaleLargeTimestamp(mediaDuration, outputBytes, processedInputBytes)
            } else {
                Util.scaleLargeTimestamp(
                    mediaDuration,
                    outputBytes * inputAudioFormat.sampleRate,
                    processedInputBytes * outputAudioFormat.sampleRate,
                )
            }
        } else {
            (mediaDuration.toDouble() / speed.toDouble()).toLong()
        }

    override fun getDurationAfterProcessorApplied(durationUs: Long): Long = getPlayoutDuration(durationUs)

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw UnhandledAudioFormatException(inputAudioFormat)
        val outputSampleRateHz = if (pendingOutputSampleRate == SAMPLE_RATE_NO_CHANGE) inputAudioFormat.sampleRate else pendingOutputSampleRate
        pendingInputAudioFormat = inputAudioFormat
        pendingOutputAudioFormat = AudioFormat(outputSampleRateHz, inputAudioFormat.channelCount, C.ENCODING_PCM_16BIT)
        pendingSonicRecreation = true
        return pendingOutputAudioFormat
    }

    override fun isActive(): Boolean =
        pendingOutputAudioFormat.sampleRate != NO_SAMPLE_RATE && !areParametersSetToDefaultValues()

    private fun areParametersSetToDefaultValues(): Boolean =
        abs(speed - 1f) < CLOSE_THRESHOLD &&
            abs(pitch - 1f) < CLOSE_THRESHOLD &&
            pendingOutputAudioFormat.sampleRate == pendingInputAudioFormat.sampleRate

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val sonic = checkNotNull(sonic)
        inputBytes += inputBuffer.remaining()
        sonic.queueInput(inputBuffer)
    }

    override fun queueEndOfStream() {
        sonic?.queueEndOfStream()
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val sonic = sonic
        if (sonic != null) {
            val outputSize = sonic.outputSize
            if (outputSize > 0) {
                if (buffer.capacity() < outputSize) {
                    buffer = ByteBuffer.allocateDirect(outputSize).order(ByteOrder.nativeOrder())
                } else {
                    buffer.clear()
                }
                sonic.getOutput(buffer)
                buffer.flip()
                outputBytes += outputSize
                outputBuffer = buffer
            }
        }
        val output = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return output
    }

    override fun isEnded(): Boolean = inputEnded && (sonic == null || sonic?.outputSize == 0)

    override fun flush(streamMetadata: StreamMetadata) {
        if (isActive) {
            inputAudioFormat = pendingInputAudioFormat
            outputAudioFormat = pendingOutputAudioFormat
            // As Media3's: once set, the flag stays set, so every flush makes a new Sonic.
            if (pendingSonicRecreation) {
                sonic = CleanSonic(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, speed, pitch, outputAudioFormat.sampleRate)
            } else {
                sonic?.flush()
            }
        }
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputBytes = 0
        outputBytes = 0
        inputEnded = false
    }

    override fun reset() {
        speed = 1f
        pitch = 1f
        pendingInputAudioFormat = AudioFormat.NOT_SET
        pendingOutputAudioFormat = AudioFormat.NOT_SET
        inputAudioFormat = AudioFormat.NOT_SET
        outputAudioFormat = AudioFormat.NOT_SET
        buffer = AudioProcessor.EMPTY_BUFFER
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        pendingOutputSampleRate = SAMPLE_RATE_NO_CHANGE
        pendingSonicRecreation = false
        sonic = null
        inputBytes = 0
        outputBytes = 0
        inputEnded = false
    }

    private companion object {
        const val SAMPLE_RATE_NO_CHANGE: Int = -1

        /** AudioFormat.NOT_SET's sample rate (Format.NO_VALUE). */
        const val NO_SAMPLE_RATE: Int = -1
        const val CLOSE_THRESHOLD: Float = 1e-4f
        const val MIN_BYTES_FOR_DURATION_SCALING_CALCULATION: Long = 1024
    }
}

/**
 * Sonic's time stretch (Media3 1.11.1's Sonic with its 16-bit implementation folded in): the same arithmetic, step for
 * step, except at [queueEndOfStream]. Interleaved 16-bit PCM in the buffers' own byte order.
 */
internal class CleanSonic(
    private val inputSampleRateHz: Int,
    private val channelCount: Int,
    private val speed: Float,
    private val pitch: Float,
    outputSampleRateHz: Int,
) {
    private val rate: Float = inputSampleRateHz.toFloat() / outputSampleRateHz.toFloat()
    private val minPeriod: Int = inputSampleRateHz / MAXIMUM_PITCH
    private val maxPeriod: Int = inputSampleRateHz / MINIMUM_PITCH
    private val maxRequiredFrameCount: Int = 2 * maxPeriod
    private val downSampleBuffer = ShortArray(maxRequiredFrameCount)
    private var inputBuffer = ShortArray(maxRequiredFrameCount * channelCount)
    private var outputBuffer = ShortArray(maxRequiredFrameCount * channelCount)
    private var pitchBuffer = ShortArray(maxRequiredFrameCount * channelCount)
    private var inputFrameCount = 0
    private var outputFrameCount = 0
    private var pitchFrameCount = 0
    private var oldRatePosition = 0
    private var newRatePosition = 0
    private var remainingInputToCopyFrameCount = 0
    private var prevPeriod = 0
    private var minDiff = 0
    private var maxDiff = 0
    private var prevMinDiff = 0
    private var accumulatedSpeedAdjustmentError = 0.0

    val pendingInputBytes: Int get() = inputFrameCount * channelCount * BYTES_PER_SAMPLE

    val outputSize: Int
        get() {
            check(outputFrameCount >= 0)
            return outputFrameCount * channelCount * BYTES_PER_SAMPLE
        }

    fun queueInput(buffer: ByteBuffer) {
        val bytesToWrite = buffer.remaining()
        val framesToWrite = bytesToWrite / (channelCount * BYTES_PER_SAMPLE)
        inputBuffer = ensureSpaceForAdditionalFrames(inputBuffer, inputFrameCount, framesToWrite)
        buffer.asShortBuffer().get(inputBuffer, inputFrameCount * channelCount, bytesToWrite / 2)
        buffer.position(buffer.position() + bytesToWrite)
        inputFrameCount += framesToWrite
        processStreamInput()
    }

    fun getOutput(buffer: ByteBuffer) {
        check(outputFrameCount >= 0)
        val framesToRead = min(buffer.remaining() / (channelCount * BYTES_PER_SAMPLE), outputFrameCount)
        buffer.asShortBuffer().put(outputBuffer, 0, framesToRead * channelCount)
        buffer.position(buffer.position() + framesToRead * BYTES_PER_SAMPLE * channelCount)
        outputFrameCount -= framesToRead
        System.arraycopy(outputBuffer, framesToRead * channelCount, outputBuffer, 0, outputFrameCount * channelCount)
    }

    /**
     * Sends out what is still held. With pitch and rate untouched (a speed change that keeps the pitch: every Camp drift
     * correction, the Speed sheet with its pitch kept), the frames still in the input buffer pick up exactly where the
     * output left off (each skip or insert of a pitch period ends on the input frame that follows it), so they go out as
     * they are: no silence after them, so nothing for the last frames to blend into. That is a few hundredths of a
     * second played at 1x instead of the old speed. Otherwise this is Media3's drain: silence pads the stretch, and the
     * output is cut back to the length the input stands for.
     */
    fun queueEndOfStream() {
        if (pitch == 1f && rate == 1f) {
            copyToOutput(0, inputFrameCount)
            inputFrameCount = 0
            remainingInputToCopyFrameCount = 0
            pitchFrameCount = 0
            accumulatedSpeedAdjustmentError = 0.0
            return
        }
        val remainingFrameCount = inputFrameCount
        val s = (speed / pitch).toDouble()
        val r = (rate * pitch).toDouble()
        val adjustedRemainingFrames = remainingFrameCount - remainingInputToCopyFrameCount
        val expectedOutputFrames = outputFrameCount +
            ((adjustedRemainingFrames / s + remainingInputToCopyFrameCount + accumulatedSpeedAdjustmentError + pitchFrameCount) / r + 0.5).toInt()
        accumulatedSpeedAdjustmentError = 0.0
        inputBuffer = ensureSpaceForAdditionalFrames(inputBuffer, inputFrameCount, remainingFrameCount + 2 * maxRequiredFrameCount)
        inputBuffer.fill(0, remainingFrameCount * channelCount, remainingFrameCount * channelCount + 2 * maxRequiredFrameCount * channelCount)
        inputFrameCount += 2 * maxRequiredFrameCount
        processStreamInput()
        if (outputFrameCount > expectedOutputFrames) outputFrameCount = max(expectedOutputFrames, 0)
        inputFrameCount = 0
        remainingInputToCopyFrameCount = 0
        pitchFrameCount = 0
    }

    fun flush() {
        inputFrameCount = 0
        outputFrameCount = 0
        pitchFrameCount = 0
        oldRatePosition = 0
        newRatePosition = 0
        remainingInputToCopyFrameCount = 0
        prevPeriod = 0
        accumulatedSpeedAdjustmentError = 0.0
        prevMinDiff = 0
        minDiff = 0
        maxDiff = 0
    }

    private fun copyToOutput(positionFrames: Int, frameCount: Int) {
        outputBuffer = ensureSpaceForAdditionalFrames(outputBuffer, outputFrameCount, frameCount)
        System.arraycopy(inputBuffer, positionFrames * channelCount, outputBuffer, outputFrameCount * channelCount, frameCount * channelCount)
        outputFrameCount += frameCount
    }

    private fun copyInputToOutput(positionFrames: Int): Int {
        val frameCount = min(maxRequiredFrameCount, remainingInputToCopyFrameCount)
        copyToOutput(positionFrames, frameCount)
        remainingInputToCopyFrameCount -= frameCount
        return frameCount
    }

    private fun findPitchPeriod(position: Int): Int {
        // Find the pitch period. This is a critical step, and we may have to try multiple ways to get a good answer. This
        // version uses AMDF. To improve speed, we down sample by an integer factor to get in the 11 kHz range, and then
        // do it again with a narrower frequency range without down sampling.
        var period: Int
        val skip = if (inputSampleRateHz > AMDF_FREQUENCY) inputSampleRateHz / AMDF_FREQUENCY else 1
        if (channelCount == 1 && skip == 1) {
            period = findPitchPeriodInRange(inputBuffer, position, minPeriod, maxPeriod)
        } else {
            downSampleInput(position, skip)
            period = findPitchPeriodInRange(downSampleBuffer, 0, minPeriod / skip, maxPeriod / skip)
            if (skip != 1) {
                period *= skip
                var minP = period - skip * 4
                var maxP = period + skip * 4
                if (minP < minPeriod) minP = minPeriod
                if (maxP > maxPeriod) maxP = maxPeriod
                if (channelCount == 1) {
                    period = findPitchPeriodInRange(inputBuffer, position, minP, maxP)
                } else {
                    downSampleInput(position, 1)
                    period = findPitchPeriodInRange(downSampleBuffer, 0, minP, maxP)
                }
            }
        }
        val retPeriod = if (isPreviousPeriodBetter()) prevPeriod else period
        prevMinDiff = minDiff
        prevPeriod = period
        return retPeriod
    }

    private fun isPreviousPeriodBetter(): Boolean {
        if (minDiff == 0 || prevPeriod == 0) return false
        if (maxDiff > minDiff * 3) return false // Got a reasonable match this period.
        if (minDiff * 2 <= prevMinDiff * 3) return false // Mismatch is not that much greater this period.
        return true
    }

    private fun downSampleInput(position: Int, skip: Int) {
        // If skip is greater than one, average skip samples together and write them to the down-sample buffer. If
        // channelCount is greater than one, mix the channels together as we down sample.
        val frameCount = maxRequiredFrameCount / skip
        val samplesPerValue = channelCount * skip
        val start = position * channelCount
        for (i in 0 until frameCount) {
            var value = 0
            for (j in 0 until samplesPerValue) value += inputBuffer[start + i * samplesPerValue + j]
            value /= samplesPerValue
            downSampleBuffer[i] = value.toShort()
        }
    }

    private fun findPitchPeriodInRange(samples: ShortArray, position: Int, minPeriod: Int, maxPeriod: Int): Int {
        // Find the best frequency match in the range, and given a sample skip multiple. For now, just find the pitch of
        // the first channel.
        var bestPeriod = 0
        var worstPeriod = 255
        var minDiff = 1
        var maxDiff = 0
        val start = position * channelCount
        for (period in minPeriod..maxPeriod) {
            var diff = 0
            for (i in 0 until period) {
                val sVal = samples[start + i]
                val pVal = samples[start + period + i]
                diff += abs(sVal - pVal)
            }
            // Note that the highest number of samples we add into diff will be less than 256, since we skip samples.
            // Thus, diff is a 24 bit number, and we can safely multiply by numSamples without overflow.
            if (diff * bestPeriod < minDiff * period) {
                minDiff = diff
                bestPeriod = period
            }
            if (diff * worstPeriod > maxDiff * period) {
                maxDiff = diff
                worstPeriod = period
            }
        }
        this.minDiff = minDiff / bestPeriod
        this.maxDiff = maxDiff / worstPeriod
        return bestPeriod
    }

    private fun moveNewSamplesToPitchBuffer(originalOutputFrameCount: Int) {
        val frameCount = outputFrameCount - originalOutputFrameCount
        pitchBuffer = ensureSpaceForAdditionalFrames(pitchBuffer, pitchFrameCount, frameCount)
        System.arraycopy(outputBuffer, originalOutputFrameCount * channelCount, pitchBuffer, pitchFrameCount * channelCount, frameCount * channelCount)
        outputFrameCount = originalOutputFrameCount
        pitchFrameCount += frameCount
    }

    private fun removePitchFrames(frameCount: Int) {
        if (frameCount == 0) return
        System.arraycopy(pitchBuffer, frameCount * channelCount, pitchBuffer, 0, (pitchFrameCount - frameCount) * channelCount)
        pitchFrameCount -= frameCount
    }

    private fun interpolate(input: ShortArray, inputPosition: Int, oldSampleRate: Long, newSampleRate: Long): Short {
        val left = input[inputPosition]
        val right = input[inputPosition + channelCount]
        val position = newRatePosition * oldSampleRate
        val leftPosition = oldRatePosition * newSampleRate
        val rightPosition = (oldRatePosition + 1) * newSampleRate
        val ratio = rightPosition - position
        val width = rightPosition - leftPosition
        return ((ratio * left + (width - ratio) * right) / width).toInt().toShort()
    }

    private fun adjustRate(rate: Float, originalOutputFrameCount: Int) {
        if (outputFrameCount == originalOutputFrameCount) return
        var newSampleRate = (inputSampleRateHz / rate).toLong()
        var oldSampleRate = inputSampleRateHz.toLong()
        // Set these values to help with the integer math.
        while (newSampleRate != 0L && oldSampleRate != 0L && newSampleRate % 2 == 0L && oldSampleRate % 2 == 0L) {
            newSampleRate /= 2
            oldSampleRate /= 2
        }
        moveNewSamplesToPitchBuffer(originalOutputFrameCount)
        // Leave at least one frame in the pitch buffer.
        var position = 0
        while (position < pitchFrameCount - 1) {
            while ((oldRatePosition + 1) * newSampleRate > newRatePosition * oldSampleRate) {
                outputBuffer = ensureSpaceForAdditionalFrames(outputBuffer, outputFrameCount, 1)
                for (i in 0 until channelCount) {
                    outputBuffer[outputFrameCount * channelCount + i] =
                        interpolate(pitchBuffer, position * channelCount + i, oldSampleRate, newSampleRate)
                }
                newRatePosition++
                outputFrameCount++
            }
            oldRatePosition++
            if (oldRatePosition.toLong() == oldSampleRate) {
                oldRatePosition = 0
                check(newRatePosition.toLong() == newSampleRate)
                newRatePosition = 0
            }
            position++
        }
        removePitchFrames(pitchFrameCount - 1)
    }

    private fun skipPitchPeriod(position: Int, speed: Double, period: Int): Int {
        // Skip over a pitch period, and copy period/speed samples to the output.
        val newFrameCount: Int
        if (speed >= 2.0) {
            val expectedFrameCount = period / (speed - 1.0) + accumulatedSpeedAdjustmentError
            newFrameCount = Math.round(expectedFrameCount).toInt()
            accumulatedSpeedAdjustmentError = expectedFrameCount - newFrameCount
        } else {
            newFrameCount = period
            val expectedInputToCopy = period * (2.0 - speed) / (speed - 1.0) + accumulatedSpeedAdjustmentError
            remainingInputToCopyFrameCount = Math.round(expectedInputToCopy).toInt()
            accumulatedSpeedAdjustmentError = expectedInputToCopy - remainingInputToCopyFrameCount
        }
        outputBuffer = ensureSpaceForAdditionalFrames(outputBuffer, outputFrameCount, newFrameCount)
        overlapAdd(newFrameCount, outputBuffer, outputFrameCount, inputBuffer, position, inputBuffer, position + period)
        outputFrameCount += newFrameCount
        return newFrameCount
    }

    private fun insertPitchPeriod(position: Int, speed: Double, period: Int): Int {
        // Insert a pitch period, and determine how much input to copy directly.
        val newFrameCount: Int
        if (speed < 0.5) {
            val expectedFrameCount = period * speed / (1.0 - speed) + accumulatedSpeedAdjustmentError
            newFrameCount = Math.round(expectedFrameCount).toInt()
            accumulatedSpeedAdjustmentError = expectedFrameCount - newFrameCount
        } else {
            newFrameCount = period
            val expectedInputToCopy = period * (2.0 * speed - 1.0) / (1.0 - speed) + accumulatedSpeedAdjustmentError
            remainingInputToCopyFrameCount = Math.round(expectedInputToCopy).toInt()
            accumulatedSpeedAdjustmentError = expectedInputToCopy - remainingInputToCopyFrameCount
        }
        outputBuffer = ensureSpaceForAdditionalFrames(outputBuffer, outputFrameCount, period + newFrameCount)
        System.arraycopy(inputBuffer, position * channelCount, outputBuffer, outputFrameCount * channelCount, period * channelCount)
        overlapAdd(newFrameCount, outputBuffer, outputFrameCount + period, inputBuffer, position + period, inputBuffer, position)
        outputFrameCount += period + newFrameCount
        return newFrameCount
    }

    private fun changeSpeed(speed: Double) {
        if (inputFrameCount < maxRequiredFrameCount) return
        val frameCount = inputFrameCount
        var positionFrames = 0
        do {
            if (remainingInputToCopyFrameCount > 0) {
                positionFrames += copyInputToOutput(positionFrames)
            } else {
                val period = findPitchPeriod(positionFrames)
                positionFrames += if (speed > 1.0) {
                    period + skipPitchPeriod(positionFrames, speed, period)
                } else {
                    insertPitchPeriod(positionFrames, speed, period)
                }
            }
        } while (positionFrames + maxRequiredFrameCount <= frameCount)
        removeProcessedInputFrames(positionFrames)
    }

    private fun removeProcessedInputFrames(positionFrames: Int) {
        val remainingFrames = inputFrameCount - positionFrames
        System.arraycopy(inputBuffer, positionFrames * channelCount, inputBuffer, 0, remainingFrames * channelCount)
        inputFrameCount = remainingFrames
    }

    private fun processStreamInput() {
        // Resample as many pitch periods as we have buffered on the input.
        val originalOutputFrameCount = outputFrameCount
        val s = (speed / pitch).toDouble()
        val r = rate * pitch
        if (s > MINIMUM_SPEEDUP_RATE.toDouble() || s < MINIMUM_SLOWDOWN_RATE.toDouble()) {
            changeSpeed(s)
        } else {
            copyToOutput(0, inputFrameCount)
            inputFrameCount = 0
        }
        if (r != 1f) adjustRate(r, originalOutputFrameCount)
    }

    private fun overlapAdd(
        frameCount: Int,
        out: ShortArray,
        outPosition: Int,
        rampDown: ShortArray,
        rampDownPosition: Int,
        rampUp: ShortArray,
        rampUpPosition: Int,
    ) {
        for (i in 0 until channelCount) {
            var o = outPosition * channelCount + i
            var u = rampUpPosition * channelCount + i
            var d = rampDownPosition * channelCount + i
            for (t in 0 until frameCount) {
                out[o] = ((rampDown[d] * (frameCount - t) + rampUp[u] * t) / frameCount).toShort()
                o += channelCount
                d += channelCount
                u += channelCount
            }
        }
    }

    /** [buffer] with room for [additionalFrameCount] more frames after its first [frameCount], grown as Media3 grows it. */
    private fun ensureSpaceForAdditionalFrames(buffer: ShortArray, frameCount: Int, additionalFrameCount: Int): ShortArray {
        val currentCapacityFrames = buffer.size / channelCount
        if (frameCount + additionalFrameCount <= currentCapacityFrames) return buffer
        val newCapacityFrames = 3 * currentCapacityFrames / 2 + additionalFrameCount
        return buffer.copyOf(newCapacityFrames * channelCount)
    }

    private companion object {
        const val BYTES_PER_SAMPLE: Int = 2
        const val MINIMUM_PITCH: Int = 65
        const val MAXIMUM_PITCH: Int = 400
        const val AMDF_FREQUENCY: Int = 4000
        const val MINIMUM_SPEEDUP_RATE: Float = 1.00001f
        const val MINIMUM_SLOWDOWN_RATE: Float = 0.99999f
    }
}
