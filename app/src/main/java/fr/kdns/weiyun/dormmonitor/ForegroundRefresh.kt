package fr.kdns.weiyun.dormmonitor

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** There is one timer per visible data screen, never a process-wide polling loop. */
@Composable
internal fun ForegroundRefresh(vm: MonitorModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val connectivity = LocalContext.current.getSystemService(ConnectivityManager::class.java)
    val target = vm.refreshTarget ?: return
    LaunchedEffect(vm, lifecycle, target) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refreshWhileVisible(vm, target, connectivity)
        }
    }
}

// Use Android's main Handler for the timeout, independently of the frame clock
// used by the composition. Returning to a screen still uses elapsedRealtime.
private suspend fun refreshWhileVisible(
    vm: MonitorModel,
    target: String,
    connectivity: ConnectivityManager?
) = withContext(Dispatchers.Main.immediate) {
    val online = Channel<Unit>(Channel.CONFLATED)
    val callback = object : ConnectivityManager.NetworkCallback() {
        // Registering also reports the current connection. It is not a
        // recovery and must not bypass backoff on an initial failure.
        private var validated = runCatching {
            connectivity?.activeNetwork?.takeIf { network ->
                connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            }
        }.getOrNull()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                if (validated != network) online.trySend(Unit)
                validated = network
            } else if (validated == network) validated = null
        }
        override fun onLost(network: Network) {
            if (validated == network) validated = null
        }
    }
    // Connectivity callbacks are an accelerator. Polling also works on devices
    // where registering the callback fails or the network is never validated.
    val registered = connectivity != null && runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
    try {
        var trigger = RefreshSchedule.Trigger.ENTER
        while (isActive && vm.refreshTarget == target) {
            snapshotFlow {
                vm.sessionStartup == SessionStartup.RESTORING || vm.busy || vm.homeRefreshing || vm.detailRefreshing
            }.first { !it }
            if (vm.refreshTarget != target) break
            val wait = vm.nextRefreshDelay(trigger)
            if (wait == 0L) {
                vm.refresh()
                trigger = RefreshSchedule.Trigger.TIMER
            } else {
                trigger = withTimeoutOrNull(wait) {
                    select {
                        online.onReceive { RefreshSchedule.Trigger.ONLINE }
                        vm.refreshTimingChanges.onReceive { RefreshSchedule.Trigger.TIMER }
                    }
                } ?: RefreshSchedule.Trigger.TIMER
            }
        }
    } finally {
        if (registered) runCatching { connectivity?.unregisterNetworkCallback(callback) }
        online.close()
    }
}
