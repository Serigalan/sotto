// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import com.serigalan.sotto.ui.Place
import com.serigalan.sotto.ui.PlaceUi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/** Asks the phone's receiver where it is, and only while someone waits for it. */
class PlaceFinder(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    val allowed: Boolean get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Ends with the best place that was found in time. */
    @SuppressLint("MissingPermission")
    fun find(): Flow<PlaceUi> = callbackFlow {
        if (!allowed) {
            send(PlaceUi.Denied)
            close()
        } else if (!manager.isLocationEnabled) {
            send(PlaceUi.Off)
            close()
        } else {
            var best: Location? = null
            fun found(refining: Boolean) = best!!.let { PlaceUi.Found(Place(it.latitude, it.longitude), if (it.hasAccuracy()) it.accuracy.toInt() else null, refining) }
            val listener = LocationListener { location ->
                val before = best
                if (before == null || location.accuracy <= before.accuracy) best = location
                val goodEnough = best!!.hasAccuracy() && best!!.accuracy <= GOOD
                trySend(found(refining = !goodEnough))
                if (goodEnough) close()
            }
            for (provider in manager.getProviders(true)) if (provider != LocationManager.PASSIVE_PROVIDER) {
                manager.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
            }
            launch {
                var seconds = 0
                var after = 0
                while (seconds < PATIENCE && after < REFINE) {
                    if (best == null) {
                        // Every few seconds: the display need not be redrawn for each of them.
                        if (seconds % 5 == 0) trySend(PlaceUi.Searching(seconds))
                    } else after++
                    delay(1000)
                    seconds++
                }
                trySend(if (best == null) PlaceUi.NotFound else found(refining = false))
                close()
            }
            awaitClose { manager.removeUpdates(listener) }
        }
    }

    private companion object {
        /** Metres. */
        const val GOOD = 15f

        /** Seconds until it gives up, and for how long it goes on once there is something. */
        const val PATIENCE = 180
        const val REFINE = 20
    }
}
