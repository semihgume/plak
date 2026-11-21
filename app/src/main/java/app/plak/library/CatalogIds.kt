package app.plak.library

private val CATALOG_ID = Regex("[A-Za-z0-9_-]{1,128}")

/**
 * [value] if it has the shape of an artist or album browse id, otherwise null. Every artist or
 * album id read from a file or another process (saved queue, backup, download record, media item)
 * goes through this before it is used.
 */
internal fun catalogIdOrNull(value: String?): String? = value?.takeIf { CATALOG_ID.matches(it) }
