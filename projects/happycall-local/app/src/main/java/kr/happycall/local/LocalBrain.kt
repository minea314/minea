package kr.happycall.local

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Role
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A text-only, on-device LiteRT-LM 0.19.1 adapter. No network access is performed here.
 *
 * initialize/reply/close may be called from the main thread: all model creation, inference dispatch,
 * and resource disposal run on one owned worker. Calls are serialized; cancel() may be called at
 * any time. A new conversation is created for every reply because native cancellation does not
 * roll a conversation's KV cache back to its previous turn.
 *
 * [transcript] in [reply] contains PREVIOUS messages, using user/customer or assistant/model roles.
 * The current customer utterance must be supplied only through customerText.
 */
class LocalBrain(
    private val modelFile: File,
    private val cacheDirectory: File,
    private val useGpu: Boolean,
) {
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "happycall-local-brain").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val operations = Mutex()
    private val stateLock = Any()
    private val closing = AtomicBoolean(false)
    private val cancellationEpoch = AtomicLong(0)
    private val closeCompleted = CompletableDeferred<Unit>()

    // Only accessed by the serialized worker, except activeRequest under stateLock.
    private var engine: Engine? = null
    private var activeRequest: Request? = null

    suspend fun initialize() {
        checkOpen()
        operations.withLock {
            checkOpen()
            withContext(worker) {
                if (engine?.isInitialized() == true) return@withContext
                require(modelFile.isFile && modelFile.canRead() && modelFile.length() > 0) {
                    "AI 모델 파일을 먼저 준비해 주세요."
                }
                if (!cacheDirectory.exists()) cacheDirectory.mkdirs()
                check(cacheDirectory.isDirectory && cacheDirectory.canWrite()) {
                    "AI 모델의 작업 공간을 만들 수 없습니다."
                }

                val candidate = Engine(
                    EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = if (useGpu) Backend.GPU() else Backend.CPU(threadCount = 4),
                        maxNumTokens = CONTEXT_TOKENS,
                        cacheDir = cacheDirectory.absolutePath,
                        // Keep constrained decoding independent of the MTP drafter.
                        speculativeDecodingConfig = SpeculativeDecodingConfig(SpeculativeDecodingMode.OFF),
                    ),
                )
                try {
                    candidate.initialize()
                    currentCoroutineContext().ensureActive()
                    checkOpen()
                    engine = candidate
                } catch (failure: Throwable) {
                    if (candidate.isInitialized()) {
                        try {
                            candidate.close()
                        } catch (cleanupFailure: Throwable) {
                            failure.addSuppressed(cleanupFailure)
                        }
                    }
                    // In particular, GPU failures are surfaced; switching to CPU is a UI choice.
                    throw failure
                }
            }
        }
    }

    /** Returns completed primary text only; reasoning channels are never appended. */
    suspend fun reply(
        systemPrompt: String,
        transcript: List<Pair<String, String>>,
        customerText: String,
    ): String = infer(systemPrompt, transcript, customerText, MAX_CUSTOMER_CHARS, RESPONSE_FORMAT)

    /**
     * Optional operator-only summary. The caller already has a verbatim fallback and must not
     * delay handoff while waiting for this generation. Assistant statements never enter this prompt.
     */
    suspend fun summarize(customerStatements: List<String>): String = infer(
        HandoffSummary.MODEL_PROMPT,
        emptyList(),
        HandoffSummary.inputForModel(customerStatements),
        HandoffSummary.MAX_MODEL_INPUT_CHARS,
        SUMMARY_RESPONSE_FORMAT,
    )

    private suspend fun infer(
        systemPrompt: String,
        transcript: List<Pair<String, String>>,
        customerText: String,
        maxCustomerChars: Int,
        responseFormat: ResponseFormat,
    ): String {
        checkOpen()
        val epoch = cancellationEpoch.get()
        val instruction = systemPrompt.trim()
        val customer = customerText.trim()
        require(instruction.isNotEmpty() && instruction.length <= MAX_SYSTEM_CHARS) {
            "상담 지침이 비어 있거나 너무 깁니다."
        }
        require(customer.isNotEmpty() && customer.length <= maxCustomerChars) {
            "AI 입력이 비어 있거나 너무 깁니다."
        }
        require(instruction.length + customer.length <= MAX_INPUT_CHARS) { "AI 입력 한도를 넘었습니다." }
        val messages = boundedHistory(
            transcript,
            (MAX_INPUT_CHARS - instruction.length - customer.length)
                .coerceIn(0, MAX_HISTORY_CHARS),
        )

        return operations.withLock {
            checkOpen()
            checkEpoch(epoch)
            withContext(worker) {
                currentCoroutineContext().ensureActive()
                checkEpoch(epoch)
                val loadedEngine = checkNotNull(engine?.takeIf { it.isInitialized() }) {
                    "AI 모델을 먼저 불러와 주세요."
                }
                val conversation = loadedEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(instruction),
                        initialMessages = messages,
                        samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.2),
                        automaticToolCalling = false,
                        maxOutputToken = OUTPUT_TOKENS,
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                        // JSON shape is enforced by the native decoder, not just requested in prose.
                        enableResponseFormat = true,
                        // Keep the model's channel parser: an empty list would disable separation.
                        channels = null,
                    ),
                )
                val request = Request(conversation, epoch)
                var dispatchAttempted = false
                try {
                    currentCoroutineContext().ensureActive()
                    synchronized(stateLock) {
                        checkEpoch(epoch)
                        checkOpen()
                        activeRequest = request
                    }

                    dispatchAttempted = true
                    try {
                        conversation.sendMessageAsync(
                            text = customer,
                            callback = object : MessageCallback {
                                override fun onMessage(message: Message) {
                                    if (message.role != Role.MODEL) return
                                    synchronized(request.outputLock) {
                                        if (request.finished) return
                                        message.contents.contents.filterIsInstance<Content.Text>()
                                            .forEach { request.text.append(it.text) }
                                    }
                                }

                                override fun onDone() = finish(request, null)

                                override fun onError(throwable: Throwable) =
                                    finish(request, throwable)
                            },
                            maxOutputToken = OUTPUT_TOKENS,
                            thinkingConfig = ThinkingConfig(enableThinking = false),
                            responseFormat = responseFormat,
                        )
                        synchronized(stateLock) {
                            request.started = true
                            // cancel() can arrive while native dispatch is entering the engine.
                            // Retry it after dispatch so an early no-op cannot leave generation alive.
                            if (request.cancelled || cancellationEpoch.get() != epoch || closing.get()) {
                                cancelLocked(request)
                            }
                        }
                    } catch (failure: Throwable) {
                        finish(request, failure)
                        throw failure
                    }

                    val response = request.result.await()
                    currentCoroutineContext().ensureActive()
                    checkEpoch(epoch)
                    // An empty but completed generation is a validation result, not a native
                    // runtime failure. Keep it observable in the UI's raw-output diagnostics.
                    response
                } finally {
                    if (!dispatchAttempted) request.terminated.complete(Unit)
                    if (!request.terminated.isCompleted) {
                        synchronized(stateLock) { cancelLocked(request) }
                    }
                    // Flow cancellation alone does NOT stop LiteRT-LM 0.19.1 (awaitClose is empty).
                    // Wait for a native terminal callback before disposing its conversation/engine.
                    withContext(NonCancellable) { request.terminated.await() }
                    synchronized(stateLock) {
                        if (activeRequest === request) activeRequest = null
                    }
                    conversation.close()
                }
            }
        }
    }

    /** Invalidates queued/current replies and asks the active native generation to stop. */
    fun cancel() {
        cancellationEpoch.incrementAndGet()
        synchronized(stateLock) { activeRequest?.let(::cancelLocked) }
    }

    /** Idempotent, waits for in-flight native work before deleting resources. */
    suspend fun close() {
        if (!closing.compareAndSet(false, true)) {
            withContext(NonCancellable) { closeCompleted.await() }
            return
        }
        withContext(NonCancellable) {
            cancel()
            try {
                operations.withLock {
                    withContext(worker) {
                        val loadedEngine = engine
                        engine = null
                        if (loadedEngine?.isInitialized() == true) loadedEngine.close()
                    }
                }
                closeCompleted.complete(Unit)
            } catch (failure: Throwable) {
                closeCompleted.completeExceptionally(failure)
                throw failure
            } finally {
                worker.close()
            }
        }
    }

    private fun checkOpen() {
        check(!closing.get()) { "이미 종료된 AI 엔진입니다. 다시 불러와 주세요." }
    }

    private fun checkEpoch(epoch: Long) {
        if (cancellationEpoch.get() != epoch || closing.get()) {
            throw CancellationException("해당 답변 생성이 취소되었습니다.")
        }
    }

    // stateLock prevents cancelProcess from racing with removal and conversation.close().
    private fun cancelLocked(request: Request) {
        request.cancelled = true
        if (activeRequest === request && request.started && !request.terminated.isCompleted) {
            // Even if native cancellation fails, the epoch discards stale output and disposal still
            // waits for its terminal callback. Never free a running native conversation here.
            runCatching { request.conversation.cancelProcess() }
        }
    }

    private fun finish(request: Request, failure: Throwable?) {
        synchronized(request.outputLock) {
            if (request.finished) return
            request.finished = true
            request.terminated.complete(Unit)
            if (failure != null) request.result.completeExceptionally(failure)
            else request.result.complete(request.text.toString().trim())
        }
    }

    /** Keep complete recent messages; do not cut off a negation at a character boundary. */
    private fun boundedHistory(transcript: List<Pair<String, String>>, charBudget: Int): List<Message> {
        var remaining = charBudget
        val recent = ArrayList<Message>()
        for ((role, rawText) in transcript.takeLast(MAX_HISTORY_MESSAGES).asReversed()) {
            val text = rawText.trim()
            if (text.isEmpty()) continue
            val normalizedRole = role.lowercase(Locale.ROOT)
            val isUser = normalizedRole in setOf("user", "customer", "고객")
            val isModel = normalizedRole in setOf("assistant", "model", "ai", "안내")
            if (!isUser && !isModel) continue // Never promote transcript content to system messages.
            if (text.length > remaining) break
            recent.add(if (isUser) Message.user(text) else Message.model(text))
            remaining -= text.length
        }
        return recent.asReversed()
    }

    private class Request(val conversation: Conversation, val epoch: Long) {
        val result = CompletableDeferred<String>()
        val terminated = CompletableDeferred<Unit>()
        val outputLock = Any()
        val text = StringBuilder()
        var finished = false // outputLock
        var started = false // stateLock
        var cancelled = false // stateLock
    }

    private companion object {
        const val CONTEXT_TOKENS = 2048
        // Allow room for the JSON envelope and a short Korean answer; generation stays bounded.
        const val OUTPUT_TOKENS = 384
        val RESPONSE_FORMAT = ResponseFormat.json(
            """{"type":"object","properties":{"reply":{"type":"string"},"action":{"type":"string","enum":["ask_status","clarify","handoff","end"]}},"required":["reply","action"],"additionalProperties":false}""",
        )
        val SUMMARY_RESPONSE_FORMAT = ResponseFormat.json(
            """{"type":"object","properties":{"summary":{"type":"string"}},"required":["summary"],"additionalProperties":false}""",
        )
        const val MAX_SYSTEM_CHARS = 1600
        const val MAX_CUSTOMER_CHARS = 400
        const val MAX_HISTORY_MESSAGES = 6
        const val MAX_HISTORY_CHARS = 900
        // Character limits bound input growth, not exact tokenizer length; the native 2048-token
        // limit remains authoritative. A context-overflow exception is surfaced to the caller.
        const val MAX_INPUT_CHARS = 2000
    }
}
