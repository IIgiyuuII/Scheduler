package com.example.schedule.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Наблюдает за наличием сети. Приложение работает без интернета, поэтому это нужно только
 * для понятного сообщения в авиарежиме (C6), а не для загрузки данных.
 */
@Composable
fun rememberIsOnline(): Boolean {
    val context = LocalContext.current.applicationContext
    var online by remember { mutableStateOf(isOnline(context)) }

    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // registerDefaultNetworkCallback может прислать onLost раньше, чем activeNetwork
        // перестанет возвращать старую сеть. Поэтому храним доступные сети сами.
        val availableNetworks = mutableSetOf<Network>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                availableNetworks += network
                online = true
            }

            override fun onLost(network: Network) {
                availableNetworks -= network
                online = availableNetworks.isNotEmpty()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    availableNetworks += network
                } else {
                    availableNetworks -= network
                }
                online = availableNetworks.isNotEmpty()
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        } catch (e: RuntimeException) {
            online = false
            Log.w("NetworkStatus", "Не удалось подписаться на состояние сети", e)
        }
        onDispose {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }
    return online
}

/**
 * Отдельно следит за системным флагом авиарежима. Это нужно, потому что при авиарежиме
 * Wi-Fi может остаться включённым, и одной проверки connectivity недостаточно.
 */
@Composable
fun rememberAirplaneMode(): Boolean {
    val context = LocalContext.current.applicationContext
    var airplaneMode by remember { mutableStateOf(isAirplaneMode(context)) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                airplaneMode = isAirplaneMode(ctx)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED),
            // Системные broadcast-ы нужно принимать с флагом EXPORTED, иначе часть из них
            // может не дойти (см. документацию Android по context-registered receivers).
            ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return airplaneMode
}

private fun isAirplaneMode(context: Context): Boolean =
    Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

private fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val network = cm.activeNetwork ?: return false
    val capabilities = cm.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
