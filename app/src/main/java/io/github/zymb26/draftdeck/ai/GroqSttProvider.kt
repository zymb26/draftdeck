package io.github.zymb26.draftdeck.ai

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.max

@Serializable
data class GroqTranscriptionResponse(
    val text: String? = null,
)

@Serializable
data class GroqApiErrorEnvelope(
    val error: GroqApiErrorDetail? = null,
)

@Serializable
data class GroqApiErrorDetail(
    val message: String? = null,
    val type: String? = null,
    val code: String? = null,
)

class GroqSttProvider(
    private val okHttpClient: OkHttpClient,
    private val apiKeyProvider: suspend () -> String,
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val model: String = DEFAULT_MODEL,
) : SttProvider {

    override val id: String = "groq-whisper-large-v3-turbo"

    override suspend fun transcribe(request: SttRequest): SttResult {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            return SttResult.Failure(ProviderError.MissingApiKey)
        }

        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                name = "file",
                filename = "dictation.wav",
                body = request.wavBytes.toRequestBody(AUDIO_WAV_MEDIA_TYPE),
            )
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")

        val language = request.languageHint?.trim().orEmpty()
        if (language.isNotEmpty()) {
            multipartBuilder.addFormDataPart("language", language)
        }

        val prompt = buildVocabularyPrompt(request.vocabulary)
        if (prompt != null) {
            multipartBuilder.addFormDataPart("prompt", prompt)
        }

        val httpRequest = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $apiKey")
            .post(multipartBuilder.build())
            .build()

        val timeoutMs = computeSttTimeoutMs(request.durationMs)
        val timedClient = okHttpClient.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        val startNanos = System.nanoTime()
        val call = timedClient.newCall(httpRequest)

        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isCancelled) return
                    val error = if (call.isCanceled()) ProviderError.Timeout else mapIoException(e)
                    cont.resume(SttResult.Failure(error))
                }

                override fun onResponse(call: Call, response: Response) {
                    val latencyMs = (System.nanoTime() - startNanos) / 1_000_000L
                    try {
                        response.use { resp ->
                            val code = resp.code
                            val retryAfterHeader = resp.header("Retry-After")
                            val rawBody = resp.body.string()
                            if (cont.isCancelled) return
                            cont.resume(
                                mapHttpResponse(
                                    code = code,
                                    body = rawBody,
                                    retryAfterHeader = retryAfterHeader,
                                    latencyMs = latencyMs,
                                ),
                            )
                        }
                    } catch (e: IOException) {
                        if (cont.isCancelled) return
                        val error = if (call.isCanceled()) ProviderError.Timeout else mapIoException(e)
                        cont.resume(SttResult.Failure(error))
                    }
                }
            })
        }
    }

    companion object {
        const val DEFAULT_ENDPOINT_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val DEFAULT_MODEL = "whisper-large-v3-turbo"
        private const val MIN_STT_TIMEOUT_MS = 15_000L
        private const val MAX_VOCAB_PROMPT_CHARS = 640
        private val AUDIO_WAV_MEDIA_TYPE = "audio/wav".toMediaType()

        internal fun computeSttTimeoutMs(durationMs: Long): Long {
            val scaledMs = (max(0L, durationMs) * 0.5).toLong()
            return max(MIN_STT_TIMEOUT_MS, scaledMs)
        }

        internal fun buildVocabularyPrompt(vocabulary: List<String>): String? {
            if (vocabulary.isEmpty()) return null
            val sb = StringBuilder()
            for (rawTerm in vocabulary) {
                val term = rawTerm.trim()
                if (term.isEmpty()) continue
                val needed = if (sb.isEmpty()) term.length else term.length + 2
                if (sb.length + needed > MAX_VOCAB_PROMPT_CHARS) break
                if (sb.isNotEmpty()) sb.append(", ")
                sb.append(term)
            }
            return sb.toString().ifEmpty { null }
        }

        internal fun parseRetryAfterSeconds(headerValue: String?): Int? {
            val trimmed = headerValue?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            trimmed.toIntOrNull()?.let { seconds ->
                return seconds.takeIf { it >= 0 }
            }
            trimmed.toDoubleOrNull()?.let { seconds ->
                if (seconds >= 0.0 && seconds.isFinite()) {
                    return ceil(seconds).toInt()
                }
            }
            return null
        }

        internal fun mapHttpResponse(
            code: Int,
            body: String?,
            retryAfterHeader: String?,
            latencyMs: Long,
        ): SttResult {
            return when {
                code == 401 || code == 403 -> SttResult.Failure(ProviderError.Unauthorized)
                code == 429 -> SttResult.Failure(
                    ProviderError.RateLimited(parseRetryAfterSeconds(retryAfterHeader)),
                )
                code in 200..299 -> {
                    val payload = body?.trim().orEmpty()
                    if (payload.isEmpty()) {
                        return SttResult.Failure(ProviderError.ParseError(rawPayload = body))
                    }
                    try {
                        val dto = DraftDeckJson.decodeFromString(
                            GroqTranscriptionResponse.serializer(),
                            payload,
                        )
                        val text = dto.text ?: return SttResult.Failure(
                            ProviderError.ParseError(rawPayload = payload.take(240)),
                        )
                        SttResult.Success(transcript = text.trim(), latencyMs = latencyMs)
                    } catch (_: SerializationException) {
                        SttResult.Failure(ProviderError.ParseError(rawPayload = payload.take(240)))
                    } catch (_: IllegalArgumentException) {
                        SttResult.Failure(ProviderError.ParseError(rawPayload = payload.take(240)))
                    }
                }
                else -> {
                    val message = extractErrorMessage(body)
                    SttResult.Failure(ProviderError.HttpError(code = code, message = message))
                }
            }
        }

        internal fun mapIoException(e: IOException): ProviderError {
            return when (e) {
                is SocketTimeoutException,
                is InterruptedIOException,
                -> ProviderError.Timeout
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                -> ProviderError.NetworkOffline
                else -> ProviderError.NetworkOffline
            }
        }

        private fun extractErrorMessage(body: String?): String? {
            val payload = body?.trim().orEmpty()
            if (payload.isEmpty()) return null
            return try {
                val envelope = DraftDeckJson.decodeFromString(
                    GroqApiErrorEnvelope.serializer(),
                    payload,
                )
                envelope.error?.message?.trim()?.takeIf { it.isNotEmpty() }?.take(180)
            } catch (_: Exception) {
                payload.take(120)
            }
        }
    }
}
