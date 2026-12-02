package com.pennywiseai.shared.domain.tags

/**
 * What a tag's name is. A tag is a free-text label any number of transactions can carry, across
 * categories ("Trip", "Work"). Its name is trimmed with inner spaces collapsed, and two names that
 * differ only in case are the same tag: the first spelling saved is kept.
 */
object Tags {
    /** [name] as it is stored, or null when nothing is left of it. */
    fun normalize(name: String): String? = name.trim().split(WHITESPACE).joinToString(" ").takeIf { it.isNotEmpty() }

    /** What makes two names the same tag. */
    fun key(name: String): String? = normalize(name)?.lowercase()

    /** [names] normalized, blanks dropped, and each tag once, in the order first given. */
    fun distinct(names: List<String>): List<String> = names.mapNotNull { normalize(it) }.distinctBy { it.lowercase() }

    private val WHITESPACE = Regex("\\s+")
}
