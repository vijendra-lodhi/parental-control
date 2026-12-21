package com.pocketnas

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var profileName: Button
    private lateinit var avatar: android.widget.ImageButton
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }
    private val profileListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Profile.VERSION) renderProfile()
    }
    private val picker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val owner = prefs.getString(KEY_USERNAME, null)
            kotlin.concurrent.thread {
                try {
                    val image = contentResolver.loadThumbnail(uri, android.util.Size(256, 256), null)
                    val photo = Profile.encode(image)
                    synchronized(Profile) {
                        if (prefs.getString(KEY_USERNAME, null) == owner)
                            Profile.update(prefs, org.json.JSONObject().put("photo", photo))
                    }
                } catch (_: Exception) {
                    runOnUiThread { Toast.makeText(this, "Could not save photo", Toast.LENGTH_SHORT).show() }
                }
            }
        }
    }

    private fun renderProfile() {
        profileName.text = Profile.name(prefs)
        val photo = Profile.photo(prefs)
        if (photo.isEmpty()) avatar.setImageResource(android.R.drawable.ic_menu_camera)
        else avatar.setImageBitmap(Profile.decode(photo))
    }

    private lateinit var connection: TextView
    private lateinit var storageBtn: Button
    private lateinit var batteryBtn: Button
    private lateinit var notifAccessBtn: Button
    private lateinit var autoStartSwitch: Switch
    private lateinit var nightSyncSwitch: Switch
    private lateinit var allowRemoteSwitch: Switch
    private lateinit var userInput: EditText
    private lateinit var passInput: EditText
    private lateinit var toggleBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!prefs.contains(KEY_AUTO_START)) {
            prefs.edit().putBoolean(KEY_AUTO_START, true).apply()
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#000000"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(52, 72, 52, 64)
        }

        val title = TextView(this).apply {
            text = "PocketNAS Server"
            textSize = 26f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 28)
        }

        storageBtn = Button(this).apply {
            setOnClickListener { requestStorageAccess() }
        }

        batteryBtn = Button(this).apply {
            setOnClickListener { requestBatteryExemption() }
        }

        notifAccessBtn = Button(this).apply {
            setOnClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Share notification previews?")
                    .setMessage("Everyone signed in to this server can read the latest 100 notification previews, including private messages. Leave this off for a shared family login.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Settings") { _, _ -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    .show()
            }
        }

        autoStartSwitch = Switch(this).apply {
            text = "Auto-start after reboot"
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(KEY_AUTO_START, true)
            setPadding(0, 28, 0, 14)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(KEY_AUTO_START, checked).apply()
            }
        }

        nightSyncSwitch = Switch(this).apply {
            text = "Background sync only 11 PM – 2 AM"
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(KEY_NIGHT_WINDOW_ONLY, true)
            setPadding(0, 6, 0, 14)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(KEY_NIGHT_WINDOW_ONLY, checked).apply()
            }
        }

        allowRemoteSwitch = Switch(this).apply {
            text = "Allow internet / static IP access"
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(KEY_ALLOW_REMOTE, true)
            setPadding(0, 6, 0, 20)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(KEY_ALLOW_REMOTE, checked).apply()
            }
        }

        val userLabel = TextView(this).apply {
            text = "Username"
            textSize = 13f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 10, 0, 4)
        }

        userInput = EditText(this).apply {
            hint = "Enter username"
            setText(prefs.getString(KEY_USERNAME, "vijendra"))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            inputType = InputType.TYPE_CLASS_TEXT
        }

        val passLabel = TextView(this).apply {
            text = "Password"
            textSize = 13f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 12, 0, 4)
        }

        passInput = EditText(this).apply {
            hint = "Enter password"
            setText(prefs.getString(KEY_FAMILY_PIN, "")?.takeUnless { it == "1234" })
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val saveCredsBtn = Button(this).apply {
            text = "Save Credentials"
            setOnClickListener {
                val u = userInput.text.toString().trim()
                val p = passInput.text.toString().trim()
                if (u.isEmpty() || p.length < 8 || p == "12345678") {
                    Toast.makeText(this@MainActivity, "Choose a username and unique password (8+ characters)", Toast.LENGTH_SHORT).show()
                } else {
                    synchronized(Profile) {
                        val edit = prefs.edit().putBoolean("server_enabled", ServerService.shouldRun(this@MainActivity))
                        if (u != prefs.getString(KEY_USERNAME, "vijendra")) Profile.reset(prefs, edit)
                        edit.putString(KEY_USERNAME, u).putString(KEY_FAMILY_PIN, p).apply()
                        // A stopped server can still have persistent sessions on disk.
                        prefs.edit().remove("active_sessions_json").remove("active_sessions").apply()
                        ServerService.credentialsChanged()
                    }
                    Toast.makeText(this@MainActivity, "Credentials saved", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val spacer = TextView(this).apply { setPadding(0, 24, 0, 0) }

        toggleBtn = Button(this).apply {
            setOnClickListener { toggleServer() }
        }

        root.addView(title)
        root.addView(Button(this).apply {
            isAllCaps = false
            text = "Network name · ${ServerService.discoveryName(context)}"
            setOnClickListener {
                val field = EditText(context).apply {
                    setSingleLine()
                    setText(ServerService.discoveryName(context))
                    selectAll()
                }
                val box = androidx.appcompat.app.AlertDialog.Builder(context)
                    .setTitle("Server name")
                    .setMessage("Visible to nearby devices on this network. Choose a different name for each server.")
                    .setView(field).setNegativeButton("Cancel", null).setPositiveButton("Save", null).show()
                box.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    val name = field.text.toString().trim()
                    if (name.isEmpty() || name.toByteArray().size > 44 || name.any { it.isISOControl() }) {
                        field.error = "Enter a short name (up to 44 UTF-8 bytes)"
                    } else {
                        ServerService.rename(context, name)
                        text = "Network name · $name"
                        box.dismiss()
                    }
                }
            }
        })
        root.addView(storageBtn)
        root.addView(batteryBtn)
        root.addView(notifAccessBtn)
        root.addView(autoStartSwitch)
        root.addView(nightSyncSwitch)
        root.addView(allowRemoteSwitch)
        root.addView(userLabel)
        root.addView(userInput)
        root.addView(passLabel)
        root.addView(passInput)
        root.addView(saveCredsBtn)
        root.addView(spacer)
        val checklistTitle = TextView(this).apply {
            text = "One-Time System Settings"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, 32, 0, 8)
        }

        val checklist = TextView(this).apply {
            text = "• Turn OFF 'Pause app activity if unused'\n" +
                "• Battery: Unrestricted + Auto-start ON\n" +
                "• Keep your screen lock. After a restart Android may require one unlock before sharing files.\n" +
                "• Reserve this phone’s address on your router. Use trusted Wi-Fi only. HTTP is unencrypted.\n" +
                "• Use a charge limit if available. Stop Server stays off after reboot."
            textSize = 12.5f
            setTextColor(Color.parseColor("#9CA3AF"))
            setLineSpacing(6f, 1.1f)
        }

        root.addView(toggleBtn)
        connection = TextView(this).apply {
            setTextIsSelectable(true)
            setTextColor(Color.LTGRAY)
            textSize = 15f
            setPadding(0, 18, 0, 8)
        }
        root.addView(connection)
        root.addView(Button(this).apply {
            text = "Hide app"
            setOnClickListener {
                Toast.makeText(context, "Reopen PocketNAS from the launcher or the server notification", Toast.LENGTH_LONG).show()
                moveTaskToBack(true)
            }
        })
        root.addView(TextView(this).apply {
            text = "Shared profile · Tap photo or name to edit"
            setPadding(0, 24, 0, 8)
        })
        val side = (56 * resources.displayMetrics.density).toInt()
        avatar = android.widget.ImageButton(this).apply {
            contentDescription = "Change shared photo"
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            setOnClickListener { picker.launch("image/*") }
        }
        profileName = Button(this).apply {
            isAllCaps = false
            setOnClickListener {
                val field = EditText(this@MainActivity).apply {
                    setSingleLine()
                    setText(Profile.name(prefs))
                    selectAll()
                }
                androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Shared display name").setView(field)
                    .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                        runCatching { Profile.update(prefs, org.json.JSONObject().put("displayName", field.text.toString())) }
                            .onFailure { Toast.makeText(context, "Use 1–64 characters", Toast.LENGTH_SHORT).show() }
                    }.show()
            }
        }
        root.addView(LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(avatar, side, side)
            addView(profileName, LinearLayout.LayoutParams(0, -2, 1f))
        })
        root.addView(checklistTitle)
        root.addView(checklist)

        root.addView(Button(this).apply {
            text = "Open app settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        scroll.addView(root)
        setContentView(scroll)

        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(profileListener)
        renderProfile()
        refreshUi()
        updater.run()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(profileListener)
        toggleBtn.removeCallbacks(updater)
        super.onPause()
    }

    private val updater = object : Runnable {
        override fun run() {
            toggleBtn.text = if (ServerService.isRunning) "Stop Server" else "Start Server"
            connection.text = when {
                !ServerService.isRunning -> ""
                !ServerService.listening -> "Waiting for port 8080 · retrying automatically"
                else -> {
                    val addresses = runCatching {
                        java.net.NetworkInterface.getNetworkInterfaces().toList()
                            .sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("ap") }
                            .flatMap { it.inetAddresses.toList() }
                            .filterIsInstance<java.net.Inet4Address>()
                            .filter { it.isSiteLocalAddress || it.isLinkLocalAddress }
                            .map { "http://${it.hostAddress}:${ServerService.PORT}" }.distinct()
                    }.getOrDefault(emptyList())
                    val allowRemote = prefs.getBoolean(KEY_ALLOW_REMOTE, true)
                    val remoteNote = if (allowRemote) "\nInternet / static IP: forward TCP port ${ServerService.PORT} to this phone" else ""
                    if (addresses.isEmpty()) "Listening · connect to Wi-Fi or a hotspot$remoteNote"
                    else addresses.joinToString("\n", "Client address\n", remoteNote)
                }
            }
            toggleBtn.postDelayed(this, 2500)
        }
    }

    private fun refreshUi() {
        val storageOk = storageGranted(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)

        storageBtn.text = if (storageOk) "1. All Files Access: OK" else "1. Grant All Files Access"
        batteryBtn.text = if (batteryOk) "2. Battery Exemption: OK" else "2. Disable Battery Optimization"
        val enabledListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        val notifOk = enabledListeners.contains(packageName)
        notifAccessBtn.text = if (notifOk) "3. Notification Access: OK" else "3. Notification Access (optional)"

        toggleBtn.text = if (ServerService.isRunning) "Stop Server" else "Start Server"
    }

    private fun toggleServer() {
        if (ServerService.isRunning) {
            ServerService.stop(this)
        } else {
            val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            val password = prefs.getString(KEY_FAMILY_PIN, null)
            if (password.isNullOrBlank() || password == "1234" || password != passInput.text.toString().trim() ||
                prefs.getString(KEY_USERNAME, "vijendra") != userInput.text.toString().trim()) {
                Toast.makeText(this, "Save your username and password first", Toast.LENGTH_LONG).show()
                return
            }
            prefs.edit().putBoolean("server_enabled", true).apply()
            ServerService.start(this)
        }
        toggleBtn.postDelayed({ refreshUi() }, 300)
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                101
            )
        }
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }

    companion object {
        fun storageGranted(context: Context) = if (Build.VERSION.SDK_INT >= 30)
            Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

        const val PREFS_NAME = "pocketnas_prefs"
        const val KEY_AUTO_START = "auto_start"
        const val KEY_NIGHT_WINDOW_ONLY = "night_window_only"
        const val KEY_ALLOW_REMOTE = "allow_remote"
        const val KEY_USERNAME = "server_username"
        const val KEY_FAMILY_PIN = "family_pin"
    }
}
