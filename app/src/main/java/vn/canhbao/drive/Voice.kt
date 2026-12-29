package vn.canhbao.drive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import vn.canhbao.core.Event
import vn.canhbao.data.Prefs
import java.util.Locale

/** Đọc cảnh báo tiếng Việt, tạm giảm nhạc khi đọc. Âm thanh ra loa xe qua Android Auto hoặc Bluetooth. */
class Voice(ctx: Context) : AutoCloseable {
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    @Volatile private var ready = false
    private var n = 0
    private val tts: TextToSpeech = TextToSpeech(ctx) { status -> if (status == TextToSpeech.SUCCESS) init() }

    private fun init() {
        tts.setAudioAttributes(attrs)
        val r = tts.setLanguage(Locale.forLanguageTag("vi-VN"))
        ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        tts.setSpeechRate(1.1f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = done(id)
            @Deprecated("Bắt buộc phải có")
            override fun onError(id: String?) = done(id)
            override fun onStop(id: String?, interrupted: Boolean) = done(id)
        })
    }

    private fun done(id: String?) { if (id == n.toString()) audio.abandonAudioFocusRequest(focus) }

    fun speak(events: List<Event>, prefs: Prefs) {
        if (!prefs.voice || !ready) return
        val say = events.filter { e -> e !is Event.Ahead || e.poi.kind.camera || prefs.voiceTurns }
        if (say.isEmpty()) return
        // Quá tốc độ và camera quan trọng nhất: đọc trước, cắt câu đang đọc dở.
        val sorted = say.sortedBy {
            when (it) { is Event.Overspeed -> 0; is Event.Ahead -> if (it.poi.kind.camera) 1 else 3; is Event.LimitChanged -> 2 }
        }.take(2)
        val urgent = sorted.first().let { it is Event.Overspeed || (it is Event.Ahead && it.poi.kind.camera) }
        audio.requestAudioFocus(focus)
        n++
        tts.speak(sorted.joinToString(". ") { it.speech }, if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, n.toString())
    }

    override fun close() {
        tts.stop()
        tts.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }
}
