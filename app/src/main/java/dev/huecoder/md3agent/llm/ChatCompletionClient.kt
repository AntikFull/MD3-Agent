package dev.huecoder.md3agent.llm

import dev.huecoder.md3agent.data.settings.ProviderProfile
import dev.huecoder.md3agent.llm.auth.ProviderAuthorizer
import dev.huecoder.md3agent.llm.wire.ChatRequest
import dev.huecoder.md3agent.llm.wire.ChatStream
import dev.huecoder.md3agent.llm.wire.ChatWire
import dev.huecoder.md3agent.llm.wire.OpenAiImagesWire
import dev.huecoder.md3agent.llm.wire.wireJson
import dev.huecoder.md3agent.net.HttpClientProvider
import dev.huecoder.md3agent.net.executeCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class ChatCompletionClient(
    private val httpClients: HttpClientProvider,
    private val diagnostics: StreamDiagnostics = NoStreamDiagnostics,
    private val authorizer: ProviderAuthorizer = ProviderAuthorizer.None,
) {
    fun stream(
        provider: ProviderProfile,
        model: String,
        turns: List<ChatTurn>,
        tools: List<ToolSpec> = emptyList(),
        options: CompletionOptions = CompletionOptions(),
    ): Flow<CompletionEvent> = flow {
        val wire = ChatWire.of(provider.format)
        val endpoint = ProviderEndpoint(authorizer.authorize(provider))
        val chat = ChatRequest(model, turns, tools, options)
        val imagesApi = OpenAiImagesWire.handles(provider, model)
        val request = if (imagesApi) OpenAiImagesWire.request(endpoint, chat) else wire.request(endpoint, chat)
        val call = httpClients.current().newCall(request)
        val trace = StreamTrace()
        try {
            call.executeCancellable { response ->
                if (!response.isSuccessful) throw httpError(response)
                val contentType = response.body.contentType()?.let { "${it.type}/${it.subtype}".lowercase() }
                if (!imagesApi && contentType == "text/html") {
                    throw ProviderException.Http(response.code, "Server returned HTML instead of an SSE stream (check the provider URL or network portal)")
                }
                trace.onResponse()
                if (imagesApi) OpenAiImagesWire.events(readBoundedBody(response, IMAGE_BODY_LIMIT_BYTES)).forEach { emit(it) }
                else emitServerSentEvents(response, wire.newStream(), trace, provider.format)
            }
        } catch (e: IOException) {
            if (call.isCanceled()) throw CancellationException("Stream cancelled", e)
            val failure = trace.failure(e)
            diagnostics.failed(failure)
            throw ProviderException.Network(e, failure.kind)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<CompletionEvent>.emitServerSentEvents(
        response: Response,
        stream: ChatStream,
        trace: StreamTrace,
        format: dev.huecoder.md3agent.data.settings.ApiFormat,
    ) {
        val source = response.body.source()
        var finished = false
        var usageSeen = false
        var currentEvent: String? = null
        val dataLines = StringBuilder()

        suspend fun dispatchEvent(): Boolean {
            if (dataLines.isEmpty()) {
                currentEvent = null
                return false
            }
            val data = dataLines.toString().trim()
            dataLines.setLength(0)
            val eventType = currentEvent
            currentEvent = null
            if (data.isEmpty() || data == SSE_DONE) return data == SSE_DONE
            if (eventType == SSE_EVENT_ERROR) {
                throw ProviderException.Http(code = 0, message = errorMessageOf(data))
            }
            for (event in stream.events(parseChunk(data))) {
                emit(event)
                if (event is CompletionEvent.Finished) finished = true
                if (event is CompletionEvent.Usage) usageSeen = true
            }
            return false
        }

        while (!(finished && usageSeen)) {
            val line = source.readUtf8Line()
            if (line == null) {
                dispatchEvent()
                if (!finished) diagnostics.endedWithoutFinish(trace.timings())
                break
            }
            trace.onChunk()
            when {
                line.isEmpty() -> {
                    val done = dispatchEvent()
                    if (done || (finished && (usageSeen || format != dev.huecoder.md3agent.data.settings.ApiFormat.OPENAI))) break
                }
                line.startsWith(SSE_EVENT_PREFIX) -> currentEvent = line.removePrefix(SSE_EVENT_PREFIX).trim()
                line.startsWith(SSE_DATA_PREFIX) -> {
                    if (dataLines.isNotEmpty()) dataLines.append('\n')
                    dataLines.append(line.removePrefix(SSE_DATA_PREFIX).trimStart())
                }
            }
        }
        if (!finished) emit(CompletionEvent.Finished(reason = null))
    }

    private fun parseChunk(data: String): JsonObject {
        val chunk = try {
            wireJson.parseToJsonElement(data).jsonObject
        } catch (e: SerializationException) {
            throw ProviderException.MalformedResponse("Could not parse response chunk: ${data.take(ERROR_PREVIEW_CHARS)}")
        } catch (e: IllegalArgumentException) {
            throw ProviderException.MalformedResponse("Response chunk is not a JSON object: ${data.take(ERROR_PREVIEW_CHARS)}")
        }
        chunk["error"]?.takeUnless { it is JsonNull }?.let { throw ProviderException.Http(code = 0, message = errorMessageOf(chunk.toString())) }
        return chunk
    }

    private fun httpError(response: Response): ProviderException.Http {
        val body = readBoundedBody(response, ERROR_BODY_LIMIT_BYTES)
        return ProviderException.Http(response.code, "HTTP ${response.code}: ${errorMessageOf(body)}", parseRetryAfterMs(response.header("Retry-After")))
    }

    private fun readBoundedBody(response: Response, limitBytes: Long): String {
        val source = response.body.source()
        source.request(limitBytes)
        val buffer = source.buffer
        val bytes = minOf(buffer.size, limitBytes)
        return buffer.readString(bytes, response.body.contentType()?.charset() ?: Charsets.UTF_8)
    }

    private fun parseRetryAfterMs(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { seconds -> return TimeUnit.SECONDS.toMillis(seconds.coerceAtLeast(0L)) }
        return runCatching {
            val targetMs = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            (targetMs - System.currentTimeMillis()).coerceAtLeast(0L)
        }.getOrNull()
    }

    private fun errorMessageOf(body: String): String {
        val parsed = runCatching { wireJson.parseToJsonElement(body) }.getOrNull()
        val root = (parsed as? JsonObject) ?: ((parsed as? JsonArray)?.firstOrNull() as? JsonObject)
        val message = when (val error = root?.get("error")) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> error.contentOrNull
            else -> (root?.get("message") as? JsonPrimitive)?.contentOrNull
        }
        return message ?: body.take(ERROR_PREVIEW_CHARS).ifBlank { "empty response" }
    }

    private companion object {
        const val SSE_DATA_PREFIX = "data:"
        const val SSE_EVENT_PREFIX = "event:"
        const val SSE_EVENT_ERROR = "error"
        const val SSE_DONE = "[DONE]"
        const val ERROR_PREVIEW_CHARS = 300
        const val ERROR_BODY_LIMIT_BYTES = 64L * 1024L
        const val IMAGE_BODY_LIMIT_BYTES = 24L * 1024L * 1024L
    }
}
