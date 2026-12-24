package edu.saihs.touchsense.scene

/**
 * Collects the connected cells around [start] in a map that is [width] cells wide, row by row. [take] says whether a
 * cell belongs to them, and has to refuse it from then on. They end up at the beginning of [queue], which has one place
 * for every cell of the map; returns how many they are.
 */
internal inline fun flood(start: Int, width: Int, queue: IntArray, take: (Int) -> Boolean): Int {
    var end = 0
    if (take(start)) queue[end++] = start
    var at = 0
    while (at < end) {
        val i = queue[at++]
        val x = i % width
        if (x > 0 && take(i - 1)) queue[end++] = i - 1
        if (x < width - 1 && take(i + 1)) queue[end++] = i + 1
        if (i >= width && take(i - width)) queue[end++] = i - width
        if (i < queue.size - width && take(i + width)) queue[end++] = i + width
    }
    return end
}
