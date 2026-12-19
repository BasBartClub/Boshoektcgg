package com.example.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class WalkingRouteResult(
    val steps: List<NavStep>,
    val fullPolyline: List<LatLngPoint>,
    val distanceMeters: Int,
    val durationSeconds: Int?,
    val isTurnByTurn: Boolean,
)

class RoutingService(
    clientOverride: OkHttpClient? = null,
) {
    private val client: OkHttpClient by lazy {
        clientOverride ?: OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
    suspend fun fetchWalkingRoute(
        origin: LatLngPoint,
        destination: ParkLocation,
        language: SupportedLanguage,
    ): WalkingRouteResult = withContext(Dispatchers.IO) {
        try {
            val url =
                "https://routing.openstreetmap.de/routed-foot/route/v1/foot/" +
                    "${origin.lng},${origin.lat};${destination.coords.lng},${destination.coords.lat}" +
                    "?overview=full&geometries=geojson&steps=true"

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "BosBuddyAndroid/1.0")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "OSRM route HTTP ${response.code}; using direct route fallback")
                    return@withContext fallbackDirectRoute(origin, destination, language)
                }
                val body = response.body?.string().orEmpty()
                parseOsrmResponse(body, origin, destination, language)
                    ?: fallbackDirectRoute(origin, destination, language)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Walking route request failed; using direct fallback", e)
            fallbackDirectRoute(origin, destination, language)
        }
    }

    private fun parseOsrmResponse(
        jsonBody: String,
        origin: LatLngPoint,
        destination: ParkLocation,
        language: SupportedLanguage,
    ): WalkingRouteResult? {
        val root = JSONObject(jsonBody)
        val routes = root.optJSONArray("routes") ?: return null
        if (routes.length() == 0) return null

        val route = routes.getJSONObject(0)
        val totalDistance = route.optDouble("distance", haversineMeters(origin, destination.coords)).roundToInt()
        val totalDuration = route.optDouble("duration", -1.0).let { if (it >= 0) it.roundToInt() else null }

        val fullPolyline = parseGeoJsonLine(route.optJSONObject("geometry"))
        val steps = mutableListOf<NavStep>()
        val legs = route.optJSONArray("legs")
        if (legs != null) {
            for (l in 0 until legs.length()) {
                val leg = legs.getJSONObject(l)
                val rawSteps = leg.optJSONArray("steps") ?: continue
                for (s in 0 until rawSteps.length()) {
                    val stepObj = rawSteps.getJSONObject(s)
                    val coords = parseGeoJsonLine(stepObj.optJSONObject("geometry"))
                    val stepDistance = stepObj.optDouble("distance", 0.0).roundToInt()
                    val maneuver = stepObj.optJSONObject("maneuver")
                    val type = maneuver?.optString("type").orEmpty()
                    val modifier = maneuver?.optString("modifier").orEmpty()
                    val streetName = stepObj.optString("name").orEmpty().trim()

                    val instruction = formatManeuver(
                        type = type,
                        modifier = modifier,
                        streetName = streetName,
                        distanceMeters = stepDistance,
                        destLabel = destination.label,
                        language = language,
                    )
                    val start = coords.firstOrNull() ?: origin
                    val end = coords.lastOrNull() ?: destination.coords
                    steps.add(
                        NavStep(
                            instruction = instruction,
                            distanceMeters = stepDistance,
                            polyline = coords.ifEmpty { listOf(start, end) },
                            start = start,
                            end = end,
                        ),
                    )
                }
            }
        }

        if (steps.isEmpty()) return null
        return WalkingRouteResult(
            steps = steps,
            fullPolyline = fullPolyline.ifEmpty { listOf(origin, destination.coords) },
            distanceMeters = totalDistance.coerceAtLeast(1),
            durationSeconds = totalDuration,
            isTurnByTurn = true,
        )
    }

    private fun parseGeoJsonLine(geometry: JSONObject?): List<LatLngPoint> {
        val coordsArr = geometry?.optJSONArray("coordinates") ?: return emptyList()
        val points = ArrayList<LatLngPoint>(coordsArr.length())
        for (i in 0 until coordsArr.length()) {
            val pair = coordsArr.optJSONArray(i) ?: continue
            if (pair.length() >= 2) {
                points.add(LatLngPoint(lat = pair.getDouble(1), lng = pair.getDouble(0)))
            }
        }
        return points
    }

    private fun formatManeuver(
        type: String,
        modifier: String,
        streetName: String,
        distanceMeters: Int,
        destLabel: String,
        language: SupportedLanguage,
    ): String {
        val distSuffix = if (distanceMeters > 0) " (${formatDistance(distanceMeters)})" else ""
        val roadSuffix = if (streetName.isNotEmpty()) {
            when (language) {
                SupportedLanguage.EN -> " onto $streetName"
                SupportedLanguage.FR -> " sur $streetName"
                SupportedLanguage.DE -> " auf $streetName"
                SupportedLanguage.ES -> " por $streetName"
                SupportedLanguage.NL -> " op $streetName"
            }
        } else {
            ""
        }

        if (type == "arrive") {
            return when (language) {
                SupportedLanguage.EN -> "Arrive at $destLabel"
                SupportedLanguage.FR -> "Arrivée à $destLabel"
                SupportedLanguage.DE -> "Ankunft bei $destLabel"
                SupportedLanguage.ES -> "Llegada a $destLabel"
                SupportedLanguage.NL -> "Aankomst bij $destLabel"
            }
        }

        val action = when (language) {
            SupportedLanguage.EN -> when {
                type == "depart" -> "Start walking"
                "left" in modifier -> "Turn left"
                "right" in modifier -> "Turn right"
                "uturn" in modifier -> "Make a U-turn"
                else -> "Continue straight"
            }
            SupportedLanguage.FR -> when {
                type == "depart" -> "Commencez à marcher"
                "left" in modifier -> "Tournez à gauche"
                "right" in modifier -> "Tournez à droite"
                else -> "Continuez tout droit"
            }
            SupportedLanguage.DE -> when {
                type == "depart" -> "Losgehen"
                "left" in modifier -> "Links abbiegen"
                "right" in modifier -> "Rechts abbiegen"
                else -> "Geradeaus weitergehen"
            }
            SupportedLanguage.ES -> when {
                type == "depart" -> "Empieza a caminar"
                "left" in modifier -> "Gira a la izquierda"
                "right" in modifier -> "Gira a la derecha"
                else -> "Sigue recto"
            }
            SupportedLanguage.NL -> when {
                type == "depart" -> "Vertrek te voet"
                "left" in modifier -> "Sla linksaf"
                "right" in modifier -> "Sla rechtsaf"
                "uturn" in modifier -> "Keer om"
                else -> "Ga rechtdoor"
            }
        }

        return "$action$roadSuffix$distSuffix"
    }

    private fun fallbackDirectRoute(
        origin: LatLngPoint,
        destination: ParkLocation,
        language: SupportedLanguage,
    ): WalkingRouteResult {
        val meters = haversineMeters(origin, destination.coords).roundToInt().coerceAtLeast(1)
        val distText = formatDistance(meters)
        val instruction = when (language) {
            SupportedLanguage.EN -> "Walk to ${destination.label} — $distText"
            SupportedLanguage.FR -> "Marchez vers ${destination.label} — $distText"
            SupportedLanguage.DE -> "Gehe zu ${destination.label} — $distText"
            SupportedLanguage.ES -> "Camina hacia ${destination.label} — $distText"
            SupportedLanguage.NL -> "Route naar ${destination.label.lowercase()} — $distText"
        }
        val step = NavStep(
            instruction = instruction,
            distanceMeters = meters,
            polyline = listOf(origin, destination.coords),
            start = origin,
            end = destination.coords,
        )
        return WalkingRouteResult(
            steps = listOf(step),
            fullPolyline = listOf(origin, destination.coords),
            distanceMeters = meters,
            durationSeconds = (meters / 1.35).roundToInt(),
            isTurnByTurn = false,
        )
    }

    companion object {
        private const val TAG = "RoutingService"

        fun formatDistance(meters: Int): String {
            return if (meters < 1000) "$meters m" else String.format("%.1f km", meters / 1000.0)
        }
    }
}
