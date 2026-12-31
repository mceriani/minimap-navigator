package it.minimapnav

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
import android.os.Handler
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import java.util.UUID

/**
 * Il display visto da Android: lo trova, lo ricorda e ci apre il collegamento Bluetooth LE. Tutto sul thread di [handler], comprese le risposte di Android.
 * Serve il permesso "Dispositivi nelle vicinanze" ([PERMISSIONS]): senza, non fa niente.
 */
@SuppressLint("MissingPermission")
class DisplayDevice(private val app: Context, private val handler: Handler, link: DisplayLink, private val changed: (Status) -> Unit) : DisplayConnection.Radio {
    enum class Status {
        /** Nessun display abbinato. */
        NONE, NO_PERMISSION, BLUETOOTH_OFF,
        /** Cerca un display nuovo. */
        LOOKING, NOT_FOUND,
        /** Abbinato, ma adesso non serve. */
        OFF,
        SEARCHING, OPENING, PAIRING, READY, NOT_PAIRED, FORGOTTEN,
        /** Troppi errori nell'app: ci si riprova di rado, e solo in viaggio. */
        BROKEN,
    }

    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val prefs = app.getSharedPreferences("display", Context.MODE_PRIVATE)
    private val random = java.security.SecureRandom()
    private val connection = DisplayConnection(this, link, { random.nextInt().toLong() and 0xFFFFFFFFL }) { tell() }
    private var gatt: BluetoothGatt? = null
    private var toDisplay: BluetoothGattCharacteristic? = null
    private var wanted = false
    private var scanning = false
    private var notFound = false
    /** Fermo per un errore nell'app: vedi [DisplayGuard]. */
    private var held = false
    private var broken = false
    private var told: Status? = null

    /** Il display da usare. Il suo indirizzo non cambia mai. */
    private var address: String?
        get() = prefs.getString("indirizzo", null)
        set(v) = prefs.edit().putString("indirizzo", v).apply()

    val status: Status
        get() = when {
            !allowed(app) -> if (address == null && !scanning) Status.NONE else Status.NO_PERMISSION
            scanning -> if (adapter?.isEnabled == true) Status.LOOKING else Status.BLUETOOTH_OFF
            notFound -> Status.NOT_FOUND
            connection.state == DisplayConnection.State.NOT_PAIRED -> Status.NOT_PAIRED
            address == null -> Status.NONE
            broken -> Status.BROKEN
            adapter?.isEnabled != true -> Status.BLUETOOTH_OFF
            else -> when (connection.state) {
                DisplayConnection.State.OFF -> Status.OFF
                DisplayConnection.State.SEARCHING -> Status.SEARCHING
                DisplayConnection.State.OPENING -> Status.OPENING
                DisplayConnection.State.PAIRING -> Status.PAIRING
                DisplayConnection.State.READY -> Status.READY
                DisplayConnection.State.NOT_PAIRED -> Status.NOT_PAIRED
                DisplayConnection.State.FORGOTTEN -> Status.FORGOTTEN
            }
        }

