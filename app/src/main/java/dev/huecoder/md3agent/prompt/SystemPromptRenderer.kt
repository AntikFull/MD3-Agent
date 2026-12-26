package dev.huecoder.md3agent.prompt

import dev.huecoder.md3agent.data.db.MemoryEntity
import dev.huecoder.md3agent.data.settings.AgentProfile
import dev.huecoder.md3agent.skills.Skill
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

class SystemPromptRenderer(
    private val deviceInfo: DeviceInfoProvider,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
    private val locale: () -> Locale = Locale::getDefault,
) {
    fun render(
        agent: AgentProfile,
        accessNotes: List<String> = emptyList(),
        instantMemories: List<MemoryEntity> = emptyList(),
        skills: List<Skill> = emptyList(),
        layer: String? = null,
        enabledTools: Set<String>? = null,
    ): String {
        val values = variables(agent)
        val prompt = PLACEHOLDER.replace(agent.systemPromptTemplate) { match ->
            values[match.groupValues[1]]?.invoke() ?: match.value
        }
        return buildString {
            layer?.let { append(it).append("\n\n").append(AGENT_HEADER).append("\n") }
            append(prompt)
            append("\n\n").append(displayNotes(enabledTools))
            if (instantMemories.isNotEmpty()) {
                append("\n\n").append(MEMORY_HEADER)
                instantMemories.forEach { append("\n- [").append(it.id).append("] ").append(it.title).append(": ").append(it.content) }
            }
            if (skills.isNotEmpty()) {
                append("\n\n").append(SKILLS_HEADER)
                skills.forEach { append("\n- ").append(it.name).append(": ").append(it.description.take(SKILL_SUMMARY_CHARS)) }
            }
            if (accessNotes.isNotEmpty()) {
                append("\n\n").append(ACCESS_HEADER)
                accessNotes.forEach { append("\n- ").append(it) }
            }
        }
    }

    fun contextNote(screenNote: String? = null): String {
        val time = now()
        val stamp = "${time.format(DateTimeFormatter.ISO_LOCAL_DATE)} ${time.format(TIME_FORMAT)}, battery ${deviceInfo.batteryDescription()}"
        return if (screenNote == null) stamp else "$stamp\n$screenNote"
    }

    val supportedVariables: List<String> get() = variables(AgentProfile()).keys.toList()

    private fun variables(agent: AgentProfile): Map<String, () -> String> {
        val time = now()
        val locale = locale()
        return mapOf(
            "agent_name" to { agent.name },
            "date" to { time.format(DateTimeFormatter.ISO_LOCAL_DATE) },
            "time" to { time.format(TIME_FORMAT) },
            "weekday" to { time.dayOfWeek.getDisplayName(TextStyle.FULL, locale) },
            "timezone" to { "${time.zone.id}, UTC${time.offset.id.replace("Z", "+00:00")}" },
            "device" to deviceInfo::deviceName,
            "android" to deviceInfo::androidVersion,
            "battery" to deviceInfo::batteryDescription,
            "locale" to { locale.toLanguageTag() },
        )
    }

    private fun displayNotes(enabledTools: Set<String>?): String = buildString {
        append("How your replies are displayed:")
        append("\n- Markdown with images alone on a line: ![short description](url \"right 50% | Caption\"). Use only real URLs returned by tools. Position: left|center|right. Width: small|medium|large|full|50%. Adjacent lines form an album/slider.")
        append("\n- Audio/video: ![Title](url \"compact cover=URL | Subtitle\") renders an inline player.")
        if (enabledTools == null || "send_files" in enabledTools || "list_files" in enabledTools) {
            append("\n- Device file/folder links: [name](file:///abs/path) (end folders with /, encode spaces as %20).")
        }
        if (enabledTools == null || "list_chats" in enabledTools || "search_messages" in enabledTools) {
            append("\n- Chat links: [title](chat://chat_id) using ids from list_chats or search_messages.")
        }
        append("\n- Extras: ==highlight==, footnotes [^1], <details><summary>Title</summary>...</details>, callouts > [!tip] Title.")
    }

    private companion object {
        const val AGENT_HEADER = "# Agent instructions"
        const val MEMORY_HEADER = "Instant memory, what you know about the user (ids in brackets):"
        const val SKILLS_HEADER = "Skills you can load with the use_skill tool. When a request matches a description, call use_skill with the name first and follow the instructions it returns:"
        const val SKILL_SUMMARY_CHARS = 300
        const val ACCESS_HEADER = "Device access available to you right now:"
        val PLACEHOLDER = Regex("""\{([a-z_]+)\}""")
        val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
    }
}
