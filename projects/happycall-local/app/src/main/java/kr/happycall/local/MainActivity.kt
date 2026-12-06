package kr.happycall.local

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var root: LinearLayout
    private lateinit var content: ScrollView
    private lateinit var statusView: TextView
    private lateinit var voice: OfflineVoice
    private var transcriptView: LinearLayout? = null
    private var editor: EditText? = null
    private var microphone: Button? = null
    private var sendButton: Button? = null
    private var voiceSummary: TextView? = null
    private var brain: LocalBrain? = null
    private var requestJob: Job? = null
    private var summaryJob: Job? = null
    private var initializeJob: Job? = null
    private var importJob: Job? = null
    private var generation = 0
    private var loading = false
    private var thinking = false
    private var ready = false
    private var currentTab = "chat"
    private var stage = CallStage.IDLE
    private val session = ConversationSession()
    private val handoffTracker = HandoffTracker()
    private var handoffSummary: String? = null
    private var handoffSummarySource = "customer_quotes"
    private var handoffReason: String? = null
    private var summaryGenerating = false
    private var handoffDialog: AlertDialog? = null
    private var handoffSummaryView: TextView? = null
    private var handoffSummaryStatusView: TextView? = null
    private var handoffAccepted = false
    private val inferenceRuns = mutableListOf<JSONObject>()
    private var inferenceSequence = 0
    private var pendingRetry: String? = null
    private var serviceContext = "휴대폰 수리 후 사용 상태를 확인하는 해피콜입니다. 수리 이력이나 비용은 제공된 정보가 없으면 추측하지 않습니다."
    private var autoRead = true
    private var useGpu = true
    private var refreshVoiceOnResume = false
    private val ink = Color.rgb(30, 39, 62)
    private val muted = Color.rgb(88, 103, 127)
    private val purple = Color.rgb(79, 84, 215)
    private val pageBackground = Color.rgb(245, 246, 252)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences("local-settings", MODE_PRIVATE)
        useGpu = preferences.getBoolean("gpu", true)
        autoRead = preferences.getBoolean("autoRead", true)
        serviceContext = preferences.getString("serviceContext", serviceContext).orEmpty()
        window.setDecorFitsSystemWindows(false)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBackground)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                WindowInsets.CONSUMED
            }
        }
        val top = column().apply {
            setPadding(dp(20), dp(18), dp(20), dp(12))
            addView(label("해피콜 로컬", 25, true))
            addView(label("기기 내 AI · 통화 연습 · 0.2.2", 14).apply { setTextColor(purple) })
        }
        root.addView(top)
        statusView = label("먼저 AI 모델을 준비해 주세요.", 14).apply {
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setBackgroundColor(Color.rgb(232, 235, 252))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(statusView)
        content = ScrollView(this).apply { isFillViewport = true }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        val navigation = LinearLayout(this).apply { setPadding(dp(12), dp(4), dp(12), dp(8)) }
        navigation.addView(button("대화 연습", false) { showChat() }, LinearLayout.LayoutParams(0, dp(52), 1f))
        navigation.addView(button("AI · 음성 설정", false) { showSettings() }, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(navigation)
        setContentView(root)
        voice = OfflineVoice(this, ::status, ::handleRecognizedSpeech, ::updateAudioUi)
        if (ModelStore.modelFile(this).isFile) {
            showChat()
            status("모델 파일이 있습니다. AI 불러오기를 눌러 주세요.")
        } else showSettings()
    }

    private fun page(): LinearLayout {
        transcriptView = null
        editor = null
        microphone = null
        sendButton = null
        voiceSummary = null
        content.removeAllViews()
        return column().apply {
            setPadding(dp(20), dp(20), dp(20), dp(24))
            content.addView(this)
        }
    }

    private fun showChat() {
        currentTab = "chat"
        val container = page()
        container.addView(label("해피콜 연습실", 23, true))
        container.addView(note("실제 전화는 발신하지 않습니다. 고객 역할로 말하거나 입력해 로컬 AI의 반응을 시험하세요."))
        if (!ready) {
            container.addView(button(if (loading) "AI를 준비하고 있어요…" else "AI 불러오기") { loadModel() }.apply { isEnabled = !loading })
        }
        val controls = LinearLayout(this)
        controls.addView(button("새 대화 시작") { beginCall() }, LinearLayout.LayoutParams(0, dp(54), 1f))
        controls.addView(button("멈추기", false) { interrupt("생성과 음성 재생을 멈췄습니다.") }, LinearLayout.LayoutParams(0, dp(54), 1f))
        container.addView(controls)
        container.addView(label(stageLabel(), 14, true).apply { setPadding(0, dp(10), 0, dp(10)); setTextColor(purple) })
        if (stage == CallStage.HANDOFF_PENDING || stage == CallStage.HANDOFF) {
            val summaryCard = column().apply {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = round(Color.rgb(232, 242, 239))
                addView(label(if (stage == CallStage.HANDOFF_PENDING) "직접 응대를 기다리고 있습니다" else "직접 응대 중", 18, true))
                addView(note(handoffSummary ?: HandoffSummary.fallback(handoffTracker.customerStatements)))
                if (stage == CallStage.HANDOFF_PENDING) addView(button("불편사항 확인 · 이어받기") { showHandoffDialog() })
            }
            container.addView(summaryCard)
        }
        val messages = column()
        transcriptView = messages
        if (session.messages.isEmpty()) messages.addView(note("AI를 불러온 뒤 새 대화를 시작하면 첫 인사를 건넵니다."))
        else session.messages.forEach(::renderMessage)
        container.addView(messages)
        val input = EditText(this).apply {
            hint = "고객 답변을 입력하세요"
            textSize = 17f
            setTextColor(ink)
            setHintTextColor(muted)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = round(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(400))
        }
        editor = input
        container.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val row = LinearLayout(this)
        val mic = button("말하기", false) { microphonePressed() }
        microphone = mic
        row.addView(mic, LinearLayout.LayoutParams(0, dp(54), 1f))
        val send = button("답변 보내기") { submit(input.text.toString()) }
        sendButton = send
        row.addView(send, LinearLayout.LayoutParams(0, dp(54), 1f))
        container.addView(row)
        pendingRetry?.let { retryText ->
            container.addView(button("같은 답변으로 다시 생성", false) { submit(retryText, retry = true) }.apply {
                isEnabled = ready && !thinking && !loading && stage in activeStages
            })
        }
        container.addView(note("말하기를 누르면 재생 중인 안내가 멈춥니다. 현재 버전은 버튼으로 말할 차례를 전환합니다."))
        container.addView(button("요약 보고 직접 응대", false) {
            if (stage == CallStage.IDLE || stage == CallStage.ENDED) status("먼저 대화를 시작해 주세요.")
            else if (stage == CallStage.HANDOFF_PENDING) showHandoffDialog()
            else if (stage == CallStage.HANDOFF) status("이미 직접 응대 모드입니다. 자동 답변은 중지되어 있습니다.")
            else beginHandoff("operator_requested_handoff")
        })
        container.addView(button("연습 종료", false) {
            interrupt("대화 연습을 종료했습니다.")
            dismissHandoffDialog()
            stage = CallStage.ENDED
            pendingRetry = null
            showChat()
        })
        if (inferenceRuns.isNotEmpty()) container.addView(button("최근 AI 원문 보기", false) { showInferenceDetails() })
        if (session.messages.isNotEmpty()) {
            container.addView(button("대화·AI 진단 기록 공유", false) { exportTranscript() })
            container.addView(note("공유 기록에는 고객 입력, AI가 만든 원문, 앱의 처리 결과가 포함됩니다."))
        }
        updateAudioUi()
    }

    private fun showSettings() {
        if (currentTab == "chat" && ::voice.isInitialized) interrupt("음성·AI 생성을 멈추고 설정을 열었습니다.")
        dismissHandoffDialog()
        currentTab = "settings"
        val container = page()
        container.addView(label("폰 안에서 준비하는 AI", 23, true))
        container.addView(note("PC와 외부 AI API 키 없이 사용합니다. 처음 한 번 모델과 한국어 음성 데이터를 준비해야 합니다."))
        container.addView(label("1. AI 모델", 18, true))
        container.addView(note("권장 모델: Gemma 4 E2B · 약 2.6 GB\n파일 이름: ${ModelStore.MODEL_FILENAME}\n파일을 가져올 때 앱 내부로 복사하므로 추가 여유 공간이 필요합니다."))
        container.addView(button("공식 모델 페이지 열기", false) {
            AlertDialog.Builder(this)
                .setTitle("휴대폰에서 모델 받기")
                .setMessage("공식 페이지의 Files and versions에서 ${ModelStore.MODEL_FILENAME} 파일을 내려받으세요. 다른 GPU·NPU용 파일은 선택하지 마세요. 다운로드가 끝나면 이 앱으로 돌아와 모델 파일 가져오기를 누르세요.")
                .setPositiveButton("페이지 열기") { _, _ ->
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ModelStore.MODEL_PAGE))) }
                    catch (_: Exception) { status("브라우저를 열 수 없습니다. 사용 안내의 공식 모델 주소를 이용해 주세요.") }
                }.setNegativeButton("닫기", null).show()
        })
        container.addView(button(if (importJob?.isActive == true) "모델을 가져오는 중…" else "모델 파일 가져오기") {
            if (!loading && importJob?.isActive != true) {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(picker, IMPORT_MODEL)
            }
        }.apply { isEnabled = !loading && importJob?.isActive != true })
        container.addView(note(if (ModelStore.modelFile(this).isFile) "모델 파일 준비 완료 · 앱 내부에 보관됨" else "아직 모델 파일이 없습니다."))
        val gpuSwitch = Switch(this).apply {
            text = "GPU 가속 사용"
            textSize = 17f
            isChecked = useGpu
            isEnabled = !loading && !thinking
            setPadding(0, dp(12), 0, dp(12))
            setOnCheckedChangeListener { _, checked ->
                useGpu = checked
                getSharedPreferences("local-settings", MODE_PRIVATE).edit().putBoolean("gpu", checked).apply()
                ready = false
                status("실행 방식을 변경했습니다. AI 불러오기를 눌러 다시 준비해 주세요.")
            }
        }
        container.addView(gpuSwitch)
        container.addView(button(if (loading) "AI를 준비하는 중…" else "AI 불러오기") { loadModel() }.apply { isEnabled = !loading && importJob?.isActive != true })
        val memory = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        container.addView(note("현재 사용 가능한 기기 메모리: ${String.format(Locale.KOREA, "%.1f", memory.availMem / 1073741824.0)} GB\nGPU에서 불러오지 못하면 GPU 가속을 끄고 다시 시험할 수 있습니다."))
        container.addView(label("2. 한국어 음성", 18, true).apply { setPadding(0, dp(20), 0, 0) })
        voiceSummary = note("").also { container.addView(it) }
        container.addView(Switch(this).apply {
            text = "AI 답변을 목소리로 읽기"
            textSize = 17f
            isChecked = autoRead
            setPadding(0, dp(12), 0, dp(12))
            setOnCheckedChangeListener { _, checked ->
                autoRead = checked
                getSharedPreferences("local-settings", MODE_PRIVATE).edit().putBoolean("autoRead", checked).apply()
                if (!checked) voice.stopSpeaking()
            }
        })
        container.addView(button("기기 목소리 미리 듣기", false) {
            voice.speak("안녕하세요. 수리 후 사용 상태를 확인하는 자동 안내입니다. 잠시 통화 괜찮으실까요?")
        })
        container.addView(button("기기 TTS 설정 열기", false) {
            refreshVoiceOnResume = true
            try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })
        container.addView(button("음성 준비 상태 다시 확인", false) { refreshVoice() })
        container.addView(note("오프라인 한국어 음성만 사용합니다. 음성 데이터를 새로 설치했다면 준비 상태를 다시 확인해 주세요. 이번 버전의 목소리는 기기 기본 음성이며, 본인 목소리 복제는 아직 포함하지 않았습니다."))
        container.addView(label("3. 상담 배경", 18, true).apply { setPadding(0, dp(20), 0, 0) })
        container.addView(note("AI가 알아야 할 수리 내용과 확인 목적을 적으세요. 모르는 내용은 추측하지 않도록 안내합니다."))
        container.addView(EditText(this).apply {
            setText(serviceContext)
            textSize = 16f
            setTextColor(ink)
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP
            filters = arrayOf(InputFilter.LengthFilter(200))
            background = round(Color.WHITE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    serviceContext = s.toString()
                    getSharedPreferences("local-settings", MODE_PRIVATE).edit().putString("serviceContext", serviceContext).apply()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        })
        container.addView(note("해피콜 로컬 0.2.2 · S26 Ultra 우선 개발\nAI 모델 최초 로딩·한국어 인식·장시간 발열은 실제 기기에서 확인해야 합니다. 통화 발신·회선 음성 송출은 아직 연결하지 않았습니다."))
        container.addView(note("불편사항 추가 확인은 최대 2회입니다. 두 번째 답변을 받으면 잠시 기다려 달라는 안내와 함께 증상 요약·이어받기 팝업을 표시합니다."))
        updateAudioUi()
    }

    private fun loadModel() {
        if (loading || importJob?.isActive == true) return
        val file = ModelStore.modelFile(this)
        if (!file.isFile) { status("설정에서 권장 모델 파일을 먼저 가져와 주세요."); showSettings(); return }
        interrupt("AI를 불러오고 있습니다. 첫 준비에는 시간이 걸릴 수 있습니다.")
        loading = true
        ready = false
        initializeJob = scope.launch {
            try {
                brain?.close()
                val candidate = LocalBrain(file, cacheDir, useGpu)
                brain = candidate
                candidate.initialize()
                ready = true
                status("로컬 AI 준비 완료 · ${if (useGpu) "GPU" else "CPU"} · 새 대화를 시작해 보세요.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                ready = false
                status("AI를 불러오지 못했습니다. GPU 설정과 여유 메모리를 확인해 주세요. ${shortError(error)}")
            } finally {
                loading = false
                if (!isDestroyed) { if (currentTab == "settings") showSettings() else showChat() }
            }
        }
        if (currentTab == "settings") showSettings() else showChat()
    }

    private fun beginCall() {
        if (!ready) { status("AI를 먼저 불러와 주세요."); return }
        interrupt("")
        dismissHandoffDialog()
        stage = CallStage.PERMISSION
        handoffTracker.reset()
        handoffSummary = null
        handoffSummarySource = "customer_quotes"
        handoffReason = null
        handoffAccepted = false
        inferenceRuns.clear()
        inferenceSequence = 0
        pendingRetry = null
        val greeting = "안녕하세요. 수리 후 사용 상태를 확인하는 자동 안내입니다. 잠시 통화 괜찮으실까요?"
        session.begin(greeting)
        status("고객 역할로 답해 주세요. 말하기 또는 입력을 사용할 수 있습니다.")
        showChat()
        if (autoRead) voice.speak(greeting)
    }

    private fun submit(raw: String, retry: Boolean = false) {
        val text = raw.trim()
        if (text.isBlank()) return
        if (text.length > 400) { status("고객 답변은 한 번에 400자 이내로 입력해 주세요."); return }
        if (!ready || thinking || loading) { status("AI 준비가 끝난 뒤 답변을 보내 주세요."); return }
        if (stage !in activeStages) {
            status("새 대화를 시작하거나 직접 응대를 마친 뒤 다시 시험해 주세요."); return
        }
        voice.cancelListening()
        voice.stopSpeaking()
        val history = session.history()
        if (!retry) session.addCustomer(text)
        handoffTracker.recordCustomer(text, stage, retry)
        pendingRetry = null
        editor?.setText("")
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        val immediate = DialoguePolicy.immediateDecision(text, stage)
        if (immediate != null) {
            applyDecision(immediate, text, "앱의 전환·종료 규칙으로 처리했습니다.")
            return
        }
        if (handoffTracker.shouldHandoffBeforeReply(stage)) {
            beginHandoff("question_limit_reached")
            return
        }
        val local = brain ?: run {
            pendingRetry = text
            status("AI 엔진이 준비되지 않았습니다. AI를 다시 불러와 주세요.")
            showChat()
            return
        }
        val requestGeneration = ++generation
        val requestStage = stage
        val prompt = DialoguePolicy.systemPrompt(stage, serviceContext, handoffTracker.questionsAsked)
        val backend = if (useGpu) "GPU" else "CPU"
        val inferenceId = ++inferenceSequence
        val run = JSONObject().put("id", inferenceId).put("provider", "litert_lm_on_device")
            .put("model", ModelStore.MODEL_NAME).put("backend", backend)
            .put("stage_before", requestStage.name).put("input", text)
            .put("purpose", "dialogue").put("follow_up_questions_before", handoffTracker.questionsAsked)
            .put("history_messages", history.size).put("system_prompt_chars", prompt.length)
            .put("output_format", "json_schema").put("inference_completed", false)
            .put("status", "running")
        inferenceRuns.add(run)
        if (inferenceRuns.size > MAX_INFERENCE_RECORDS) inferenceRuns.removeAt(0)
        thinking = true
        showChat()
        status("휴대폰 안에서 답변을 만들고 있습니다…")
        requestJob = scope.launch {
            val started = SystemClock.elapsedRealtime()
            try {
                val rawReply = withTimeout(25_000L) { local.reply(prompt, history, text) }
                val durationMs = SystemClock.elapsedRealtime() - started
                run.put("inference_completed", true).put("duration_ms", durationMs)
                    .put("has_model_text", rawReply.isNotBlank())
                    .put("raw_output_chars", rawReply.length)
                    .put("raw_model_output", rawReply.take(MAX_RAW_DIAGNOSTIC_CHARS))
                    .put("raw_output_truncated_in_log", rawReply.length > MAX_RAW_DIAGNOSTIC_CHARS)
                if (requestGeneration != generation) {
                    run.put("status", "discarded_after_interrupt")
                    return@launch
                }
                val decision = DialoguePolicy.parseAndValidate(rawReply, requestStage)
                run.put("status", if (decision.usable) "accepted" else "validation_failed")
                    .put("reply_origin", decision.origin.name).put("decision_reason", decision.reason)
                    .put("validation_notes", JSONArray(decision.validationNotes))
                    .put("stage_after", decision.nextStage.name).put("displayed_reply", decision.reply)
                thinking = false
                val time = String.format(Locale.KOREA, "%.1f", durationMs / 1000.0)
                val message = if (!decision.usable) {
                    pendingRetry = text
                    if (rawReply.isBlank()) "로컬 AI 실행 종료 · $backend · ${time}초 / 생성된 답변이 없습니다. 다시 생성해 주세요."
                    else "로컬 AI 생성 완료 · $backend · ${time}초 / 답변 처리 오류. AI 원문을 확인하거나 다시 생성해 주세요."
                } else "로컬 AI 생성 완료 · $backend · ${time}초 · ${when (decision.nextStage) {
                    CallStage.HANDOFF_PENDING, CallStage.HANDOFF -> "직접 응대 준비"
                    CallStage.ENDED -> "안내 종료"
                    else -> if (decision.origin == ReplyOrigin.MODEL_REPAIRED) "형식 보정 후 표시" else "답변 확인 완료"
                }}"
                applyDecision(decision, text, message, backend, durationMs, inferenceId)
            } catch (cancelled: CancellationException) {
                run.put("status", "cancelled_or_timed_out")
                    .put("duration_ms", SystemClock.elapsedRealtime() - started)
                if (requestGeneration == generation) {
                    thinking = false
                    pendingRetry = text
                    session.addNotice("AI 생성이 제한 시간을 넘겼거나 중지됐습니다. 같은 답변으로 다시 생성할 수 있습니다.", "app_error", inferenceId)
                    status("AI 생성이 완료되지 않았습니다. 다시 생성하거나 직접 응대로 전환해 주세요.")
                    showChat()
                }
            } catch (error: Throwable) {
                run.put("status", "inference_error").put("error", shortError(error))
                    .put("duration_ms", SystemClock.elapsedRealtime() - started)
                if (requestGeneration == generation) {
                    thinking = false
                    pendingRetry = text
                    session.addNotice("로컬 AI 실행 오류: ${shortError(error)}", "app_error", inferenceId)
                    status("로컬 AI 생성에 실패했습니다. 최근 AI 원문 보기에서 오류를 확인해 주세요.")
                    showChat()
                }
            } finally {
                if (requestGeneration == generation) { thinking = false; updateAudioUi() }
            }
        }
    }

    private fun applyDecision(
        decision: CallDecision,
        customer: String,
        message: String,
        backend: String? = null,
        durationMs: Long? = null,
        inferenceId: Int? = null,
    ) {
        if (decision.usable && decision.nextStage in setOf(CallStage.HANDOFF_PENDING, CallStage.HANDOFF)) {
            beginHandoff(decision.reason)
            return
        }
        handoffTracker.recordAcceptedDecision(stage, decision)
        if (decision.usable) stage = decision.nextStage
        session.recordDecision(customer, decision, backend, durationMs, inferenceId)
        status(message)
        showChat()
        content.post { if (content.childCount > 0) content.smoothScrollTo(0, content.getChildAt(0).height) }
        if (autoRead && decision.usable) voice.speak(decision.reply)
    }

    /** Stop customer questioning immediately; summary generation must never block takeover. */
    private fun beginHandoff(reason: String) {
        if (stage == CallStage.HANDOFF_PENDING) { showHandoffDialog(); return }
        if (stage !in activeStages) return
        interrupt("")
        stage = CallStage.HANDOFF_PENDING
        pendingRetry = null
        handoffReason = reason
        handoffAccepted = false
        val statements = handoffTracker.customerStatements
        handoffSummary = HandoffSummary.fallback(statements)
        handoffSummarySource = "customer_quotes"
        session.addAnnouncement(DialoguePolicy.HANDOFF_WAIT_REPLY)
        status("추가 질문을 멈췄습니다. 불편사항을 확인하고 이어받기를 눌러 주세요.")
        showChat()
        if (autoRead) voice.speak(DialoguePolicy.HANDOFF_WAIT_REPLY)
        showHandoffDialog()

        val local = brain ?: return
        if (!ready || statements.isEmpty()) return
        val requestGeneration = generation
        val backend = if (useGpu) "GPU" else "CPU"
        val inferenceId = ++inferenceSequence
        val run = JSONObject().put("id", inferenceId).put("provider", "litert_lm_on_device")
            .put("model", ModelStore.MODEL_NAME).put("backend", backend).put("purpose", "handoff_summary")
            .put("stage_before", CallStage.HANDOFF_PENDING.name).put("customer_statements", JSONArray(statements))
            .put("system_prompt_chars", HandoffSummary.MODEL_PROMPT.length)
            .put("output_format", "json_schema").put("inference_completed", false).put("status", "running")
        inferenceRuns.add(run)
        if (inferenceRuns.size > MAX_INFERENCE_RECORDS) inferenceRuns.removeAt(0)
        summaryGenerating = true
        refreshHandoffPopup()
        summaryJob = scope.launch {
            val started = SystemClock.elapsedRealtime()
            try {
                val raw = withTimeout(12_000L) { local.summarize(statements) }
                run.put("inference_completed", true).put("duration_ms", SystemClock.elapsedRealtime() - started)
                    .put("has_model_text", raw.isNotBlank()).put("raw_output_chars", raw.length)
                    .put("raw_model_output", raw.take(MAX_RAW_DIAGNOSTIC_CHARS))
                    .put("raw_output_truncated_in_log", raw.length > MAX_RAW_DIAGNOSTIC_CHARS)
                if (requestGeneration != generation || stage != CallStage.HANDOFF_PENDING) {
                    run.put("status", "discarded_after_interrupt")
                    return@launch
                }
                val summary = HandoffSummary.parse(raw)
                if (summary != null) {
                    handoffSummary = summary
                    handoffSummarySource = "local_model"
                    run.put("status", "accepted").put("decision_reason", "summary_validated")
                        .put("displayed_summary", summary)
                } else {
                    run.put("status", "validation_failed").put("decision_reason", "summary_rejected_using_customer_quotes")
                }
            } catch (cancelled: CancellationException) {
                run.put("status", "cancelled_or_timed_out")
                    .put("duration_ms", SystemClock.elapsedRealtime() - started)
            } catch (error: Exception) {
                run.put("status", "inference_error").put("error", shortError(error))
                    .put("duration_ms", SystemClock.elapsedRealtime() - started)
            } finally {
                if (requestGeneration == generation && stage == CallStage.HANDOFF_PENDING) {
                    summaryGenerating = false
                    summaryJob = null
                    refreshHandoffPopup()
                    if (currentTab == "chat") showChat()
                }
            }
        }
    }

    private fun showHandoffDialog() {
        if (stage != CallStage.HANDOFF_PENDING || isFinishing || isDestroyed || currentTab != "chat") return
        if (handoffDialog?.isShowing == true) { refreshHandoffPopup(); return }
        val box = column().apply { setPadding(dp(20), dp(8), dp(20), dp(12)) }
        box.addView(label("불편사항 요약", 18, true))
        handoffSummaryStatusView = note("").also { box.addView(it) }
        handoffSummaryView = label("", 17).apply { setTextIsSelectable(true) }.also { box.addView(it) }
        val evidence = note(HandoffSummary.fallback(handoffTracker.customerStatements)).apply {
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        box.addView(button("고객 원문 확인", false) {
            evidence.visibility = if (evidence.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        box.addView(evidence)
        box.addView(note("추가 질문은 중지되어 있습니다. 내용을 확인한 뒤 직접 응대해 주세요."))
        val dialog = AlertDialog.Builder(this).setTitle("담당자 이어받기")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("이어받기") { _, _ -> acceptHandoff() }
            .setNegativeButton("나중에 확인") { _, _ ->
                status("직접 응대를 기다립니다. 요약 카드에서 다시 이어받을 수 있습니다.")
            }.create()
        handoffDialog = dialog
        dialog.setOnDismissListener {
            if (handoffDialog === dialog) {
                handoffDialog = null
                handoffSummaryView = null
                handoffSummaryStatusView = null
            }
        }
        dialog.setCanceledOnTouchOutside(false)
        refreshHandoffPopup()
        dialog.show()
    }

    private fun refreshHandoffPopup() {
        handoffSummaryView?.text = handoffSummary ?: HandoffSummary.fallback(handoffTracker.customerStatements)
        handoffSummaryStatusView?.text = when {
            summaryGenerating -> "고객 원문을 먼저 표시합니다. 요약을 정리하는 중에도 바로 이어받을 수 있습니다."
            handoffSummarySource == "local_model" -> "고객 발언을 바탕으로 정리한 요약"
            else -> "고객이 말씀하신 내용"
        }
    }

    private fun dismissHandoffDialog() {
        val dialog = handoffDialog
        handoffDialog = null
        handoffSummaryView = null
        handoffSummaryStatusView = null
        dialog?.dismiss()
    }

    private fun acceptHandoff() {
        if (stage != CallStage.HANDOFF_PENDING) return
        interrupt("")
        dismissHandoffDialog()
        handoffAccepted = true
        stage = CallStage.HANDOFF
        session.addNotice("담당자가 직접 응대 모드로 전환했습니다. 자동 질문과 음성 재생이 중지됐습니다.")
        status("직접 응대 모드입니다. 자동 질문은 중지되어 있습니다.")
        showChat()
    }

    private fun microphonePressed() {
        if (!ready || loading || importJob?.isActive == true) {
            status("AI를 먼저 불러와 주세요. 준비가 끝나면 말하기를 사용할 수 있습니다.")
            return
        }
        if (voice.listening) { voice.finishListening(); return }
        if (stage !in activeStages) {
            status(if (stage == CallStage.HANDOFF_PENDING) "추가 질문을 멈췄습니다. 요약을 확인하고 이어받기를 눌러 주세요." else "먼저 새 대화를 시작해 주세요."); return
        }
        if (thinking) interrupt("기존 답변 생성을 멈추고 말씀을 듣겠습니다.")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_PERMISSION)
            return
        }
        voice.listen()
    }

    private fun handleRecognizedSpeech(text: String) {
        if (text.length > 400) {
            editor?.setText(text.take(400))
            status("인식된 말이 길어 자동 전송하지 않았습니다. 입력 내용을 확인해 주세요.")
        } else submit(text)
    }

    private fun interrupt(message: String) {
        generation++
        requestJob?.cancel()
        summaryJob?.cancel()
        summaryGenerating = false
        brain?.cancel()
        thinking = false
        if (::voice.isInitialized) { voice.cancelListening(); voice.stopSpeaking() }
        if (message.isNotBlank()) status(message)
        updateAudioUi()
        refreshHandoffPopup()
    }

    private fun updateAudioUi() {
        if (!::voice.isInitialized || isDestroyed) return
        microphone?.text = if (voice.listening) "말하기 마침" else if (thinking) "답변 끊고 말하기" else "말하기"
        microphone?.isEnabled = ready && !loading && importJob?.isActive != true && stage in activeStages
        sendButton?.isEnabled = ready && !thinking && !voice.listening && stage in activeStages
        editor?.isEnabled = ready && !thinking && !voice.listening && stage in activeStages
        voiceSummary?.text = "기기 내 음성 인식: ${if (voice.recognitionAvailable) "서비스 있음 · 한국어 사용 가능 여부는 첫 인식에서 확인" else "사용할 수 없음 · 입력으로 시험 가능"}\n오프라인 한국어 TTS: ${if (voice.koreanVoiceReady) "준비됨" else "준비되지 않음"}"
    }

    @Deprecated("Activity result for this small native prototype")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != IMPORT_MODEL || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        interrupt("모델 파일을 확인하고 앱 안으로 복사합니다…")
        ready = false
        importJob = scope.launch {
            try {
                brain?.close()
                brain = null
                ModelStore.importModel(this@MainActivity, uri) { copied, total ->
                    val percent = if (total > 0) " · ${copied * 100 / total}%" else ""
                    status("모델 가져오는 중${percent} · ${copied / (1024 * 1024)} MB")
                }
                status("모델 파일 검증 완료. AI 불러오기를 눌러 주세요.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) { status(error.message ?: "모델을 가져오지 못했습니다.") }
            finally {
                importJob = null
                if (!isDestroyed) showSettings()
            }
        }
        showSettings()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == MICROPHONE_PERMISSION) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) microphonePressed()
            else status("마이크 권한 없이도 입력으로 대화를 시험할 수 있습니다.")
        }
    }

    private fun exportTranscript() {
        val messages = JSONArray()
        session.messages.forEach { messages.put(it.toJson()) }
        val document = JSONObject().put("app", "해피콜 로컬 0.2.2").put("simulation", true)
            .put("model", ModelStore.MODEL_NAME).put("stage", stage.name).put("messages", messages)
            .put("runtime", JSONObject().put("provider", "litert_lm_on_device")
                .put("library_version", "0.19.1").put("engine_ready", ready)
                .put("selected_backend", if (useGpu) "GPU" else "CPU")
                .put("model_file_present", ModelStore.modelFile(this).isFile)
                .put("internet_permission", false))
            .put("inference_record_limit", MAX_INFERENCE_RECORDS)
            .put("inference_runs", JSONArray(inferenceRuns))
            .put("follow_up_question_limit", 2)
            .put("follow_up_questions_asked", handoffTracker.questionsAsked)
            .put("handoff", if (handoffReason == null) JSONObject.NULL else JSONObject()
                .put("reason", handoffReason).put("accepted_by_operator", handoffAccepted)
                .put("summary", handoffSummary).put("summary_source", handoffSummarySource)
                .put("summary_in_progress", summaryGenerating)
                .put("customer_statements", JSONArray(handoffTracker.customerStatements)))
        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "해피콜 로컬 0.2.2 대화·AI 진단 기록")
            .putExtra(Intent.EXTRA_TEXT, document.toString(2))
        startActivity(Intent.createChooser(share, "테스트 기록 공유"))
    }

    private fun showInferenceDetails() {
        val run = inferenceRuns.lastOrNull() ?: return
        val generated = run.optBoolean("inference_completed")
        val duration = if (run.has("duration_ms"))
            String.format(Locale.KOREA, "%.1f초", run.optLong("duration_ms") / 1000.0) else "진행 중"
        val state = when (run.optString("status")) {
            "accepted" -> "앱이 답변을 확인하고 표시함"
            "validation_failed" -> "AI 원문을 앱이 처리하지 못함"
            "inference_error" -> "AI 실행 중 오류"
            "cancelled_or_timed_out" -> "생성 중지 또는 시간 초과"
            "discarded_after_interrupt" -> "중지 후 도착하여 사용하지 않은 응답"
            else -> "생성 중"
        }
        val raw = run.optString("raw_model_output").ifBlank { "완료된 AI 원문이 없습니다." }
        val detail = """
            실행: 휴대폰 내 LiteRT-LM · ${run.optString("backend")}
            모델: ${ModelStore.MODEL_NAME}
            용도: ${if (run.optString("purpose") == "handoff_summary") "담당자용 불편사항 요약" else "고객 응답"}
            추론 완료: ${if (generated) "예" else "아니요"} · $duration
            반환한 원문: ${run.optInt("raw_output_chars")}자
            처리 결과: $state
            처리 사유: ${run.optString("decision_reason").ifBlank { run.optString("error", "없음") }}

            AI가 만든 원문
            $raw

            전체 기록은 ‘대화·AI 진단 기록 공유’에 포함됩니다.
        """.trimIndent()
        val detailView = label(detail, 15).apply {
            setTextIsSelectable(true)
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        AlertDialog.Builder(this).setTitle("최근 AI 실행 결과")
            .setView(ScrollView(this).apply { addView(detailView) })
            .setPositiveButton("닫기", null).show()
    }

    private fun refreshVoice() {
        if (::voice.isInitialized) voice.close()
        voice = OfflineVoice(this, ::status, ::handleRecognizedSpeech, ::updateAudioUi)
        status("설치된 오프라인 한국어 음성을 다시 확인하고 있습니다.")
        updateAudioUi()
    }

    override fun onResume() {
        super.onResume()
        if (refreshVoiceOnResume && ::voice.isInitialized) {
            refreshVoiceOnResume = false
            refreshVoice()
        }
        if (stage == CallStage.HANDOFF_PENDING && ::root.isInitialized) {
            root.post { showHandoffDialog() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (::voice.isInitialized) interrupt("화면을 나가 음성과 답변 생성을 멈췄습니다.")
        dismissHandoffDialog()
    }

    override fun onDestroy() {
        generation++
        dismissHandoffDialog()
        if (::voice.isInitialized) voice.close()
        scope.cancel()
        val local = brain
        if (local != null) CoroutineScope(Dispatchers.IO).launch { local.close() }
        brain = null
        super.onDestroy()
    }

    private fun renderMessage(entry: ChatEntry) {
        val role = entry.role
        val text = entry.text
        val title = when (entry.source) {
            "customer" -> "고객 역할"
            "local_model" -> "로컬 AI가 만든 답변"
            "local_model_repaired" -> "로컬 AI 답변 · 형식 보정"
            "app_greeting" -> "앱의 시작 안내"
            "app_handoff" -> "고객 대기 안내"
            "app_rule" -> "앱의 전환·종료 안내"
            "app_safety" -> "앱의 확인 안내"
            "app_error" -> "앱 오류 · 고객에게 읽지 않음"
            else -> "앱 안내"
        }
        val box = column().apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = round(if (role == "user") Color.rgb(231, 234, 255) else Color.WHITE)
            addView(label(title, 13, true).apply { setTextColor(purple) })
            addView(label(text, 17).apply { setTextIsSelectable(true); setPadding(0, dp(6), 0, 0) })
            if (entry.durationMs != null) addView(label("${entry.backend} · ${String.format(Locale.KOREA, "%.1f", entry.durationMs / 1000.0)}초", 12).apply {
                setTextColor(muted); setPadding(0, dp(6), 0, 0)
            })
        }
        transcriptView?.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }

    private fun stageLabel() = when (stage) {
        CallStage.IDLE -> if (ready) "AI 준비 완료" else "모델 준비"
        CallStage.PERMISSION -> "통화 가능 여부 확인"
        CallStage.STATUS -> "수리 후 사용 상태 확인"
        CallStage.CLARIFY -> "불편사항 추가 확인 ${handoffTracker.questionsAsked}/2회"
        CallStage.HANDOFF_PENDING -> "직접 응대 대기 · 추가 질문 중지"
        CallStage.HANDOFF -> "직접 응대 모드 · 실제 통화 전환 없음"
        CallStage.ENDED -> "연습 종료"
    }

    private fun status(text: String) { if (::statusView.isInitialized && !isDestroyed) statusView.text = text }
    private fun shortError(error: Throwable): String = (error.message ?: error.javaClass.simpleName).take(140)
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(ink)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private fun note(value: String) = label(value, 15).apply {
        setTextColor(muted); setPadding(0, dp(10), 0, dp(14))
    }
    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(15).toFloat() }
    private fun button(value: String, primary: Boolean = true, action: () -> Unit) = Button(this).apply {
        text = value; textSize = 16f; isAllCaps = false
        minHeight = dp(52)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        backgroundTintList = ColorStateList.valueOf(if (primary) purple else Color.rgb(231, 234, 246))
        setTextColor(if (primary) Color.WHITE else ink)
        setOnClickListener { action() }
    }

    companion object {
        private const val IMPORT_MODEL = 100
        private const val MICROPHONE_PERMISSION = 101
        private const val MAX_INFERENCE_RECORDS = 40
        private const val MAX_RAW_DIAGNOSTIC_CHARS = 4096
        private val activeStages = setOf(CallStage.PERMISSION, CallStage.STATUS, CallStage.CLARIFY)
    }
}
