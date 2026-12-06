package kr.happycall.local

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Only the platform's explicitly on-device recognizer and offline Korean voices are used. */
class OfflineVoice(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onRecognition: (String) -> Unit,
    private val onChanged: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) stopSpeaking() }
        .build()
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var recognitionGeneration = 0
    private var utteranceGeneration = 0
    private var closed = false
    var listening = false
        private set
    var speaking = false
        private set
    var koreanVoiceReady = false
        private set
    val recognitionAvailable: Boolean
        get() = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    init {
        tts = TextToSpeech(context) { status -> handler.post {
            if (closed) return@post
            if (status == TextToSpeech.SUCCESS) {
                val voice = tts?.voices.orEmpty()
                    .filter {
                        it.locale.language == "ko" && !it.isNetworkConnectionRequired &&
                            !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                    }
                    .maxWithOrNull(compareBy<android.speech.tts.Voice> { it.quality }.thenBy { -it.latency })
                if (voice != null) {
                    koreanVoiceReady = tts?.setVoice(voice) == TextToSpeech.SUCCESS
                    tts?.setSpeechRate(0.95f)
                    tts?.setAudioAttributes(attributes)
                }
            }
            onChanged()
        } }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = updateUtterance(id, true)
            override fun onDone(id: String?) = updateUtterance(id, false)
            @Deprecated("Android callback")
            override fun onError(id: String?) = updateUtterance(id, false, "기기 음성 재생에 실패했습니다.")
            override fun onError(id: String?, code: Int) =
                updateUtterance(id, false, "기기 음성 재생에 실패했습니다. 한국어 음성 데이터와 미디어 음량을 확인해 주세요.")
        })
    }

    private fun updateUtterance(id: String?, active: Boolean, error: String? = null) {
        handler.post {
            if (closed || id != "voice-$utteranceGeneration") return@post
            speaking = active
            if (!active) audioManager.abandonAudioFocusRequest(focus)
            if (error != null) onStatus(error)
            onChanged()
        }
    }

    fun speak(text: String): Boolean {
        cancelListening()
        stopSpeaking()
        if (closed || !koreanVoiceReady) {
            onStatus("오프라인 한국어 TTS가 준비되지 않았습니다. 설정에서 한국어 음성 데이터를 설치하거나 텍스트로 시험해 주세요.")
            return false
        }
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            onStatus("지금은 다른 앱이 오디오를 사용 중입니다. 답변은 화면에서 확인할 수 있습니다.")
            return false
        }
        speaking = true
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voice-$utteranceGeneration")
        if (result != TextToSpeech.SUCCESS) {
            speaking = false
            audioManager.abandonAudioFocusRequest(focus)
            onStatus("음성을 재생하지 못했습니다. 답변은 화면에서 확인해 주세요.")
        }
        onChanged()
        return result == TextToSpeech.SUCCESS
    }

    fun stopSpeaking() {
        utteranceGeneration++
        tts?.stop()
        speaking = false
        audioManager.abandonAudioFocusRequest(focus)
        onChanged()
    }

    fun listen() {
        stopSpeaking()
        cancelListening()
        if (closed) return
        if (!recognitionAvailable) {
            onStatus("이 기기에서 앱용 오프라인 음성 인식을 사용할 수 없습니다. 고객 답변을 직접 입력해 주세요.")
            return
        }
        val generation = ++recognitionGeneration
        val local = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = local
        local.setRecognitionListener(object : RecognitionListener {
            fun current() = !closed && generation == recognitionGeneration
            override fun onReadyForSpeech(params: Bundle?) {
                if (current()) { listening = true; onStatus("고객 역할로 말씀해 주세요. 말을 마치면 자동으로 처리합니다."); onChanged() }
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (current()) { listening = false; onChanged() } }
            override fun onError(error: Int) {
                if (!current()) return
                listening = false
                val message = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말씀을 듣지 못했습니다. 다시 누르거나 직접 입력해 주세요."
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "오프라인 한국어 음성 인식이 준비되지 않았습니다. 음성 인식 언어를 확인하고, 우선 입력으로 시험해 주세요."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요합니다. 권한 없이도 직접 입력할 수 있습니다."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성 인식이 아직 처리 중입니다. 잠시 후 다시 눌러 주세요."
                    else -> "오프라인 음성 인식을 시작하지 못했습니다(코드 $error). 고객 답변을 직접 입력할 수 있습니다."
                }
                onStatus(message)
                onChanged()
            }
            override fun onResults(results: Bundle?) {
                if (!current()) return
                listening = false
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                onChanged()
                if (text.isNotBlank()) onRecognition(text) else onStatus("인식된 말이 없습니다. 다시 말씀해 주세요.")
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.KOREA.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        try {
            listening = true
            local.startListening(intent)
            onChanged()
        } catch (error: Exception) {
            cancelListening()
            onStatus("오프라인 음성 인식을 열 수 없습니다. 입력으로 대화를 시험해 주세요.")
        }
    }

    fun finishListening() { recognizer?.stopListening() }

    fun cancelListening() {
        recognitionGeneration++
        listening = false
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        onChanged()
    }

    fun close() {
        closed = true
        cancelListening()
        stopSpeaking()
        tts?.shutdown()
        tts = null
    }
}
