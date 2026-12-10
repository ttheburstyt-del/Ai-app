package com.example.data

import android.content.Context
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class CompanionRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(expectedUserId: String? = null): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        if (expectedUserId != null) {
            check(uid == expectedUserId) { "Signed-in user changed; refusing cross-user Firestore operation." }
        }
        return uid
    }

    fun observeProfile(userId: String): Flow<CompanionProfile?> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CompanionProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    logListenerErrorIfSignedIn(error, OperationType.GET, path, uid)
                    throw error
                }
        )
    }

    fun observeMessages(userId: String): Flow<List<ChatMessage>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/messages"
        emitAll(
            db.collection("users").document(uid).collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    logListenerErrorIfSignedIn(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observeMemories(userId: String): Flow<List<MemoryItem>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/memories"
        emitAll(
            db.collection("users").document(uid).collection("memories")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        MemoryItem::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    logListenerErrorIfSignedIn(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    suspend fun ensureProfileExists(userId: String, defaultName: String): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid)
            val existingSnap = docRef.get().await()
            if (!existingSnap.exists()) {
                val safeName = defaultName.trim().take(60)
                val payload = mapOf(
                    "userId" to uid,
                    "preferredName" to safeName,
                    "languageMode" to LanguageMode.HINGLISH.name,
                    "conversationStyle" to ConversationStyle.AUTO.name,
                    "allowPlayfulNicknames" to false,
                    "autoMemoryEnabled" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateProfile(
        userId: String,
        preferredName: String? = null,
        languageMode: LanguageMode? = null,
        conversationStyle: ConversationStyle? = null,
        allowPlayfulNicknames: Boolean? = null,
        autoMemoryEnabled: Boolean? = null
    ): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val updates = buildMap<String, Any> {
                preferredName?.let { put("preferredName", it.trim().take(60)) }
                languageMode?.let { put("languageMode", it.name) }
                conversationStyle?.let { put("conversationStyle", it.name) }
                allowPlayfulNicknames?.let { put("allowPlayfulNicknames", it) }
                autoMemoryEnabled?.let { put("autoMemoryEnabled", it) }
                put("updatedAt", FieldValue.serverTimestamp())
            }
            val docRef = db.collection("users").document(uid)
            val existingSnap = docRef.get().await()
            if (existingSnap.exists()) {
                docRef.update(updates).await()
            } else {
                val fullPayload = mapOf(
                    "userId" to uid,
                    "preferredName" to (preferredName?.trim()?.take(60) ?: ""),
                    "languageMode" to (languageMode ?: LanguageMode.HINGLISH).name,
                    "conversationStyle" to (conversationStyle ?: ConversationStyle.AUTO).name,
                    "allowPlayfulNicknames" to (allowPlayfulNicknames ?: false),
                    "autoMemoryEnabled" to (autoMemoryEnabled ?: true),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(fullPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun addMessage(
        userId: String,
        role: MessageRole,
        content: String,
        mode: ConversationStyle,
        detectedTone: String? = null
    ): Result<Unit> {
        var path = "users/$userId/messages"
        return try {
            val uid = requireUserId(userId)
            val sanitizedContent = content.trim().take(12000)
            require(sanitizedContent.isNotEmpty()) { "Message content must not be blank." }
            val sanitizedTone = detectedTone?.trim()?.take(40)?.takeIf { it.isNotEmpty() }

            val docRef = db.collection("users").document(uid).collection("messages").document()
            path = docRef.path

            val rawPayload = mapOf(
                "userId" to uid,
                "role" to role.name,
                "content" to sanitizedContent,
                "mode" to mode.name,
                "detectedTone" to sanitizedTone,
                "createdAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            val payload = rawPayload.filterValues { it != null } as Map<String, Any>
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteMessage(userId: String, messageId: String): Result<Unit> {
        val path = "users/$userId/messages/$messageId"
        return try {
            val uid = requireUserId(userId)
            require(messageId.isNotBlank()) { "Message ID must not be blank." }
            db.collection("users").document(uid)
                .collection("messages").document(messageId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun clearChatHistory(userId: String, messageIds: List<String>): Result<Unit> {
        val path = "users/$userId/messages"
        return try {
            val uid = requireUserId(userId)
            val chunks = messageIds.filter { it.isNotBlank() }.chunked(400)
            for (chunk in chunks) {
                val batch = db.batch()
                val messagesCol = db.collection("users").document(uid).collection("messages")
                chunk.forEach { id -> batch.delete(messagesCol.document(id)) }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun addMemory(
        userId: String,
        category: MemoryCategory,
        title: String,
        detail: String,
        source: MemorySource = MemorySource.MANUAL,
        pinned: Boolean = false
    ): Result<Unit> {
        var path = "users/$userId/memories"
        return try {
            val uid = requireUserId(userId)
            val safeTitle = title.trim().take(120)
            val safeDetail = detail.trim().take(600)
            require(safeTitle.isNotEmpty()) { "Memory title cannot be empty." }
            require(safeDetail.isNotEmpty()) { "Memory detail cannot be empty." }

            val docRef = db.collection("users").document(uid).collection("memories").document()
            path = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "category" to category.name,
                "title" to safeTitle,
                "detail" to safeDetail,
                "source" to source.name,
                "pinned" to pinned,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateMemory(
        userId: String,
        memoryId: String,
        category: MemoryCategory,
        title: String,
        detail: String,
        source: MemorySource,
        pinned: Boolean
    ): Result<Unit> {
        val path = "users/$userId/memories/$memoryId"
        return try {
            val uid = requireUserId(userId)
            require(memoryId.isNotBlank()) { "Memory ID must not be blank." }
            val safeTitle = title.trim().take(120)
            val safeDetail = detail.trim().take(600)
            require(safeTitle.isNotEmpty()) { "Memory title cannot be empty." }
            require(safeDetail.isNotEmpty()) { "Memory detail cannot be empty." }

            db.collection("users").document(uid)
                .collection("memories").document(memoryId)
                .update(
                    mapOf(
                        "category" to category.name,
                        "title" to safeTitle,
                        "detail" to safeDetail,
                        "source" to source.name,
                        "pinned" to pinned,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleMemoryPin(userId: String, memoryId: String, pinned: Boolean): Result<Unit> {
        val path = "users/$userId/memories/$memoryId"
        return try {
            val uid = requireUserId(userId)
            require(memoryId.isNotBlank()) { "Memory ID must not be blank." }
            db.collection("users").document(uid)
                .collection("memories").document(memoryId)
                .update(
                    mapOf(
                        "pinned" to pinned,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteMemory(userId: String, memoryId: String): Result<Unit> {
        val path = "users/$userId/memories/$memoryId"
        return try {
            val uid = requireUserId(userId)
            require(memoryId.isNotBlank()) { "Memory ID must not be blank." }
            db.collection("users").document(uid)
                .collection("memories").document(memoryId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    private fun logListenerErrorIfSignedIn(
        error: Throwable,
        operationType: OperationType,
        path: String,
        uid: String
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) return
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
    }
}
