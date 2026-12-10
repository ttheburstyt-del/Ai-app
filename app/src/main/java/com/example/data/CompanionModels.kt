package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class LanguageMode(val displayName: String, val badge: String) {
    HINGLISH("Hinglish", "Hinglish"),
    ENGLISH("English", "English"),
    HINDI("Hindi", "Hindi");

    companion object {
        fun fromRaw(raw: String?): LanguageMode =
            entries.firstOrNull { it.name == raw } ?: HINGLISH
    }
}

enum class ConversationStyle(
    val label: String,
    val subtitle: String
) {
    AUTO("Auto", "Adapts naturally to your vibe"),
    CASUAL("Casual", "Short, relaxed, playful Hinglish"),
    DEEP("Deep", "Thoughtful, expressive & meaningful"),
    TECHNICAL("Tech", "Clear, structured coding & debugging"),
    EDUCATION("Study", "Simple explanations with examples"),
    CREATIVE("Creative", "Scripts, stories & brainstorming"),
    SERIOUS("Serious", "Calm, respectful & focused");

    companion object {
        fun fromRaw(raw: String?): ConversationStyle =
            entries.firstOrNull { it.name == raw } ?: AUTO
    }
}

enum class MessageRole {
    USER,
    COMPANION;

    companion object {
        fun fromRaw(raw: String?): MessageRole =
            entries.firstOrNull { it.name == raw } ?: USER
    }
}

enum class MemoryCategory(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    PERSONAL_PREFERENCES(
        label = "Personal Preferences",
        shortLabel = "Preferences",
        description = "Preferred name, language style, interests & hobbies"
    ),
    IMPORTANT_DETAILS(
        label = "Important Details",
        shortLabel = "Important",
        description = "Key facts, decisions & meaningful discussions"
    ),
    ONGOING_PROJECTS(
        label = "Ongoing Projects",
        shortLabel = "Projects",
        description = "Active projects, progress, plans & requirements"
    ),
    CONVERSATIONAL_CONTEXT(
        label = "Conversational Context",
        shortLabel = "Context",
        description = "Recent topics, unfinished threads & cues"
    );

    companion object {
        fun fromRaw(raw: String?): MemoryCategory =
            entries.firstOrNull { it.name == raw } ?: IMPORTANT_DETAILS
    }
}

enum class MemorySource(val label: String) {
    AUTO("Learned"),
    MANUAL("Added by you");

    companion object {
        fun fromRaw(raw: String?): MemorySource =
            entries.firstOrNull { it.name == raw } ?: AUTO
    }
}

@Keep
@IgnoreExtraProperties
data class CompanionProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val preferredName: String = "",
    val languageMode: String = LanguageMode.HINGLISH.name,
    val conversationStyle: String = ConversationStyle.AUTO.name,
    val allowPlayfulNicknames: Boolean = false,
    val autoMemoryEnabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedLanguageMode(): LanguageMode = LanguageMode.fromRaw(languageMode)
    fun resolvedStyle(): ConversationStyle = ConversationStyle.fromRaw(conversationStyle)
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val role: String = MessageRole.USER.name,
    val content: String = "",
    val mode: String = ConversationStyle.AUTO.name,
    val detectedTone: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun resolvedRole(): MessageRole = MessageRole.fromRaw(role)
    fun resolvedStyle(): ConversationStyle = ConversationStyle.fromRaw(mode)
}

@Keep
@IgnoreExtraProperties
data class MemoryItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val category: String = MemoryCategory.IMPORTANT_DETAILS.name,
    val title: String = "",
    val detail: String = "",
    val source: String = MemorySource.AUTO.name,
    val pinned: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedCategory(): MemoryCategory = MemoryCategory.fromRaw(category)
    fun resolvedSource(): MemorySource = MemorySource.fromRaw(source)
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

data class MemoryExtractionOperation(
    val action: String, // "ADD", "UPDATE", "FORGET"
    val existingMemoryId: String?,
    val category: MemoryCategory,
    val title: String,
    val detail: String
)

data class StarterPrompt(
    val title: String,
    val subtitle: String,
    val promptText: String,
    val style: ConversationStyle
)

object CompanionStarters {
    val items: List<StarterPrompt> = listOf(
        StarterPrompt(
            title = "Chai & Casual Baat",
            subtitle = "Light banter, witty check-in",
            promptText = "Hey Companion! Aaj ka din kaafi random raha, tum batao kya scene hai?",
            style = ConversationStyle.CASUAL
        ),
        StarterPrompt(
            title = "Code & Tech Help",
            subtitle = "Debug, architect, or explain",
            promptText = "Mujhe ek technical concept simple Hinglish mein samajhna hai aur ek bug debug karna hai.",
            style = ConversationStyle.TECHNICAL
        ),
        StarterPrompt(
            title = "YouTube & Creative",
            subtitle = "Scripts, hooks & ideas",
            promptText = "Chalo ek engaging YouTube video concept aur catchy intro hook brainstorm karte hain!",
            style = ConversationStyle.CREATIVE
        ),
        StarterPrompt(
            title = "Plan My Day",
            subtitle = "Realistic goals & focus blocks",
            promptText = "Aaj ke liye ek practical daily schedule aur priority breakdown bana do without overpacking.",
            style = ConversationStyle.AUTO
        )
    )
}
