package org.hbabcock.climatelogger

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

// Android's own Bluetooth API, no library. Every call here needs the "Nearby devices"
// permission (BLUETOOTH_SCAN and BLUETOOTH_CONNECT); the setup screens ask for it
// before using anything in this file, hence the MissingPermission suppressions.

val bluetoothPermissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

fun hasBluetoothPermissions(context: Context): Boolean =
    bluetoothPermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

fun bluetoothAdapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

/** A device advertising the setup service, so its setup window is open. */
data class FoundSetupDevice(val address: String, val name: String, val rssiDbm: Int, val lastSeenElapsedMs: Long)

/** How long a device stays in the list after it was last heard. */
private const val FOUND_DEVICE_EXPIRY_MS = 10_000L

/**
 * Scans for devices advertising the setup service, for as long as the flow is
 * collected. Emits the current list, strongest first, whenever it changes. Devices
 * drop out once they haven't been heard for a while: their window closed or they're
 * out of range.
 */
@SuppressLint("MissingPermission")
fun scanForSetupDevices(context: Context): Flow<List<FoundSetupDevice>> = callbackFlow {
    val scanner = bluetoothAdapter(context)?.takeIf { it.isEnabled }?.bluetoothLeScanner
    if (scanner == null) {
        close(IOException("Bluetooth is off"))
        return@callbackFlow
    }
    val found = LinkedHashMap<String, FoundSetupDevice>()
    fun sendSnapshot() {
        val snapshot = synchronized(found) { found.values.sortedByDescending { it.rssiDbm } }
        trySend(snapshot)
    }
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val address = result.device.address
            // The device name is in the scan response; Android remembers it too.
            val name = result.scanRecord?.deviceName ?: result.device.name ?: address
            synchronized(found) {
                found[address] = FoundSetupDevice(address, name, result.rssi, SystemClock.elapsedRealtime())
            }
            sendSnapshot()
        }

        override fun onScanFailed(errorCode: Int) {
            close(IOException("the Bluetooth scan failed (error $errorCode)"))
        }
    }
    val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SetupService.serviceUuid)).build())
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    scanner.startScan(filters, settings, callback)
    trySend(emptyList())
    val pruner = launch {
        while (isActive) {
            delay(2_000)
            val oldestKept = SystemClock.elapsedRealtime() - FOUND_DEVICE_EXPIRY_MS
            val removedAny = synchronized(found) { found.values.removeAll { it.lastSeenElapsedMs < oldestKept } }
            if (removedAny) sendSnapshot()
        }
    }
    awaitClose {
        pruner.cancel()
        try {
            scanner.stopScan(callback)
        } catch (error: IllegalStateException) {
            // Bluetooth was turned off, which stopped the scan already.
        }
    }
}

enum class ConnectStep { CONNECTING, PAIRING, OPENING }

private const val CONNECT_TIMEOUT_MS = 25_000L
private const val PAIRING_TIMEOUT_MS = 90_000L
private const val GATT_OPERATION_TIMEOUT_MS = 30_000L
private const val MTU_TIMEOUT_MS = 5_000L
private const val REQUESTED_MTU = 517
private const val DEFAULT_ATT_MTU = 23

/** The connection failed or broke. The message is readable on its own. */
class SetupConnectionException(message: String) : IOException(message)

/**
 * One Bluetooth LE connection to a device's setup service, carrying its text
 * commands (docs/protocol.md). Bluetooth GATT allows one operation at a time, so
 * every operation waits for its callback before the next starts, and commands run
 * one at a time.
 */
@SuppressLint("MissingPermission")
class SetupConnection(context: Context, private val address: String, private val onDisconnected: () -> Unit) {
    private val context = context.applicationContext
    private val device: BluetoothDevice = bluetoothAdapter(this.context)?.getRemoteDevice(address)
        ?: throw SetupConnectionException("This phone has no Bluetooth")
    private val gattEvents = Channel<GattEvent>(Channel.UNLIMITED)
    private val replyEvents = Channel<ReplyEvent>(Channel.UNLIMITED)
    private val commandLock = Mutex()
    private var gatt: BluetoothGatt? = null
    private var commandCharacteristic: BluetoothGattCharacteristic? = null

    @Volatile private var writePieceSize = DEFAULT_ATT_MTU - 3

    @Volatile private var closed = false

    /** Set once open() finishes; disconnections before that are open()'s to report. */
    @Volatile private var opened = false

    private sealed interface ReplyEvent {
        class Bytes(val bytes: ByteArray) : ReplyEvent
        data object Disconnected : ReplyEvent
    }

