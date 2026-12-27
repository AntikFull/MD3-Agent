package dev.huecoder.md3agent.data.settings

data class AppSettings(
    val providers: List<ProviderProfile>,
    val activeSelection: ModelSelection?,
    val rememberedModels: Map<String, RememberedModel> = emptyMap(),
    val agents: AgentSettings,
    val network: NetworkSettings,
    val tools: ToolSettings,
    val chat: ChatSettings,
    val voice: VoiceSettings,
    val ui: InterfaceSettings,
    val notifications: NotificationSettings = NotificationSettings(),
    val assistant: AssistantSettings = AssistantSettings(),
    val mode: ModeSettings = ModeSettings(),
) {
    fun provider(id: String?): ProviderProfile? = providers.firstOrNull { it.id == id }

    fun rememberedIn(providerId: String?): ModelSelection? = rememberedModels[providerId]?.selectionIn(providerId.orEmpty())

    fun agent(id: String?): AgentProfile = agents.resolve(id)
}
