/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package fr.makoff.music.ui.screens.wrapped

import android.content.res.Resources
import fr.makoff.music.R
import kotlin.random.Random

data class MessagePair(val range: LongRange, val tease: String, val reveal: String)

object WrappedRepository {
    private val ranges = listOf(
        0L..999L,
        1000L..4999L,
        5000L..14999L,
        15000L..39999L,
        40000L..Long.MAX_VALUE,
    )

    /** The two arrays hold the same number of messages for each range, in the order of [ranges]. */
    fun getMessage(resources: Resources, minutes: Long): MessagePair {
        val teases = resources.getStringArray(R.array.wrapped_minutes_teases)
        val reveals = resources.getStringArray(R.array.wrapped_minutes_reveals)
        val perRange = teases.size / ranges.size
        val rangeIndex = ranges.indexOfFirst { minutes in it }.coerceAtLeast(0)
        val index = rangeIndex * perRange + Random.nextInt(perRange)
        return MessagePair(ranges[rangeIndex], teases[index], reveals[index].format(minutes))
    }
}
