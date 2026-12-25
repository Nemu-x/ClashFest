package com.github.kr328.clash.util

import android.content.Context
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.model.GeoDownload
import com.github.kr328.clash.design.dialog.withModelProgressBar
import com.github.kr328.clash.design.util.applyGeoDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private const val POLL_MS = 500L

/** Polls without a download after which it counts as over: the core goes from one mirror or file to the next. */
private const val QUIET_POLLS = 3

/**
 * Runs [block] and, whenever the core downloads a geodata database meanwhile, shows the progress
 * with a Cancel button. Nothing appears when no database is missing, which is the usual case.
 */
suspend fun <T> Context.withGeoDownloadProgress(block: suspend () -> T): T = coroutineScope {
    val watcher = launch(Dispatchers.Main) {
        try {
            while (isActive) {
                queryGeoDownload()?.let { showGeoDownload(it) }
                delay(POLL_MS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The progress is a courtesy: losing the service must not fail what it accompanies.
            Log.w("Geodata download progress unavailable", e)
        }
    }
    try {
        block()
    } finally {
        watcher.cancel()
    }
}

private suspend fun Context.showGeoDownload(first: GeoDownload) = coroutineScope {
    withModelProgressBar {
        var download: GeoDownload? = first
        var quiet = 0
        while (quiet < QUIET_POLLS) {
            download?.let {
                configure {
                    onCancel = { launch { withClash { cancelGeoDownload() } } }
                    applyGeoDownload(
                        this@showGeoDownload,
                        asset = it.asset,
                        receivedKiB = (it.received shr 10).toInt(),
                        totalKiB = (it.total shr 10).toInt(),
                    )
                }
            }
            delay(POLL_MS)
            download = queryGeoDownload()
            quiet = if (download == null) quiet + 1 else 0
        }
    }
}

private suspend fun queryGeoDownload(): GeoDownload? =
    withClash { queryGeoDownload() }.takeIf { it.isNotEmpty() }
        ?.let { Json.decodeFromString(GeoDownload.serializer(), it) }
