package com.denartes.nomad.cursor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

internal class WirelessDebuggingOwnership(
    private val readEnabled: () -> Boolean?,
    private val writeEnabled: (Boolean) -> Boolean,
    private val hasPermission: () -> Boolean,
    private val readOwned: () -> Boolean,
    private val saveOwned: (Boolean) -> Boolean
) {
    @Synchronized
    fun enableIfNeeded(): Result<Boolean> = runCatching {
        when (readEnabled() ?: error("Wireless debugging setting is unavailable.")) {
            true -> false
            false -> {
                check(hasPermission()) { "WRITE_SECURE_SETTINGS permission is not granted." }
                check(saveOwned(true)) { "Could not save Wireless debugging ownership." }
                try {
                    check(writeEnabled(true)) { "Android refused to enable Wireless debugging." }
                    check(readEnabled() == true) { "Wireless debugging setting did not become enabled." }
                } catch (failure: Throwable) {
                    runCatching { writeEnabled(false) }
                    saveOwned(false)
                    throw failure
                }
                true
            }
        }
    }

    @Synchronized
    fun restoreIfOwned(): Result<Boolean> = runCatching {
        if (!readOwned()) return@runCatching false
        when (readEnabled()) {
            false -> {
                check(saveOwned(false)) { "Could not clear Wireless debugging ownership." }
                false
            }
            true -> {
                check(hasPermission()) { "WRITE_SECURE_SETTINGS permission is no longer granted." }
                check(writeEnabled(false)) { "Android refused to disable Wireless debugging." }
                check(readEnabled() == false) { "Wireless debugging setting did not become disabled." }
                check(saveOwned(false)) { "Could not clear Wireless debugging ownership." }
                true
            }
            null -> error("Wireless debugging setting is unavailable.")
        }
    }
}

internal object CursorShutdownOrder {
    fun stopInputThenDestroyDevice(stopInput: () -> Unit, destroyDevice: () -> Boolean): Boolean {
        stopInput()
        return destroyDevice()
    }
}

internal class WirelessDebuggingLifecycle(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val ownership = WirelessDebuggingOwnership(
        readEnabled = {
            Settings.Global.getString(appContext.contentResolver, SETTING)?.toIntOrNull()?.let { it != 0 }
        },
        writeEnabled = { enabled ->
            Settings.Global.putInt(appContext.contentResolver, SETTING, if (enabled) 1 else 0)
        },
        hasPermission = {
            appContext.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        },
        readOwned = { preferences.getBoolean(KEY_ENABLED_BY_APP, false) },
        saveOwned = { enabled -> preferences.edit().putBoolean(KEY_ENABLED_BY_APP, enabled).commit() }
    )

    fun enableIfNeeded(): Result<Boolean> = ownership.enableIfNeeded()

    fun restoreIfOwned(): Result<Boolean> = ownership.restoreIfOwned()

    fun isOwnedByApp(): Boolean =
        appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED_BY_APP, false)

    fun relinquishOwnership(): Boolean =
        preferences.edit().putBoolean(KEY_ENABLED_BY_APP, false).commit()

    fun canManage(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun isEnabled(): Boolean? =
        runCatching {
            Settings.Global.getString(appContext.contentResolver, SETTING)?.toIntOrNull()?.let { it != 0 }
        }.getOrNull()

    companion object {
        const val PREFERENCES = "wireless_debugging_lifecycle"
        const val KEY_ENABLED_BY_APP = "enabled_by_app"
        const val SETTING = "adb_wifi_enabled"
    }
}
