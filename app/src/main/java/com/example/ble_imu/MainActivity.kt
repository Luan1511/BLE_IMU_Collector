package com.example.ble_imu

import android.Manifest
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.opencsv.CSVWriter
import java.io.File
import java.io.FileWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    // UI Elements
    private lateinit var btnScan: Button
    private lateinit var btnConnect: Button
    private lateinit var btnStartLog: Button
    private lateinit var btnStopLog: Button
    private lateinit var btnExport: Button
    private lateinit var spinnerLabel: Spinner
    private lateinit var tvStatus: TextView
    private lateinit var tvAx: TextView
    private lateinit var tvAy: TextView
    private lateinit var tvAz: TextView
    private lateinit var tvGx: TextView
    private lateinit var tvGy: TextView
    private lateinit var tvGz: TextView

    // BLE
    private val bluetoothAdapter: BluetoothAdapter by lazy {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }
    private var bluetoothGatt: BluetoothGatt? = null
    private val SERVICE_UUID = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b")
    private val CHARACTERISTIC_UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8")

    // Data
    private val dataBuffer = mutableListOf<ByteArray>()
    private val csvData = mutableListOf<Array<String>>()
    private var isLogging = false
    private var currentLabel = "unknown"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initUI()
        setupPermissions()
    }

    private fun initUI() {
        btnScan = findViewById(R.id.btnScan)
        btnConnect = findViewById(R.id.btnConnect)
        btnStartLog = findViewById(R.id.btnStartLog)
        btnStopLog = findViewById(R.id.btnStopLog)
        btnExport = findViewById(R.id.btnExport)
        spinnerLabel = findViewById(R.id.spinnerLabel)
        tvStatus = findViewById(R.id.tvStatus)
        tvAx = findViewById(R.id.tvAx)
        tvAy = findViewById(R.id.tvAy)
        tvAz = findViewById(R.id.tvAz)
        tvGx = findViewById(R.id.tvGx)
        tvGy = findViewById(R.id.tvGy)
        tvGz = findViewById(R.id.tvGz)

        // Setup label spinner
        val labels = arrayOf("static", "walking", "running", "jumping", "sitting")
        spinnerLabel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        spinnerLabel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                currentLabel = labels[position]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnScan.setOnClickListener { scanForDevices() }
        btnConnect.setOnClickListener { connectToDevice() }
        btnStartLog.setOnClickListener { startLogging() }
        btnStopLog.setOnClickListener { stopLogging() }
        btnExport.setOnClickListener { exportCSV() }

        btnStartLog.isEnabled = false
        btnStopLog.isEnabled = false
    }

    private fun setupPermissions() {
        val permissions = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
        ActivityCompat.requestPermissions(this, permissions, 1)
    }

    private fun scanForDevices() {
        tvStatus.text = "Scanning..."
        bluetoothAdapter.bluetoothLeScanner.startScan(scanCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (ActivityCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            if (result.device.name == "ESP32_IMU_Sensor") {
                bluetoothAdapter.bluetoothLeScanner.stopScan(this)
                tvStatus.text = "Found: ${result.device.name}"
                connectToDevice(result.device)
            }
        }
    }

    private fun connectToDevice(device: BluetoothDevice? = null) {
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        device?.let {
            tvStatus.text = "Connecting..."
            bluetoothGatt = it.connectGatt(this, false, gattCallback)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (ActivityCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    runOnUiThread { tvStatus.text = "Connected! Discovering services..." }
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    runOnUiThread { tvStatus.text = "Disconnected" }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                characteristic?.let {
                    if (ActivityCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.BLUETOOTH_CONNECT
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        return
                    }
                    gatt.setCharacteristicNotification(it, true)
                    val descriptor = it.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(descriptor)

                    runOnUiThread {
                        tvStatus.text = "Ready!"
                        btnStartLog.isEnabled = true
                    }
                }
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val data = characteristic.value
            processIMUData(data)
        }
    }

    private fun processIMUData(data: ByteArray) {
        // Buffer để ghép nhiều notify
        dataBuffer.add(data)

        // Tính tổng bytes
        val totalBytes = dataBuffer.sumOf { it.size }

        // Cần đủ 24 bytes cho 6 float
        if (totalBytes >= 24) {
            // Ghép tất cả byte
            val completeData = ByteArray(totalBytes)
            var offset = 0
            for (chunk in dataBuffer) {
                chunk.copyInto(completeData, offset)
                offset += chunk.size
            }

            // Parse 6 float (24 bytes đầu)
            val buffer = ByteBuffer.wrap(completeData, 0, 24).order(ByteOrder.LITTLE_ENDIAN)
            val time_fake = buffer.float
            val ax = buffer.float
            val ay = buffer.float
            val az = buffer.float
            val gx = buffer.float
            val gy = buffer.float
            val gz = buffer.float

            // Cập nhật UI
            runOnUiThread {
                tvAx.text = "%.3f".format(time_fake)
                tvAx.text = "%.3f".format(ax)
                tvAy.text = "%.3f".format(ay)
                tvAz.text = "%.3f".format(az)
                tvGx.text = "%.3f".format(gx)
                tvGy.text = "%.3f".format(gy)
                tvGz.text = "%.3f".format(gz)
            }

            // Lưu vào CSV nếu đang log
            if (isLogging) {
                val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
                csvData.add(arrayOf(
                    timestamp,
                    "%.3f".format(ax), "%.3f".format(ay), "%.3f".format(az),
                    "%.3f".format(gx), "%.3f".format(gy), "%.3f".format(gz),
                    currentLabel
                ))
            }

            // Clear buffer
            dataBuffer.clear()
        }
    }

    private fun startLogging() {
        isLogging = true
        csvData.clear()
        csvData.add(arrayOf("timestamp", "ax", "ay", "az", "gx", "gy", "gz", "label"))
        btnStartLog.isEnabled = false
        btnStopLog.isEnabled = true
        tvStatus.text = "Logging... (${currentLabel})"
    }

    private fun stopLogging() {
        isLogging = false
        btnStartLog.isEnabled = true
        btnStopLog.isEnabled = false
        tvStatus.text = "Stopped. ${csvData.size - 1} samples"
    }

    private fun exportCSV() {
        val fileName = "imu_${currentLabel}_${System.currentTimeMillis()}.csv"
        val file = File(getExternalFilesDir(null), fileName)

        try {
            val writer = CSVWriter(FileWriter(file))
            writer.writeAll(csvData)
            writer.close()

            Toast.makeText(this, "Saved: ${file.absolutePath}", Toast.LENGTH_LONG).show()
            tvStatus.text = "Exported: $fileName"
        } catch (e: Exception) {
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        bluetoothGatt?.close()
    }
}