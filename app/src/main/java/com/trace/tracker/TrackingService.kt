package com.trace.tracker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/** Foreground service that records GPS points while TRACE is tracking. */
class TrackingService : Service(), LocationListener {

    private var locationManager: LocationManager? = null
    private var notificationManager: NotificationManager? = null
    private var lastNotificationUpdate = 0L

    override fun onCreate() {
        super.onCreate()
        notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTracking()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startTracking()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        stopTracking()
        super.onDestroy()
    }

    private fun startTracking() {
        val notification = buildNotification("Waiting for a GPS fix")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: Exception) {
            stopSelf()
            return
        }
        isRunning = true
        startLocationUpdates()
    }

    private fun stopTracking() {
        val manager = locationManager
        if (manager != null) {
            try {
                manager.removeUpdates(this)
            } catch (error: Exception) {
                // Ignore removal problems.
            }
        }
        if (isRunning) {
            isRunning = false
            try {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            } catch (error: Exception) {
                // Ignore foreground stop problems.
            }
        }
    }

    private fun startLocationUpdates() {
        val manager = locationManager ?: return
        try {
            if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
                manager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1000L,
                    0f,
                    this,
                    Looper.getMainLooper()
                )
            } else if (hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                manager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    1000L,
                    0f,
                    this,
                    Looper.getMainLooper()
                )
            }
        } catch (error: SecurityException) {
            stopTracking()
        } catch (error: IllegalArgumentException) {
            // Provider is not available on this device.
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    override fun onLocationChanged(location: Location) {
        val point = TrackPoint(
            location.latitude,
            location.longitude,
            location.accuracy,
            location.speed,
            System.currentTimeMillis()
        )
        TrackRepository.appendPoint(this, point)
        lastPoint = point
        for (listener in listeners.toList()) {
            listener(point)
        }
        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdate >= 2000L) {
            lastNotificationUpdate = now
            val distance = TrackRepository.distanceMeters(TrackRepository.loadPoints(this))
            val speedText = String.format(Locale.US, "%.1f km/h", location.speed * 3.6)
            val text = speedText + "  |  " + TraceUi.formatDistance(distance)
            notificationManager?.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    override fun onProviderEnabled(provider: String) {
        // Provider became available, nothing to do.
    }

    override fun onProviderDisabled(provider: String) {
        // Provider disappeared, keep the last known state.
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "TRACE tracking",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Shows the status of the active track"
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(status: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("TRACE is tracking")
            .setContentText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(0, "Stop tracking", stopIntent)
            .build()
    }

    companion object {

        private const val CHANNEL_ID = "trace_tracking_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.trace.tracker.action.START"
        const val ACTION_STOP = "com.trace.tracker.action.STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastPoint: TrackPoint? = null
            private set

        private val listeners = mutableListOf&lt;(TrackPoint) -&gt; Unit&gt;()

        fun addListener(listener: (TrackPoint) -&gt; Unit) {
            if (!listeners.contains(listener)) {
                listeners.add(listener)
            }
        }

        fun removeListener(listener: (TrackPoint) -&gt; Unit) {
            listeners.remove(listener)
        }

        fun start(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
