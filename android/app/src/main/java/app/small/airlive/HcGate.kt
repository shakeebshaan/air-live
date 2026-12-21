package app.small.airlive

import androidx.health.connect.client.HealthConnectClient

/*
 * Round 6 C-128: below Android 14 Health Connect is an app of its own, and it cannot run below Android 9. A permission
 * sheet asked for while it is missing names a package that is not there, and the launch throws. Every ask passes
 * Engine.askHealthSafe (this check, else Setup's Install / Update step), and MainActivity.askHealth catches the rest.
 */
internal object HcGate {
    /** The short message when the sheet would not open. */
    const val FAILED = "Health Connect would not open on this phone. Install or update it from the Play Store, then try again."

    /** Whether Health Connect's own status lets a permission sheet open. */
    fun canAsk(sdkStatus: Int): Boolean = sdkStatus == HealthConnectClient.SDK_AVAILABLE

    /** Whether a screen may offer a Health Connect sheet: the app is there and the phone runs Android 9 or newer. */
    fun app(snap: PermSnapshot): Boolean = snap.hc == HcApp.AVAILABLE && snap.sdk >= 28
}
