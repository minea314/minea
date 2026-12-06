package kr.happycall.local

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

object ModelStore {
    const val MODEL_NAME = "Gemma 4 E2B"
    const val MODEL_PAGE = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm"
    const val MODEL_FILENAME = "gemma-4-E2B-it.litertlm"
    const val EXPECTED_SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
    private const val MAX_BYTES = 4L * 1024 * 1024 * 1024
    private const val RESERVE_BYTES = 256L * 1024 * 1024

    fun modelFile(context: Context): File = File(context.filesDir, MODEL_FILENAME)

    suspend fun importModel(context: Context, uri: Uri, progress: (Long, Long) -> Unit): File =
        withContext(Dispatchers.IO) {
            var size = -1L
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) size = it.getLong(0)
            }
            require(size <= MAX_BYTES) { "이 버전은 Gemma 4 E2B 모델 파일만 지원합니다." }
            val needed = (if (size > 0) size else 3L * 1024 * 1024 * 1024) + RESERVE_BYTES
            require(StatFs(context.filesDir.absolutePath).availableBytes > needed) {
                "앱 저장 공간이 부족합니다. 모델 복사를 위해 약 3 GB 이상을 비워 주세요."
            }
            val temporary = File(context.filesDir, "model-import.part")
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        var lastProgress = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            copied += count
                            require(copied <= MAX_BYTES) { "지원하는 모델 크기를 초과했습니다." }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            if (copied - lastProgress >= 16L * 1024 * 1024) {
                                lastProgress = copied
                                withContext(Dispatchers.Main) { progress(copied, size) }
                            }
                        }
                        output.flush()
                        output.fd.sync()
                    }
                } ?: error("선택한 파일을 열 수 없습니다.")
                coroutineContext.ensureActive()
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                require(actualHash == EXPECTED_SHA256) {
                    "모델 파일이 다르거나 다운로드가 완료되지 않았습니다. 권장 파일 이름을 확인해 주세요."
                }
                val target = modelFile(context)
                java.nio.file.Files.move(
                    temporary.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                withContext(Dispatchers.Main) { progress(copied, size) }
                target
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }
}
