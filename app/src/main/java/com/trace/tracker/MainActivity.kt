package com.trace.tracker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A single recorded GPS fix. */
data class TrackPoint(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Float,
    val speed: Float,
    val timestamp: Long
) {

    fun distanceTo(other: TrackPoint): Double {
        val result = FloatArray(1)
        Location.distanceBetween(latitude, longitude, other.latitude, other.longitude, result)
        return result[0].toDouble()
    }

    fun encode(): String {
        return "$latitude|$longitude|$accuracy|$speed|$timestamp"
    }

    companion object {
        fun decode(raw: String): TrackPoint? {
            val parts = raw.split("|")
            if (parts.size &lt; 5) return null
            return try {
                TrackPoint(
                    parts[0].toDouble(),
                    parts[1].toDouble(),
                    parts[2].toFloat(),
                    parts[3].toFloat(),
                    parts[4].toLong()
                )
            } catch (error: NumberFormatException) {
                null
            }
        }
    }
}

/** A finished track that is kept in the history list. */
data class SavedTrack(
    val name: String,
    val startedAt: Long,
    val endedAt: Long,
    val distanceMeters: Double,
    val pointCount: Int,
    val gpxPath: String
) {

    fun encode(): String {
        return "$name~$startedAt~$endedAt~$distanceMeters~$pointCount~$gpxPath"
    }

    companion object {
        fun decode(raw: String): SavedTrack? {
            val parts = raw.split("~")
            if (parts.size &lt; 6) return null
            return try {
                SavedTrack(
                    parts[0],
                    parts[1].toLong(),
                    parts[2].toLong(),
                    parts[3].toDouble(),
                    parts[4].toInt(),
                    parts[5]
                )
            } catch (error: NumberFormatException) {
                null
            }
        }
    }
}

/** Persistence layer backed by SharedPreferences. */
object TrackRepository {

    private const val PREFS_NAME = "trace_tracker_prefs"
    private const val KEY_POINTS = "current_track_points"
    private const val KEY_STARTED = "current_track_started"
    private const val KEY_HISTORY = "track_history"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadPoints(context: Context): MutableList&lt;TrackPoint&gt; {
        val raw = prefs(context).getString(KEY_POINTS, "").orEmpty()
        if (raw.isEmpty()) return mutableListOf()
        return raw.split("\n").mapNotNull { TrackPoint.decode(it) }.toMutableList()
    }

    fun startedAt(context: Context): Long {
        return prefs(context).getLong(KEY_STARTED, 0L)
    }

    fun setStartedAt(context: Context, value: Long) {
        prefs(context).edit().putLong(KEY_STARTED, value).apply()
    }

    fun appendPoint(context: Context, point: TrackPoint) {
        val builder = StringBuilder(prefs(context).getString(KEY_POINTS, "").orEmpty())
        if (builder.isNotEmpty()) builder.append('\n')
        builder.append(point.encode())
        prefs(context).edit().putString(KEY_POINTS, builder.toString()).apply()
    }

    fun clearCurrent(context: Context) {
        prefs(context).edit().remove(KEY_POINTS).remove(KEY_STARTED).apply()
    }

    fun history(context: Context): List&lt;SavedTrack&gt; {
        val raw = prefs(context).getString(KEY_HISTORY, "").orEmpty()
        if (raw.isEmpty()) return emptyList()
        return raw.split("\n").mapNotNull { SavedTrack.decode(it) }.reversed()
    }

    fun addTrack(context: Context, track: SavedTrack) {
        val builder = StringBuilder(prefs(context).getString(KEY_HISTORY, "").orEmpty())
        if (builder.isNotEmpty()) builder.append('\n')
        builder.append(track.encode())
        prefs(context).edit().putString(KEY_HISTORY, builder.toString()).apply()
    }

    fun distanceMeters(points: List&lt;TrackPoint&gt;): Double {
        var total = 0.0
        for (index in 1 until points.size) {
            total += points[index].distanceTo(points[index - 1])
        }
        return total
    }
}

/** Colours, formatting and small helpers used by the interface. */
object TraceUi {

    const val COLOR_BACKGROUND = 0xFF0B0F14.toInt()
    const val COLOR_SURFACE = 0xFF141C24.toInt()
    const val COLOR_STROKE = 0xFF24303C.toInt()
    const val COLOR_TEXT = 0xFFF2F5F7.toInt()
    const val COLOR_TEXT_MUTED = 0xFF93A1AC.toInt()
    const val COLOR_ACCENT = 0xFF42D6A4.toInt()

