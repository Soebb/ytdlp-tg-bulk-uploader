package com.soebb.localbotapi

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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

class BotApiService : Service() {
    companion object {
        const val ACTION_STATUS = "com.soebb.localbotapi.STATUS"
        const val ACTION_QUERY = "com.soebb.localbotapi.QUERY"
        const val ACTION_STOP = "com.soebb.localbotapi.STOP"
        const val EXTRA_API_ID = "api_id"
        const val EXTRA_API_HASH = "api_hash"
        const val EXTRA_PORT = "port"
        const val EXTRA_BIND_ADDRESS = "bind_address"
        const val EXTRA_WIFI_ONLY = "wifi_only"
        private const val CHANNEL_ID = "local_bot_api_server"
        private const val NOTIFICATION_ID = 2061
        private const val WIFI_REQUEST_TIMEOUT_MS = 30_000
        private const val WIFI_VALIDATION_TIMEOUT_MS = 35_000L
    }

    private data class ServerConfig(
        val apiId: String,
        val apiHash: String,
        val port: Int,
        val bindAddress: String
    )

    @Volatile private var process: Process? = null
    @Volatile private var activeBindAddress = "127.0.0.1"
    @Volatile private var activeNetworkLabel = "Automatic"
    @Volatile private var currentStatus = "Stopped"
    @Volatile private var selectedWifiNetwork: Network? = null
    @Volatile private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var launchClaimed = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wifiValidationTimeout: Runnable? = null
    private val logLines = ArrayDeque<String>()
    private val logLock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopServer(); return START_NOT_STICKY }
            ACTION_QUERY -> { publishStatus(); return START_NOT_STICKY }
        }

        if (process?.isAlive == true) { publishStatus(); return START_STICKY }

        releaseWifiRequest()
        launchClaimed = false
        selectedWifiNetwork = null

        val apiId = intent?.getStringExtra(EXTRA_API_ID).orEmpty()
        val apiHash = intent?.getStringExtra(EXTRA_API_HASH).orEmpty()
        val port = intent?.getIntExtra(EXTRA_PORT, 8081) ?: 8081
        val bindAddress = intent?.getStringExtra(EXTRA_BIND_ADDRESS) ?: "127.0.0.1"
        val wifiOnly = intent?.getBooleanExtra(EXTRA_WIFI_ONLY, false) ?: false
        if (apiId.toLongOrNull() == null || apiHash.isBlank() || port !in 1024..65535 ||
            !bindAddress.matches(Regex("^(127\\.0\\.0\\.1|(?:[0-9]{1,3}\\.){3}[0-9]{1,3})$"))) {
            currentStatus = "Invalid configuration"
            publishStatus()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Starting"))
        currentStatus = if (wifiOnly) "Waiting for Wi-Fi internet" else "Starting"
        publishStatus()

        val config = ServerConfig(apiId, apiHash, port, bindAddress)
        if (wifiOnly) {
            requestWifiAndStart(config, startId)
        } else {
            launchServer(config, networkHandle = 0L, startId = startId)
        }
        return START_STICKY
    }

    private fun requestWifiAndStart(config: ServerConfig, startId: Int) {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                appendLog("Wi-Fi network found; waiting for Android internet validation")
                currentStatus = "Checking Wi-Fi internet"
                publishStatus()
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val isValidated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (!hasInternet || !isValidated) return

                val shouldLaunch = synchronized(this@BotApiService) {
                    if (wifiNetworkCallback !== this || launchClaimed || process?.isAlive == true) {
                        false
                    } else {
                        launchClaimed = true
                        selectedWifiNetwork = network
                        true
                    }
                }
                if (shouldLaunch) {
                    val callbackRef = this
                    mainHandler.post {
                        if (wifiNetworkCallback !== callbackRef || selectedWifiNetwork != network) return@post
                        cancelWifiValidationTimeout()
                        appendLog("Wi-Fi internet validated; binding the native server process to this network")
                        launchServer(config, network.networkHandle, startId)
                    }
                }
            }

            override fun onLost(network: Network) {
                if (selectedWifiNetwork == network) {
                    mainHandler.post { handleSelectedWifiLost(network) }
                }
            }

            override fun onUnavailable() {
                mainHandler.post {
                    failWifiStart(this, startId, "No Wi-Fi network with internet became available")
                }
            }
        }

        wifiNetworkCallback = callback
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        try {
            connectivity.requestNetwork(request, callback, WIFI_REQUEST_TIMEOUT_MS)
        } catch (error: Exception) {
            failWifiStart(callback, startId, "Could not request Wi-Fi network: ${error.message ?: error.javaClass.simpleName}")
            return
        }

        val timeout = Runnable {
            if (wifiNetworkCallback === callback && selectedWifiNetwork == null && !launchClaimed) {
                failWifiStart(callback, startId, "Wi-Fi connected but internet was not validated in time")
            }
        }
        wifiValidationTimeout = timeout
        mainHandler.postDelayed(timeout, WIFI_VALIDATION_TIMEOUT_MS)
    }

    private fun failWifiStart(
        callback: ConnectivityManager.NetworkCallback,
        startId: Int,
        reason: String
    ) {
        if (wifiNetworkCallback !== callback || process?.isAlive == true) return
        releaseWifiRequest()
        appendLog(reason)
        currentStatus = "Wi-Fi unavailable — server not started"
        publishStatus()
        stopForegroundCompat()
        stopSelf(startId)
    }

    private fun handleSelectedWifiLost(network: Network) {
        if (selectedWifiNetwork != network) return
        appendLog("Selected Wi-Fi network was lost. Stopping the server; cellular fallback is disabled.")
        selectedWifiNetwork = null
        val child = process
        process = null
        child?.destroy()
        releaseWifiRequest()
        currentStatus = "Wi-Fi disconnected — server stopped (no cellular fallback)"
        publishStatus()
        stopForegroundCompat()
        stopSelf()
    }

    private fun launchServer(config: ServerConfig, networkHandle: Long, startId: Int) {
        try {
            val nativeDir = applicationInfo.nativeLibraryDir
            val launcher = File(nativeDir, "libnetwork-launcher.so")
            val executable = File(nativeDir, "libtelegram-bot-api.so")
            if (!launcher.isFile || !launcher.canExecute()) {
                throw IllegalStateException("Native network launcher missing or not executable")
            }
            if (!executable.isFile || !executable.canExecute()) {
                throw IllegalStateException("Native server binary missing or not executable in nativeLibraryDir")
            }
            val dataDir = File(filesDir, "bot-api")
            val tempDir = File(dataDir, "tmp")
            if ((!dataDir.exists() && !dataDir.mkdirs()) || (!tempDir.exists() && !tempDir.mkdirs())) {
                throw IllegalStateException("Cannot create private server data directories")
            }

            val command = listOf(
                launcher.absolutePath,
                networkHandle.toString(),
                executable.absolutePath,
                "--api-id=${config.apiId}",
                "--api-hash=${config.apiHash}",
                "--local",
                "--http-ip-address=${config.bindAddress}",
                "--http-port=${config.port}",
                "--dir=${dataDir.absolutePath}",
                "--temp-dir=${tempDir.absolutePath}"
            )
            val child = ProcessBuilder(command).directory(dataDir).redirectErrorStream(true).start()
            process = child
            activeBindAddress = config.bindAddress
            activeNetworkLabel = if (networkHandle == 0L) "Automatic" else "Wi-Fi only"
            currentStatus = "Running"
            appendLog(if (networkHandle == 0L) {
                "Outbound route: Android automatic network selection"
            } else {
                "Outbound route: Wi-Fi only (native process network binding active)"
            })
            publishStatus()

            Thread({ readOutput(child) }, "bot-api-log-reader").apply { isDaemon = true; start() }
            Thread({
                val exitCode = runCatching { child.waitFor() }.getOrNull()
                if (process === child) process = null
                if (currentStatus != "Stopping" && !currentStatus.startsWith("Wi-Fi disconnected")) {
                    currentStatus = "Stopped (exit ${exitCode ?: "unknown"})"
                    appendLog("Server process exited with code ${exitCode ?: "unknown"}")
                    publishStatus()
                    releaseWifiRequest()
                    stopForegroundCompat()
                    stopSelf()
                }
            }, "bot-api-watchdog").apply { isDaemon = true; start() }
        } catch (error: Exception) {
            appendLog("Startup failed: ${error.message ?: error.javaClass.simpleName}")
            currentStatus = "Startup failed"
            publishStatus()
            releaseWifiRequest()
            stopForegroundCompat()
            stopSelf(startId)
        }
    }

    private fun readOutput(child: Process) {
        try {
            BufferedReader(InputStreamReader(child.inputStream)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val safe = line.replace(Regex("/bot[0-9]+:[A-Za-z0-9_-]+"), "/bot<REDACTED>")
                    appendLog(safe)
                    publishStatus()
                }
            }
        } catch (error: Exception) {
            appendLog("Log reader stopped: ${error.javaClass.simpleName}")
        }
    }

    private fun appendLog(line: String) {
        synchronized(logLock) {
            logLines.addLast(line)
            while (logLines.size > 120) logLines.removeFirst()
        }
        val snapshot = synchronized(logLock) { logLines.joinToString("\n") }
        getSharedPreferences("runtime", MODE_PRIVATE).edit().putString("logs", snapshot).apply()
    }

    private fun stopServer() {
        currentStatus = "Stopping"
        publishStatus()
        releaseWifiRequest()
        val child = process
        process = null
        if (child != null) {
            child.destroy()
            Thread({
                try {
                    if (!child.waitFor(5, TimeUnit.SECONDS)) child.destroyForcibly()
                } catch (_: InterruptedException) {
                    child.destroyForcibly()
                }
                currentStatus = "Stopped"
                publishStatus()
                stopForegroundCompat()
                stopSelf()
            }, "bot-api-stop").start()
        } else {
            currentStatus = "Stopped"
            publishStatus()
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun cancelWifiValidationTimeout() {
        wifiValidationTimeout?.let(mainHandler::removeCallbacks)
        wifiValidationTimeout = null
    }

    private fun releaseWifiRequest() {
        cancelWifiValidationTimeout()
        val callback = wifiNetworkCallback
        wifiNetworkCallback = null
        selectedWifiNetwork = null
        if (callback != null) {
            runCatching {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
            }
        }
    }

    private fun publishStatus() {
        val logs = synchronized(logLock) { logLines.joinToString("\n") }
        getSharedPreferences("runtime", MODE_PRIVATE).edit()
            .putString("status", currentStatus).putString("logs", logs).apply()
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName)
            .putExtra("status", currentStatus).putExtra("logs", logs))
        if (currentStatus == "Running") {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, buildNotification("$activeNetworkLabel · $activeBindAddress"))
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Local Bot API server", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val immutable = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        val stopIntent = PendingIntent.getService(this, 1,
            Intent(this, BotApiService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or immutable)
        val openIntent = PendingIntent.getActivity(this, 2,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or immutable)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)
        return builder.setContentTitle("Local Bot API").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .setOngoing(true).build()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
    }

    override fun onDestroy() {
        releaseWifiRequest()
        process?.let { runCatching { it.destroy() } }
        process = null
        super.onDestroy()
    }
}
