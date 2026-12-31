// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

/** Deeper than any real answer; the system's parser calls itself for each level, and would run out of stack. */
private const val DEEPEST = 64

/**
 * Whether [text] is one object as RFC 8259 writes it, [DEEPEST] levels at most (standard F175). The system's own reader takes much more
 * (texts in `'` or in nothing, comments), so what is counted here would not be what it finds. By hand: a regular expression would copy
 * the whole text for each number.
 */
internal fun isStrictJson(text: String): Boolean = StrictJson(text).isObject()

private class StrictJson(private val text: String) {
    private var at = 0
    private fun now() = if (at < text.length) text[at] else '\u0000'

    fun isObject(): Boolean {
        space()
        return now() == '{' && value(0) && at == text.length
    }

    /** With the space around it. */
    private fun value(depth: Int): Boolean {
        space()
        val read = when (now()) {
            '{' -> group('}', depth) { space(); string() && run { space(); take(':') } && value(depth + 1) }
            '[' -> group(']', depth) { value(depth + 1) }
            '"' -> string()
            't' -> word("true")
            'f' -> word("false")
            'n' -> word("null")
            else -> number()
        }
        space()
        return read
    }

    private inline fun group(end: Char, depth: Int, one: () -> Boolean): Boolean {
        if (depth >= DEEPEST) return false
        at++
        space()
        if (take(end)) return true
        do { if (!one()) return false } while (take(','))
        return take(end)
    }

    private fun string(): Boolean {
        if (!take('"')) return false
        while (at < text.length) {
            val c = text[at++]
            if (c == '"') return true
            if (c < ' ') return false
            if (c == '\\' && !escape()) return false
        }
        return false
    }

    private fun escape(): Boolean {
        val c = now()
        at++
        if (c != 'u') return c in "\"\\/bfnrt"
        repeat(4) { if (now().let { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return false; at++ }
        return true
    }

    private fun number(): Boolean {
        take('-')
        if (!take('0') && !digits()) return false
        if (take('.') && !digits()) return false
        if (take('e') || take('E')) { take('+') || take('-'); return digits() }
        return true
    }

    private fun digits(): Boolean {
        val from = at
        while (now() in '0'..'9') at++
        return at > from
    }

    private fun word(all: String) = text.startsWith(all, at).also { if (it) at += all.length }
    private fun take(c: Char) = (now() == c && at < text.length).also { if (it) at++ }
    private fun space() { while (now().let { it == ' ' || it == '\n' || it == '\r' || it == '\t' }) at++ }
}
