package io.github.zymb26.draftdeck.ai

import kotlinx.serialization.json.Json

val DraftDeckJson: Json = Json {
    ignoreUnknownKeys = true
}

enum class DictationMode { RAW, CLEAN, TIGHTEN }

data class CursorContext(
    val before: String?,
    val after: String?,
    val isPasswordField: Boolean,
)

class SttRequest(
    val wavBytes: ByteArray,
    val durationMs: Long,
    val languageHint: String? = null,
    val vocabulary: List<String> = emptyList(),
)

data class CleanupRequest(
    val rawTranscript: String,
    val mode: DictationMode,
    val cursorContext: CursorContext,
    val vocabulary: List<String> = emptyList(),
)

sealed interface ProviderError {
    data object MissingApiKey : ProviderError
    data object Unauthorized : ProviderError
    data class RateLimited(val retryAfterSeconds: Int?) : ProviderError
    data object Timeout : ProviderError
    data object NetworkOffline : ProviderError
    data class HttpError(val code: Int, val message: String?) : ProviderError
    data class ParseError(val rawPayload: String?) : ProviderError
}

sealed interface SttResult {
    data class Success(val transcript: String, val latencyMs: Long) : SttResult
    data class Failure(val error: ProviderError) : SttResult
}

sealed interface CleanupResult {
    data class Success(val text: String, val usedFallbackParser: Boolean, val latencyMs: Long) : CleanupResult
    data class Failure(val error: ProviderError) : CleanupResult
}

interface SttProvider {
    val id: String
    suspend fun transcribe(request: SttRequest): SttResult
}

interface TextCleanupProvider {
    val id: String
    suspend fun cleanup(request: CleanupRequest): CleanupResult
}
