/*
 * SPDX-FileCopyrightText: 2026 arikw
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.chiller3.bcr

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.util.Log

/**
 * Captures the far end of a VoIP call (eg. WhatsApp): a copy of everything played with usage
 * [AudioAttributes.USAGE_VOICE_COMMUNICATION], taken through an audio policy loopback mix. The
 * audio keeps playing to the speaker or earpiece as usual (LOOP_BACK|RENDER).
 *
 * The AudioPolicy classes are @SystemApi, so they are reached through reflection. They are in the
 * hidden API "sdk" list, so reflection is not blocked. The caller must be a privileged app with
 * MODIFY_AUDIO_ROUTING and CAPTURE_VOICE_COMMUNICATION_OUTPUT.
 *
 * Audio from an app that set its capture policy to ALLOW_CAPTURE_BY_NONE is not delivered (silence).
 */
class VoipCapture(private val context: Context, sampleRate: Int) : AutoCloseable {
    companion object {
        private val TAG = VoipCapture::class.java.simpleName

        /** Pseudo audio source number meaning "VoIP far end" in [RecorderThread]'s source list. */
        const val SOURCE_VOIP_DOWNLINK = -1000

        private const val PKG = "android.media.audiopolicy"
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val policy: Any
    private val mix: Any
    private var registered = false

    init {
        val ruleBuilderClass = Class.forName("$PKG.AudioMixingRule\$Builder")
        val ruleClass = Class.forName("$PKG.AudioMixingRule")
        val mixClass = Class.forName("$PKG.AudioMix")
        val mixBuilderClass = Class.forName("$PKG.AudioMix\$Builder")
        val policyClass = Class.forName("$PKG.AudioPolicy")
        val policyBuilderClass = Class.forName("$PKG.AudioPolicy\$Builder")

        val ruleMatchUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
        val routeLoopBack = mixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
        val routeRender = mixClass.getField("ROUTE_FLAG_RENDER").getInt(null)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .build()

        val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
        ruleBuilderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.java)
            .invoke(ruleBuilder, attrs, ruleMatchUsage)
        val rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
        mixBuilderClass.getMethod("setRouteFlags", Int::class.java)
            .invoke(mixBuilder, routeLoopBack or routeRender)
        mix = mixBuilderClass.getMethod("build").invoke(mixBuilder)!!

        val policyBuilder = policyBuilderClass.getConstructor(Context::class.java)
            .newInstance(context)
        policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
        policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)!!

        val result = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass)
            .invoke(audioManager, policy) as Int
        if (result != 0) { // AudioManager.SUCCESS (@SystemApi)
            throw Exception("registerAudioPolicy failed: $result")
        }
        registered = true
        Log.i(TAG, "Registered VoIP loopback audio policy at $sampleRate Hz")
    }

    /** Create the [AudioRecord] that reads the captured far-end audio. */
    fun createAudioRecord(): AudioRecord {
        val method = policy.javaClass.getMethod("createAudioRecordSink", mix.javaClass)
        return method.invoke(policy, mix) as AudioRecord
    }

    override fun close() {
        if (registered) {
            try {
                AudioManager::class.java.getMethod("unregisterAudioPolicy", policy.javaClass)
                    .invoke(audioManager, policy)
                Log.i(TAG, "Unregistered VoIP loopback audio policy")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister audio policy", e)
            }
            registered = false
        }
    }
}
