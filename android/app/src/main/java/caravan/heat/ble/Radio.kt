package caravan.heat.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.util.Log
import caravan.heat.core.Command
import caravan.heat.core.HeaterStatus
import caravan.heat.core.Protocol
import caravan.heat.core.Reading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

private const val TAG = "HeatRadio"
private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

data class Found(val address: String, val name: String)

@SuppressLint("MissingPermission") // The service and screens check permission first.
class Radio(private val context: Context) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    val isOn get() = adapter?.isEnabled == true

    private fun scan(filters: List<ScanFilter>) = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner ?: throw IOException("Bluetooth is off")
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) { trySend(result) }
            override fun onScanFailed(code: Int) { close(IOException("scan failed ($code)")) }
        }
        // Filters are required: Android stops unfiltered scans while the screen is off.
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        awaitClose { runCatching { scanner.stopScan(cb) } }
    }

    /** Listens for one thermometer broadcast. No connection, so its own app must not be holding it. */
    suspend fun thermometer(address: String): Reading? = withTimeoutOrNull(25_000) {
        scan(listOf(ScanFilter.Builder().setDeviceAddress(address).build())).mapNotNull {
            it.scanRecord?.getManufacturerSpecificData(Protocol.GOVEE_COMPANY)?.let(Protocol::govee)
        }.firstOrNull()
    }

    /** Nearby heaters and thermometers, by the names they broadcast. */
    suspend fun find(): List<Found> {
        val all = linkedMapOf<String, Found>()
        withTimeoutOrNull(12_000) {
            scan(listOf(ScanFilter.Builder().build())).collect { r ->
                val name = r.scanRecord?.deviceName ?: r.device.name ?: return@collect
                if (isHeater(name) || isThermometer(name)) all[r.device.address] = Found(r.device.address, name)
            }
        }
        return all.values.toList()
    }

    /** Sends [cmds], then asks for the status. Null if the heater can't be reached; it often drops the first connection. */
    suspend fun heater(address: String, passkey: Int, cmds: List<Command> = emptyList()): HeaterStatus? {
        repeat(3) { attempt ->
            val s = Session(address)
            try {
                s.open()
                var last: HeaterStatus? = null
                for (c in cmds + Command(Protocol.STATUS, 0)) last = s.request(c, passkey)
                return last
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "heater attempt ${attempt + 1}: no answer in time")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "heater attempt ${attempt + 1}: ${e.message}")
            } finally {
                s.close()
            }
            delay(3_000)
        }
        return null
    }

    private inner class Session(private val address: String) {
        private val replies = Channel<ByteArray>(Channel.UNLIMITED)
        private val ready = CompletableDeferred<Unit>()
        @Volatile private var pending: CompletableDeferred<Int>? = null
        private var gatt: BluetoothGatt? = null

        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    g.discoverServices()
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    val e = IOException("disconnected (status $status)")
                    ready.completeExceptionally(e)
                    pending?.completeExceptionally(e)
                    replies.close(e)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) ready.complete(Unit)
                else ready.completeExceptionally(IOException("service discovery failed ($status)"))
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { pending?.complete(status) }
            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { pending?.complete(status) }

            // API 33+ calls this one only.
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                replies.trySend(value.copyOf())
            }

            // API 31-32 call this one only.
            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                c.value?.let { replies.trySend(it.copyOf()) }
            }
        }

        private fun pipe() = gatt?.getService(uuid("ffe0"))?.getCharacteristic(uuid("ffe1"))
            ?: throw IOException("this isn't a supported heater")

        suspend fun open() {
            val a = adapter?.takeIf { it.isEnabled } ?: throw IOException("Bluetooth is off")
            val g = a.getRemoteDevice(address).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw IOException("could not connect")
            gatt = g
            withTimeout(15_000) { ready.await() }
            val ch = pipe()
            if (!g.setCharacteristicNotification(ch, true)) throw IOException("could not listen for replies")
            val cccd = ch.getDescriptor(uuid("2902")) ?: throw IOException("could not listen for replies")
            step {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) && g.writeDescriptor(cccd)
                }
            }
        }

        private suspend fun step(start: () -> Boolean) {
            val done = CompletableDeferred<Int>()
            pending = done
            try {
                if (!start()) throw IOException("Bluetooth busy")
                val status = withTimeout(5_000) { done.await() }
                if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("Bluetooth error $status")
            } finally {
                pending = null
            }
        }

        suspend fun request(c: Command, passkey: Int): HeaterStatus {
            val g = gatt ?: throw IOException("not connected")
            val ch = pipe()
            val frame = Protocol.frame(c, passkey)
            while (replies.tryReceive().isSuccess) { /* drop stale replies */ }
            step {
                val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(ch, frame, type) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run { ch.writeType = type; ch.value = frame; g.writeCharacteristic(ch) }
                }
            }
            return withTimeout(5_000) {
                var s: HeaterStatus?
                do s = Protocol.status(replies.receive(), c.cmd) while (s == null)
                s
            }.also { delay(1_000) }
        }

        fun close() {
            gatt?.runCatching { disconnect(); close() }
            gatt = null
        }
    }

    companion object {
        fun isHeater(name: String) = name.startsWith("BYD-") || name.startsWith("BAC-")
        fun isThermometer(name: String) = name.startsWith("GVH5075")
    }
}
