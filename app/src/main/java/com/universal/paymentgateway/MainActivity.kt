package com.universal.paymentgateway

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlin.random.Random
import java.util.Locale
class MainActivity : AppCompatActivity() {

    private lateinit var tvPermissionStatus: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var tvServiceStatus: TextView
    private lateinit var tvCurrentCounter: TextView
    private lateinit var tvPendingCount: TextView

    private lateinit var etCounterId: EditText
    private lateinit var etSupabaseUrl: EditText
    private lateinit var etSupabaseKey: EditText

    private lateinit var btnRequestPermissions: MaterialButton
    private lateinit var btnBatteryOptimization: MaterialButton
    private lateinit var btnSaveAndStart: MaterialButton
    private lateinit var btnStopService: MaterialButton
    private lateinit var btnSyncNow: MaterialButton
    private lateinit var btnTestDummySms: MaterialButton

    private lateinit var rvSmsLogs: RecyclerView
    private lateinit var tvEmptyLogs: TextView
    private lateinit var logAdapter: SmsLogAdapter

    private var dummyCounter = 0

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionUi()
    }

    private val uiUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshDashboardUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupRecyclerView()
        loadSavedSettings()
        setupClickListeners()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(SupabaseSyncManager.ACTION_GATEWAY_UPDATED)
        ContextCompat.registerReceiver(
            this,
            uiUpdateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        updatePermissionUi()
        refreshDashboardUi()
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(uiUpdateReceiver)
        } catch (_: Exception) {
        }
    }

    private fun bindViews() {
        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        tvCurrentCounter = findViewById(R.id.tvCurrentCounter)
        tvPendingCount = findViewById(R.id.tvPendingCount)

        etCounterId = findViewById(R.id.etCounterId)
        etSupabaseUrl = findViewById(R.id.etSupabaseUrl)
        etSupabaseKey = findViewById(R.id.etSupabaseKey)

        btnRequestPermissions = findViewById(R.id.btnRequestPermissions)
        btnBatteryOptimization = findViewById(R.id.btnBatteryOptimization)
        btnSaveAndStart = findViewById(R.id.btnSaveAndStart)
        btnStopService = findViewById(R.id.btnStopService)
        btnSyncNow = findViewById(R.id.btnSyncNow)
        btnTestDummySms = findViewById(R.id.btnTestDummySms)

        rvSmsLogs = findViewById(R.id.rvSmsLogs)
        tvEmptyLogs = findViewById(R.id.tvEmptyLogs)
    }

    private fun setupRecyclerView() {
        logAdapter = SmsLogAdapter()
        rvSmsLogs.layoutManager = LinearLayoutManager(this)
        rvSmsLogs.isNestedScrollingEnabled = false
        rvSmsLogs.adapter = logAdapter
    }

    private fun loadSavedSettings() {
        etCounterId.setText(SupabaseSyncManager.getCounterId(this))
        etSupabaseUrl.setText(SupabaseSyncManager.getSupabaseUrl(this))
        etSupabaseKey.setText(SupabaseSyncManager.getSupabaseAnonKey(this))
    }

    private fun setupClickListeners() {
        btnRequestPermissions.setOnClickListener {
            requestRequiredPermissions()
        }

        btnBatteryOptimization.setOnClickListener {
            requestIgnoreBatteryOptimization()
        }

        btnSaveAndStart.setOnClickListener {
            val counterId = etCounterId.text.toString().trim()
            val supabaseUrl = etSupabaseUrl.text.toString().trim()
            val supabaseKey = etSupabaseKey.text.toString().trim()

            if (counterId.isEmpty()) {
                etCounterId.error = "Counter ID is required"
                return@setOnClickListener
            }
            if (!supabaseUrl.startsWith("https://")) {
                etSupabaseUrl.error = "Valid https:// Supabase URL is required"
                return@setOnClickListener
            }
            if (supabaseKey.isEmpty()) {
                etSupabaseKey.error = "Supabase Anon Key is required"
                return@setOnClickListener
            }

            SupabaseSyncManager.saveSettings(this, counterId, supabaseUrl, supabaseKey)

            if (!hasSmsPermissions()) {
                Toast.makeText(
                    this,
                    "Settings saved. Please grant SMS permissions first.",
                    Toast.LENGTH_LONG
                ).show()
                requestRequiredPermissions()
                return@setOnClickListener
            }

            GatewayService.start(this)
            Toast.makeText(this, "Settings saved & Gateway Service started", Toast.LENGTH_SHORT).show()
            refreshDashboardUi()
        }

        btnStopService.setOnClickListener {
            GatewayService.stop(this)
            Toast.makeText(this, "Gateway Service stopped", Toast.LENGTH_SHORT).show()
            rvSmsLogs.postDelayed({ refreshDashboardUi() }, 200)
        }

        btnSyncNow.setOnClickListener {
            if (!SupabaseSyncManager.isConfigured(this)) {
                Toast.makeText(this, "Please configure Supabase URL and Key first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "Syncing offline queue...", Toast.LENGTH_SHORT).show()
            SupabaseSyncManager.syncPendingQueueAsync(this) { synced, remaining ->
                runOnUiThread {
                    refreshDashboardUi()
                    Toast.makeText(
                        this,
                        "Sync finished: $synced sent, $remaining pending",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        btnTestDummySms.setOnClickListener {
            triggerDummySms()
        }
    }

    private fun triggerDummySms() {
        dummyCounter++
        val randomTrx = "TEST" + Random.nextInt(100000, 999999)
        val amount = listOf("500.00", "1,250.00", "750.50")[dummyCounter % 3]

        val (sender, rawSms) = when (dummyCounter % 3) {
            0 -> "bKash" to "You have received Tk $amount from 01711000000. Fee Tk 0.00. Balance Tk 5,500.00. TrxID $randomTrx at 30/11/2026 22:30"
            1 -> "NAGAD" to "Money Received. Amount: Tk $amount Sender: 01811000000 Ref: Demo TxnID: $randomTrx Balance: Tk 3,200.00"
            else -> "16216" to "Cash-In to A/C:**123 Tk$amount from 01911000000 Fee:Tk0.00 Your A/C Balance:Tk4,100.00 TxnId:$randomTrx Date:30-NOV-26"
        }

        val parsed = SmsParser.parse(sender, rawSms)
        if (parsed != null) {
            SupabaseSyncManager.handleIncomingPayment(this, parsed)
            Toast.makeText(
                this,
                "Simulated ${parsed.provider} SMS: Tk ${parsed.amount} (${parsed.trxId})",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(this, "Dummy SMS failed parser test", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hasSmsPermissions(): Boolean {
        val receiveGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val readGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        return receiveGranted && readGranted
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimization() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Battery optimization already ignored!", Toast.LENGTH_SHORT).show()
            updatePermissionUi()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun updatePermissionUi() {
        val smsOk = hasSmsPermissions()
        val notifOk = hasNotificationPermission()
        tvPermissionStatus.text = when {
            smsOk && notifOk -> "SMS & Notification Permissions: Granted"
            smsOk -> "SMS: Granted | Notifications: Needed"
            else -> "SMS & Notification Permissions: Action Needed"
        }
        tvPermissionStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (smsOk && notifOk) R.color.status_synced else R.color.status_pending
            )
        )

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(packageName)
        tvBatteryStatus.text = if (ignoringBattery) {
            "Battery Optimization: Unrestricted (Good)"
        } else {
            "Battery Optimization: Restricted (Tap button below)"
        }
        tvBatteryStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (ignoringBattery) R.color.status_synced else R.color.status_pending
            )
        )
    }

    private fun refreshDashboardUi() {
        val active = GatewayService.isRunning
        tvServiceStatus.text = if (active) "ACTIVE" else "STOPPED"
        tvServiceStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (active) R.color.status_synced else R.color.status_stopped
            )
        )

        tvCurrentCounter.text = SupabaseSyncManager.getCounterId(this)
        val pendingCount = SupabaseSyncManager.getPendingQueueCount(this)
        tvPendingCount.text = pendingCount.toString()

        val logs = SupabaseSyncManager.getRecentLogs(this)
        logAdapter.submitList(logs)
        tvEmptyLogs.visibility = if (logs.isEmpty()) View.VISIBLE else View.GONE
    }

    private class SmsLogAdapter : RecyclerView.Adapter<SmsLogAdapter.LogViewHolder>() {

        private val items = ArrayList<SmsLogItem>()

        fun submitList(newItems: List<SmsLogItem>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LogViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_sms_log, parent, false)
            return LogViewHolder(view)
        }

        override fun onBindViewHolder(holder: LogViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        class LogViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val tvProviderAmount: TextView = itemView.findViewById(R.id.tvProviderAmount)
            private val tvSyncBadge: TextView = itemView.findViewById(R.id.tvSyncBadge)
            private val tvTrxMeta: TextView = itemView.findViewById(R.id.tvTrxMeta)
            private val tvRawMessage: TextView = itemView.findViewById(R.id.tvRawMessage)

            fun bind(item: SmsLogItem) {
                tvProviderAmount.text = "${item.provider} • Tk ${String.format(Locale.US, "%.2f", item.amount)}"
                tvTrxMeta.text = "TrxID: ${item.trxId}  |  ${item.timestamp}"
                tvRawMessage.text = item.rawMessage

                val isSynced = item.status.equals("Synced", ignoreCase = true)
                tvSyncBadge.text = if (isSynced) "Synced" else "Pending"
                val colorRes = if (isSynced) R.color.status_synced else R.color.status_pending
                tvSyncBadge.setTextColor(ContextCompat.getColor(itemView.context, colorRes))
            }
        }
    }
}
