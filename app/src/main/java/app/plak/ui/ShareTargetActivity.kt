package app.plak.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * "Share > Plak": receives plain text from another app and hands it to [MainActivity] in Plak's
 * own task, then closes. Without this step the share sheet would open Plak inside the sharing
 * app's task, beside the Plak already running. Shows nothing itself.
 *
 * Only the text goes on, cut to [MAX_TEXT_LENGTH] characters; the UI looks for a link in it.
 */
class ShareTargetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent?.takeIf { it.action == Intent.ACTION_SEND }
        if (shared != null) {
            // No text at all still reaches the UI, which then says it found no link.
            val text = shared.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().take(MAX_TEXT_LENGTH)
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        finish()
    }

    private companion object {
        const val MAX_TEXT_LENGTH = 10_000
    }
}