    private val news = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                    BluetoothAdapter.STATE_ON -> resume()
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                        stopScan()
                        connection.stop()
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val d = device(intent) ?: return
                    if (d.address != address) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0)) {
                        BluetoothDevice.BOND_BONDED -> connection.bonded(true, now())
                        BluetoothDevice.BOND_NONE -> connection.bonded(false, now())
                    }
                }
            }
            tell()
        }
    }

    init {
        val f = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }
        app.registerReceiver(news, f, null, handler)
    }

    /** Tiene aperto il collegamento con il display già abbinato, se c'è. */
    fun start() {
        wanted = true
        resume()
        tell()
    }

    /** Se il display non è collegato riprova adesso. */
    fun hurry() {
        if (!wanted || held) return
        connection.hurry(now())
        resume()
    }

    fun stop() {
        wanted = false
        stopScan()
        connection.stop()
        tell()
    }

    /** C'è stato un errore nell'app: si scollega e non si ricollega fino a [release]. [broken]: succede da un po', e va detto. */
    fun hold(broken: Boolean) {
        held = true
        this.broken = broken
        try {
            stopScan()
            connection.stop()
        } finally {
            tell()
        }
    }

    fun release() {
        held = false
        broken = false
        resume()
        tell()
    }

    /** Cerca un display acceso qui vicino e si abbina: il telefono chiederà il codice che si legge sul display. */
    fun pair() {
        connection.stop()
        address = null
        wanted = true
        notFound = false
        startScan()
        tell()
    }

    /** Non usa più il display. L'abbinamento resta nelle impostazioni Bluetooth del telefono, che un'app non può cambiare. */
    fun forget() {
        stop()
        address = null
        notFound = false
        tell()
    }

    private fun resume() {
        if (!wanted || held || !allowed(app) || adapter?.isEnabled != true) return
        if (scanning) return startScan()
        if (address != null && connection.state == DisplayConnection.State.OFF) connection.start(false, now())
        pumping()
    }

    /** Fa andare avanti il collegamento. Da chiamare anche quando c'è qualcosa di nuovo da mandare. */
    fun pump() = connection.tick(now())

    private val beat = object : Runnable {
        override fun run() {
            connection.tick(now())
            if (connection.state != DisplayConnection.State.OFF && connection.state != DisplayConnection.State.NOT_PAIRED)
                handler.postDelayed(this, if (connection.state == DisplayConnection.State.READY) DisplayConnection.PUMP_MS else REST_MS)
        }
    }

    private fun pumping() {
        handler.removeCallbacks(beat)
        handler.post(beat)
    }

    private fun tell() {
        val s = status
        if (s == told) return
        told = s
        Log.i(TAG, "display: $s")
        changed(s)
    }

    // ------------------------------------------------------------------ ricerca

    private val scan = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            handler.post {
                if (!scanning) return@post
                stopScan()
                address = result.device.address
                connection.start(true, now())
                pumping()
                tell()
            }
        }

        override fun onScanFailed(error: Int) {
            Log.w(TAG, "ricerca del display non partita: $error")
            handler.post(giveUp)
        }
    }

    private val giveUp = Runnable {
        if (!scanning) return@Runnable
        stopScan()
        notFound = true
        tell()
    }

    private fun startScan() {
        scanning = true
        val scanner = adapter?.takeIf { it.isEnabled && allowed(app) }?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, SCAN_MS)
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        handler.removeCallbacks(giveUp)
        if (adapter?.isEnabled == true && allowed(app)) adapter.bluetoothLeScanner?.stopScan(scan)
    }

    // ------------------------------------------------------------------ collegamento

    override fun open(soon: Boolean): Boolean = try {
        val d = address?.takeIf { adapter?.isEnabled == true && allowed(app) }?.let { adapter?.getRemoteDevice(it) }
        gatt = d?.connectGatt(app, !soon, Answers(), BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK or BluetoothDevice.PHY_LE_2M_MASK, handler)
        gatt != null
    } catch (e: SecurityException) {
        // Permesso tolto mentre l'app era aperta.
        false
    }

    override fun bonded() = ask { it.device.bondState == BluetoothDevice.BOND_BONDED }
    /** Il display chiede l'abbinamento appena ci si collega: può essere già cominciato. */
    override fun bond() = ask { it.device.bondState == BluetoothDevice.BOND_BONDING || it.device.createBond() }
    override fun longer() = ask { it.requestMtu(MTU) }
    override fun find() = ask { it.discoverServices() }

    override fun listen() = ask { g ->
        val from = g.getService(SERVICE)?.getCharacteristic(TO_PHONE)
        val switch = from?.getDescriptor(NOTIFY_SWITCH)
        if (from == null || switch == null || !g.setCharacteristicNotification(from, true)) return@ask false
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(switch, on) == BluetoothStatusCodes.SUCCESS else {
            @Suppress("DEPRECATION")
            switch.value = on
            @Suppress("DEPRECATION")
            g.writeDescriptor(switch)
        }
    }

    override fun write(packet: ByteArray): DisplayConnection.Sent {
        val g = gatt ?: return DisplayConnection.Sent.NO
        val to = toDisplay ?: return DisplayConnection.Sent.NO
        try {
            if (Build.VERSION.SDK_INT >= 33) return when (g.writeCharacteristic(to, packet, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)) {
                BluetoothStatusCodes.SUCCESS -> DisplayConnection.Sent.YES
                BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> DisplayConnection.Sent.LATER
                else -> DisplayConnection.Sent.NO
            }
            to.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            to.value = packet
            // Prima di Android 13 non dice perché: se non è solo occupato il collegamento cade da solo.
            @Suppress("DEPRECATION")
            return if (g.writeCharacteristic(to)) DisplayConnection.Sent.YES else DisplayConnection.Sent.LATER
        } catch (e: SecurityException) {
            return DisplayConnection.Sent.NO
        }
    }

    override fun close() {
        val g = gatt ?: return
        gatt = null
        toDisplay = null
        try {
            g.disconnect()
            g.close()
        } catch (e: SecurityException) {
            Log.w(TAG, "display chiuso senza permesso")
        }
    }

    private fun ask(what: (BluetoothGatt) -> Boolean): Boolean = try {
        gatt?.let(what) ?: false
    } catch (e: SecurityException) {
        false
    }

    /** Le risposte di Android a un collegamento. Quelle di un collegamento già chiuso non contano. */
    private inner class Answers : BluetoothGattCallback() {
        private fun mine(g: BluetoothGatt, what: () -> Unit) {
            // La prima risposta può arrivare prima che connectGatt abbia reso il collegamento: sullo stesso thread però viene eseguita dopo.
            if (Thread.currentThread() !== handler.looper.thread) handler.post { if (g === gatt) what() } else if (g === gatt) what()
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) = mine(g) {
            if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connection.opened(now())
            else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "display scollegato, motivo $status")
                connection.closed(now())
            }
        }

        // Se non riesce restano i pacchetti corti: più lento, ma va.
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = mine(g) {
            connection.longer(if (status == BluetoothGatt.GATT_SUCCESS) minOf(mtu, MTU) - 3 else 0, now())
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = mine(g) {
            toDisplay = g.getService(SERVICE)?.getCharacteristic(TO_DISPLAY)
            connection.found(status == BluetoothGatt.GATT_SUCCESS && toDisplay != null, now())
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = mine(g) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                // Le posizioni devono arrivare subito, e la mappa in fretta.
                ask { it.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                ask { it.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED); true }
            }
            connection.listening(status == BluetoothGatt.GATT_SUCCESS, now())
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = mine(g) { connection.written(now()) }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = mine(g) { connection.received(value, now()) }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            // Il valore può cambiare prima che lo si legga: se ne tiene una copia.
            val value = c.value?.copyOf() ?: return
            mine(g) { connection.received(value, now()) }
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        private const val TAG = "MinimapNav"
        private val SERVICE = UUID.fromString("6102842f-cc7d-465f-ae98-c465915d74ff")
        private val TO_DISPLAY = UUID.fromString("61028430-cc7d-465f-ae98-c465915d74ff")
        private val TO_PHONE = UUID.fromString("61028431-cc7d-465f-ae98-c465915d74ff")
        private val NOTIFY_SWITCH = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MTU = 517
        private const val SCAN_MS = 30_000L
        private const val REST_MS = 200L

        /** I permessi da chiedere, vuoto se non servono: prima di Android 12 bastano quelli dell'installazione. */
        val PERMISSIONS: Array<String> = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()

        fun allowed(c: Context) = PERMISSIONS.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private fun device(i: Intent): BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else {
            @Suppress("DEPRECATION")
            i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }
}
