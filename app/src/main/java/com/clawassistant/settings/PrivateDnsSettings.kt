package com.clawassistant.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import java.net.IDN

/** Reads system Private DNS and writes it only with Android's explicit settings grant. */
internal object PrivateDnsSettings {
    // Android's Settings.Global names are hidden API constants. The provider accepts these keys.
    private const val MODE = "private_dns_mode"
    private const val DEFAULT_MODE = "private_dns_default_mode"
    private const val HOSTNAME = "private_dns_specifier"

    enum class Mode(val systemValue: String, val label: String) {
        AUTOMATIC("opportunistic", "Automatic"),
        OFF("off", "Off"),
        CUSTOM("hostname", "Custom")
    }

    data class State(val mode: Mode?, val hostname: String?)

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    fun restricted(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            context.getSystemService(UserManager::class.java)
                ?.hasUserRestriction(UserManager.DISALLOW_CONFIG_PRIVATE_DNS) == true

    fun canChange(context: Context): Boolean =
        supported && !restricted(context) &&
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun read(context: Context): State? {
        if (!supported) return null
        return try {
            val resolver = context.contentResolver
            val modeValue = Settings.Global.getString(resolver, MODE)?.takeUnless(String::isBlank)
                ?: Settings.Global.getString(resolver, DEFAULT_MODE)?.takeUnless(String::isBlank)
                ?: Mode.AUTOMATIC.systemValue
            State(Mode.entries.firstOrNull { it.systemValue == modeValue },
                Settings.Global.getString(resolver, HOSTNAME))
        } catch (_: SecurityException) {
            null
        }
    }

    fun apply(context: Context, mode: Mode, input: String): Boolean {
        if (!canChange(context)) return false
        val hostname = if (mode == Mode.CUSTOM) providerHostname(input) ?: return false else null
        val resolver = context.contentResolver
        return try {
            val previous = Settings.Global.getString(resolver, HOSTNAME)
            val hostnameChanged = hostname != null && hostname != previous
            if (hostnameChanged && !Settings.Global.putString(resolver, HOSTNAME, hostname)) return false
            try {
                if (Settings.Global.putString(resolver, MODE, mode.systemValue)) {
                    val saved = read(context)
                    return saved?.mode == mode && (hostname == null || saved.hostname == hostname)
                }
            } catch (_: SecurityException) {
                // Restore the previous provider if only the hostname write went through.
            }
            if (hostnameChanged && Settings.Global.getString(resolver, HOSTNAME) == hostname) {
                Settings.Global.putString(resolver, HOSTNAME, previous)
            }
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun providerHostname(input: String): String? {
        val hostname = try {
            IDN.toASCII(input.trim().removeSuffix("."), IDN.USE_STD3_ASCII_RULES)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val labels = hostname.split('.')
        return hostname.takeIf {
            it.length <= 253 && labels.size >= 2 &&
                labels.all { label -> label.length in 1..63 && label.first() != '-' && label.last() != '-' } &&
                labels.last().any { character -> character in 'a'..'z' || character in 'A'..'Z' }
        }
    }
}
