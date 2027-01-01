/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.parser

import android.util.Xml
import app.opentv.core.ReusedRegex
import app.opentv.data.model.Programme
import app.opentv.sports.CategoryChoice
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/**
 * Streaming XMLTV guide parser.
 *
 * Two properties matter more than anything else here, because between them they account
 * for most of the "my EPG is broken" reports that plague IPTV players:
 *
 * 1. **It streams.** Programmes are emitted to a callback as they are parsed rather than
 *    accumulated into a list. A week of guide data for 5,000 channels is comfortably
 *    150 MB of XML and several million programmes; nothing about that fits in the heap
 *    of a £30 TV stick. The caller batches into the database as they arrive.
 *
 * 2. **Times are parsed to UTC, correctly.** XMLTV timestamps look like
 *    `20260727183000 +0100`. The offset is frequently *not* the device's offset, and is
 *    sometimes absent entirely. Getting this wrong shifts the whole guide by hours —
 *    the single most-reported EPG bug in this category of app. We normalise to epoch
 *    millis at parse time and never store anything else.
 */
object XmltvParser {

    /** Result of a parse run, for logging and for surfacing honest errors to the user. */
    data class Stats(
        val channelCount: Int,
        val programmeCount: Int,
        val skippedProgrammes: Int,
    )

