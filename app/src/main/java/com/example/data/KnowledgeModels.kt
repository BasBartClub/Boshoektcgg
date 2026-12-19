package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.ZipInputStream
import kotlin.math.ln

@Keep
@IgnoreExtraProperties
data class KnowledgeSource(
    @DocumentId val id: String = "",
    val name: String = "",
    val sizeBytes: Long = 0L,
    val chunkCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class KnowledgeChunk(
    @DocumentId val id: String = "",
    val sourceId: String = "",
    val sourceName: String = "",
    val chunkIndex: Long = 0L,
    val content: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
)

object TextChunker {
    private val SENTENCE_REGEX = Regex("""[^.!?]+[.!?]+|\S[^.!?]*$""")

    fun chunkText(text: String, target: Int = 800, maxChunks: Int = 500): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()

        val sentences = SENTENCE_REGEX.findAll(clean).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
            .ifEmpty { listOf(clean) }

        val chunks = mutableListOf<String>()
        var current = ""

        for (s in sentences) {
            if (s.length > target) {
                if (current.isNotBlank()) {
                    chunks.add(current.trim())
                    current = ""
                }
                var idx = 0
                while (idx < s.length) {
                    val end = (idx + target).coerceAtMost(s.length)
                    chunks.add(s.substring(idx, end).trim())
                    idx += target
                }
                continue
            }
            val candidate = if (current.isEmpty()) s else "$current $s"
            if (candidate.length > target && current.isNotEmpty()) {
                chunks.add(current.trim())
                current = s
            } else {
                current = candidate
            }
        }
        if (current.isNotBlank()) {
            chunks.add(current.trim())
        }

        return chunks
            .map { it.trim() }
            .filter { it.length > 20 }
            .ifEmpty { if (clean.length <= 4000) listOf(clean) else listOf(clean.take(4000)) }
            .take(maxChunks)
            .map { it.take(4000) }
    }
}

object KnowledgeRetriever {
    private val STOP_WORDS = setOf(
        "de", "het", "een", "en", "van", "in", "op", "te", "is", "zijn", "voor", "met", "naar",
        "wat", "waar", "hoe", "kan", "ik", "je", "mij", "me", "over", "iets", "kort", "vertel",
        "the", "a", "an", "and", "of", "in", "on", "to", "is", "are", "for", "with", "where",
        "what", "how", "can", "i", "you", "about", "me", "le", "la", "les", "un", "une", "et",
        "der", "die", "das", "und", "el", "la", "los", "las", "y",
    )

    private fun tokenize(text: String): List<String> {
        return text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
    }

    fun findTopMatches(
        query: String,
        chunks: List<KnowledgeChunk>,
        topK: Int = 5,
    ): List<KnowledgeChunk> {
        if (chunks.isEmpty()) return emptyList()
        if (chunks.size <= topK) return chunks

        val queryTokens = tokenize(query).distinct()
        if (queryTokens.isEmpty()) return chunks.take(topK)

        val tokenizedDocs = chunks.map { chunk ->
            chunk to tokenize("${chunk.sourceName} ${chunk.content}")
        }
        val docCount = chunks.size.toDouble()
        val df = mutableMapOf<String, Int>()
        for ((_, tokens) in tokenizedDocs) {
            for (token in tokens.distinct()) {
                df[token] = (df[token] ?: 0) + 1
            }
        }

        val scored = tokenizedDocs.map { (chunk, docTokens) ->
            val lowerContent = chunk.content.lowercase()
            var score = 0.0
            for (qt in queryTokens) {
                val exactCount = docTokens.count { it == qt }
                val prefixCount = if (exactCount == 0 && qt.length >= 4) {
                    docTokens.count { it.startsWith(qt.take(4)) || qt.startsWith(it.take(4)) }
                } else {
                    0
                }
                if (exactCount > 0 || prefixCount > 0) {
                    val freq = exactCount + prefixCount * 0.5
                    val docFreq = df[qt] ?: 1
                    val idf = ln(1.0 + (docCount / (docFreq.toDouble() + 0.5)))
                    score += freq * idf
                } else if (qt in lowerContent) {
                    score += 0.6
                }
            }
            chunk to score
        }

        val sorted = scored.sortedByDescending { it.second }
        val nonZero = sorted.filter { it.second > 0.0 }.take(topK).map { it.first }
        return nonZero.ifEmpty { chunks.take(topK) }
    }
}

data class ExtractedDocument(
    val fileName: String,
    val sizeBytes: Long,
    val text: String,
)

object DocumentTextExtractor {
    fun extractFromUri(context: Context, uri: Uri): Result<ExtractedDocument> {
        return try {
            var fileName = "document.txt"
            var sizeBytes = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                    if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                }
            }
            val lower = fileName.lowercase()
            val text = when {
                lower.endsWith(".docx") -> extractDocx(context, uri)
                lower.endsWith(".pdf") -> extractPdfText(context, uri)
                else -> extractPlainText(context, uri)
            }.trim()

