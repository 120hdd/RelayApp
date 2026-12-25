package com.erelay.relay

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import androidx.core.content.ContextCompat

/**
 * Connects as a television starts, for whoever switched that on. Off in the
 * manifest, so that a phone or a TV that never asked is not woken at all;
 * the waiting for a network is the service's ([RelayVpnService.ACTION_BOOT]),
 * because a receiver has only seconds.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action !in STARTS) return
        val core = (ctx.applicationContext as RelayApp).core
        // Android's question can only be answered in a window, and there is
        // nobody to choose a server.
        if (VpnService.prepare(ctx) != null || !core.picked.value.startsWith("file:") || !core.ready().ok) return
        try {
            ContextCompat.startForegroundService(ctx,
                Intent(ctx, RelayVpnService::class.java).setAction(RelayVpnService.ACTION_BOOT))
        } catch (e: Exception) {
            android.util.Log.w(RelayVpnService.TAG, "connecting at the start: ${e.message}")
        }
    }

    companion object {
        /** The second is what some cheap boxes send for a start out of standby. */
        private val STARTS = setOf(Intent.ACTION_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON")

        private fun self(ctx: Context) = ComponentName(ctx, BootReceiver::class.java)

        fun on(ctx: Context) = ctx.packageManager.getComponentEnabledSetting(self(ctx)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        fun set(ctx: Context, on: Boolean) = ctx.packageManager.setComponentEnabledSetting(self(ctx),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP)

        private const val TRIES = 6

        /**
         * How long to wait before connecting again by itself after [why], in
         * milliseconds, or null to leave it. Only a line that is not up yet is
         * worth another go. An account that was turned away gets one, once the
         * server is ready to hear it: knocking before then is what locks it.
         */
        fun again(why: String, tries: Int, now: Long): Long? {
            if (tries >= TRIES) return null
            val until = com.erelay.relay.ui.turnedAwayUntil(why)
            return when {
                until > 0 -> if (tries == 1) ((until - now).coerceAtLeast(0) + 5) * 1000 else null
                noInternet(why) -> 10_000L * tries
                else -> null
            }
        }

        /** Every server failed for want of a network, by the core's own words for it (failure.go). */
        fun noInternet(why: String) = Regex("all-refused: \\d+ no internet").matches(why.trim())
    }
}
