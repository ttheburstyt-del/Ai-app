package com.example.viewmodel

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ChatMessage
import com.example.data.CompanionAiEngine
import com.example.data.CompanionProfile
import com.example.data.CompanionRepository
import com.example.data.ConversationStyle
import com.example.data.LanguageMode
import com.example.data.MemoryCategory
import com.example.data.MemoryItem
import com.example.data.MemorySource
import com.example.data.MessageRole
import com.example.data.UiState
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "CompanionViewModel"
private const val STOP_TIMEOUT_MILLIS = 5000L

class CompanionViewModel(
    private val repository: CompanionRepository,
    private val aiEngine: CompanionAiEngine,
    private val currentUserId: String,
    private val defaultDisplayName: String
) : ViewModel() {

    val profileState: StateFlow<UiState<CompanionProfile?>> =
        repository.observeProfile(currentUserId)
            .map<CompanionProfile?, UiState<CompanionProfile?>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = unwrapFirestoreError(error)
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing profile", root)
                emit(UiState.Error(root.message ?: "Failed to load profile."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    val messagesState: StateFlow<UiState<List<ChatMessage>>> =
        repository.observeMessages(currentUserId)
            .map<List<ChatMessage>, UiState<List<ChatMessage>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = unwrapFirestoreError(error)
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing messages", root)
                emit(UiState.Error(root.message ?: "Failed to load conversation."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    val memoriesState: StateFlow<UiState<List<MemoryItem>>> =
        repository.observeMemories(currentUserId)
            .map<List<MemoryItem>, UiState<List<MemoryItem>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = unwrapFirestoreError(error)
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing memories", root)
                emit(UiState.Error(root.message ?: "Failed to load memories."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    private val _activeStyle = MutableStateFlow(ConversationStyle.AUTO)
    val activeStyle: StateFlow<ConversationStyle> = _activeStyle.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _streamingReply = MutableStateFlow<String?>(null)
    val streamingReply: StateFlow<String?> = _streamingReply.asStateFlow()

    private val _aiError = MutableStateFlow<String?>(null)
    val aiError: StateFlow<String?> = _aiError.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    init {
        viewModelScope.launch {
            val result = repository.ensureProfileExists(currentUserId, defaultDisplayName)
            result.onFailure { e ->
                Log.w(TAG, "Profile initialization notice: ${e.message}")
            }
        }
        viewModelScope.launch {
            profileState.collect { state ->
                if (state is UiState.Success && state.data != null) {
                    _activeStyle.value = state.data.resolvedStyle()
                }
            }
        }
    }

    fun clearAiError() {
        _aiError.value = null
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun selectConversationStyle(style: ConversationStyle) {
        _activeStyle.value = style
        viewModelScope.launch {
            repository.updateProfile(
                userId = currentUserId,
                conversationStyle = style
            )
        }
    }

    fun sendMessage(rawText: String, attachedImage: Bitmap? = null) {
        val text = rawText.trim()
        if ((text.isEmpty() && attachedImage == null) || _isGenerating.value) return

        val style = _activeStyle.value
        val currentProfile = (profileState.value as? UiState.Success)?.data
        val currentMessages = (messagesState.value as? UiState.Success)?.data.orEmpty()
        val currentMemories = (memoriesState.value as? UiState.Success)?.data.orEmpty()

        val savedUserContent = when {
            text.isNotEmpty() && attachedImage != null -> "[Photo attached]\n$text"
            text.isNotEmpty() -> text
            else -> "[Photo attached]"
        }

        viewModelScope.launch {
            _aiError.value = null
            _isGenerating.value = true
            _streamingReply.value = ""

            val saveUserResult = repository.addMessage(
                userId = currentUserId,
                role = MessageRole.USER,
                content = savedUserContent,
                mode = style
            )
            if (saveUserResult.isFailure) {
                _isGenerating.value = false
                _streamingReply.value = null
                _aiError.value = saveUserResult.exceptionOrNull()?.localizedMessage
                    ?: "Could not save your message."
                return@launch
            }

            try {
                val reply = aiEngine.streamCompanionReply(
                    historyMessages = currentMessages,
                    userText = text,
                    attachedImage = attachedImage,
                    profile = currentProfile,
                    memories = currentMemories,
                    activeStyle = style,
                    onStreamUpdate = { partial ->
                        _streamingReply.value = partial
                    }
                )

                if (reply.isBlank()) {
                    _aiError.value = "Companion returned an empty response. Please try again."
                } else {
                    val saveReplyResult = repository.addMessage(
                        userId = currentUserId,
                        role = MessageRole.COMPANION,
                        content = reply,
                        mode = style
                    )
                    if (saveReplyResult.isFailure) {
                        _aiError.value = saveReplyResult.exceptionOrNull()?.localizedMessage
                            ?: "Reply generated but could not be saved to cloud history."
                    } else if (currentProfile?.autoMemoryEnabled != false && text.isNotBlank()) {
                        extractAndPersistMemories(
                            userMessage = text,
                            companionReply = reply,
                            existingMemories = currentMemories
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Companion reply timed out after fallback attempt", e)
                _aiError.value = "Response timed out — network lag ho sakta hai. Try sending again."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Companion AI inference failed", e)
                _aiError.value = e.localizedMessage ?: "Something went wrong while talking to Companion."
            } finally {
                _isGenerating.value = false
                _streamingReply.value = null
            }
        }
    }

    fun triggerProactiveCheckIn() {
        if (_isGenerating.value) return
        val style = _activeStyle.value
        val currentProfile = (profileState.value as? UiState.Success)?.data
        val currentMessages = (messagesState.value as? UiState.Success)?.data.orEmpty()
        val currentMemories = (memoriesState.value as? UiState.Success)?.data.orEmpty()

        viewModelScope.launch {
            _aiError.value = null
            _isGenerating.value = true
            _streamingReply.value = ""
            try {
                val reply = aiEngine.generateProactiveCheckIn(
                    profile = currentProfile,
                    memories = currentMemories,
                    recentMessages = currentMessages,
                    activeStyle = style,
                    onStreamUpdate = { partial ->
                        _streamingReply.value = partial
                    }
                )
                if (reply.isNotBlank()) {
                    repository.addMessage(
                        userId = currentUserId,
                        role = MessageRole.COMPANION,
                        content = reply,
                        mode = style,
                        detectedTone = "proactive"
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Proactive check-in timed out", e)
                _aiError.value = "Timed out while sparking a conversation. Try again!"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Proactive check-in failed", e)
                _aiError.value = e.localizedMessage ?: "Couldn't spark a conversation right now."
            } finally {
                _isGenerating.value = false
                _streamingReply.value = null
            }
        }
    }

    private fun extractAndPersistMemories(
        userMessage: String,
        companionReply: String,
        existingMemories: List<MemoryItem>
    ) {
        viewModelScope.launch {
            try {
                val ops = aiEngine.extractMemoriesFromExchange(
                    userMessage = userMessage,
                    companionReply = companionReply,
                    existingMemories = existingMemories
                )
                if (ops.isEmpty()) return@launch

                val validIds = existingMemories.map { it.id }.toSet()
                var lastSavedLabel: String? = null
                for (op in ops) {
                    when (op.action) {
                        "ADD" -> {
                            val res = repository.addMemory(
                                userId = currentUserId,
                                category = op.category,
                                title = op.title,
                                detail = op.detail,
                                source = MemorySource.AUTO,
                                pinned = false
                            )
                            if (res.isSuccess) lastSavedLabel = "Remembered: ${op.title}"
                        }
                        "UPDATE" -> {
                            val targetId = op.existingMemoryId
                            if (targetId != null && targetId in validIds) {
                                val prev = existingMemories.firstOrNull { it.id == targetId }
                                val res = repository.updateMemory(
                                    userId = currentUserId,
                                    memoryId = targetId,
                                    category = op.category,
                                    title = op.title,
                                    detail = op.detail,
                                    source = MemorySource.AUTO,
                                    pinned = prev?.pinned ?: false
                                )
                                if (res.isSuccess) lastSavedLabel = "Updated memory: ${op.title}"
                            }
                        }
                        "FORGET" -> {
                            val targetId = op.existingMemoryId
                            if (targetId != null && targetId in validIds) {
                                val res = repository.deleteMemory(currentUserId, targetId)
                                if (res.isSuccess) lastSavedLabel = "Forgot: ${op.title.ifBlank { "memory" }}"
                            }
                        }
                    }
                }
                if (lastSavedLabel != null) {
                    _statusBanner.value = lastSavedLabel
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Non-blocking background memory extraction: log cleanly without breaking chat
                Log.w(TAG, "Background memory extraction skipped: ${e.message}")
            }
        }
    }

    fun addManualMemory(
        category: MemoryCategory,
        title: String,
        detail: String,
        pinned: Boolean
    ) {
        viewModelScope.launch {
            val res = repository.addMemory(
                userId = currentUserId,
                category = category,
                title = title,
                detail = detail,
                source = MemorySource.MANUAL,
                pinned = pinned
            )
            res.onSuccess {
                _statusBanner.value = "Saved to memory: ${title.trim()}"
            }.onFailure { e ->
                _aiError.value = e.localizedMessage ?: "Failed to save memory."
            }
        }
    }

    fun updateMemory(
        memoryId: String,
        category: MemoryCategory,
        title: String,
        detail: String,
        pinned: Boolean
    ) {
        viewModelScope.launch {
            val res = repository.updateMemory(
                userId = currentUserId,
                memoryId = memoryId,
                category = category,
                title = title,
                detail = detail,
                source = MemorySource.MANUAL,
                pinned = pinned
            )
            res.onSuccess {
                _statusBanner.value = "Updated memory"
            }.onFailure { e ->
                _aiError.value = e.localizedMessage ?: "Failed to update memory."
            }
        }
    }

    fun toggleMemoryPin(memory: MemoryItem) {
        viewModelScope.launch {
            val res = repository.toggleMemoryPin(
                userId = currentUserId,
                memoryId = memory.id,
                pinned = !memory.pinned
            )
            res.onFailure { e ->
                _aiError.value = e.localizedMessage ?: "Failed to update pin state."
            }
        }
    }

    fun deleteMemory(memoryId: String) {
        viewModelScope.launch {
            val res = repository.deleteMemory(currentUserId, memoryId)
            res.onSuccess {
                _statusBanner.value = "Memory forgotten"
            }.onFailure { e ->
                _aiError.value = e.localizedMessage ?: "Failed to remove memory."
            }
        }
    }

    fun updatePreferences(
        preferredName: String? = null,
        languageMode: LanguageMode? = null,
        conversationStyle: ConversationStyle? = null,
        allowPlayfulNicknames: Boolean? = null,
        autoMemoryEnabled: Boolean? = null
    ) {
        if (conversationStyle != null) {
            _activeStyle.value = conversationStyle
        }
        viewModelScope.launch {
            val res = repository.updateProfile(
                userId = currentUserId,
                preferredName = preferredName,
                languageMode = languageMode,
                conversationStyle = conversationStyle,
                allowPlayfulNicknames = allowPlayfulNicknames,
                autoMemoryEnabled = autoMemoryEnabled
            )
            res.onSuccess {
                _statusBanner.value = "Preferences saved"
            }.onFailure { e ->
                _aiError.value = e.localizedMessage ?: "Could not save preferences."
            }
        }
    }

    fun clearAllMessages() {
        val ids = (messagesState.value as? UiState.Success)?.data?.map { it.id }.orEmpty()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val res = repository.clearChatHistory(currentUserId, ids)
            res.onSuccess {
                _statusBanner.value = "Chat history cleared (long-term memories kept)"
            }.onFailure { e ->
                _aiError.value = e.localizedMessage ?: "Could not clear chat history."
            }
        }
    }

    private fun unwrapFirestoreError(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
}