    private sealed interface GattEvent {
        data class ConnectionChanged(val status: Int, val newState: Int) : GattEvent
        data class ServicesDiscovered(val status: Int) : GattEvent
        data class MtuChanged(val mtu: Int, val status: Int) : GattEvent
        data class CharacteristicWritten(val status: Int) : GattEvent
        data class CharacteristicRead(val status: Int) : GattEvent
        data class DescriptorWritten(val status: Int) : GattEvent
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            gattEvents.trySend(GattEvent.ConnectionChanged(status, newState))
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                replyEvents.trySend(ReplyEvent.Disconnected)
                if (opened && !closed) onDisconnected()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            gattEvents.trySend(GattEvent.ServicesDiscovered(status))
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            // Android 14 and newer exchange the MTU by themselves, so this can come unasked.
            if (status == BluetoothGatt.GATT_SUCCESS) writePieceSize = mtu - 3
            gattEvents.trySend(GattEvent.MtuChanged(mtu, status))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            gattEvents.trySend(GattEvent.CharacteristicWritten(status))
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            gattEvents.trySend(GattEvent.CharacteristicRead(status))
        }

        @Deprecated("Android 12 calls this one")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) gattEvents.trySend(GattEvent.CharacteristicRead(status))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            gattEvents.trySend(GattEvent.DescriptorWritten(status))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == SetupService.replyCharacteristicUuid) replyEvents.trySend(ReplyEvent.Bytes(value.copyOf()))
        }

        @Deprecated("Android 12 calls this one")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == SetupService.replyCharacteristicUuid) {
                @Suppress("DEPRECATION")
                characteristic.value?.let { replyEvents.trySend(ReplyEvent.Bytes(it.copyOf())) }
            }
        }
    }

    /**
     * Connects, pairs if the phone and device aren't bonded yet (Android shows its
     * pairing dialog), and turns on reply indications. Reports each step as it starts.
     */
    suspend fun open(onStep: (ConnectStep) -> Unit) {
        onStep(ConnectStep.CONNECTING)
        connectWithOneRetry()
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            onStep(ConnectStep.PAIRING)
            bond()
        }
        onStep(ConnectStep.OPENING)
        val connectedGatt = gatt ?: throw SetupConnectionException("The connection was closed")
        // A bigger MTU sends a command in one piece. If the phone ignores the request,
        // 20-byte pieces still work.
        if (connectedGatt.requestMtu(REQUESTED_MTU)) {
            withTimeoutOrNull(MTU_TIMEOUT_MS) { awaitEvent<GattEvent.MtuChanged>() }
        }
        if (!connectedGatt.discoverServices()) throw SetupConnectionException("Couldn't list the device's services")
        val discovered = awaitEvent<GattEvent.ServicesDiscovered>()
        if (discovered.status != BluetoothGatt.GATT_SUCCESS) {
            throw SetupConnectionException("Couldn't list the device's services (status ${discovered.status})")
        }
        val service = connectedGatt.getService(SetupService.serviceUuid)
            ?: throw SetupConnectionException("This device doesn't have the Climate Logger setup service")
        val command = service.getCharacteristic(SetupService.commandCharacteristicUuid)
        val reply = service.getCharacteristic(SetupService.replyCharacteristicUuid)
        if (command == null || reply == null) throw SetupConnectionException("The device's setup service is incomplete")
        commandCharacteristic = command
        enableIndications(connectedGatt, reply)
        // The reply characteristic needs an encrypted link, so reading it once makes
        // sure encryption works before any secret is sent.
        if (!connectedGatt.readCharacteristic(reply)) throw SetupConnectionException("Couldn't read from the device")
        val read = awaitEvent<GattEvent.CharacteristicRead>()
        if (read.status != BluetoothGatt.GATT_SUCCESS) throw encryptionFailure(read.status)
        opened = true
    }

    /** Sends one command line and returns its reply's status lines, ending with "ok". */
    suspend fun runCommand(commandLine: String, timeoutMs: Long = COMMAND_REPLY_TIMEOUT_MS): List<String> = commandLock.withLock {
        require(commandLine.toByteArray(Charsets.UTF_8).size <= MAX_COMMAND_BYTES) { "command too long" }
        val connectedGatt = gatt ?: throw SetupConnectionException("The connection was closed")
        val characteristic = commandCharacteristic ?: throw SetupConnectionException("The connection isn't open")
        // Drop anything left over from an earlier reply.
        while (replyEvents.tryReceive().isSuccess) Unit
        for (piece in commandPieces(commandLine, writePieceSize)) {
            writeCharacteristic(connectedGatt, characteristic, piece)
            val written = awaitEvent<GattEvent.CharacteristicWritten>()
            if (written.status != BluetoothGatt.GATT_SUCCESS) {
                throw if (isSecurityStatus(written.status)) encryptionFailure(written.status) else {
                    SetupConnectionException("The device didn't accept the command (status ${written.status})")
                }
            }
        }
        val assembler = ReplyAssembler()
        withTimeoutOrNull(timeoutMs) {
            var replyLines: List<String>? = null
            while (replyLines == null) {
                when (val event = replyEvents.receive()) {
                    is ReplyEvent.Bytes -> replyLines = assembler.feed(event.bytes)
                    ReplyEvent.Disconnected -> throw SetupConnectionException("The device disconnected")
                }
            }
            replyLines
        } ?: throw SetupConnectionException("No reply from the device within ${timeoutMs / 1000} s")
    }

    /** Disconnects. Safe to call more than once. */
    fun close() {
        closed = true
        replyEvents.trySend(ReplyEvent.Disconnected)
        gatt?.let { openGatt ->
            openGatt.disconnect()
            openGatt.close()
        }
        gatt = null
    }

    private suspend fun connectWithOneRetry() {
        // The first connection after Bluetooth starts often fails with status 133
        // (GATT_ERROR) and works when tried again.
        for (attempt in 1..2) {
            while (gattEvents.tryReceive().isSuccess) Unit
            val newGatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw SetupConnectionException("Couldn't start a Bluetooth connection")
            gatt = newGatt
            val event = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { awaitConnectionChange() }
            if (event != null && event.status == BluetoothGatt.GATT_SUCCESS && event.newState == BluetoothProfile.STATE_CONNECTED) {
                return
            }
            newGatt.close()
            gatt = null
            if (closed) throw SetupConnectionException("The connection was closed")
            if (attempt == 2) {
                throw SetupConnectionException(
                    if (event == null) "The device didn't answer. Its setup window may have closed." else "Couldn't connect (status ${event.status})",
                )
            }
            delay(1_000)
        }
    }

    private suspend fun awaitConnectionChange(): GattEvent.ConnectionChanged {
        while (true) {
            val event = gattEvents.receive()
            if (event is GattEvent.ConnectionChanged) return event
        }
    }

    private suspend fun bond() {
        val bondState = CompletableDeferred<Int>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                val changed = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                if (changed?.address != address) return
                when (val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                    BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_NONE -> bondState.complete(state)
                }
            }
        }
        // Exported because the Bluetooth stack, not this app, sends it. Only the system
        // can send this protected broadcast, so other apps can't fake it.
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        try {
            if (device.bondState == BluetoothDevice.BOND_BONDED) return
            // createBond() returns false when pairing has already started, which is fine.
            if (!device.createBond() && device.bondState == BluetoothDevice.BOND_NONE) {
                throw SetupConnectionException("The phone wouldn't start pairing")
            }
            when (withTimeoutOrNull(PAIRING_TIMEOUT_MS) { bondState.await() }) {
                BluetoothDevice.BOND_BONDED -> Unit
                null -> throw SetupConnectionException("Pairing timed out")
                else -> throw SetupConnectionException("Pairing was cancelled or failed")
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private suspend fun enableIndications(connectedGatt: BluetoothGatt, reply: BluetoothGattCharacteristic) {
        if (!connectedGatt.setCharacteristicNotification(reply, true)) throw SetupConnectionException("Couldn't subscribe to replies")
        val descriptor = reply.getDescriptor(SetupService.clientConfigurationUuid)
            ?: throw SetupConnectionException("The device's reply characteristic can't send indications")
        val value = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            connectedGatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            connectedGatt.writeDescriptor(descriptor)
        }
        if (!started) throw SetupConnectionException("Couldn't subscribe to replies")
        val written = awaitEvent<GattEvent.DescriptorWritten>()
        if (written.status != BluetoothGatt.GATT_SUCCESS) {
            throw if (isSecurityStatus(written.status)) encryptionFailure(written.status) else {
                SetupConnectionException("Couldn't subscribe to replies (status ${written.status})")
            }
        }
    }

    private fun writeCharacteristic(connectedGatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, piece: ByteArray) {
        val writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT  // with response
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            connectedGatt.writeCharacteristic(characteristic, piece, writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            characteristic.writeType = writeType
            @Suppress("DEPRECATION")
            characteristic.value = piece
            @Suppress("DEPRECATION")
            connectedGatt.writeCharacteristic(characteristic)
        }
        if (!started) throw SetupConnectionException("Couldn't send the command")
    }

    /**
     * Waits for the callback of the operation just started. A disconnection ends the
     * wait with an error instead.
     */
    private suspend inline fun <reified T : GattEvent> awaitEvent(): T = withTimeoutOrNull(GATT_OPERATION_TIMEOUT_MS) {
        var result: T? = null
        while (result == null) {
            when (val event = gattEvents.receive()) {
                is T -> result = event
                is GattEvent.ConnectionChanged ->
                    if (event.newState == BluetoothProfile.STATE_DISCONNECTED) throw SetupConnectionException("The device disconnected")
                else -> Unit  // a late callback from an earlier operation
            }
        }
        result
    } ?: throw SetupConnectionException("The device stopped answering")

    private fun isSecurityStatus(status: Int): Boolean =
        status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION || status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION ||
            status == GATT_INSUFFICIENT_AUTHORIZATION

    private fun encryptionFailure(status: Int) = SetupConnectionException(
        "Couldn't set up an encrypted link (status $status). If the device was erased, it has forgotten this " +
            "phone: remove it in Android's Bluetooth settings and try again.",
    )

    private companion object {
        const val GATT_INSUFFICIENT_AUTHORIZATION = 8
    }
}
