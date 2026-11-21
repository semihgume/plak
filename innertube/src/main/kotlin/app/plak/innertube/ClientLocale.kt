package app.plak.innertube

/**
 * Language (`hl`, e.g. "tr") and region (`gl`, e.g. "TR") sent with every request. Shared by the
 * request classes of one [InnerTube] and changed through [InnerTube.setLocale].
 */
internal class ClientLocale(@Volatile var hl: String, @Volatile var gl: String)
