// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/** Tells when the phone moves to another network, so that the connection moves along at once. */
class Networks(context: Context, private val moved: (online: Boolean) -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var current: Network? = null
    private var usable = false

    fun watch() = manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            // Behind a sign-in page, or while the phone still checks it, a network does not lead anywhere yet.
            val now = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (network == current && now == usable) return
            current = network
            usable = now
            if (now) moved(true)
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            usable = false
            moved(false)
        }
    })
}
