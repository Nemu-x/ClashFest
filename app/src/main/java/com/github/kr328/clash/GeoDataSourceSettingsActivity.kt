package com.github.kr328.clash

import androidx.activity.result.contract.ActivityResultContracts
import com.github.kr328.clash.design.GeoDataSourceSettingsDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.util.errorText
import com.github.kr328.clash.design.util.showExceptionToast
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.sendGeoUpdateSettingsChanged
import com.github.kr328.clash.util.GeoDatabaseImportKind
import com.github.kr328.clash.util.GeoDatabaseImportResult
import com.github.kr328.clash.util.geoDatabaseImportAcceptedExtensionsLabel
import com.github.kr328.clash.util.importGeoDatabaseFromUri
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withGeoDownloadProgress
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

class GeoDataSourceSettingsActivity : BaseActivity<GeoDataSourceSettingsDesign>() {
    override suspend fun main() {
        val service = ServiceStore(this)
        val config = GeoDataSourceSettingsDesign.Config(
            preset = service.geoDataSourcePreset,
            customGeoIp = service.geoDataCustomGeoIp.takeIf { it.isNotBlank() },
            customGeoSite = service.geoDataCustomGeoSite.takeIf { it.isNotBlank() },
            customMmdb = service.geoDataCustomMmdb.takeIf { it.isNotBlank() },
            customAsn = service.geoDataCustomAsn.takeIf { it.isNotBlank() },
            updateOverMetered = service.geoUpdateOverMetered,
        )

        fun save() {
            service.geoDataSourcePreset = config.preset
            service.geoDataCustomGeoIp = config.customGeoIp?.trim().orEmpty()
            service.geoDataCustomGeoSite = config.customGeoSite?.trim().orEmpty()
            service.geoDataCustomMmdb = config.customMmdb?.trim().orEmpty()
            service.geoDataCustomAsn = config.customAsn?.trim().orEmpty()
            if (service.geoUpdateOverMetered != config.updateOverMetered) {
                service.geoUpdateOverMetered = config.updateOverMetered
                sendGeoUpdateSettingsChanged()
            }
        }
        defer { save() }

        val design = GeoDataSourceSettingsDesign(this, config)
        setContentDesign(design)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    // no-op
                }
                design.requests.onReceive {
                    when (it) {
                        GeoDataSourceSettingsDesign.Request.UpdateGeoDatabases -> {
                            save()
                            launch { updateGeoDatabases(design) }
                        }
                        else -> handleGeoImport(it)
                    }
                }
            }
        }
    }

    private suspend fun updateGeoDatabases(design: GeoDataSourceSettingsDesign) {
        design.setGeoUpdateBusy(true)
        try {
            val message = withGeoDownloadProgress { withClash { updateGeoDatabases() } }
            if (message == null) {
                design.showToast(R.string.geo_update_success, ToastDuration.Long)
            } else {
                design.showExceptionToast(errorText(message))
            }
        } catch (e: Exception) {
            design.showExceptionToast(e)
        } finally {
            design.setGeoUpdateBusy(false)
        }
    }

    private suspend fun handleGeoImport(request: GeoDataSourceSettingsDesign.Request) {
        val kind = when (request) {
            GeoDataSourceSettingsDesign.Request.ImportGeoIp ->
                GeoDatabaseImportKind.GeoIp
            GeoDataSourceSettingsDesign.Request.ImportGeoSite ->
                GeoDatabaseImportKind.GeoSite
            GeoDataSourceSettingsDesign.Request.ImportCountryMmdb ->
                GeoDatabaseImportKind.CountryMmdb
            GeoDataSourceSettingsDesign.Request.ImportAsnMmdb ->
                GeoDatabaseImportKind.AsnMmdb
            GeoDataSourceSettingsDesign.Request.UpdateGeoDatabases ->
                return
        }
        val uri = startActivityForResult(
            ActivityResultContracts.GetContent(),
            "*/*",
        )
        when (importGeoDatabaseFromUri(uri, kind)) {
            GeoDatabaseImportResult.BadExtension ->
                MaterialAlertDialogBuilder(this@GeoDataSourceSettingsActivity)
                    .setTitle(R.string.geofile_unknown_db_format)
                    .setMessage(
                        getString(
                            R.string.geofile_unknown_db_format_message,
                            geoDatabaseImportAcceptedExtensionsLabel(),
                        ),
                    )
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            else -> Unit
        }
    }
}
