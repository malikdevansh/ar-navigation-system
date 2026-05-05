package com.navigationapp.feedback

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID

/**
 * VoiceGuidanceManager
 * ─────────────────────
 * Wraps Android's TextToSpeech engine for navigation audio output.
 *
 * Features:
 *  - On-device TTS (no network required)
 *  - Configurable speech rate (user preference)
 *  - Priority queue: FLUSH for critical alerts, ADD for normal guidance
 *  - Utterance ID tracking for callbacks
 *  - Graceful init failure handling
 *
 * Design note:
 *  TTS engine initialization is async. Calls to speak() before init
 *  is complete are queued internally and replayed on ready.
 */
class VoiceGuidanceManager(private val context: Context) {

    companion object {
        private const val TAG = "VoiceGuidanceManager"
        private const val DEFAULT_SPEECH_RATE  = 1.0f
        private const val DEFAULT_SPEECH_PITCH = 1.0f
        // INVARIANT 12: Bound cache size to prevent long-run heap drift
        private const val MAX_COOLDOWN_ENTRIES = 64
    }

    private var tts: TextToSpeech? = null
    private var isInitialized = false

    // Queue for messages received before TTS is ready
    private val pendingQueue = mutableListOf<Pair<String, Int>>()

    // Semantic Cooldown Cache
    private val statementCooldowns = HashMap<String, Long>()
    private val DEFAULT_COOLDOWN_MS = 6000L // 6 seconds
    private var lastSpeakTimeMs = 0L
    private val GLOBAL_COOLDOWN_MS = 2500L
    private var lastSpokenText: String? = null

    // Callback for upstream monitoring (optional)
    var onSpeechStarted: ((String) -> Unit)? = null
    var onSpeechFinished: ((String) -> Unit)? = null

    init {
        initTTS()
    }

    // ── Initialization ───────────────────────────────────────

    private fun initTTS() {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val langResult = tts?.setLanguage(Locale.US)

                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Log.e(TAG, "TTS language not supported. Trying default locale.")
                    tts?.setLanguage(Locale.getDefault())
                }

                applySpeechSettings()
                setupProgressListener()

                isInitialized = true
                Log.d(TAG, "TTS engine initialized.")

                // Flush any queued messages
                flushPendingQueue()

            } else {
                Log.e(TAG, "TTS initialization failed with status: $status")
            }
        }
    }

    private fun applySpeechSettings() {
        val prefs = context.getSharedPreferences("nav_prefs", Context.MODE_PRIVATE)
        val rate  = prefs.getFloat("tts_speed", DEFAULT_SPEECH_RATE)
        tts?.setSpeechRate(rate)
        tts?.setPitch(DEFAULT_SPEECH_PITCH)
    }

    private fun setupProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                utteranceId?.let { onSpeechStarted?.invoke(it) }
            }
            override fun onDone(utteranceId: String?) {
                utteranceId?.let { onSpeechFinished?.invoke(it) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                Log.e(TAG, "TTS error for utterance: $utteranceId")
            }
        })
    }

    // ── Public API ───────────────────────────────────────────

    /**
     * Speak the given text.
     *
     * @param text      The message to speak
     * @param queueMode TextToSpeech.QUEUE_FLUSH (interrupt) or QUEUE_ADD (append)
     *                  Use FLUSH for critical obstacle alerts.
     *                  Use ADD for normal turn-by-turn guidance.
     */
    fun speak(
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH, // default to FLUSH to prevent stale instructions
        isCritical: Boolean = false
    ) {
        if (!isInitialized) {
            pendingQueue.add(Pair(text, queueMode))
            return
        }

        // Semantic Cooldown Intelligence 
        val now = System.currentTimeMillis()
        val lastSpokenThisText = statementCooldowns[text]
        val isSameAsLast = (text == lastSpokenText)
        
        if (isCritical) {
            // Critical alerts only bypass cooldown if the state changes!
            if (isSameAsLast) {
                // Prevent repeated STOP spam if state hasn't changed
                if (lastSpokenThisText != null && (now - lastSpokenThisText) < DEFAULT_COOLDOWN_MS) {
                    return
                }
            }
            // If text is different, bypass completely (0ms delay) to ensure fast reaction
        } else {
            // GUARD 7 — Voice Synchronization Lock:
            // Drop non-critical speech if TTS is currently speaking.
            // This prevents backlog buildup and sentence overlap.
            // Non-critical instructions are re-evaluated next frame anyway.
            if (isSpeaking()) {
                return
            }
            // Global cooldown to pace natural speech and prevent machine-gunning
            if ((now - lastSpeakTimeMs) < GLOBAL_COOLDOWN_MS) {
                return
            }
            // Cooldown for repeating the exact same text
            if (lastSpokenThisText != null && (now - lastSpokenThisText) < DEFAULT_COOLDOWN_MS) {
                // Completely disregard repetitive nagging commands
                return
            }
        }
        
        lastSpeakTimeMs = now
        lastSpokenText = text
        // INVARIANT 12: Evict oldest entries to prevent unbounded HashMap growth over long sessions
        if (statementCooldowns.size >= MAX_COOLDOWN_ENTRIES) {
            val oldest = statementCooldowns.minByOrNull { it.value }?.key
            if (oldest != null) statementCooldowns.remove(oldest)
        }
        statementCooldowns[text] = now

        val utteranceId = UUID.randomUUID().toString()
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }

        // INVARIANT 8: Honor the queueMode parameter — FLUSH for critical (interrupt), ADD for normal
        tts?.speak(text, queueMode, params, utteranceId)
        Log.v(TAG, "Speaking [mode=$queueMode]: $text")
    }

    /**
     * Immediately stop all speech output.
     * Use for emergency stops or when user mutes app.
     */
    fun stopSpeaking() {
        tts?.stop()
    }

    /**
     * Update speech rate from user preferences.
     * Can be called at runtime (from SettingsActivity).
     */
    fun setSpeechRate(rate: Float) {
        tts?.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
    }

    /**
     * Check if TTS is currently speaking.
     */
    fun isSpeaking(): Boolean = tts?.isSpeaking == true

    // ── Private Helpers ──────────────────────────────────────

    private fun flushPendingQueue() {
        pendingQueue.forEach { (text, mode) -> speak(text, mode) }
        pendingQueue.clear()
    }

    // ── Lifecycle ────────────────────────────────────────────

    /**
     * Must be called in Activity.onDestroy() to release engine resources.
     */
    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        isInitialized = false
        Log.d(TAG, "TTS engine shut down.")
    }
}
