package com.workbuddy.wordbook

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 发音播放器 v1.3：
 * 1) 优先播放在线真人录音（有道词典语音库，国内访问快，单词/例句都支持）；
 * 2) 播放失败（断网/超时）时自动回退到系统 TTS 引擎；
 * 3) 系统 TTS 自身带语言回退（美音→英音→默认）和初始化重试。
 */
class TtsPlayer(context: Context) {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var player: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var ready = false
        private set

    /** 正在播在线音频的标记，防止 TTS 和录音同时出声 */
    private val playingOnline = AtomicBoolean(false)

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                val result = engine.setLanguage(Locale.US)
                if (result == TextToSpeech.LANG_MISSING_DATA ||
                    result == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    val fallback = engine.setLanguage(Locale.UK)
                    if (fallback == TextToSpeech.LANG_MISSING_DATA ||
                        fallback == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        engine.setLanguage(Locale.getDefault())
                    }
                }
                engine.setSpeechRate(0.9f)
                ready = true
            } else {
                ready = false
            }
        }
    }

    /** 对外入口：播单词或例句 */
    fun speak(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        stopTts()
        Thread {
            if (playOnline(t)) return@Thread
            mainHandler.post { speakWithTts(t) }
        }.start()
    }

    /** 在线真人录音：有道 dictvoice，type=2 英式真人发音 */
    private fun playOnline(text: String): Boolean {
        playingOnline.set(true)
        var mp: MediaPlayer? = null
        return try {
            val url = "https://dict.youdao.com/dictvoice?audio=" +
                    URLEncoder.encode(text, "UTF-8") + "&type=2"
            mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(url)
            mp.prepare() // 后台线程阻塞加载，不卡界面
            mp.setOnCompletionListener { done ->
                done.release()
                if (player === done) player = null
                playingOnline.set(false)
            }
            mp.setOnErrorListener { p, _, _ ->
                if (player === p) player = null
                playingOnline.set(false)
                p.release()
                true
            }
            player = mp
            mp.start()
            true
        } catch (e: Exception) {
            playingOnline.set(false)
            try {
                mp?.release()
            } catch (ignored: Exception) {
            }
            false
        }
    }

    private fun speakWithTts(text: String) {
        if (playingOnline.get()) return
        if (ready) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "taotao")
        } else {
            // TTS 初始化中：等 800ms 再试一次
            Thread {
                Thread.sleep(800)
                if (ready && !playingOnline.get()) {
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "taotao")
                }
            }.start()
        }
    }

    private fun stopTts() {
        try {
            tts?.stop()
        } catch (ignored: Exception) {
        }
    }

    /** 停掉当前所有声音 */
    fun stop() {
        stopTts()
        try {
            player?.let { p ->
                player = null
                p.stop()
                p.release()
            }
        } catch (ignored: Exception) {
        }
        playingOnline.set(false)
    }

    fun shutdown() {
        stop()
        try {
            tts?.shutdown()
        } catch (ignored: Exception) {
        }
        tts = null
        ready = false
    }
}
