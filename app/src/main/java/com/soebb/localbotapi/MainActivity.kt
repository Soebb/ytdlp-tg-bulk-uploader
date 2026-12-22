package com.soebb.localbotapi

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

class MainActivity : Activity() {
    private val bindLocalId = 1001
    private val bindWifiId = 1002
    private val outboundAutoId = 2001
    private val outboundWifiId = 2002
    private lateinit var apiIdInput: EditText
    private lateinit var apiHashInput: EditText
    private lateinit var portInput: EditText
    private lateinit var botTokenInput: EditText
    private lateinit var destinationChannelInput: EditText
    private lateinit var bulkPanel: BulkUploadPanel
    private lateinit var statusText: TextView
    private lateinit var endpointText: TextView
    private lateinit var bindModeGroup: RadioGroup
    private lateinit var outboundNetworkGroup: RadioGroup
    private lateinit var getMeResultText: TextView
    private lateinit var getMeButton: Button
    private lateinit var logsText: TextView
    private lateinit var ytDlpUpdateRow: LinearLayout
    private lateinit var ytDlpUpdateText: TextView
    private lateinit var ytDlpUpdateButton: Button

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BotApiService.ACTION_STATUS) {
                renderStatus(intent.getStringExtra("status") ?: "Unknown", intent.getStringExtra("logs") ?: "")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        val secrets = SecretStore(this)
        apiIdInput.setText(runCatching { secrets.apiId() }.getOrDefault(""))
        apiHashInput.setText(runCatching { secrets.apiHash() }.getOrDefault(""))
        botTokenInput.setText(runCatching { secrets.botToken() }.getOrDefault(""))
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        portInput.setText(settings.getInt("port", 8081).toString())
        bindModeGroup.check(if (settings.getBoolean("wifi_bind", false)) bindWifiId else bindLocalId)
        outboundNetworkGroup.check(if (settings.getBoolean("wifi_only", false)) outboundWifiId else outboundAutoId)
        updateEndpointPreview()
        renderStatus(
            getSharedPreferences("runtime", MODE_PRIVATE).getString("status", "Stopped") ?: "Stopped",
            getSharedPreferences("runtime", MODE_PRIVATE).getString("logs", "") ?: ""
        )
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(receiver, IntentFilter(BotApiService.ACTION_STATUS))
        startService(Intent(this, BotApiService::class.java).setAction(BotApiService.ACTION_QUERY))
    }

    override fun onStop() {
        runCatching { unregisterReceiver(receiver) }
        super.onStop()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(16))
            setBackgroundColor(0xFFF5F7FA.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        content.addView(TextView(this).apply {
            text = "YTDLP TG Uploader"
            textSize = 26f
            setTextColor(0xFF17212B.toInt())
            gravity = Gravity.CENTER_VERTICAL
        })
        content.addView(TextView(this).apply {
            text = "Official Telegram Bot API server · on-device"
            textSize = 13f
            setTextColor(0xFF657786.toInt())
            setPadding(0, dp(4), 0, dp(20))
        })
        ytDlpUpdateRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0xFFE8F1FF.toInt())
            visibility = View.GONE
        }
        ytDlpUpdateText = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF174A8B.toInt())
        }
        ytDlpUpdateRow.addView(ytDlpUpdateText)
        ytDlpUpdateButton = Button(this).apply {
            text = "Install update"
            setOnClickListener { bulkPanel.installYtDlpUpdate() }
        }
        ytDlpUpdateRow.addView(ytDlpUpdateButton, LinearLayout.LayoutParams(-1, dp(42)).apply {
            topMargin = dp(6)
        })
        content.addView(ytDlpUpdateRow, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        statusText = TextView(this).apply {
            textSize = 17f
            setTextColor(0xFF137A45.toInt())
            setPadding(0, dp(8), 0, dp(4))
        }
        content.addView(statusText)
        endpointText = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFF2457A7.toInt())
            setPadding(0, 0, 0, dp(12))
        }
        content.addView(endpointText)

        content.addView(label("Server network access"))
        bindModeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(RadioButton(this@MainActivity).apply {
                id = bindLocalId
                text = "Local only (127.0.0.1) — recommended"
            })
            addView(RadioButton(this@MainActivity).apply {
                id = bindWifiId
                text = "Wi-Fi / LAN — allow other devices on this Wi-Fi"
            })
            setOnCheckedChangeListener { _, _ -> updateEndpointPreview() }
        }
        content.addView(bindModeGroup)
        content.addView(TextView(this).apply {
            text = "Wi-Fi/LAN mode controls incoming connections only. It exposes the unauthenticated HTTP Bot API to reachable devices on this Wi-Fi. Use only on a trusted network. The server binds to the phone's Wi-Fi IPv4 address, never 0.0.0.0. Stop and restart the server after changing this mode."
            textSize = 12f
            setTextColor(0xFF9A4D00.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(0xFFFFF1D6.toInt())
        })

        content.addView(label("Outbound internet route"))
        outboundNetworkGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(RadioButton(this@MainActivity).apply {
                id = outboundAutoId
                text = "Automatic — Android chooses the network (default)"
            })
            addView(RadioButton(this@MainActivity).apply {
                id = outboundWifiId
                text = "Wi-Fi only — never fall back to mobile data"
            })
        }
        content.addView(outboundNetworkGroup)
        content.addView(TextView(this).apply {
            text = "Wi-Fi only applies to the native Telegram server process, not just this app's test button. The app waits for a Wi-Fi network with validated internet before starting. If that Wi-Fi network is lost, the server is stopped; it will not switch its traffic to cellular. This setting is independent of the incoming Local-only / Wi-Fi-LAN option above. Selecting the Wi-Fi network directly may bypass an active VPN."
            textSize = 12f
            setTextColor(0xFF9A4D00.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(0xFFFFF1D6.toInt())
        })

        content.addView(label("Telegram API ID"))
        apiIdInput = field("Numeric API ID", false).also(content::addView)
        content.addView(label("Telegram API Hash"))
        apiHashInput = field("API Hash", true).also(content::addView)
        content.addView(label("HTTP port"))
        portInput = field("8081", false).also(content::addView)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(18), 0, dp(12))
        }
        buttons.addView(Button(this).apply {
            text = "Start server"
            setOnClickListener { startServer() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(8) })
        buttons.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener { stopServer() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        content.addView(buttons)

        content.addView(label("Test Bot API · getMe"))
        botTokenInput = field("Bot Token from BotFather", true).also(content::addView)
        getMeButton = Button(this).apply {
            text = "Test getMe"
            setOnClickListener { testGetMe() }
        }
        content.addView(getMeButton, LinearLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
        getMeResultText = TextView(this).apply {
            text = "Enter your bot token and start the server to test the connection."
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFF334155.toInt())
            setBackgroundColor(0xFFE8EEF5.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        content.addView(getMeResultText, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(label("Destination channel"))
        destinationChannelInput = field("Channel @username or -100… ID", false).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            textDirection = View.TEXT_DIRECTION_LTR
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
        }.also(content::addView)
        destinationChannelInput.setText(getSharedPreferences("settings", MODE_PRIVATE).getString("destination_chat", "") ?: "")

        bulkPanel = BulkUploadPanel(
            this,
            { botTokenInput.text.toString() },
            { destinationChannelInput.text.toString() },
            { localApiBaseUrl() },
            ::renderYtDlpUpdate
        )
        content.addView(bulkPanel, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(label("Server log"))
        logsText = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFE2E8F0.toInt())
            setBackgroundColor(0xFF17212B.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minHeight = dp(160)
            text = "Waiting for server…"
        }
        content.addView(logsText, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
    }

    private fun label(value: String) = TextView(this).apply {
        text = value
        textSize = 13f
        setTextColor(0xFF475569.toInt())
        setPadding(0, dp(10), 0, dp(5))
    }

    private fun field(hintValue: String, secret: Boolean) = EditText(this).apply {
        hint = hintValue
        textSize = 15f
        setSingleLine(true)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = if (secret) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        else android.text.InputType.TYPE_CLASS_NUMBER
        textDirection = View.TEXT_DIRECTION_LTR
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
        setBackgroundColor(0xFFFFFFFF.toInt())
    }

    private fun updateEndpointPreview() {
        val port = portInput.text.toString().toIntOrNull() ?: 8081
        val wifiMode = ::bindModeGroup.isInitialized && bindModeGroup.checkedRadioButtonId == bindWifiId
        endpointText.text = if (wifiMode) {
            val address = findWifiIpv4Address()
            if (address != null) "Wi-Fi endpoint: http://$address:$port"
            else "Wi-Fi endpoint: unavailable — connect to Wi-Fi before starting"
        } else {
            "Local endpoint: http://127.0.0.1:$port"
        }
    }

    private fun findWifiIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val network = interfaces.nextElement()
                if (!network.isUp || network.isLoopback || !network.name.startsWith("wlan", ignoreCase = true)) continue
                val addresses = network.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress &&
                        !address.isLinkLocalAddress && address.isSiteLocalAddress) {
                        return address.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun startServer() {
        val apiId = apiIdInput.text.toString().trim()
        val apiHash = apiHashInput.text.toString().trim()
        val port = portInput.text.toString().toIntOrNull()
        if (apiId.toLongOrNull() == null || apiHash.isBlank() || port == null || port !in 1024..65535) {
            renderStatus("Configuration error: enter API ID, API Hash and a port from 1024 to 65535", "")
            return
        }
        val wifiMode = bindModeGroup.checkedRadioButtonId == bindWifiId
        val bindAddress = if (wifiMode) findWifiIpv4Address() else "127.0.0.1"
        if (bindAddress == null) {
            renderStatus("Wi-Fi unavailable: connect to Wi-Fi and try again", "")
            return
        }
        val wifiOnly = outboundNetworkGroup.checkedRadioButtonId == outboundWifiId

        SecretStore(this).save(apiId, apiHash)
        getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putInt("port", port)
            .putBoolean("wifi_bind", wifiMode)
            .putBoolean("wifi_only", wifiOnly)
            .apply()
        val intent = Intent(this, BotApiService::class.java).apply {
            putExtra(BotApiService.EXTRA_API_ID, apiId)
            putExtra(BotApiService.EXTRA_API_HASH, apiHash)
            putExtra(BotApiService.EXTRA_PORT, port)
            putExtra(BotApiService.EXTRA_BIND_ADDRESS, bindAddress)
            putExtra(BotApiService.EXTRA_WIFI_ONLY, wifiOnly)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun testGetMe() {
        val token = botTokenInput.text.toString().trim()
        val port = portInput.text.toString().toIntOrNull()
        if (token.isBlank()) {
            getMeResultText.text = "Enter your bot token first."
            return
        }
        if (port == null || port !in 1024..65535) {
            getMeResultText.text = "Invalid HTTP port. Use a port from 1024 to 65535."
            return
        }
        val wifiMode = bindModeGroup.checkedRadioButtonId == bindWifiId
        val apiHost = if (wifiMode) findWifiIpv4Address() else "127.0.0.1"
        if (apiHost == null) {
            getMeResultText.text = "Wi-Fi IPv4 address unavailable. Connect to Wi-Fi and try again."
            return
        }

        getMeButton.isEnabled = false
        getMeResultText.text = "Connecting to Local Bot API…"
        Thread({
            var connection: HttpURLConnection? = null
            val result = try {
                connection = (URL("http://$apiHost:$port/bot$token/getMe").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 10000
                    useCaches = false
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText().take(16000) }.orEmpty()
                "HTTP $code\n$body"
            } catch (error: Exception) {
                "Connection failed: ${error.message ?: error.javaClass.simpleName}\nMake sure the server is running and the port is correct."
            } finally {
                connection?.disconnect()
            }
            runOnUiThread {
                getMeResultText.text = result
                getMeButton.isEnabled = true
            }
        }, "local-bot-api-get-me").start()
    }

    private fun localApiBaseUrl(): String {
        val port = portInput.text.toString().toIntOrNull() ?: 8081
        val wifiMode = bindModeGroup.checkedRadioButtonId == bindWifiId
        val host = if (wifiMode) findWifiIpv4Address() ?: "127.0.0.1" else "127.0.0.1"
        return "http://$host:$port"
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::bulkPanel.isInitialized) bulkPanel.onActivityResult(requestCode, resultCode, data)
    }

    override fun onPause() {
        runCatching { SecretStore(this).saveBotToken(botTokenInput.text.toString().trim()) }
        runCatching {
            getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putString("destination_chat", destinationChannelInput.text.toString().trim())
                .apply()
        }
        super.onPause()
    }

    private fun stopServer() {
        startService(Intent(this, BotApiService::class.java).setAction(BotApiService.ACTION_STOP))
    }

    private fun renderYtDlpUpdate(message: String, canInstall: Boolean) {
        ytDlpUpdateRow.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        ytDlpUpdateText.text = message
        ytDlpUpdateButton.visibility = if (canInstall) View.VISIBLE else View.GONE
        ytDlpUpdateButton.isEnabled = canInstall
    }

    private fun renderStatus(status: String, logs: String) {
        statusText.text = "Status: $status"
        logsText.text = logs.ifBlank { "No server output yet." }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
