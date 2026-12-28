package com.example.android_logininternet.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.example.android_logininternet.MainActivity
import com.example.android_logininternet.R
import com.example.android_logininternet.data.SettingsRepository
import com.example.android_logininternet.util.EventLog
import com.example.android_logininternet.wifi.WifiNetworks
import com.example.android_logininternet.wifi.WifiSsidReader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class CampusLoginService : Service() {
    companion object {
        private const val CHANNEL = "campus_auto_login"
        private const val ALERT_CHANNEL = "campus_login_attention"
        private const val NOTIFICATION_ID = 1
        private const val ALERT_ID = 2
        private const val STOP = "stop_campus_auto_login"
        private const val MINUTE = 60_000L
        private val runningState = MutableStateFlow(false)
        val running = runningState.asStateFlow()
        private val statusState = MutableStateFlow("")
        val status = statusState.asStateFlow()
        private var appVisible = false
        private var active: CampusLoginService? = null

        fun setAppVisible(visible: Boolean) {
            appVisible = visible
            active?.onVisibilityChanged()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val settings by lazy { SettingsRepository(this) }
    private val check = Runnable { checkNetwork() }
    private var portal: BackgroundPortal? = null
    private var campusNetwork: Network? = null
    private var campusSsid: String? = null
    private var unvalidatedSince: Long? = null
    private var alertSent = false
    private var nextAttempt = 0L
    private var retryDelay = 2 * MINUTE
    private var lastMessage: String? = null

    private val wifiNetworks = linkedMapOf<Network, NetworkCapabilities>()
    private val wifiCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                updateNetwork(network, capabilities)

            override fun onLost(network: Network) = removeNetwork(network)
        }
    } else {
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                updateNetwork(network, capabilities)

            override fun onLost(network: Network) = removeNetwork(network)
        }
    }

    private fun updateNetwork(network: Network, capabilities: NetworkCapabilities) {
        wifiNetworks[network] = capabilities
        checkNetwork()
    }

    private fun removeNetwork(network: Network) {
        wifiNetworks.remove(network)
        if (campusNetwork == network) resetNetwork(null, null)
        checkNetwork()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (active === this) return START_NOT_STICKY
        val started = runCatching {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "校园网后台自动登录", NotificationManager.IMPORTANCE_LOW)
            )
            notifications.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL, "校园网认证提醒", NotificationManager.IMPORTANCE_DEFAULT)
            )
            startForeground(NOTIFICATION_ID, notification("正在启动 Wi-Fi 监听"))
            connectivity.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                wifiCallback,
                handler
            )
        }
        if (started.isFailure) {
            statusState.value = "后台监听启动失败，请检查精确定位权限和系统定位"
            EventLog.add("后台", "监听启动失败")
            stopSelf()
            return START_NOT_STICKY
        }
        active = this
        runningState.value = true
        onVisibilityChanged()
        return START_NOT_STICKY
    }

    private fun onVisibilityChanged() {
        handler.removeCallbacks(check)
        if (appVisible) {
            if (portal != null || lastMessage == null) show("应用退到后台后开始检查校园 Wi-Fi")
            closePortal()
        } else {
            handler.postDelayed(check, 1500)
        }
    }

    private fun checkNetwork() {
        handler.removeCallbacks(check)
        if (active !== this || appVisible) return
        // 补查 SSID 可见性变化和重试时间，Wi-Fi 变化则由系统回调直接触发。
        handler.postDelayed(check, MINUTE)
        val captive = NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL
        val candidates = wifiNetworks.entries.sortedByDescending { it.value.hasCapability(captive) }
        var ssidHidden = false
        var selectedSsid: String? = null
        val selected = candidates.firstOrNull { (network, caps) ->
            val callbackSsid = WifiNetworks.normalizeSsid((caps.transportInfo as? WifiInfo)?.ssid)
            // 仅在系统当前 Wi-Fi 与唯一候选一致时，才使用旧的全局 SSID 来源。
            val ssid = callbackSsid ?: if (candidates.size == 1 && WifiNetworks.wifiNetwork(this) == network) {
                WifiNetworks.readSsid(this)
            } else null
            ssidHidden = ssidHidden || ssid == null
            if (ssid in WifiSsidReader.CAMPUS_SSIDS) {
                selectedSsid = ssid
                true
            } else false
        }
        if (selected == null) {
            closePortal()
            if (ssidHidden) {
                show("无法识别 Wi-Fi 名称，请检查精确定位权限和系统定位")
                if (candidates.any { it.value.hasCapability(captive) }) {
                    remind("Wi-Fi 需要认证，但名称不可见。请检查定位设置或使用系统登录页。")
                }
            } else {
                show("等待连接 XTU-STUDENT 或 XTU-FREE")
            }
            return
        }
        val (wifi, capabilities) = selected
        val ssid = selectedSsid
        if (campusNetwork != wifi || campusSsid != ssid) resetNetwork(wifi, ssid)
        if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            closePortal()
            unvalidatedSince = null
            retryDelay = 2 * MINUTE
            nextAttempt = 0
            clearReminder()
            show("$ssid 已联网，正在监听")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (portal != null) return
        if (now < nextAttempt) {
            handler.removeCallbacks(check)
            handler.postDelayed(check, minOf(nextAttempt - now, MINUTE))
            return
        }
        val captiveDetected = capabilities.hasCapability(captive)
        val unvalidatedStart = unvalidatedSince ?: now.also { unvalidatedSince = it }
        val probeWait = 8_000L - (now - unvalidatedStart)
        if (!captiveDetected && probeWait > 0) {
            show("已连接 $ssid，等待系统确认是否需要认证")
            handler.removeCallbacks(check)
            handler.postDelayed(check, probeWait)
            return
        }
        val account = settings.account
        val password = settings.password
        if (account.isBlank() || password.isBlank()) {
            show("请先在应用设置中填写学号和密码")
            remind("请先在应用设置中填写学号和密码，或使用系统登录页。")
            return
        }
        if (!WifiNetworks.bind(this, wifi)) {
            retry("无法切换到校园 Wi-Fi")
            return
        }
        show(if (captiveDetected) "$ssid 需要认证，正在后台登录" else "$ssid 尚未联网，正在检查校园门户")
        val result = runCatching {
            BackgroundPortal(this, handler, account, password, ::onPortalResult).also {
                portal = it
                it.start()
            }
        }
        if (result.isFailure) {
            if (portal == null) WifiNetworks.unbind(this) else closePortal()
            retry("认证页启动失败")
        }
    }

    private fun onPortalResult(result: BackgroundPortal.Result) {
        closePortal()
        when (result) {
            BackgroundPortal.Result.SUCCESS -> {
                clearReminder()
                retryDelay = 2 * MINUTE
                nextAttempt = SystemClock.elapsedRealtime() + 15 * MINUTE
                show("校园网认证成功，正在监听")
            }
            BackgroundPortal.Result.OFF_HOURS -> {
                nextAttempt = SystemClock.elapsedRealtime() + 15 * MINUTE
                show("当前不在认证时段，约 15 分钟后再检查")
                remind("校园门户提示当前不在认证时段，稍后会自动检查。")
            }
            BackgroundPortal.Result.FAILED -> retry("本轮认证未完成")
        }
    }

    private fun retry(message: String) {
        nextAttempt = SystemClock.elapsedRealtime() + retryDelay
        show("$message，约 ${retryDelay / MINUTE} 分钟后再试")
        remind("$message。如需立即联网，点此打开应用并手动登录。")
        retryDelay = (retryDelay * 2).coerceAtMost(15 * MINUTE)
    }

    private fun resetNetwork(network: Network?, ssid: String?) {
        closePortal()
        campusNetwork = network
        campusSsid = ssid
        unvalidatedSince = null
        nextAttempt = 0
        retryDelay = 2 * MINUTE
        clearReminder()
    }

    private fun closePortal() {
        val current = portal ?: return
        portal = null
        try {
            current.close()
        } finally {
            WifiNetworks.unbind(this)
        }
    }

    private fun show(message: String) {
        if (message == lastMessage) return
        lastMessage = message
        statusState.value = message
        notifications.notify(NOTIFICATION_ID, notification(message))
        EventLog.add("后台", message)
    }

    private fun openAppIntent(): PendingIntent {
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val openApp = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(this, 0, openApp, pendingFlags)
    }

    private fun remind(message: String) {
        if (alertSent) return
        alertSent = true
        notifications.notify(
            ALERT_ID,
            Notification.Builder(this, ALERT_CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("校园网需要处理")
                .setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setContentIntent(openAppIntent())
                .setAutoCancel(true)
                .build()
        )
    }

    private fun clearReminder() {
        if (!alertSent) return
        alertSent = false
        notifications.cancel(ALERT_ID)
    }

    private fun notification(message: String): Notification {
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CampusLoginService::class.java).setAction(STOP), pendingFlags
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("校园网后台自动登录")
            .setContentText(message)
            .setContentIntent(openAppIntent())
            .addAction(Notification.Action.Builder(null, "停止监听", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        if (active === this) {
            active = null
            runningState.value = false
            statusState.value = ""
            connectivity.unregisterNetworkCallback(wifiCallback)
        }
        handler.removeCallbacks(check)
        closePortal()
        clearReminder()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
