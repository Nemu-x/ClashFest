package com.github.kr328.clash.design.util

import android.content.Context
import com.github.kr328.clash.design.Design
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.service.util.GeoDataErrors
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The text for an error the user sees: the engine's own, except for a geodata database it could not get. */
fun Context.errorText(message: String): String = when {
    GeoDataErrors.isCancelled(message) -> getString(R.string.geodata_download_cancelled)
    GeoDataErrors.isNothingToUpdate(message) -> getString(R.string.geo_update_nothing)
    GeoDataErrors.isUnavailable(message) ->
        getString(R.string.format_geodata_unavailable, GeoDataErrors.detail(message))
    else -> message
}

suspend fun Design<*>.showExceptionToast(message: CharSequence) {
    showToast(message, ToastDuration.Long) {
        setAction(R.string.detail) {
            MaterialAlertDialogBuilder(it.context)
                .setTitle(R.string.error)
                .setMessage(message)
                .setCancelable(true)
                .setPositiveButton(R.string.ok) { _, _ -> }
                .show()
        }
    }
}

suspend fun Design<*>.showExceptionToast(exception: Exception) {
    showExceptionToast(context.errorText(exception.message ?: "Unknown"))
}