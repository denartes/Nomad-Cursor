package com.denartes.nomad.cursor

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

class RecoveryStatusProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_STATUS) return null
        return Bundle().apply {
            putBoolean(KEY_CONNECTED, MotionObservationService.connected)
            putBoolean(KEY_KEY_FILTERING, MotionObservationService.keyFiltering)
            putBoolean(KEY_CURSOR_ACTIVE, CursorModeService.runtimeActive)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val METHOD_STATUS = "status"
        const val KEY_CONNECTED = "connected"
        const val KEY_KEY_FILTERING = "keyFiltering"
        const val KEY_CURSOR_ACTIVE = "cursorActive"
    }
}
