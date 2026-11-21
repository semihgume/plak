package app.plak.innertube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThumbnailsTest {
    private val base = "https://yt3.googleusercontent.com/IEjqFn4PFFMWZuxCyJXAQFRSo_6vVAS_XZjeQF4O3iHDeAcxIHpQJzhBCEkICy69sxMPxBTy3NpvdAU-rA"

    @Test
    fun `rewrites width and height and keeps other options`() {
        assertEquals("$base=w400-h400-l90-rj", thumbnailUrl("$base=w544-h544-l90-rj", 400))
        assertEquals("$base=w400-h400-l90-rj", thumbnailUrl("$base=w120-h120-l90-rj", 400))
    }

    @Test
    fun `rewrites the s form`() {
        assertEquals("$base=s300", thumbnailUrl("$base=s120", 300))
        assertEquals("$base=s300-c-k", thumbnailUrl("$base=s120-c-k", 300))
    }

    @Test
    fun `size is capped at 1400`() {
        assertEquals("$base=w1400-h1400-l90-rj", thumbnailUrl("$base=w60-h60-l90-rj", 5000))
    }

    @Test
    fun `ggpht host is rewritten too`() {
        assertEquals(
            "https://lh3.ggpht.com/abc-DEF_1=w256-h256-l90-rj",
            thumbnailUrl("https://lh3.ggpht.com/abc-DEF_1=w60-h60-l90-rj", 256),
        )
    }

    @Test
    fun `other urls are unchanged`() {
        val signed = "https://i.ytimg.com/vi/YzH9-glqEMo/hqdefault.jpg?sqp=-oaymwEWCJADEOEBIAQqCggAEOADGC0guwJIWg&rs=AMzJL3nKjQrHwwROQ8BP0rTnfop3qXnl2w"
        assertEquals(signed, thumbnailUrl(signed, 400))
        assertEquals("$base", thumbnailUrl(base, 400))
    }

    @Test
    fun `null stays null`() {
        assertNull(thumbnailUrl(null, 400))
    }
}
