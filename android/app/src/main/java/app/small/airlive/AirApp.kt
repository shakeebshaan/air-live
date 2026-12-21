package app.small.airlive

import android.app.Application

/**
 * 5.2 B8: the first code of every Air Live process. History encrypted opens its key before any receiver, job or service
 * writes a store ([SafeDroid.light]): the Wi-Fi place log, the recording check and the phone's step log run in processes the
 * app's screen never opened. Nothing else starts here.
 */
class AirApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SafeDroid.light(this)
    }
}
