package com.example.data

import android.graphics.Bitmap
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "CompanionAiEngine"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class CompanionAiEngine {

    private val memoryExtractionSchema: Schema by lazy {
        Schema.obj(
            properties = mapOf(
                "operations" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "action" to Schema.enumeration(
                                values = listOf("ADD", "UPDATE", "FORGET"),
                                description = "ADD a brand new memory, UPDATE an existing memory ID with corrected/newer details, or FORGET an existing memory ID when the user asks to forget or remove it."
                            ),
                            "existingMemoryId" to Schema.string(
                                description = "Existing memory document ID when action is UPDATE or FORGET; empty string when action is ADD.",
                                nullable = true
                            ),
                            "category" to Schema.enumeration(
                                values = MemoryCategory.entries.map { it.name },
                                description = "Memory category aligned with Companion Long-Term Memory System."
                            ),
                            "title" to Schema.string(
                                description = "Short concise title (under 60 characters)."
                            ),
                            "detail" to Schema.string(
                                description = "Clear factual summary of the remembered preference, detail, ongoing project, or conversational context (under 300 characters)."
                            )
                        ),
                        optionalProperties = listOf("existingMemoryId")
                    ),
                    description = "0 to 2 genuine long-term memory updates extracted from the exchange. Return an empty list if nothing worth remembering long-term was shared."
                )
            )
        )
    }

    private val primaryMemoryExtractorModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = memoryExtractionSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
            systemInstruction = content {
                text(
                    """
                    You are the Long-Term Memory Extractor for Companion.
                    Analyze the latest user message and Companion's reply against existing stored memories.
                    Extract ONLY genuinely useful, durable personal facts into 4 categories:
                    - PERSONAL_PREFERENCES: preferred name, language preference, communication style, interests, hobbies.
                    - IMPORTANT_DETAILS: meaningful life updates, decisions, goals, constraints.
                    - ONGOING_PROJECTS: project names, progress, ideas, tech stack, plans.
                    - CONVERSATIONAL_CONTEXT: unfinished threads or topics worth following up on later.

                    STRICT PRIVACY & QUALITY RULES:
                    1. NEVER store passwords, PINs, OTPs, credit card numbers, API keys, bank details, or private secrets.
                    2. NEVER invent facts not stated by the user.
                    3. Ignore trivial greetings or one-off jokes ("hi", "haha", "ok") — return an empty operations array.
                    4. If the user corrects an existing memory, emit UPDATE with its exact existingMemoryId.
                    5. If the user asks to forget something matching an existing memory, emit FORGET with its exact existingMemoryId.
                    6. Avoid duplicates — if an identical fact already exists, do not emit ADD.
                    7. Return at most 2 operations per exchange.
                    """.trimIndent()
                )
            }
        )
    }

    private val fallbackMemoryExtractorModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = memoryExtractionSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
            systemInstruction = content {
                text(
                    """
                    You are the Long-Term Memory Extractor for Companion.
                    Extract 0 to 2 durable, non-sensitive memories from the latest exchange (ADD, UPDATE, or FORGET).
                    Never store passwords, OTPs, keys, or invented details. Avoid duplicates.
                    """.trimIndent()
                )
            }
        )
    }

    private fun createChatModel(
        modelName: String,
        level: ThinkingLevel,
        systemInstructionText: String
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            temperature = 0.85f
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = content {
            text(systemInstructionText)
        }
    )

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun streamCompanionReply(
        historyMessages: List<ChatMessage>,
        userText: String,
        attachedImage: Bitmap?,
        profile: CompanionProfile?,
        memories: List<MemoryItem>,
        activeStyle: ConversationStyle,
        onStreamUpdate: (String) -> Unit
    ): String {
        val systemInstructionText = CompanionSystemPrompt.buildRuntimeSystemInstruction(
            profile = profile,
            memories = memories,
            activeStyle = activeStyle
        )

        val primary = createChatModel(PRIMARY_MODEL, ThinkingLevel.LOW, systemInstructionText)
        val fallback = createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, systemInstructionText)

        // Build clean alternating recent history (last 20 turns)
        val recentHistory: List<Content> = buildSafeChatHistory(historyMessages.takeLast(20))

        val incomingContent = content("user") {
            if (attachedImage != null) {
                image(attachedImage)
            }
            val effectivePrompt = userText.trim().ifEmpty {
                "Is image ko dekho aur apne natural Hinglish style mein react karo ya help karo."
            }
            text(effectivePrompt)
        }

        return runWithFallback(primary, fallback) { model ->
            val chat = model.startChat(history = recentHistory)
            val accumulated = StringBuilder()
            chat.sendMessageStream(incomingContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onStreamUpdate(accumulated.toString())
                }
            }
            accumulated.toString().trim()
        }
    }

    suspend fun generateProactiveCheckIn(
        profile: CompanionProfile?,
        memories: List<MemoryItem>,
        recentMessages: List<ChatMessage>,
        activeStyle: ConversationStyle,
        onStreamUpdate: (String) -> Unit
    ): String {
        val systemInstructionText = CompanionSystemPrompt.buildRuntimeSystemInstruction(
            profile = profile,
            memories = memories,
            activeStyle = activeStyle
        )
        val primary = createChatModel(PRIMARY_MODEL, ThinkingLevel.LOW, systemInstructionText)
        val fallback = createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, systemInstructionText)

        val recentContextSummary = recentMessages.takeLast(4).joinToString("\n") { msg ->
            "${msg.role}: ${msg.content.take(220)}"
        }

        val prompt = buildString {
            append("Start a natural, proactive, spontaneous Companion message (1 to 3 short sentences).\n")
            if (memories.isNotEmpty()) {
                append("If there is an ongoing project, preference, or unfinished topic in memory, follow up casually and wittily on it.\n")
            } else {
                append("Share an interesting observation, a fun creative spark, or a relaxed Hinglish check-in.\n")
            }
            if (recentContextSummary.isNotBlank()) {
                append("Recent conversation context (do not repeat old greetings):\n$recentContextSummary\n")
            }
            append("Keep it warm, playful, respectful, and never pushy.")
        }

        return runWithFallback(primary, fallback) { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onStreamUpdate(accumulated.toString())
                }
            }
            accumulated.toString().trim()
        }
    }

    suspend fun extractMemoriesFromExchange(
        userMessage: String,
        companionReply: String,
        existingMemories: List<MemoryItem>
    ): List<MemoryExtractionOperation> {
        val existingBlock = if (existingMemories.isEmpty()) {
            "None"
        } else {
            existingMemories.take(25).joinToString("\n") { mem ->
                "- id=${mem.id} | category=${mem.category} | title=${mem.title} | detail=${mem.detail}"
            }
        }

        val prompt = """
            EXISTING MEMORIES:
            $existingBlock

            LATEST USER MESSAGE:
            $userMessage

            COMPANION REPLY:
            $companionReply

            Return the JSON object with the `operations` array.
        """.trimIndent()

        val jsonString = runWithFallback(
            primary = primaryMemoryExtractorModel,
            fallback = fallbackMemoryExtractorModel
        ) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) return emptyList()

        val root = JSONObject(jsonString)
        val opsArray = root.optJSONArray("operations") ?: return emptyList()
        val parsed = mutableListOf<MemoryExtractionOperation>()
        for (i in 0 until opsArray.length()) {
            val item = opsArray.optJSONObject(i) ?: continue
            val action = item.optString("action", "").uppercase()
            if (action !in listOf("ADD", "UPDATE", "FORGET")) continue
            val existingId = item.optString("existingMemoryId", "").trim().takeIf { it.isNotEmpty() }
            val category = MemoryCategory.fromRaw(item.optString("category", ""))
            val title = item.optString("title", "").trim().take(120)
            val detail = item.optString("detail", "").trim().take(600)
            if (action == "FORGET" && existingId != null) {
                parsed.add(MemoryExtractionOperation(action, existingId, category, title, detail))
            } else if (title.isNotEmpty() && detail.isNotEmpty()) {
                parsed.add(MemoryExtractionOperation(action, existingId, category, title, detail))
            }
        }
        return parsed.take(2)
    }

    private fun buildSafeChatHistory(messages: List<ChatMessage>): List<Content> {
        // Ensure valid role alternation and non-empty text for Gemini startChat()
        val result = mutableListOf<Content>()
        var lastRole: String? = null
        for (msg in messages) {
            val text = msg.content.trim()
            if (text.isEmpty()) continue
            val geminiRole = if (msg.resolvedRole() == MessageRole.USER) "user" else "model"
            if (result.isEmpty() && geminiRole != "user") {
                // Gemini chat history should begin with a user turn when possible
                continue
            }
            if (geminiRole == lastRole && result.isNotEmpty()) {
                // Replace consecutive same-role entries by merging text to preserve strict alternation
                val previousText = result.removeAt(result.lastIndex).parts
                    .filterIsInstance<com.google.firebase.ai.type.TextPart>()
                    .joinToString("\n") { it.text }
                result.add(content(geminiRole) { text("$previousText\n$text") })
            } else {
                result.add(content(geminiRole) { text(text) })
                lastRole = geminiRole
            }
        }
        // History passed to startChat before a new user sendMessage must end on "model"
        if (result.isNotEmpty() && result.last().role == "user") {
            result.removeAt(result.lastIndex)
        }
        return result
    }
}
