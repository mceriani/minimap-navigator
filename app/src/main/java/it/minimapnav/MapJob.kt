package it.minimapnav

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import java.io.IOException
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Scarica e aggiorna la mappa senza che nessuno ci pensi: ogni notte, con il Wi-Fi, solo quello che è cambiato. Lo fa partire Android, anche
 * con l'app chiusa. Se Android lo ferma, manca la rete o si parte per un viaggio, la volta dopo riprende da lì.
 */
class MapJob : JobService() {
    @Volatile private var stop = false

    override fun onStartJob(params: JobParameters): Boolean {
        stop = false
        PhoneMap.prepare(this)
        val asked = params.jobId == NOW
        if (asked && Build.VERSION.SDK_INT >= 34) setNotification(params, NOTE, note(null), JOB_END_NOTIFICATION_POLICY_REMOVE)
        if (!running.compareAndSet(false, true)) {
            jobFinished(params, true)
            return false
        }
        Thread({
            val again = try { update(params, asked) } finally {
                PhoneMap.progress = null
                running.set(false)
            }
            // Fermato da Android: ha già deciso lui quando riprovare.
            if (!stop) {
                jobFinished(params, again)
                if (!again) schedule(this, true)
            }
        }, "aggiorna-mappa").start()
        return true
    }

    /** Dà true se bisogna riprovare tra poco. */
    private fun update(params: JobParameters, asked: Boolean): Boolean {
        if (PhoneMap.traveling) { stopped = true; return true }
        val data = PhoneMap.data() ?: return true
        var told = 0L
        val start = System.nanoTime()
        try {
            val changed = MapUpdate(data, WebMapSource(BuildConfig.MAP), { PhoneMap.near }, { stop || PhoneMap.traveling }) { p ->
                PhoneMap.progress = p
                val now = System.nanoTime()
                if (asked && Build.VERSION.SDK_INT >= 34 && now - told > TimeUnit.SECONDS.toNanos(2)) {
                    told = now
                    setNotification(params, NOTE, note(p), JOB_END_NOTIFICATION_POLICY_REMOVE)
                }
            }.run()
            Log.i(TAG, "mappa ${if (changed) "aggiornata" else "già aggiornata"}: ${data.version}, ${(System.nanoTime() - start) / 1_000_000_000} secondi")
            trouble(this, "")
            prefs(this).edit().putLong("controllata", System.currentTimeMillis()).apply()
            return false
        } catch (e: MapUpdate.Stopped) {
            Log.i(TAG, "mappa: mi fermo, riprendo dopo")
            stopped = true
            return true
        } catch (e: MapData.NoRoom) {
            Log.w(TAG, "mappa: ${e.message}")
            trouble(this, "Spazio: ${e.message}")
            // Tra un minuto il telefono sarà pieno uguale: si riprova la notte dopo.
            return false
        } catch (e: IOException) {
            Log.w(TAG, "mappa non aggiornata: ${e.message}")
            trouble(this, "Non sono riuscito ad aggiornarla: riprovo da solo")
            return true
        } catch (e: RuntimeException) {
            Log.e(TAG, "mappa non aggiornata", e)
            trouble(this, "Non sono riuscito ad aggiornarla: riprovo da solo")
            return true
        } finally {
            PhoneMap.changed()
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stop = true
        return true
    }

    private fun note(p: MapUpdate.Progress?): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("mappa", "Mappa sul telefono", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "mappa").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Scarico la mappa d'Italia")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(1000, if (p == null || p.total == 0L) 0 else (p.done * 1000 / p.total).toInt(), p == null).build()
    }

    companion object {
        private const val TAG = "MinimapNav"
        private const val NIGHT = 11
        private const val NOW = 12
        private const val NOTE = 2
        /** Un viaggio ha fermato l'aggiornamento. */
        @Volatile private var stopped = false
        private val running = java.util.concurrent.atomic.AtomicBoolean()
        /** La mappa nuova esce tra le 2 e le 4 e mezza, a seconda dell'ora legale e di quanto fa aspettare GitHub: a quest'ora c'è. */
        private val AT = LocalTime.of(5, 30)

        private fun prefs(c: Context) = c.getSharedPreferences("mappa", Context.MODE_PRIVATE)

        /** Se si vuole la mappa sul telefono. */
        fun wanted(c: Context) = prefs(c).getBoolean("voluta", false)

        /** L'ultima volta che è andato tutto bene. */
        fun checked(c: Context) = prefs(c).getLong("controllata", 0)

        /** Chiesto, ma non ancora partito. */
        fun waiting(c: Context) = !running.get() && c.getSystemService(JobScheduler::class.java).getPendingJob(NOW) != null

        /** L'ultimo problema, a parole, vuoto se è andata bene. */
        fun trouble(c: Context): String = prefs(c).getString("problema", "").orEmpty()
        private fun trouble(c: Context, words: String) = prefs(c).edit().putString("problema", words).apply()

        /** Il prossimo aggiornamento, stanotte. Se è già previsto non cambia niente, a meno che sia [done] quello di adesso. */
        fun schedule(c: Context, done: Boolean = false) {
            val jobs = c.getSystemService(JobScheduler::class.java)
            if (!wanted(c) || !done && jobs.getPendingJob(NIGHT) != null) return
            val now = ZonedDateTime.now()
            val next = now.with(AT).let { if (it.isAfter(now)) it else it.plusDays(1) }
            jobs.schedule(job(c, NIGHT).setMinimumLatency(Duration.between(now, next).toMillis()).setRequiresBatteryNotLow(true).setPersisted(true).build())
        }

        /** Comincia adesso: l'ha chiesto chi usa l'app, che ce l'ha davanti. */
        @SuppressLint("MissingPermission")
        fun start(c: Context) {
            prefs(c).edit().putBoolean("voluta", true).putString("problema", "").apply()
            val job = job(c, NOW)
            if (Build.VERSION.SDK_INT >= 34) job.setUserInitiated(true).setEstimatedNetworkBytes(BYTES, 0) else job.setMinimumLatency(0)
            c.getSystemService(JobScheduler::class.java).schedule(job.build())
            schedule(c)
        }

        /** Si ferma, e ci riprova da solo la notte dopo. Quello che c'è già resta. */
        fun stop(c: Context) {
            val jobs = c.getSystemService(JobScheduler::class.java)
            jobs.cancel(NOW)
            jobs.cancel(NIGHT)
            schedule(c, true)
        }

        /** Non si vuole più la mappa. */
        fun forget(c: Context) {
            prefs(c).edit().clear().apply()
            stop(c)
        }

        /** Dopo un viaggio riprende quello che il viaggio aveva fermato. */
        fun resume(c: Context) {
            if (!stopped || !wanted(c)) return
            stopped = false
            c.getSystemService(JobScheduler::class.java).schedule(job(c, NIGHT).setMinimumLatency(60_000).setPersisted(true).build())
        }

        private fun job(c: Context, id: Int) = JobInfo.Builder(id, ComponentName(c, MapJob::class.java))
            // Mai con i giga del telefono.
            .setRequiredNetwork(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED).build())
            .setBackoffCriteria(TimeUnit.MINUTES.toMillis(10), JobInfo.BACKOFF_POLICY_EXPONENTIAL)

        private const val BYTES = 2_500_000_000L
    }
}
