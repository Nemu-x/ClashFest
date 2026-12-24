package com.github.kr328.clash.design.util

import android.content.Context
import com.github.kr328.clash.core.model.FetchStatus
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.dialog.ModelProgressBarConfigure

/** [cancelGeoDownload] stops the download of a geodata database, the one step that can be cancelled. */
fun ModelProgressBarConfigure.applyFetchStatus(
    context: Context,
    status: FetchStatus,
    cancelGeoDownload: () -> Unit,
) {
    onCancel = cancelGeoDownload.takeIf { status.action == FetchStatus.Action.FetchGeoData }
    when (status.action) {
        FetchStatus.Action.FetchConfiguration -> {
            text = context.getString(
                R.string.format_fetching_configuration,
                status.args.getOrElse(0) { "…" },
            )
            isIndeterminate = true
        }
        FetchStatus.Action.FetchProviders -> {
            text = context.getString(
                R.string.format_fetching_provider,
                status.args.getOrElse(0) { "…" },
            )
            isIndeterminate = false
            max = status.max
            progress = status.progress
        }
        FetchStatus.Action.FetchGeoData -> applyGeoDownload(
            context,
            asset = status.args.getOrElse(0) { "" },
            receivedKiB = status.progress,
            totalKiB = status.max,
        )
        FetchStatus.Action.Verifying -> {
            text = context.getString(R.string.verifying)
            isIndeterminate = false
            max = status.max
            progress = status.progress
        }
    }
}

/** A geodata database being downloaded; [totalKiB] is not positive while the size is unknown. */
fun ModelProgressBarConfigure.applyGeoDownload(context: Context, asset: String, receivedKiB: Int, totalKiB: Int) {
    text = context.getString(R.string.format_downloading_geodata, asset)
    if (totalKiB > 0) {
        isIndeterminate = false
        max = totalKiB
        progress = receivedKiB
    } else {
        isIndeterminate = true
    }
}
