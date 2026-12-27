package dev.huecoder.md3agent.data.settings

import dev.huecoder.md3agent.llm.models.ReasoningEffort
import kotlinx.serialization.Serializable

@Serializable
data class ProviderProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val extraHeaders: List<HeaderEntry> = emptyList(),
    val format: ApiFormat = ApiFormat.OPENAI,
    val chatGptAuth: ChatGptAuth? = null,
)

@Serializable
data class HeaderEntry(val name: String, val value: String)

@Serializable
data class NetworkSettings(
    val dohEnabled: Boolean = false,
    val dohUrl: String = "",
)

@Serializable
data class ModelSelection(val providerId: String, val modelId: String, val reasoningEffort: ReasoningEffort? = null)

@Serializable
data class RememberedModel(val modelId: String, val reasoningEffort: String? = null) {
    fun selectionIn(providerId: String): ModelSelection =
        ModelSelection(providerId, modelId, reasoningEffort?.let(ReasoningEffort::fromWire))

    companion object {
        fun of(selection: ModelSelection) = RememberedModel(selection.modelId, selection.reasoningEffort?.wireName)
    }
}
