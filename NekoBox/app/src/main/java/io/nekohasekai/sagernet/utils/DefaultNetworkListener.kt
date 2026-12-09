package io.nekohasekai.sagernet.utils

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DefaultNetworkListener {
    // The service and its callbacks share one main-thread ordering, including on old Android.
    private val mainHandler = Handler(Looper.getMainLooper())
    private class Listener(val beforeChange: () -> Unit, val published: (Network?, String?) -> Unit)
    private val listeners = mutableMapOf<Any, Listener>()
    private var registered: Callback? = null
    private val current = UnderlaySnapshot<Network>()
    private val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

    suspend fun start(key: Any, beforeChange: () -> Unit = {}, listener: (Network?, String?) -> Unit) = withContext(Dispatchers.Main.immediate) {
        if (registered == null) {
            val callback = Callback()
            val cm = SagerNet.connectivity
            try {
                when {
                    Build.VERSION.SDK_INT >= 31 -> cm.registerBestMatchingNetworkCallback(request, callback, mainHandler)
                    Build.VERSION.SDK_INT >= 26 -> cm.requestNetwork(request, callback, mainHandler)
                    else -> cm.requestNetwork(request, callback)
                }
                registered = callback
            } catch (e: Exception) {
                Logs.w(e) // Never substitute activeNetwork: it can be our own VPN.
            }
        }
        listeners[key] = Listener(beforeChange, listener)
        listener(current.network, publishUnderlay())
    }

    // Publish only the NOT_VPN network selected by ConnectivityManager. Without a valid
    // interface index, report loss instead of guessing the first up interface (possibly tun0).
    private fun publishUnderlay(): String? {
        val name = current.name.takeIf { current.network != null }.orEmpty()
        val index = if (name.isEmpty()) 0 else try {
            java.net.NetworkInterface.getByName(name)?.index ?: 0
        } catch (_: java.net.SocketException) { 0 }
        libcore.Libcore.updateDefaultInterface(if (index > 0) name else "", index.coerceAtLeast(0))
        return name.takeIf { index > 0 }
    }

    /** Called on the main thread before core teardown, never from the IO close worker. */
    fun stop(key: Any) {
        listeners.remove(key)
        if (listeners.isEmpty()) {
            val old = registered
            registered = null
            current.clear()
            publishUnderlay()
            if (old != null) try {
                SagerNet.connectivity.unregisterNetworkCallback(old)
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }

    private class Callback : ConnectivityManager.NetworkCallback() {
        private fun dispatch(update: () -> Boolean) {
            val deliver = Runnable {
                if (registered === this && update()) {
                    // Native interface publication can synchronously reset active connections.
                    listeners.values.forEach { it.beforeChange() }
                    val publishedName = publishUnderlay()
                    listeners.values.forEach { it.published(current.network, publishedName) }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) deliver.run() else mainHandler.post(deliver)
        }

        override fun onAvailable(network: Network) = dispatch {
            // From O onward the ordered LinkProperties callback supplies the snapshot. Older
            // versions do not guarantee it immediately follows onAvailable.
            val initial = if (Build.VERSION.SDK_INT < 26) SagerNet.connectivity.getLinkProperties(network)?.interfaceName else null
            current.available(network, initial)
        }
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = dispatch {
            current.properties(network, link.interfaceName)
        }
        override fun onLost(network: Network) = dispatch { current.lost(network) }
    }
}

/** A late loss or LinkProperties callback from the previous default cannot undo a handover. */
internal class UnderlaySnapshot<N : Any> {
    var network: N? = null
        private set
    var name: String? = null
        private set
    fun available(next: N, initialName: String?): Boolean {
        if (network == next) return false
        network = next
        name = initialName
        return true
    }
    fun properties(source: N, newName: String?): Boolean {
        if (network != source || name == newName) return false
        name = newName
        return true
    }
    fun lost(source: N): Boolean {
        if (network != source) return false
        clear()
        return true
    }
    fun clear() { network = null; name = null }
}