            if (text.isBlank()) {
                Result.failure(
                    IllegalArgumentException(
                        "Geen leesbare tekst gevonden in $fileName. Voor gescande PDF's kun je de tekst kopiëren via 'Tekst toevoegen'.",
                    ),
                )
            } else {
                val effectiveSize = if (sizeBytes > 0L) sizeBytes else text.toByteArray(Charsets.UTF_8).size.toLong()
                Result.success(
                    ExtractedDocument(
                        fileName = fileName.take(200),
                        sizeBytes = effectiveSize.coerceIn(0L, 10_000_000L),
                        text = text,
                    ),
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractPlainText(context: Context, uri: Uri): String {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                return reader.readText()
            }
        }
        return ""
    }

    private fun extractDocx(context: Context, uri: Uri): String {
        val sb = StringBuilder()
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ZipInputStream(stream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name == "word/document.xml") {
                        val xml = zis.bufferedReader(Charsets.UTF_8).readText()
                        val cleaned = xml
                            .replace(Regex("</w:p>"), "\n")
                            .replace(Regex("<[^>]+>"), " ")
                            .replace("&amp;", "&")
                            .replace("&lt;", "<")
                            .replace("&gt;", ">")
                            .replace("&quot;", "\"")
                            .replace("&apos;", "'")
                            .replace(Regex("[ \\t]+"), " ")
                        sb.append(cleaned)
                        break
                    }
                    entry = zis.nextEntry
                }
            }
        }
        return sb.toString()
    }

    private fun extractPdfText(context: Context, uri: Uri): String {
        // Lightweight pure-Kotlin PDF text extractor for uncompressed/literal text operators
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return ""
        val raw = String(bytes, Charsets.ISO_8859_1)
        val matches = Regex("\\(([^()\\\\]{2,})\\)\\s*Tj").findAll(raw)
            .map { it.groupValues[1] }
            .joinToString(" ")
        if (matches.length >= 25) return matches
        val tjArray = Regex("\\[(.*?)\\]\\s*TJ", RegexOption.DOT_MATCHES_ALL).findAll(raw)
            .flatMap { m -> Regex("\\(([^()\\\\]+)\\)").findAll(m.groupValues[1]).map { it.groupValues[1] } }
            .joinToString(" ")
        return tjArray
    }
}

object DefaultParkGuideContent {
    const val SOURCE_NAME = "Bos_Buddy_Parkgids.txt"
    val TEXT = """
Welkom op Vakantiepark Het Groene Bos! Hier vind je alle belangrijke informatie voor je verblijf.

Receptie & Openingstijden:
De receptie bevindt zich direct bij de hoofdingang (startpunt). De receptie is dagelijks geopend van 08:30 tot 19:00 uur. Op vrijdag en maandag (wisseldagen) zijn wij extra lang open tot 20:30 uur. Inchecken kan vanaf 15:00 uur en uitchecken is voor 10:00 uur. Voor spoedgevallen buiten openingstijden bel je het noodnummer op de sleutelhanger.

Huisjes & Accommodaties:
Op het park staan gezellige boshuisjes voor 2 tot 8 personen. Huisje 7 ligt rustig aan de westkant van het park met uitzicht op het dennenbos en is geschikt voor 4 personen (huisdieren welkom). Huisje 14 ligt in het zonnige zuidelijke deel van het park vlak bij de vijver, geschikt voor 6 personen met ruime tuin en terras. Alle huisjes beschikken over gratis WiFi (netwerk: GroeneBos-Gast), een volledig uitgeruste keuken, vloerverwarming en een eigen parkeerplaats.

Restaurant & Eten:
Het parkrestaurant 'De Eikenhof' met zonnig terras ligt aan de zuidoostkant van het park. De keuken is dagelijks geopend van 11:30 tot 21:00 uur voor lunch, pannenkoeken, streekgerechten en borrelplanken. Verse broodjes voor het ontbijt kun je de avond ervoor tot 18:00 uur bestellen bij de receptie of via de broodjesservice (afhalen tussen 08:00 en 09:30 uur).

Zwembad:
Het verwarmde openluchtzwembad met apart ondiep peuterbadje ligt aan de noordwestkant van het park. Geopend van mei tot september, dagelijks van 09:30 tot 19:00 uur. Toegang is gratis voor alle parkgasten; kinderen zonder zwemdiploma alleen onder begeleiding van een volwassene.

Speeltuin & Vijver:
De grote natuurspeeltuin met glijbanen, kabelbaan en schommels bevindt zich aan de noordoostkant en is vrij toegankelijk van zonsopgang tot zonsondergang. De rustige bosvijver in het zuiden is een fijne plek om te wandelen, op een bankje te lezen en eendjes te kijken (eendjes liever niet voeren met brood).

Parkregels & Extra faciliteiten:
Tussen 22:00 en 07:00 uur geldt parkrust. Auto's rijden stapvoets (max 15 km/u). Bij de hoofdingang kun je e-bikes, kinderfietsen en bolderkarren huren via de receptie.
    """.trimIndent()
}