    fun speedColor(speedMs: Float): Int {
        val kmh = speedMs * 3.6
        return when {
            kmh &lt; 1.0 -&gt; 0xFF4FA3FF.toInt()
            kmh &lt; 6.0 -&gt; 0xFF3DDC84.toInt()
            kmh &lt; 15.0 -&gt; 0xFFFFD54F.toInt()
            kmh &lt; 35.0 -&gt; 0xFFFF9800.toInt()
            else -&gt; 0xFFFF5252.toInt()
        }
    }

    fun formatDistance(meters: Double): String {
        return if (meters &lt; 1000.0) {
            String.format(Locale.US, "%.0f m", meters)
        } else {
            String.format(Locale.US, "%.2f km", meters / 1000.0)
        }
    }

    fun formatDuration(millis: Long): String {
        val total = millis / 1000
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun formatTime(timestamp: Long): String {
        return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestamp))
    }

    fun formatDate(timestamp: Long): String {
        return SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(Date(timestamp))
    }
}

/** Writes a GPX 1.1 file for a finished track. */
object GpxWriter {

    fun export(context: Context, points: List&lt;TrackPoint&gt;, name: String): String? {
        if (points.isEmpty()) return null
        return try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val directory = context.getExternalFilesDir(null) ?: context.filesDir
            val file = File(directory, "TRACE_" + stamp + ".gpx")
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            val builder = StringBuilder()
            builder.append("&lt;?xml version=\"1.0\" encoding=\"UTF-8\"?&gt;\n")
            builder.append("&lt;gpx version=\"1.1\" creator=\"TRACE\" xmlns=\"http://www.topografix.com/GPX/1/1\"&gt;\n")
            builder.append("  &lt;trk&gt;\n")
            builder.append("    &lt;name&gt;").append(name).append("&lt;/name&gt;\n")
            builder.append("    &lt;trkseg&gt;\n")
            for (point in points) {
                builder.append("      &lt;trkpt lat=\"").append(point.latitude)
                    .append("\" lon=\"").append(point.longitude).append("\"&gt;\n")
                builder.append("        &lt;time&gt;").append(iso.format(Date(point.timestamp))).append("&lt;/time&gt;\n")
                builder.append("      &lt;/trkpt&gt;\n")
            }
            builder.append("    &lt;/trkseg&gt;\n")
            builder.append("  &lt;/trk&gt;\n")
            builder.append("&lt;/gpx&gt;\n")
            file.writeText(builder.toString())
            file.absolutePath
        } catch (error: Exception) {
            null
        }
    }
}

/** Dark, modern GPS tracker interface. */
class MainActivity : AppCompatActivity() {

    private lateinit var speedView: TextView
    private lateinit var distanceView: TextView
    private lateinit var durationView: TextView
    private lateinit var historyView: LinearLayout
    private lateinit var startButton: MaterialButton
    private lateinit var stopButton: MaterialButton

    private var mapView: MapView? = null
    private var statusView: TextView? = null
    private var pathOverlay: Polyline? = null

    private var points: MutableList&lt;TrackPoint&gt; = mutableListOf()
    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    private val updateListener: (TrackPoint) -&gt; Unit = { point -&gt;
        points = TrackRepository.loadPoints(this@MainActivity)
        redrawPath()
        refreshStats()
        statusView?.text = "Last fix " + TraceUi.formatTime(point.timestamp)
    }

