package com.doview.androidmods.homewifi

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.RequiresApi
import com.doview.androidmods.core.ModId
import com.doview.androidmods.mods
import com.doview.androidmods.settings.ProviderStore
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisAppActivity
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal const val HOME_WIFI_SECRET = "home-wifi-handoff-private"
private const val CHANNEL = "home-wifi-handoff"
private const val NOTIFICATION = 8744

internal fun Context.homeWifiEndpoint(): String? = getString(R.string.mods_home_wifi_host)
    .takeIf(String::isNotBlank)?.let { "http://$it:8744/v1/wifi/home" }

@RequiresApi(31)
internal fun Context.canReadHomeWifi(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        getSystemService(LocationManager::class.java).isLocationEnabled

class HomeWifiService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var listener: ConnectivityManager.NetworkCallback? = null
    private var request: Job? = null
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (listener != null) return START_NOT_STICKY
        val config = mods.config.value
        val endpoint = homeWifiEndpoint()
        if (Build.VERSION.SDK_INT < 31 || !canReadHomeWifi() || endpoint == null ||
            config?.homeWifiHandoffEnabled != true || config.homeWifiSsid.isBlank()
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Home Wi-Fi Handoff", NotificationManager.IMPORTANCE_LOW))
        val openSettings = PendingIntent.getActivity(
            this, NOTIFICATION, Intent(this, FlorisAppActivity::class.java)
                .putExtra("screen", ModId.HOME_WIFI_HANDOFF.id), PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            startForeground(
                NOTIFICATION,
                Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.mods_icon_remote)
                    .setContentTitle("Home Wi-Fi Handoff").setContentText("Watching for your home Wi-Fi")
                    .setContentIntent(openSettings).setOngoing(true).build(),
            )
            watch(config.homeWifiSsid, endpoint)
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        running.value = true
        status.value = "Watching for home Wi-Fi"
        scope.launch {
            mods.config.collect {
                if (it?.homeWifiHandoffEnabled != true || it.homeWifiSsid != config.homeWifiSsid) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    @RequiresApi(31)
    private fun watch(ssid: String, endpoint: String) {
        val joins = HomeWifiJoin<Network>(ssid)
        val callback = object : ConnectivityManager.NetworkCallback(
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
        ) {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val name = (capabilities.transportInfo as? WifiInfo)?.ssid?.removeSurrounding("\"")
                if (!canReadHomeWifi()) {
                    onLost(network)
                } else if (name == null || name == "<unknown ssid>") {
                    return
                } else if (name != ssid) {
                    onLost(network)
                } else if (joins.joined(network, ssid)) {
                    request?.cancel()
                    request = scope.launch { hint(endpoint) }
                }
            }

            override fun onLost(network: Network) {
                if (joins.left(network)) {
                    request?.cancel()
                    status.value = "Watching for home Wi-Fi"
                }
            }
        }
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            callback, Handler(Looper.getMainLooper()),
        )
        listener = callback
    }

    @RequiresApi(31)
    private suspend fun hint(endpoint: String) {
        val token = withContext(Dispatchers.IO) {
            runCatching { ProviderStore(this@HomeWifiService, HOME_WIFI_SECRET).read() }.getOrNull()
                ?.takeIf { it.endpoint == endpoint }?.token
        }
        if (token.isNullOrBlank()) {
            status.value = "Save the laptop token first"
            return
        }
        val outgoing = Request.Builder().url(endpoint).header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody()).build()
        status.value = "Contacting the laptop over Tailscale"
        val response = retryHomeHint(
            wait = { delay(it) },
            canSend = { canReadHomeWifi() && mods.config.value?.homeWifiHandoffEnabled == true },
            send = { tailnet()?.let { send(it, outgoing) } ?: HomeHintResult.Retry },
        ) ?: return
        status.value = when (response) {
            HomeHintResult.Accepted -> "Laptop acknowledged the request"
            HomeHintResult.Rejected -> "Laptop rejected the request. Check its token and address."
            HomeHintResult.Retry -> "Laptop unreachable on this join"
        }
    }

    @Suppress("DEPRECATION")
    private fun tailnet(): Network? = connectivity.allNetworks.singleOrNull { network ->
        connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true &&
            connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().any { it.address.isTailnetV4() }
    }

    private fun InetAddress.isTailnetV4(): Boolean = this is Inet4Address &&
        address[0].toInt() == 100 && (address[1].toInt() and 0xff) in 64..127

    private suspend fun send(vpn: Network, request: Request): HomeHintResult =
        suspendCancellableCoroutine { result ->
            val call = client.newBuilder().socketFactory(vpn.socketFactory)
                .dns { host -> vpn.getAllByName(host).filter { it.isTailnetV4() } }
                .build().newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resume(HomeHintResult.Retry)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { result.resume(homeHintResult(it.code)) }
                }
            })
        }

    override fun onDestroy() {
        listener?.let(connectivity::unregisterNetworkCallback)
        listener = null
        scope.cancel()
        running.value = false
        status.value = "Stopped"
        super.onDestroy()
    }

    companion object {
        internal val status = MutableStateFlow("Stopped")
        internal val running = MutableStateFlow(false)
    }
}
