package com.sofabili.tv

import android.util.Log
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An opening, or with [ending] an ending, in milliseconds. */
data class Mark(val from: Long, val to: Long, val ending: Boolean)

/**
 * Works out where the opening and ending of an episode are, for the many seasons Bilibili has no times for.
 * It compares the subtitles with those of two episodes nearby: a song has the same lines at the same pace in each,
 * and where the song is not subtitled each has a silence of the same length. A guess, so only good for an offer to skip.
 */
class Skips {
    private class Lines(val cues: List<Cue>, val length: Long)
    private val known = HashMap<Long, Lines?>()

    private suspend fun lines(p: Part): Lines? {
        if (p.cid in known) return known[p.cid]
        val s = Api.subtitles(p).preferred(null)
        return (if (s == null) null else Lines(Api.cues(s).sortedBy { it.from }, p.duration * 1000L)).also { known[p.cid] = it }
    }

    suspend fun find(parts: List<Part>, index: Int): List<Mark> {
        if (parts[index].duration < 600) return emptyList()
        val here = lines(parts[index]) ?: return emptyList()
        val near = listOf(index + 1, index - 1, index + 2, index - 2).filter { it in parts.indices && parts[it].duration >= 600 }.take(2).mapNotNull {
            // The other one may still do.
            try { lines(parts[it]) } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no lines to compare: $e"); null }
        }
        return withContext(Dispatchers.Default) {
            val songs = near.flatMap { songs(here, it) }
            val silences = near.flatMap { silences(here, it) }
            fun longest(test: (Mark) -> Boolean) = songs.filter(test).maxByOrNull { it.to - it.from } ?: silences.filter(test).maxByOrNull { it.to - it.from }
            listOfNotNull(longest { it.from < 600_000 && it.to < here.length / 2 }, longest { it.to > here.length - 300_000 }?.copy(ending = true))
        }
    }

    /** Both in the first or both in the second half; an episode may well start by repeating the end of the last one. */
    private fun together(a: Lines, x: Long, b: Lines, y: Long) = (x < a.length / 2) == (y < b.length / 2)

    private fun songs(a: Lines, b: Lines): List<Mark> {
        val byText = b.cues.groupBy { it.text }
        val pairs = a.cues.filter { it.text.length >= 2 }.flatMap { c -> byText[c.text].orEmpty().filter { together(a, c.from, b, it.from) }.map { c.from - it.from to c } }
        return pairs.map { it.first }.distinct().flatMap { shift ->
            val same = pairs.filter { abs(it.first - shift) <= 300 }.map { it.second }.distinct().sortedBy { it.from }
            val runs = ArrayList<MutableList<Cue>>()
            for (c in same) if (runs.isNotEmpty() && c.from - runs.last().last().to <= 25_000) runs.last() += c else runs += mutableListOf(c)
            runs.mapNotNull { run ->
                val from = run.first().from; val to = run.last().to
                // Not when people talk over the song.
                if (run.size < 6 || to - from !in 35_000..120_000 || run.size < 0.7 * a.cues.count { it.from >= from && it.to <= to }) null else Mark(from, to, false)
            }
        }
    }

    private fun gaps(l: Lines): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        var end = 0L
        for ((from, to) in l.cues.map { it.from to it.to } + (l.length to l.length)) {
            if (from - end in 70_000..125_000) out += end to from
            end = maxOf(end, to)
        }
        return out
    }

    /** Songs last ninety seconds; what follows in a longer silence belongs to the story. */
    private fun silences(a: Lines, b: Lines) = gaps(b).let { others ->
        gaps(a).filter { (x, y) -> others.any { (u, v) -> together(a, x, b, u) && abs((y - x) - (v - u)) <= 3000 } }
            .map { (x, y) -> Mark(x, minOf(y - 500, x + 90_000), false) }
    }
}