    private val ticker: Runnable = object : Runnable {
        override fun run() {
            refreshStats()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureOsmdroid()
        setContentView(buildContentView())
        points = TrackRepository.loadPoints(this)
        redrawPath()
        refreshStats()
        renderHistory()
        handler.postDelayed(ticker, 1000L)
    }

    override fun onResume() {
        super.onResume()
        mapView?.onResume()
        running = TrackingService.isRunning
        TrackingService.addListener(updateListener)
        updateServiceState()
    }

    override fun onPause() {
        mapView?.onPause()
        TrackingService.removeListener(updateListener)
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        mapView?.onDetach()
        super.onDestroy()
    }

    private fun configureOsmdroid() {
        try {
            val configuration = Configuration.getInstance()
            configuration.load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
            configuration.userAgentValue = applicationContext.packageName
            val baseDir = getExternalFilesDir(null) ?: filesDir
            val basePath = File(baseDir, "osmdroid")
            val tilePath = File(baseDir, "osmdroid/tiles")
            basePath.mkdirs()
            tilePath.mkdirs()
            configuration.osmdroidBasePath = basePath
            configuration.osmdroidTileCache = tilePath
        } catch (error: Exception) {
            Toast.makeText(this, "Map storage is unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildContentView(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(TraceUi.COLOR_BACKGROUND)
        root.setPadding(dp(18), dp(18), dp(18), dp(12))

        val title = TextView(this)
        title.text = "TRACE"
        title.setTextColor(TraceUi.COLOR_ACCENT)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        title.setTypeface(Typeface.DEFAULT_BOLD)
        root.addView(title)

        val subtitle = TextView(this)
        subtitle.text = "Native GPS tracker"
        subtitle.setTextColor(TraceUi.COLOR_TEXT_MUTED)
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        root.addView(subtitle)

        speedView = buildStatValue()
        distanceView = buildStatValue()
        durationView = buildStatValue()

        val statsRow = LinearLayout(this)
        statsRow.orientation = LinearLayout.HORIZONTAL
        statsRow.addView(buildStatCard("SPEED", speedView), weightedParams())
        statsRow.addView(buildStatCard("DISTANCE", distanceView), spacedParams())
        statsRow.addView(buildStatCard("DURATION", durationView), weightedParams())
        root.addView(statsRow, verticalParams())

        root.addView(buildMapFrame(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))

        val status = TextView(this)
        status.setTextColor(TraceUi.COLOR_TEXT_MUTED)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        status.text = "Location permission required"
        statusView = status
        root.addView(status, verticalParams())

        root.addView(buildButtons(), verticalParams())

        val scroll = ScrollView(this)
        historyView = LinearLayout(this)
        historyView.orientation = LinearLayout.VERTICAL
        scroll.addView(historyView)
        scroll.isNestedScrollingEnabled = false
        root.addView(scroll, fillParams())

        return root
    }

    private fun buildStatValue(): TextView {
        val value = TextView(this)
        value.setTextColor(TraceUi.COLOR_TEXT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        value.setTypeface(Typeface.DEFAULT_BOLD)
        value.text = "--"
        return value
    }

    private fun buildStatCard(label: String, value: TextView): MaterialCardView {
        val card = MaterialCardView(this)
        card.radius = dp(16).toFloat()
        card.cardElevation = 0f
        card.strokeWidth = dp(1)
        card.strokeColor = TraceUi.COLOR_STROKE
        card.setCardBackgroundColor(TraceUi.COLOR_SURFACE)

        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(12), dp(10), dp(12), dp(12))

        val caption = TextView(this)
        caption.text = label
        caption.setTextColor(TraceUi.COLOR_TEXT_MUTED)
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        caption.setTypeface(Typeface.DEFAULT_BOLD)
        content.addView(caption)
        content.addView(value)

        card.addView(content)
        return card
    }

    private fun buildMapFrame(): View {
        val frame = FrameLayout(this)
        val created = buildMapView()
        if (created != null) {
            mapView = created
            frame.addView(created)
        } else {
            val fallback = TextView(this)
            fallback.text = "Map unavailable on this device"
            fallback.setTextColor(TraceUi.COLOR_TEXT_MUTED)
            fallback.gravity = Gravity.CENTER
            frame.addView(fallback)
        }
        return frame
    }

    private fun buildMapView(): MapView? {
        return try {
            val view = MapView(this)
            view.setTileSource(TileSourceFactory.MAPNIK)
            view.setUseDataConnection(true)
            view.setBuiltInZoomControls(true)
            view.setMultiTouchControls(true)
            view.isTilesScaledToDpi = true
            view.controller.setZoom(13.5)

            var center: GeoPoint? = null
            if (points.isNotEmpty()) {
                val last = points[points.size - 1]
                center = GeoPoint(last.latitude, last.longitude)
            } else {
                try {
                    if (hasLocationPermissions()) {
                        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                        if (manager != null) {
                            val gps = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                            val network = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                            val best = when {
                                gps != null &amp;&amp; network != null -&gt; if (gps.time &gt;= network.time) gps else network
                                gps != null -&gt; gps
                                else -&gt; network
                            }
                            if (best != null) {
                                center = GeoPoint(best.latitude, best.longitude)
                            }
                        }
                    }
                } catch (_: Exception) { }
                if (center == null) {
                    center = GeoPoint(60.1699, 24.9384)
                }
            }
            view.controller.setCenter(center)
            view.overlays.add(buildPathOverlay(view))
            view.invalidate()
            view
        } catch (error: Exception) {
            null
        }
    }

    private fun buildPathOverlay(map: MapView): Polyline {
        val line = Polyline(map)
        line.outlinePaint.color = 0xFF4FA3FF.toInt()
        line.outlinePaint.strokeWidth = dp(6).toFloat()
        line.outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
        pathOverlay = line
        return line
    }

    private fun buildButtons(): View {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL

        val row1 = LinearLayout(this)
        row1.orientation = LinearLayout.HORIZONTAL

        startButton = MaterialButton(this)
        startButton.text = "Start"
        startButton.setTextColor(0xFF06120C.toInt())
        startButton.setBackgroundColor(TraceUi.COLOR_ACCENT)
        startButton.setOnClickListener { onToggleTracking() }
        row1.addView(startButton, weightedParams())

        stopButton = MaterialButton(this)
        stopButton.text = "Stop"
        stopButton.setOnClickListener { onToggleTracking() }
        row1.addView(stopButton, spacedParams())
        column.addView(row1, verticalParams())

        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL

        val locationButton = MaterialButton(this)
        locationButton.text = "Locate"
        locationButton.setOnClickListener {
            if (!hasLocationPermissions()) {
                requestRuntimePermissions()
            } else {
                try {
                    val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                    var best: Location? = null
                    if (manager != null) {
                        val gps = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        val network = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                        best = when {
                            gps != null &amp;&amp; network != null -&gt; if (gps.time &gt;= network.time) gps else network
                            gps != null -&gt; gps
                            else -&gt; network
                        }
                    }
                    if (best != null) {
                        mapView?.controller?.setCenter(GeoPoint(best.latitude, best.longitude))
                        mapView?.controller?.setZoom(17.0)
                        mapView?.invalidate()
                        statusView?.text = "Centered on last known fix"
                    } else {
                        statusView?.text = "No recent location fix available"
                    }
                } catch (_: Exception) {
                    statusView?.text = "Could not get location"
                }
            }
        }
        row2.addView(locationButton, weightedParams())

        val exportButton = MaterialButton(this)
        exportButton.text = "Export"
        exportButton.setOnClickListener { exportCurrentTrack() }
        row2.addView(exportButton, spacedParams())
        column.addView(row2, verticalParams())

        return column
    }

    private fun onToggleTracking() {
        if (TrackingService.isRunning) {
            stopTracking()
        } else if (hasLocationPermissions()) {
            startTracking()
        } else {
            requestRuntimePermissions()
        }
    }

    private fun hasLocationPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestRuntimePermissions() {
        val permissions = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT &gt;= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        ActivityCompat.requestPermissions(this, permissions.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array&lt;out String&gt;,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        var granted = false
        for (index in permissions.indices) {
            if (index &lt; grantResults.size &amp;&amp; grantResults[index] == PackageManager.PERMISSION_GRANTED) {
                granted = true
            }
        }
        if (granted) {
            startTracking()
        } else {
            statusView?.text = "Location permission denied, tracking disabled"
            Toast.makeText(this, "Location permission is required", Toast.LENGTH_LONG).show()
        }
    }

    private fun startTracking() {
        if (!isProviderAvailable()) {
            statusView?.text = "No location provider available"
            return
        }
        TrackRepository.setStartedAt(this, System.currentTimeMillis())
        TrackingService.start(this)
        running = true
        updateServiceState()
        refreshStats()
    }

    private fun stopTracking() {
        TrackingService.stop(this)
        running = false
        updateServiceState()
        saveCurrentTrackToHistory()
        refreshStats()
    }

    private fun isProviderAvailable(): Boolean {
        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (manager == null) return false
        return try {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ||
                manager.isProviderEnabled(LocationManager.PASSIVE_PROVIDER)
        } catch (error: SecurityException) {
            false
        }
    }

    private fun updateServiceState() {
        running = TrackingService.isRunning
        startButton.isEnabled = !running
        stopButton.isEnabled = running
        if (running) {
            statusView?.text = "Tracking in background"
        } else if (statusView?.text == "Tracking in background") {
            statusView?.text = "Tracking stopped"
        }
    }

    private fun refreshStats() {
        points = TrackRepository.loadPoints(this)
        val distance = TrackRepository.distanceMeters(points)
        val started = TrackRepository.startedAt(this)
        val end = if (points.isEmpty()) 0L else points[points.size - 1].timestamp.toLong()
        val from = if (started &gt; 0L) started else (if (points.isEmpty()) 0L else points[0].timestamp)
        val to = if (running) System.currentTimeMillis() else end
        val duration = if (to &gt; from) to - from else 0L
        val lastSpeed = if (points.isEmpty()) 0f else points[points.size - 1].speed

        speedView.text = String.format(Locale.US, "%.1f km/h", lastSpeed * 3.6)
        speedView.setTextColor(TraceUi.speedColor(lastSpeed))
        distanceView.text = TraceUi.formatDistance(distance)
        durationView.text = TraceUi.formatDuration(duration)
        redrawPath()
    }

    private fun redrawPath() {
        val view = mapView ?: return
        val line = pathOverlay
        if (line == null) return
        try {
            val coordinates = ArrayList&lt;GeoPoint&gt;()
            for (point in points) {
                coordinates.add(GeoPoint(point.latitude, point.longitude))
            }
            line.setPoints(coordinates)
            if (coordinates.isNotEmpty()) {
                view.controller.setCenter(coordinates[coordinates.size - 1])
            }
            view.invalidate()
        } catch (error: Exception) {
            statusView?.text = "Map overlay unavailable"
        }
    }

    private fun renderHistory() {
        historyView.removeAllViews()
        val tracks = TrackRepository.history(this)
        val header = TextView(this)
        header.text = "TRACK HISTORY"
        header.setTextColor(TraceUi.COLOR_TEXT_MUTED)
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        header.setTypeface(Typeface.DEFAULT_BOLD)
        historyView.addView(header, verticalParams())

        if (tracks.isEmpty()) {
            historyView.addView(buildHistoryLine("No saved tracks yet"), verticalParams())
            return
        }
        for (track in tracks) {
            val text = track.name + "  |  " + TraceUi.formatDate(track.startedAt) +
                "  |  " + TraceUi.formatDistance(track.distanceMeters) +
                "  |  " + track.pointCount + " points"
            historyView.addView(buildHistoryLine(text), verticalParams())
        }
    }

    private fun buildHistoryLine(text: String): TextView {
        val line = TextView(this)
        line.text = text
        line.setTextColor(TraceUi.COLOR_TEXT)
        line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        line.setPadding(0, dp(6), 0, dp(6))
        return line
    }

    private fun saveCurrentTrackToHistory() {
        val current = points
        if (current.isEmpty()) return
        val started = TrackRepository.startedAt(this)
        val startedAt = if (started &gt; 0L) started else current[0].timestamp
        val endedAt = current[current.size - 1].timestamp
        val name = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date(startedAt))
        val gpxPath = GpxWriter.export(this, current, "TRACE " + name).orEmpty()
        val track = SavedTrack(
            name,
            startedAt,
            endedAt,
            TrackRepository.distanceMeters(current),
            current.size,
            gpxPath
        )
        TrackRepository.addTrack(this, track)
        TrackRepository.clearCurrent(this)
        points = mutableListOf()
        renderHistory()
        Toast.makeText(this, "Track saved as " + name, Toast.LENGTH_SHORT).show()
    }

    private fun exportCurrentTrack() {
        val current = TrackRepository.loadPoints(this)
        if (current.isEmpty()) {
 Toast.makeText(this, "Nothing to export yet", Toast.LENGTH_SHORT).show()
            return
        }
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val path = GpxWriter.export(this, current, "TRACE " + name)
        if (path == null) {
 Toast.makeText(this, "Export failed", Toast.LENGTH_SHORT).show()
 } else {
 Toast.makeText(this, "GPX saved to " + path, Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun fillParams(): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
 params.setMargins(0, dp(12), 0, 0)
        return params
    }

    private fun verticalParams(): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
 params.setMargins(0, dp(12), 0, 0)
        return params
    }

    private fun horizontalParams(): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
 params.setMargins(0, dp(12), 0, 0)
        return params
    }

    private fun weightedParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    private fun spacedParams(): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
 params.setMargins(dp(8), 0, 0, 0)
        return params
    }

    companion object {
        private const val REQUEST_PERMISSIONS = 42
    }
}
