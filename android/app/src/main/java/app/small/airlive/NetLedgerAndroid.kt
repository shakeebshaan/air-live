package app.small.airlive

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * 4.14 fork B, the Android glue of Z5 "check this copy": this copy's version, its signing certificate's SHA-256 (from
 * PackageManager's signing info, the same number `apksigner verify --print-certs` prints for the APK) and the installed APK
 * file's SHA-256 (the same number SHA256SUMS lists, for a copy installed from the one release file). Read on this phone only.
 */
object LedgerDroid {
    fun version(): String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    /** The signing certificate's SHA-256 (lower-case hex), or why there is none. */
    fun cert(a: Context): Pair<String?, String?> = try {
        val pm = a.packageManager
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(a.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(a.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        val list = sigs?.toList().orEmpty()
        val first = list.firstOrNull()
        when {
            first == null -> null to "Android gave no signing certificate for this copy."
            list.size > 1 -> Ledger.hex(MessageDigest.getInstance("SHA-256").digest(first.toByteArray())) to
                "This copy has ${list.size} signers; the first is shown."
            else -> Ledger.hex(MessageDigest.getInstance("SHA-256").digest(first.toByteArray())) to null
        }
    } catch (e: Exception) {
        null to "Android did not give this copy's signing certificate (${e.javaClass.simpleName})."
    }

    /** The installed APK's SHA-256 and size, or why not (several split files: a store install, no single file to compare). */
    fun apk(a: Context): Triple<String?, Long?, String?> = try {
        val info = a.applicationInfo
        val splits = info.splitSourceDirs?.size ?: 0
        val f = File(info.sourceDir)
        if (!f.exists()) Triple(null, null, "Android did not let Air Live read its installed file.")
        else {
            val (sha, n) = f.inputStream().buffered().use { Ledger.sha256(it) }
            Triple(sha, n, if (splits > 0) "This copy was installed as ${splits + 1} files (from a store), so no single download matches it; the certificate above still does." else null)
        }
    } catch (e: Exception) {
        Triple(null, null, "The installed file could not be read (${e.javaClass.simpleName}).")
    }
}
