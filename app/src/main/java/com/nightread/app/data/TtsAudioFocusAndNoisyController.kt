package com.nightread.app.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import androidx.core.content.ContextCompat

internal class TtsAudioFocusAndNoisyController(
    private val appContext: Context,
    private val mainHandler: Handler,
    private val isReleased: () -> Boolean,
    private val isActive: () -> Boolean,
    private val isPlaying: () -> Boolean,
    private val onPause: () -> Unit,
    private val onPauseForTransientLoss: () -> Unit,
    private val onResumeAfterTransientLoss: () -> Unit,
    private val onAudioBecomingNoisy: () -> Unit,
    private val onDuckVolumeRestored: () -> Unit
) {
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var pausedByTransientFocusLoss = false
    private var isNoisyReceiverRegistered = false

    var duckingVolumeScale: Float = 1.0f
        private set

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                mainHandler.post {
                    if (!isReleased() && isPlaying()) {
                        onPause()
                        onAudioBecomingNoisy()
                    }
                }
            }
        }
    }

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            if (isReleased()) return@post
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    pausedByTransientFocusLoss = false
                    duckingVolumeScale = 1.0f
                    if (isPlaying()) {
                        onPause()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (isPlaying()) {
                        pausedByTransientFocusLoss = true
                        onPauseForTransientLoss()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    if (isPlaying()) {
                        duckingVolumeScale = 0.25f
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    val wasDucked = duckingVolumeScale < 0.99f
                    duckingVolumeScale = 1.0f
                    if (pausedByTransientFocusLoss && isActive()) {
                        pausedByTransientFocusLoss = false
                        onResumeAfterTransientLoss()
                    } else if (wasDucked && isPlaying()) {
                        onDuckVolumeRestored()
                    }
                }
            }
        }
    }

    fun resetTransientAndDuckState() {
        pausedByTransientFocusLoss = false
        duckingVolumeScale = 1.0f
    }

    fun clearTransientFocusLoss() {
        pausedByTransientFocusLoss = false
    }

    fun registerBecomingNoisyReceiver() {
        if (isNoisyReceiverRegistered || isReleased()) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                becomingNoisyReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isNoisyReceiverRegistered = true
        }
    }

    fun unregisterBecomingNoisyReceiver() {
        if (!isNoisyReceiverRegistered) return
        runCatching {
            appContext.unregisterReceiver(becomingNoisyReceiver)
        }
        isNoisyReceiverRegistered = false
    }

    fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        if (hasAudioFocus) return true
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        hasAudioFocus = granted
        return granted
    }

    fun abandonAudioFocus() {
        if (!hasAudioFocus) return
        val am = audioManager
        if (am != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(audioFocusChangeListener)
            }
        }
        hasAudioFocus = false
    }
}
