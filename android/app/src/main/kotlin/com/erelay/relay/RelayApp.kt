package com.erelay.relay

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.erelay.relay.data.RelayCore
import relay.Relay

/**
 * Tells the core where its folders are before anything can ask for a list,
 * and holds the one [RelayCore] every screen reads. The service announces
 * the folders too, because either may be the first thing alive.
 */
class RelayApp : Application() {

    lateinit var core: RelayCore
        private set

    override fun onCreate() {
        super.onCreate()
        Device.read(this)
        Journal.open(this)
        AppFiles.announce(this)
        Hop.open(this)
        core = RelayCore(this)
        Providers.lendAccounts(this, core::providerOn)
        followLine()
        RelayWidget.follow(this, core)
        if (Device.tv) BootReceiver.Waking.follow(this)
        QuickActivity.offer(this)
    }

    /**
     * Tells the core when the phone moves between networks: Wi-Fi and mobile
     * data can treat a Windscribe server's name in opposite ways, and what was
     * found out about one is no use on the other (mobile/core/sayname.go).
     * Relay's own tunnel is not one of them.
     */
    private fun followLine() {
        val moved = {
            try { Relay.lineChanged() } catch (e: Throwable) { Log.w("line", "${e.message}") }
            Hop.moved()
        }
        try {
            getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { moved() }
                    override fun onLost(network: Network) { moved() }
                })
        } catch (e: Exception) {
            Log.w("line", "the network is not followed: ${e.message}")
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        RelayWidget.refit(this, core)
    }
}
