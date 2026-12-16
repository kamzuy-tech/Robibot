package com.robi.bot

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager

/**
 * Jembatan USB OTG ke Arduino Nano.
 * Protokol: "M <kiri> <kanan>\n", "S\n", "P\n"; balasan "D <cm>\n".
 */
class UsbBridge(
    private val ctx: Context,
    private val onLine: (String) -> Unit,
    private val onState: (Boolean) -> Unit
) : SerialInputOutputManager.Listener {

    private val permAction = "com.robi.bot.USB_PERMISSION"
    private val mgr = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private var port: UsbSerialPort? = null
    private var io: SerialInputOutputManager? = null
    private val sb = StringBuilder()
    private var asking = false

    @Volatile
    var connected = false
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                permAction -> {
                    asking = false
                    if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) connect()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> close()
            }
        }
    }

    fun start() {
        val f = IntentFilter(permAction).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(ctx, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        connect()
    }

    fun stop() {
        try { ctx.unregisterReceiver(receiver) } catch (e: Exception) { }
        close()
    }

    @Synchronized
    fun connect() {
        if (connected) return
        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(mgr).firstOrNull() ?: return
        val dev: UsbDevice = driver.device
        if (!mgr.hasPermission(dev)) {
            if (!asking) {
                asking = true
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(
                    ctx, 0, Intent(permAction).setPackage(ctx.packageName), flags
                )
                mgr.requestPermission(dev, pi)
            }
            return
        }
        val conn = mgr.openDevice(dev) ?: return
        try {
            val p = driver.ports[0]
            p.open(conn)
            p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            port = p
            io = SerialInputOutputManager(p, this).also { it.start() }
            connected = true
            onState(true)
        } catch (e: Exception) {
            close()
        }
    }

    @Synchronized
    fun close() {
        io?.stop()
        io = null
        try { port?.close() } catch (e: Exception) { }
        port = null
        if (connected) {
            connected = false
            onState(false)
        }
    }

    fun drive(l: Int, r: Int): Boolean = write("M $l $r\n")

    fun stopMotors(): Boolean = write("S\n")

    @Synchronized
    private fun write(s: String): Boolean {
        val p = port ?: return false
        return try {
            p.write(s.toByteArray(), 100)
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun onNewData(data: ByteArray) {
        sb.append(String(data))
        while (true) {
            val i = sb.indexOf("\n")
            if (i < 0) break
            val line = sb.substring(0, i).trim()
            sb.delete(0, i + 1)
            if (line.isNotEmpty()) onLine(line)
        }
        if (sb.length > 200) sb.clear()
    }

    override fun onRunError(e: Exception) {
        close()
    }
}
