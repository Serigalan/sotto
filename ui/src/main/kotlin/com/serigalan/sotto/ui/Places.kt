// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import java.util.Locale

/** A place on the earth, in degrees. */
data class Place(val latitude: Double, val longitude: Double)

private const val NUMBER = """(-?\d{1,3}(?:\.\d+)?)"""
private const val COMMA = """\s*(?:,|%2C|%2c)\s*"""

/** Links to places as Signal's apps and map sites write them, each with latitude before longitude. */
private val PATTERNS = listOf(
    // geo:52.52,13.40 and geo:0,0?q=52.52,13.40
    Regex("""geo:0,0\?q=$NUMBER$COMMA$NUMBER"""),
    Regex("""geo:$NUMBER$COMMA$NUMBER"""),
    // OpenStreetMap: ?mlat=..&mlon=.. or #map=zoom/lat/lon
    Regex("""openstreetmap\.org/\S*?mlat=$NUMBER&(?:amp;)?mlon=$NUMBER"""),
    Regex("""openstreetmap\.org/\S*?#map=\d+/$NUMBER/$NUMBER"""),
    // Google Maps, as Signal for Android sends a place: maps?q=lat,lon, also /maps/@lat,lon and ?ll=
    Regex("""google\.[a-z.]+/maps\S*?[?&](?:q|ll|query)=$NUMBER$COMMA$NUMBER"""),
    Regex("""google\.[a-z.]+/maps/(?:place/[^/\s]+/)?@$NUMBER,$NUMBER"""),
    // Apple Maps
    Regex("""maps\.apple\.com/\S*?[?&](?:ll|q|sll)=$NUMBER$COMMA$NUMBER"""),
    // OsmAnd and Organic Maps share links
    Regex("""osmand\.net/\S*?lat=$NUMBER&(?:amp;)?lon=$NUMBER"""),
)

/** The place a text links to, if there is one in it. */
fun findPlace(text: String): Place? {
    for (pattern in PATTERNS) {
        val found = pattern.find(text) ?: continue
        val latitude = found.groupValues[1].toDoubleOrNull() ?: continue
        val longitude = found.groupValues[2].toDoubleOrNull() ?: continue
        if (latitude in -90.0..90.0 && longitude in -180.0..180.0 && !(latitude == 0.0 && longitude == 0.0)) return Place(latitude, longitude)
    }
    return null
}

/** A link to a place on OpenStreetMap, which any phone or computer can open. */
fun Place.link(): String {
    val at = "%.5f".format(Locale.ROOT, latitude)
    val across = "%.5f".format(Locale.ROOT, longitude)
    return "https://www.openstreetmap.org/?mlat=$at&mlon=$across#map=17/$at/$across"
}

/** The address by which map apps on the phone open a place, also without the internet. */
fun Place.geo(): String {
    val at = "%.6f".format(Locale.ROOT, latitude)
    val across = "%.6f".format(Locale.ROOT, longitude)
    return "geo:$at,$across?q=$at,$across"
}
