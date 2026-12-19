package com.example.data

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLngPoint(
    val lat: Double,
    val lng: Double,
)

enum class ParkIconKey {
    START,
    RECEPTIE,
    CABIN,
    PLAYGROUND,
    POND,
    POOL,
    RESTAURANT,
    INFO_CABINS,
    INFO_FOOD,
    INFO_HOURS,
}

data class ParkLocation(
    val key: String,
    val label: String,
    val coords: LatLngPoint,
    val info: String,
    val iconKey: ParkIconKey,
    val showRouteButton: Boolean = false,
)

data class QuickInfoButton(
    val id: String,
    val label: String,
    val query: String,
    val iconKey: ParkIconKey,
)

enum class SupportedLanguage(
    val code: String,
    val localeTag: String,
    val hint: String,
    val displayName: String,
) {
    NL("nl", "nl-NL", "Nederlands — typ of spreek", "Nederlands"),
    EN("en", "en-US", "English — type or speak", "English"),
    FR("fr", "fr-FR", "Français — tapez ou parlez", "Français"),
    DE("de", "de-DE", "Deutsch — tippen oder sprechen", "Deutsch"),
    ES("es", "es-ES", "Español — escribe o habla", "Español"),
}

data class NavStep(
    val instruction: String,
    val distanceMeters: Int,
    val polyline: List<LatLngPoint>,
    val start: LatLngPoint,
    val end: LatLngPoint,
)

object ParkLocations {
    val all: Map<String, ParkLocation> = linkedMapOf(
        "start" to ParkLocation(
            key = "start",
            label = "Start",
            coords = LatLngPoint(52.1005, 5.3150),
            info = "Startpunt van het park, bij de hoofdingang.",
            iconKey = ParkIconKey.START,
            showRouteButton = false,
        ),
        "receptie" to ParkLocation(
            key = "receptie",
            label = "Receptie",
            coords = LatLngPoint(52.1005, 5.3150),
            info = "De receptie bij de hoofdingang — hier kun je inchecken en vragen stellen.",
            iconKey = ParkIconKey.RECEPTIE,
            showRouteButton = true,
        ),
        "huisje7" to ParkLocation(
            key = "huisje7",
            label = "Huisje 7",
            coords = LatLngPoint(52.1018, 5.3120),
            info = "Huisje 7, gelegen aan de westkant van het park.",
            iconKey = ParkIconKey.CABIN,
            showRouteButton = false,
        ),
        "huisje14" to ParkLocation(
            key = "huisje14",
            label = "Huisje 14",
            coords = LatLngPoint(52.0982, 5.3185),
            info = "Huisje 14, in het zuidelijke deel van het park.",
            iconKey = ParkIconKey.CABIN,
            showRouteButton = true,
        ),
        "speeltuin" to ParkLocation(
            key = "speeltuin",
            label = "Speeltuin",
            coords = LatLngPoint(52.1025, 5.3205),
            info = "De speeltuin met glijbanen en schommels, leuk voor kinderen.",
            iconKey = ParkIconKey.PLAYGROUND,
            showRouteButton = true,
        ),
        "vijver" to ParkLocation(
            key = "vijver",
            label = "Vijver",
            coords = LatLngPoint(52.0975, 5.3165),
            info = "De vijver — een rustige plek om te wandelen en eendjes te kijken.",
            iconKey = ParkIconKey.POND,
            showRouteButton = true,
        ),
        "zwembad" to ParkLocation(
            key = "zwembad",
            label = "Zwembad",
            coords = LatLngPoint(52.1030, 5.3100),
            info = "Het openluchtzwembad met ondiep gedeelte voor kinderen.",
            iconKey = ParkIconKey.POOL,
            showRouteButton = true,
        ),
        "restaurant" to ParkLocation(
            key = "restaurant",
            label = "Restaurant",
            coords = LatLngPoint(52.0990, 5.3220),
            info = "Het parkrestaurant met terras — lekker eten en drinken.",
            iconKey = ParkIconKey.RESTAURANT,
            showRouteButton = true,
        ),
    )

    val startPoint: LatLngPoint = all.getValue("start").coords

    val routeButtons: List<ParkLocation> = all.values.filter { it.showRouteButton }

    val infoButtons: List<QuickInfoButton> = listOf(
        QuickInfoButton(
            id = "huisjes",
            label = "Huisjes",
            query = "Welke huisjes zijn er?",
            iconKey = ParkIconKey.INFO_CABINS,
        ),
        QuickInfoButton(
            id = "eten",
            label = "Eten",
            query = "Waar kan ik eten?",
            iconKey = ParkIconKey.INFO_FOOD,
        ),
        QuickInfoButton(
            id = "tijden",
            label = "Tijden",
            query = "Wat zijn de openingstijden?",
            iconKey = ParkIconKey.INFO_HOURS,
        ),
    )

    fun prettyName(key: String): String = all[key]?.label?.lowercase() ?: key

    fun buildGoogleMapsUrl(dest: ParkLocation, origin: LatLngPoint?): String {
        val originParam = origin?.let { "&origin=${it.lat},${it.lng}" } ?: ""
        return "https://www.google.com/maps/dir/?api=1&destination=${dest.coords.lat},${dest.coords.lng}$originParam&travelmode=walking"
    }

    fun buildLocationContext(origin: LatLngPoint?): String {
        return all.entries.joinToString("\n") { (name, loc) ->
            "- $name (${loc.info}): ${loc.coords.lat}, ${loc.coords.lng} — ${buildGoogleMapsUrl(loc, origin)}"
        }
    }
}

private val EN_REGEX = Regex("""\b(hello|hi|where|cabin|thank|pool|hours|open|restaurant|how|get|walk)\b""")
private val FR_REGEX = Regex("""\b(bonjour|salut|chalet|merci|où|piscine|horaires|comment|aller)\b""")
private val DE_REGEX = Regex("""\b(hallo|guten|danke|hütte|wo|schwimmbad|öffnungszeiten|wie|komme)\b""")
private val ES_REGEX = Regex("""\b(hola|buenas|cabaña|gracias|dónde|piscina|horario|cómo|llegar)\b""")

fun detectLanguage(text: String): SupportedLanguage {
    val lower = text.lowercase()
    return when {
        EN_REGEX.containsMatchIn(lower) -> SupportedLanguage.EN
        FR_REGEX.containsMatchIn(lower) -> SupportedLanguage.FR
        DE_REGEX.containsMatchIn(lower) -> SupportedLanguage.DE
        ES_REGEX.containsMatchIn(lower) -> SupportedLanguage.ES
        else -> SupportedLanguage.NL
    }
}

fun haversineMeters(a: LatLngPoint, b: LatLngPoint): Double {
    val earthRadius = 6_371_000.0
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLng = Math.toRadians(b.lng - a.lng)
    val lat1 = Math.toRadians(a.lat)
    val lat2 = Math.toRadians(b.lat)
    val h = sin(dLat / 2).pow(2) + sin(dLng / 2).pow(2) * cos(lat1) * cos(lat2)
    return 2.0 * earthRadius * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

fun stripHtml(input: String): String {
    return input.replace(Regex("<[^>]+>"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}
