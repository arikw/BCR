/*
 * SPDX-FileCopyrightText: 2026 arikw
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.chiller3.bcr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Simple automatic gain control for one channel of interleaved 16-bit PCM.
 *
 * Used for the microphone channel of VoIP recordings: the raw MIC source has no gain processing
 * (unlike the VoIP app's own VOICE_COMMUNICATION capture), so speech is much quieter than the far
 * end. The gain follows a slow peak envelope: it drops quickly when the signal gets loud and rises
 * slowly when it gets quiet, up to [maxGain]. Below [noiseFloor] the gain is not raised further, so
 * silence and background hiss are not pumped up.
 */
class MicAgc(
    sampleRate: Int,
    private val targetPeak: Float = 16000f,
    private val maxGain: Float = 16f, // +24 dB
    private val noiseFloor: Float = 150f,
) {
    // Per-sample envelope release (~1.5 s) and gain rise (~3 dB/s at most).
    private val envRelease = 1f - 1f / (1.5f * sampleRate)
    private val gainRise = 1f + 0.35f / sampleRate
    private var envelope = 0f
    // Start at +12 dB: the raw mic is known to be quiet, so the first words are not lost.
    private var gain = 4f

    /** Apply in place to [channel] of [channels] in [buf] (position 0 to limit, little-endian). */
    fun process(buf: ByteBuffer, channel: Int, channels: Int) {
        val le = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = 2 * channels
        val frames = buf.limit() / frameBytes

        for (i in 0 until frames) {
            val pos = i * frameBytes + 2 * channel
            val x = le.getShort(pos).toFloat()

            envelope = max(abs(x), envelope * envRelease)

            val wanted = if (envelope < noiseFloor) {
                gain // hold: don't raise the gain on silence
            } else {
                min(maxGain, max(1f, targetPeak / envelope))
            }
            // Fall at once (avoids clipping on a sudden loud sound), rise slowly.
            gain = if (wanted < gain) wanted else min(wanted, gain * gainRise)

            val y = (x * gain).coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat())
            le.putShort(pos, y.toInt().toShort())
        }
    }
}