    /**
     * @param onChannelNumbers called with (channelId, numbers) just before [onChannelAlias] for a
     *   channel that comes with its number, as an `<lcn>` or as one of its display names (`5.1`).
     * @param onChannelAlias called with (channelId, displayNames) for each `<channel>` element, the most
     *   common name first. There may be none.
     * @param onProgramme called for each successfully parsed `<programme>`.
     *
     * [onProgramme] is a suspending callback, and this function is therefore suspending too.
     * That is deliberate: the whole point of streaming programmes out one at a time is that the
     * caller writes them to the database as they arrive, and Room's DAO methods suspend. A
     * plain callback would force the caller into either `runBlocking` on every batch or
     * buffering the entire guide in memory — and a week of data for a large provider is
     * comfortably 150 MB of XML, which is exactly what this design exists to avoid.
     *
     * The XML reading itself is blocking, so call this from a coroutine on an IO dispatcher.
     */
    suspend fun parse(
        input: InputStream,
        feedId: Long,
        onChannelNumbers: (id: String, numbers: List<String>) -> Unit = { _, _ -> },
        onChannelAlias: (id: String, displayNames: List<String>) -> Unit = { _, _ -> },
        onProgramme: suspend (Programme) -> Unit,
    ): Stats {
        var channelCount = 0
        var programmeCount = 0
        var skipped = 0

        // A guide can contain hundreds of thousands of timestamps. Keep the
        // scratch calendar local to this parse, even if the callback suspends.
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val categories = CategoryChoice()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "channel" -> {
                        val id = parser.getAttributeValue(null, "id")
                        val (displayNames, numbers) = readChannelNames(parser)
                        if (!id.isNullOrBlank()) {
                            channelCount++
                            if (numbers.isNotEmpty()) onChannelNumbers(id, numbers)
                            onChannelAlias(id, displayNames)
                        }
                    }

                    "programme" -> {
                        val programme = readProgramme(parser, feedId, categories, calendar)
                        if (programme != null) {
                            programmeCount++
                            onProgramme(programme)
                        } else {
                            skipped++
                        }
                    }
                }
            }
            event = parser.next()
        }

        return Stats(channelCount, programmeCount, skipped)
    }

    /** A channel's display names, and whatever it gives as its number. */
    private fun readChannelNames(parser: XmlPullParser): Pair<List<String>, List<String>> {
        val names = LinkedHashSet<String>()
        var numbers = emptyList<String>()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    if (parser.name == "display-name" || parser.name == "lcn") {
                        val isName = parser.name == "display-name"
                        val text = WHITESPACE.replace(readText(parser).trim(), " ")
                        depth--
                        if (isName && text.isNotEmpty()) names += text
                        if (CHANNEL_NUMBER.matches(text)) numbers = numbers + text
                    }
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> depth = 0
            }
        }
        // American guides say `13 KERA`, `13` and `KERA`. The number is no name, and adds nothing to one.
        val proper = names.filterNot { name ->
            val number = LEADING_NUMBER.find(name)?.value ?: return@filterNot false
            number.length == name.length || names.any { it != name && name.startsWith(it, number.length) }
        }
        return proper.ifEmpty { names.take(1) }.take(MAX_NAMES) to numbers
    }

    private fun readProgramme(parser: XmlPullParser, feedId: Long, choice: CategoryChoice, calendar: Calendar): Programme? {
        val channelId = parser.getAttributeValue(null, "channel")
        val start = parseXmltvTime(parser.getAttributeValue(null, "start"), calendar)
        val stop = parseXmltvTime(parser.getAttributeValue(null, "stop"), calendar)

        var title: String? = null
        var description: String? = null
        var categories = emptyList<String>()
        var iconUrl: String? = null
        var season: Int? = null
        var episode: Int? = null

        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    when (parser.name) {
                        "title" -> {
                            if (title == null) { title = readText(parser).trim(); depth-- }
                        }
                        "desc" -> {
                            if (description == null) { description = readText(parser).trim(); depth-- }
                        }
                        "category" -> {
                            val category = readText(parser).trim()
                            depth--
                            if (category.isNotEmpty()) categories = categories + category
                        }
                        "icon" -> {
                            if (iconUrl == null) iconUrl = parser.getAttributeValue(null, "src")
                        }
                        "episode-num" -> {
                            val system = parser.getAttributeValue(null, "system")
                            val value = readText(parser).trim()
                            depth--
                            if (system == "xmltv_ns") {
                                val parts = value.split('.')
                                // xmltv_ns is zero-based and may use "1/2" for part numbering.
                                season = parts.getOrNull(0)
                                    ?.substringBefore('/')?.trim()?.toIntOrNull()?.plus(1)
                                episode = parts.getOrNull(1)
                                    ?.substringBefore('/')?.trim()?.toIntOrNull()?.plus(1)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> depth = 0
            }
        }

        // A programme with no channel, no start, or a nonsensical span is not recoverable.
        if (channelId.isNullOrBlank() || start == null) return null
        val end = stop ?: (start + DEFAULT_DURATION_MILLIS)
        if (end <= start) return null

        return Programme(
            feedId = feedId,
            epgChannelId = channelId,
            startUtcMillis = start,
            endUtcMillis = end,
            title = title?.takeIf { it.isNotEmpty() } ?: UNTITLED,
            description = description?.takeIf { it.isNotEmpty() },
            category = choice.of(categories),
            season = season,
            episode = episode,
            iconUrl = iconUrl?.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * The text of the element [parser] is at, up to its end, as `nextText` gives it. That one fails on
     * an element inside the text, and the whole guide with it. Cloudflare puts one in place of every
     * mail address on the sites behind it, guides included:
     * `<a href="/cdn-cgi/l/email-protection" data-cfemail="d6b8…">[email&#160;protected]</a>`.
     */
    private fun readText(parser: XmlPullParser): String {
        var text = ""
        var depth = 1
        // How deep the element is whose own text only says that there was an address. 0 if in none.
        var hidden = 0
        while (true) {
            when (parser.next()) {
                XmlPullParser.TEXT -> if (hidden == 0) text += parser.text.orEmpty()
                XmlPullParser.START_TAG -> {
                    depth++
                    val address = parser.getAttributeValue(null, "data-cfemail")
                    if (address != null && hidden == 0) {
                        hidden = depth
                        text += decodeAddress(address)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (depth == hidden) hidden = 0
                    if (--depth == 0) return text
                }
                // The download broke off. As a success this would take the place of the old guide.
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("The guide ends inside a text")
            }
        }
    }

    /** Cloudflare's hiding of a mail address: hex, where the first byte is XORed with each of the others. */
    internal fun decodeAddress(hex: String): String {
        val bytes = hex.chunked(2).map { it.toIntOrNull(16) ?: return "" }
        if (bytes.size < 2) return ""
        return String(ByteArray(bytes.size - 1) { (bytes[it + 1] xor bytes[0]).toByte() }, Charsets.UTF_8)
    }

    /**
     * Parses an XMLTV timestamp to epoch millis (UTC).
     *
     * Accepts `YYYYMMDDHHMMSS`, `YYYYMMDDHHMM`, `YYYYMMDDHH`, `YYYYMMDD`, each optionally
     * followed by whitespace and a `+HHMM` / `-HHMM` offset. When the offset is missing the
     * value is interpreted as UTC — guessing the device's zone instead is what silently
     * shifts guides for users who travel or run a VPN.
     */
    fun parseXmltvTime(raw: String?): Long? =
        parseXmltvTime(raw, Calendar.getInstance(TimeZone.getTimeZone("UTC")))

    private fun parseXmltvTime(raw: String?, calendar: Calendar): Long? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()

        val digits = trimmed.takeWhile { it.isDigit() }
        if (digits.length < 8) return null

        val remainder = trimmed.drop(digits.length).trim()
        val offsetMinutes = parseOffset(remainder) ?: 0

        return try {
            calendar.apply {
                clear()
                set(Calendar.YEAR, digits.substring(0, 4).toInt())
                set(Calendar.MONTH, digits.substring(4, 6).toInt() - 1)
                set(Calendar.DAY_OF_MONTH, digits.substring(6, 8).toInt())
                set(Calendar.HOUR_OF_DAY, digits.segmentOrZero(8))
                set(Calendar.MINUTE, digits.segmentOrZero(10))
                set(Calendar.SECOND, digits.segmentOrZero(12))
            }
            calendar.timeInMillis - offsetMinutes * 60_000L
        } catch (_: NumberFormatException) {
            null
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    private fun String.segmentOrZero(from: Int): Int =
        if (length >= from + 2) substring(from, from + 2).toIntOrNull() ?: 0 else 0

    /** `+0100` / `-0530` / `+01:00` / `UTC` / `Z` / empty. Returns minutes east of UTC. */
    private fun parseOffset(raw: String): Int? {
        if (raw.isEmpty()) return null
        if (raw.equals("Z", true) || raw.equals("UTC", true) || raw.equals("GMT", true)) return 0

        val sign = when (raw.first()) {
            '+' -> 1
            '-' -> -1
            else -> return null
        }
        val body = raw.drop(1).replace(":", "")
        if (body.length < 4) return null
        val hours = body.substring(0, 2).toIntOrNull() ?: return null
        val minutes = body.substring(2, 4).toIntOrNull() ?: return null
        return sign * (hours * 60 + minutes)
    }

    private const val DEFAULT_DURATION_MILLIS = 30 * 60 * 1000L
    /** `101`, or `5.1` as they are written in America. */
    private val CHANNEL_NUMBER = ReusedRegex("""\d{1,5}([.-]\d{1,3})?""")

    private val LEADING_NUMBER = ReusedRegex("""^\d{1,5}(?:[.-]\d{1,3})?(?: |$)""")
    private val WHITESPACE = ReusedRegex("""\s+""")

    /** Enough for any channel. What a guide may add after these only costs time. */
    private const val MAX_NAMES = 8

    /** The title of a programme that the guide has no title for. */
    internal const val UNTITLED = "No information"
}
