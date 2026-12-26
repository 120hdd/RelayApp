package com.erelay.relay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.erelay.relay.data.Mode
import com.erelay.relay.data.RelayCore
import com.erelay.relay.ui.countryOfPick
import com.erelay.relay.ui.theme.Palette
import com.erelay.relay.ui.theme.RelayTheme
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.tv.TvQuick
import kotlinx.coroutines.launch

/**
 * Quick connect on a television, from [HomeRow]'s cards or an icon of its
 * own: a small panel over whatever is up, connecting as it opens. With a
 * connection up already it only shows it, or goes to the country its card
 * was for; it can never be what ended one. Whatever it cannot do by itself -
 * an account, a server, Android's question - is the window's.
 */
class QuickActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val core = (application as RelayApp).core
        if (!Device.tv) return openWindow()
        val up = core.conn.value.mode.let { it == Mode.ON || it == Mode.BUSY }
        val to = intent.getStringExtra(EXTRA_COUNTRY).orEmpty()
        if (to.isEmpty() || savedInstanceState != null) return show(core, savedInstanceState == null && !up)
        lifecycleScope.launch {
            // Starred ones only: any app on the television can start this.
            val star = core.stars().firstOrNull { it.country == to } ?: return@launch openWindow()
            val there = up && countryOfPick(core.picked.value).lowercase() == to
            if (!there) core.remember("file:${star.file}")
            show(core, !there)
        }
    }

    private fun show(core: RelayCore, began: Boolean) {
        if (began && !connect(core, core.picked.value)) return openWindow()
        Tone.palette = Palette.of(core.feel.value.theme)
        Tone.signal = core.feel.value.orbColors != "desktop"
        setContent {
            RelayTheme {
                TvQuick(core, began, onConnect = { if (!connect(core, it)) openWindow() },
                    onWindow = ::openWindow, onClose = ::finish)
            }
        }
    }

    /** Left for something else, it is over: the icon starts a new one. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    /** Whether it could be started at all. To a chosen server only, as everywhere on a TV. */
    private fun connect(core: RelayCore, code: String): Boolean =
        code.startsWith("file:") && core.ready().ok && core.consent() == null && core.connect(code).ok

    private fun openWindow() {
        startActivity(Intent(this, if (Device.tv) TvActivity::class.java else MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_HOME, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    companion object {
        /** On an Intent that opens this: the country to go to, and not the chosen server. */
        const val EXTRA_COUNTRY = "country"

        /**
         * The icon among a phone's, for a box whose home screen is a phone's:
         * those show nothing made for televisions. Off in the manifest, so
         * that a phone never has it.
         */
        fun offer(ctx: Context) {
            val icon = ComponentName(ctx, "com.erelay.relay.QuickIcon")
            val want = if (Device.tv && !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK))
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            try {
                if (ctx.packageManager.getComponentEnabledSetting(icon) != want)
                    ctx.packageManager.setComponentEnabledSetting(icon, want, PackageManager.DONT_KILL_APP)
            } catch (e: Exception) {
                android.util.Log.w(RelayVpnService.TAG, "the quick connect icon: ${e.message}")
            }
        }
    }
}
