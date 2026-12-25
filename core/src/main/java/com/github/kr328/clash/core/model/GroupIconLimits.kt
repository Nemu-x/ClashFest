package com.github.kr328.clash.core.model

/**
 * Ceilings for the `icon` of proxy groups. A `data:` image arrives as text and travels to the UI
 * process in a binder transaction (1 MB for the whole process, two bytes per char), so an image
 * that does not fit is dropped: the group then shows without an icon.
 */
object GroupIconLimits {
    const val MAX_CHARS = 32 * 1024

    /** All icons of one profile together: the offline preview returns every group in one call. */
    const val MAX_TOTAL_CHARS = 96 * 1024

    fun clip(raw: String): String = raw.trim().takeIf { it.length <= MAX_CHARS }.orEmpty()
}
