package com.sofabili.tv

/** The list a video was opened from, to go on with the next one. Later pages are read when they are needed. */
class Queue(videos: List<Video>, first: Video, private var page: Int, private var hasMore: Boolean, private val load: suspend (Int) -> Page) {
    private val items = ArrayList(videos)
    private var at = items.indexOfFirst { it.bvid == first.bvid }

    /** The video after the current one, or null at the end of the list. Does not move on by itself. */
    suspend fun next(): Video? {
        while (at + 1 >= items.size && hasMore) {
            val p = load(page + 1)
            page++; hasMore = p.hasMore
            val seen = items.mapTo(HashSet()) { it.bvid }
            items += p.items.filter { seen.add(it.bvid) }
        }
        return items.getOrNull(at + 1)
    }
    fun advance() { at++ }
}
