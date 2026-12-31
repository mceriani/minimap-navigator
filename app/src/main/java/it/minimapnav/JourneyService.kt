package it.minimapnav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Tiene vivo il viaggio quando lo schermo è spento o c'è un'altra app davanti: senza, Android toglie il GPS e non lascia parlare la
 * voce. Non fa altro: il viaggio è in [Journey]. Chi chiude l'app dalle app recenti chiude anche il viaggio.
 */
class JourneyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android vuole l'avviso anche se nel frattempo il viaggio è già finito.
        showNote()
        up = this
        when {
            intent?.action == END -> Journey.running()?.stop()
            Journey.running() == null -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (up === this) up = null
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Journey.running()?.stop() ?: stopSelf()
    }

    /**
     * L'avviso "Viaggio in corso". Va rifatto se il permesso delle notifiche, o quello del Bluetooth, arriva dopo la partenza: con il display collegato Android lo vuole
     * sapere, ma dirlo senza quel permesso farebbe chiudere l'app.
     */
    fun showNote() = startForeground(1, note(),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or if (DisplayDevice.allowed(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)

    private fun note(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Viaggio in corso", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val end = PendingIntent.getService(this, 1, Intent(this, JourneyService::class.java).setAction(END), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(Journey.running()?.place?.let { "Verso ${it.name}" } ?: "Viaggio in corso")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Fine del viaggio", end).build())
            .build()
    }

    companion object {
        /** Il servizio, dopo che Android lo ha fatto partire. */
        var up: JourneyService? = null
            private set
        private const val CHANNEL = "viaggio"
        private const val END = "it.minimapnav.FINE"
    }
}
