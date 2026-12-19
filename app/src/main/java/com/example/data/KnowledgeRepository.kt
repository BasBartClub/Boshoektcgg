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
import java.util.UUID

class KnowledgeRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id),
        ),
    )

    private fun requireUserId(expectedUserId: String): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("Je moet ingelogd zijn met Google om de kennisbank te gebruiken.")
        check(uid == expectedUserId) { "Ingelogde gebruiker is gewijzigd." }
        return uid
    }

    fun observeSources(userId: String): Flow<List<KnowledgeSource>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/knowledgeSources"
        emitAll(
            db.collection("users").document(uid).collection("knowledgeSources")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        KnowledgeSource::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                },
        )
    }

    fun observeChunks(userId: String): Flow<List<KnowledgeChunk>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/knowledgeChunks"
        emitAll(
            db.collection("users").document(uid).collection("knowledgeChunks")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        KnowledgeChunk::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                },
        )
    }

    suspend fun ingestDocument(
        userId: String,
        sourceName: String,
        sizeBytes: Long,
        rawText: String,
    ): Result<Int> {
        val safeName = sourceName.trim().take(200)
        val path = "users/$userId/knowledgeSources"
        return try {
            val uid = requireUserId(userId)
            require(safeName.isNotEmpty()) { "Documentnaam mag niet leeg zijn." }
            val chunks = TextChunker.chunkText(rawText)
            require(chunks.isNotEmpty()) { "Geen tekst gevonden om op te slaan." }

            val clampedSize = sizeBytes.coerceIn(0L, 10_000_000L)
            val sourceId = "src_${UUID.randomUUID().toString().replace("-", "").take(20)}"
            val userDoc = db.collection("users").document(uid)
            val sourceRef = userDoc.collection("knowledgeSources").document(sourceId)

            val sourcePayload = mapOf(
                "name" to safeName,
                "sizeBytes" to clampedSize,
                "chunkCount" to chunks.size.toLong(),
                "createdAt" to FieldValue.serverTimestamp(),
            )

            // Firestore WriteBatch supports up to 500 ops; chunk into batches of 350.
            // First batch creates source + initial chunks atomically so existsAfter() passes.
            val batchSize = 350
            var offset = 0
            var isFirstBatch = true
            while (offset < chunks.size) {
                val end = (offset + batchSize).coerceAtMost(chunks.size)
                val batch = db.batch()
                if (isFirstBatch) {
                    batch.set(sourceRef, sourcePayload)
                    isFirstBatch = false
                }
                for (i in offset until end) {
                    val chunkId = "${sourceId}_c$i"
                    val chunkRef = userDoc.collection("knowledgeChunks").document(chunkId)
                    val chunkPayload = mapOf(
                        "sourceId" to sourceId,
                        "sourceName" to safeName,
                        "chunkIndex" to i.toLong(),
                        "content" to chunks[i].take(4000),
                        "createdAt" to FieldValue.serverTimestamp(),
                    )
                    batch.set(chunkRef, chunkPayload)
                }
                batch.commit().await()
                offset = end
            }

            Result.success(chunks.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteSource(userId: String, sourceId: String): Result<Unit> {
        val path = "users/$userId/knowledgeSources/$sourceId"
        return try {
            val uid = requireUserId(userId)
            require(sourceId.isNotBlank()) { "Bron-ID ontbreekt." }
            val userDoc = db.collection("users").document(uid)

            val matchingChunks = userDoc.collection("knowledgeChunks")
                .whereEqualTo("sourceId", sourceId)
                .get()
                .await()

            val docsToDelete = matchingChunks.documents.map { it.reference } +
                userDoc.collection("knowledgeSources").document(sourceId)

            val batchSize = 400
            var offset = 0
            while (offset < docsToDelete.size) {
                val end = (offset + batchSize).coerceAtMost(docsToDelete.size)
                val batch = db.batch()
                for (i in offset until end) {
                    batch.delete(docsToDelete[i])
                }
                batch.commit().await()
                offset = end
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
