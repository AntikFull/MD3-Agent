package dev.huecoder.md3agent.data.settings

import kotlinx.serialization.Serializable

@Serializable
data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val apiKey: String = "",
    val headers: List<HeaderEntry> = emptyList(),
    val enabled: Boolean = true,
    val oauth: McpOAuthSession? = null,
    val iconKey: String? = null,
    val colorKey: String? = null,
) {
    fun requestHeaders(): List<HeaderEntry> =
        headers.filter { it.name.isNotBlank() } + listOfNotNull(apiKey.trim().takeIf { it.isNotEmpty() }?.let { HeaderEntry(AUTHORIZATION, "Bearer $it") })

    fun withoutTokenValues(): McpServer = copy(oauth = oauth?.copy(accessToken = "", refreshToken = null, expiresAt = null))

    private companion object {
        const val AUTHORIZATION = "Authorization"
    }
}

@Serializable
data class McpOAuthSession(
    val clientId: String,
    val clientSecret: String? = null,
    val tokenEndpoint: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Long? = null,
)
