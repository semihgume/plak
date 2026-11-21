package app.plak.auto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerPolicyTest {
    private fun accepted(pkg: String, trusted: Boolean = false) =
        ControllerPolicy.decide(pkg, ownPackage = "app.plak", isTrusted = trusted).accepted

    @Test
    fun ownAppIsAccepted() = assertTrue(accepted("app.plak"))

    @Test
    fun trustedControllersAreAccepted() = assertTrue(accepted("com.example.notificationlistener", trusted = true))

    @Test
    fun androidAutoAndOtherKnownControllersAreAcceptedEvenWhenNotTrusted() {
        assertTrue(accepted("com.google.android.projection.gearhead"))
        assertTrue(accepted("com.google.android.googlequicksearchbox"))
        assertTrue(accepted("com.android.systemui"))
        assertTrue(accepted("com.android.bluetooth"))
        assertTrue(accepted("com.google.android.wearable.app"))
    }

    @Test
    fun platformControllersWithoutPackageNameAreAccepted() =
        assertTrue(accepted(ControllerPolicy.LEGACY_UNKNOWN_PACKAGE))

    @Test
    fun otherAppsAreRejected() {
        assertFalse(accepted("com.example.snoop"))
        assertFalse(accepted("com.google.android.projection.gearhead.fake"))
        assertFalse(accepted(""))
    }
}
