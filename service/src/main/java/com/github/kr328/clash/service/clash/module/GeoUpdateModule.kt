package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.os.SystemClock
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/**
 * Keeps the geodata databases of the running profile up to date if the profile asks for it
 * (`geo-auto-update`, `geo-update-interval`). Only those its rules and DNS policies use are
 * downloaded, and only over a network that permits it ([permitsGeoUpdate]).
 */
class GeoUpdateModule(
    service: Service,
    private val network: StateFlow<UnderlyingNetwork?>,
) : Module<Unit>(service) {
    private val store = ServiceStore(service)

    @OptIn(ExperimentalCoroutinesApi::class) // select with a timeout; the state of a finished Deferred
    override suspend fun run() = coroutineScope {
        val changes = receiveBroadcast(capacity = Channel.CONFLATED) {
            addAction(Intents.ACTION_PROFILE_LOADED)
            addAction(Intents.ACTION_GEO_UPDATE_SETTINGS_CHANGED)
        }
        val networks = Channel<Unit>(Channel.CONFLATED)
        launch { network.collect { networks.trySend(Unit) } }

        val plan = GeoUpdatePlan()
        var running: CompletableDeferred<Unit>? = null
        var ended = false

        try {
            while (true) {
                val permitted = network.value.permitsGeoUpdate(store.geoUpdateOverMetered)
                val wait = if (running == null) {
                    plan.waitFor(Clash.queryGeoUpdateDue(), permitted, SystemClock.elapsedRealtime())
                } else {
                    null
                }

                if (wait == 0L) {
                    Log.i("GeoUpdate start")
                    ended = false
                    running = Clash.updateStaleGeo()
                } else if (running != null && !permitted && !ended) {
                    Log.i("GeoUpdate stop: the network does not permit it")
                    ended = true
                    Clash.cancelGeoUpdate()
                }

                val finished = select {
                    changes.onReceive { false }
                    networks.onReceive { false }
                    running?.onJoin?.invoke { true }
                    if (wait != null && wait > 0) onTimeout(wait) { false }
                }
                if (finished) {
                    val error = running?.getCompletionExceptionOrNull()
                    val now = SystemClock.elapsedRealtime()
                    when {
                        error == null -> plan.succeeded(now)
                        !ended -> plan.failed(now)
                    }
                    Log.i("GeoUpdate finished: ${error?.message ?: "ok"}")
                    running = null
                }
            }
        } finally {
            if (running != null) Clash.cancelGeoUpdate()
        }
    }
}
