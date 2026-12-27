package dev.huecoder.md3agent.llm.auth

import dev.huecoder.md3agent.data.settings.ProviderProfile

fun interface ProviderAuthorizer {
    suspend fun authorize(provider: ProviderProfile): ProviderProfile

    companion object {
        val None = ProviderAuthorizer { it }
    }
}
