package io.github.zymb26.draftdeck.ai

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqSttProviderTest {

    @Test
    fun deserializesGroqDtoAndIgnoresUnknownKeysWithExplicitSerializer() {
        val json = """{"text":"  Hello DraftDeck  ","x_groq":{"id":"req_123"},"duration":1.42}"""
        val dto = DraftDeckJson.decodeFromString(GroqTranscriptionResponse.serializer(), json)
        assertEquals("  Hello DraftDeck  ", dto.text)

        val mapped = GroqSttProvider.mapHttpResponse(
            code = 200,
            body = json,
            retryAfterHeader = null,
            latencyMs = 210L,
        )
        assertTrue(mapped is SttResult.Success)
        val ok = mapped as SttResult.Success
        assertEquals("Hello DraftDeck", ok.transcript)
        assertEquals(210L, ok.latencyMs)
    }

    @Test
    fun maps401And403ToUnauthorized() {
        val r401 = GroqSttProvider.mapHttpResponse(401, """{"error":{"message":"Invalid API Key"}}""", null, 50L)
        val r403 = GroqSttProvider.mapHttpResponse(403, """{"error":{"message":"Forbidden"}}""", null, 50L)
        assertEquals(SttResult.Failure(ProviderError.Unauthorized), r401)
        assertEquals(SttResult.Failure(ProviderError.Unauthorized), r403)
    }

    @Test
    fun maps429WithAndWithoutRetryAfterHeader() {
        val intRetry = GroqSttProvider.mapHttpResponse(429, "{}", "14", 40L)
        assertEquals(SttResult.Failure(ProviderError.RateLimited(14)), intRetry)

        val floatRetry = GroqSttProvider.mapHttpResponse(429, "{}", "2.2", 40L)
        assertEquals(SttResult.Failure(ProviderError.RateLimited(3)), floatRetry)

        val missingRetry = GroqSttProvider.mapHttpResponse(429, "{}", null, 40L)
        assertEquals(SttResult.Failure(ProviderError.RateLimited(null)), missingRetry)
        assertNull((missingRetry as SttResult.Failure).error.let { (it as ProviderError.RateLimited).retryAfterSeconds })
    }

    @Test
    fun maps500GroqErrorEnvelopeAndPlainFallbackToHttpError() {
        val envelopeBody = """{"error":{"message":"Upstream Whisper worker overloaded","type":"server_error","code":"internal_error"}}"""
        val r500 = GroqSttProvider.mapHttpResponse(500, envelopeBody, null, 75L)
        assertEquals(
            SttResult.Failure(ProviderError.HttpError(500, "Upstream Whisper worker overloaded")),
            r500,
        )

        val r502 = GroqSttProvider.mapHttpResponse(502, "Bad Gateway", null, 75L)
        assertEquals(
            SttResult.Failure(ProviderError.HttpError(502, "Bad Gateway")),
            r502,
        )
    }

    @Test
    fun scalesSttTimeoutWithMinimumFloor() {
        assertEquals(15_000L, GroqSttProvider.computeSttTimeoutMs(0L))
        assertEquals(15_000L, GroqSttProvider.computeSttTimeoutMs(10_000L))
        assertEquals(15_000L, GroqSttProvider.computeSttTimeoutMs(30_000L))
        assertEquals(30_000L, GroqSttProvider.computeSttTimeoutMs(60_000L))
        assertEquals(60_000L, GroqSttProvider.computeSttTimeoutMs(120_000L))
    }

    @Test
    fun mapsMalformedAndMissingText200PayloadToParseError() {
        val malformed = GroqSttProvider.mapHttpResponse(200, "{not-valid-json", null, 80L)
        assertTrue(malformed is SttResult.Failure && malformed.error is ProviderError.ParseError)

        val missingField = GroqSttProvider.mapHttpResponse(200, """{"x_groq":{"id":"1"}}""", null, 80L)
        assertTrue(missingField is SttResult.Failure && missingField.error is ProviderError.ParseError)
    }

    @Test
    fun returnsMissingApiKeyBeforeNetworkCall() = runBlocking {
        val provider = GroqSttProvider(
            okHttpClient = OkHttpClient(),
            apiKeyProvider = { "   " },
        )
        val result = provider.transcribe(SttRequest(wavBytes = ByteArray(64), durationMs = 500L))
        assertEquals(SttResult.Failure(ProviderError.MissingApiKey), result)
    }
}
