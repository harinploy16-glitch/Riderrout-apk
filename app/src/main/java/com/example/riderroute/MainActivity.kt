package com.example.riderroute

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.*
import kotlin.math.*

data class DeliveryStop(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var note: String = "",
    var lat: Double,
    var lng: Double,
    var isStart: Boolean = false,
    var completed: Boolean = false
)

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var mapView: MapView
    private lateinit var stopsRecyclerView: RecyclerView
    private lateinit var stopAdapter: StopAdapter
    private lateinit var searchInput: EditText
    private lateinit var summaryText: TextView
    private lateinit var navBanner: LinearLayout
    private lateinit var navInstructionText: TextView
    private lateinit var routeSpinner: Spinner

    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var routePolyline: Polyline? = null
    private var tts: TextToSpeech? = null
    private var locationManager: LocationManager? = null

    private val routeLists = linkedMapOf<String, MutableList<DeliveryStop>>()
    private var currentRouteName = "วันจันทร์"
    private val stops: MutableList<DeliveryStop>
        get() = routeLists.getOrPut(currentRouteName) { mutableListOf() }

    private var isRoundTrip = false
    private var isNavigating = false
    private var lastSpokenInstruction = ""

    companion object {
        private const val LOCATION_PERMISSION_CODE = 1001
        private const val PREFS_NAME = "RiderRoutePrefs"
        private const val KEY_ALL_ROUTES = "saved_all_routes"
        private const val KEY_ACTIVE_ROUTE = "active_route_name"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val osmBase = File(cacheDir, "osmdroid").apply { mkdirs() }
            val osmTiles = File(osmBase, "tiles").apply { mkdirs() }
            Configuration.getInstance().osmdroidBasePath = osmBase
            Configuration.getInstance().osmdroidTileCache = osmTiles
            Configuration.getInstance().load(this, getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE))
            Configuration.getInstance().userAgentValue = packageName

            loadStopsFromStorage()
            setContentView(buildMainUI())

            try {
                tts = TextToSpeech(this, this)
            } catch (_: Exception) { }

            checkLocationPermission()
            renderAll()
        } catch (e: Throwable) {
            val tv = TextView(this).apply {
                text = "เกิดข้อผิดพลาด:\n${android.util.Log.getStackTraceString(e)}"
                setPadding(32, 32, 32, 32)
                setTextIsSelectable(true)
            }
            setContentView(ScrollView(this).apply { addView(tv) })
        }
    }

    private fun buildMainUI(): View {
        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(28, 22, 28, 22)
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleText = TextView(this).apply {
            text = "RiderRoute"
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnMyLoc = createStyledButton("จุดเริ่มฉัน", "#10B981") { setStartToCurrentLocation() }
        val btnResetDone = createStyledButton("รีเซ็ต ✓", "#D97706") { resetCompletedInCurrentRoute() }
        val btnClear = createStyledButton("ล้างสายนี้", "#E11D48") { clearAllStops() }

        header.addView(titleText)
        header.addView(btnMyLoc)
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(8, 1) })
        header.addView(btnResetDone)
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(8, 1) })
        header.addView(btnClear)
        rootLayout.addView(header)

        val routeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 12, 24, 12)
            gravity = Gravity.CENTER_VERTICAL
        }

        val routeLabel = TextView(this).apply {
            text = "สายส่ง:"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 12, 0)
        }

        routeSpinner = Spinner(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16f
            }
            layoutParams = LinearLayout.LayoutParams(0, 84, 1f)
        }
        refreshRouteSpinner()

        val btnAddRoute = createStyledButton("+ สร้างสาย", "#3B82F6") { showAddRouteDialog() }
        val btnDeleteRoute = createStyledButton("ลบสาย", "#64748B") { deleteCurrentRoute() }

        routeBar.addView(routeLabel)
        routeBar.addView(routeSpinner)
        routeBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(10, 1) })
        routeBar.addView(btnAddRoute)
        routeBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(8, 1) })
        routeBar.addView(btnDeleteRoute)
        rootLayout.addView(routeBar)

        navBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#047857"))
            setPadding(24, 18, 24, 18)
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        navInstructionText = TextView(this).apply {
            text = "กำลังคำนวณเส้นทาง..."
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnCompleteNext = createStyledButton("✓ จุดถัดไป", "#F59E0B") { completeCurrentAndGoNext() }
        val btnStopNav = createStyledButton("หยุด", "#DC2626") { stopInAppNavigation() }
        navBanner.addView(navInstructionText)
        navBanner.addView(btnCompleteNext)
        navBanner.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(8, 1) })
        navBanner.addView(btnStopNav)
        rootLayout.addView(navBanner)

        mapView = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(19.9105, 99.8406))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f)
        }

        val mapEventsReceiver = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                val isFirst = stops.isEmpty()
                val defaultName = if (isFirst) "จุดเริ่มต้น (Start)" else "จุดส่งที่ ${stops.size}"
                val newStop = DeliveryStop(
                    name = defaultName,
                    lat = p.latitude,
                    lng = p.longitude,
                    isStart = isFirst
                )
                addStop(newStop)
                reverseGeocodeAsync(newStop)
                Toast.makeText(this@MainActivity, "ปักหมุด: $defaultName", Toast.LENGTH_SHORT).show()
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean = false
        }
        mapView.overlays.add(MapEventsOverlay(mapEventsReceiver))
        rootLayout.addView(mapView)

        val controlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(24, 16, 24, 16)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.2f)
        }

        summaryText = TextView(this).apply {
            text = "แตะบนแผนที่เพื่อปักหมุด หรือพิมพ์ค้นหาด้านล่าง"
            setTextColor(Color.parseColor("#334155"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 12)
        }
        controlPanel.addView(summaryText)

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = EditText(this).apply {
            hint = "ค้นหาสถานที่ หรือ พิกัด (19.9105, 99.8406)"
            textSize = 14f
            setPadding(24, 20, 24, 20)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                setStroke(2, Color.parseColor("#CBD5E1"))
                cornerRadius = 20f
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSearch = createStyledButton("ค้นหา", "#1E293B") { searchLocation() }
        searchRow.addView(searchInput)
        searchRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(12, 1) })
        searchRow.addView(btnSearch)
        controlPanel.addView(searchRow)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 14)
        }
        val btnOptimize = createStyledButton("จัดลำดับเส้นทางใกล้สุด (Auto)", "#F97316").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnOptimize.setOnClickListener { optimizeRoute() }

        val btnRoundTrip = createStyledButton("ไม่วนกลับ", "#64748B") {
            isRoundTrip = !isRoundTrip
            (it as Button).text = if (isRoundTrip) "วนกลับจุดเริ่ม" else "ไม่วนกลับ"
            drawActualRoadRoute()
        }
        actionRow.addView(btnOptimize)
        actionRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(12, 1) })
        actionRow.addView(btnRoundTrip)
        controlPanel.addView(actionRow)

        stopsRecyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        stopAdapter = StopAdapter(
            onToggleComplete = { stop ->
                stop.completed = !stop.completed
                saveStopsToStorage()
                renderAll()
            },
            onCompleteAndNext = { stop ->
                completeStopAndGoNext(stop)
            },
            onNavigateSingle = { stop ->
                openGoogleMapsSingle(stop)
            },
            onMoveUp = { idx ->
                if (idx > 0) {
                    Collections.swap(stops, idx, idx - 1)
                    updateStartFlags()
                    saveStopsToStorage()
                    renderAll()
                }
            },
            onMoveDown = { idx ->
                if (idx < stops.size - 1) {
                    Collections.swap(stops, idx, idx + 1)
                    updateStartFlags()
                    saveStopsToStorage()
                    renderAll()
                }
            },
            onEdit = { stop -> showEditDialog(stop) },
            onDelete = { stop ->
                stops.remove(stop)
                updateStartFlags()
                saveStopsToStorage()
                renderAll()
            }
        )
        stopsRecyclerView.adapter = stopAdapter
        controlPanel.addView(stopsRecyclerView)

        val bottomNavRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 0)
        }
        val btnVoiceNav = createStyledButton("นำทางในแอป (เสียงไทย)", "#059669").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnVoiceNav.setOnClickListener { startInAppNavigation() }

        val btnGoogleMaps = createStyledButton("เปิด Google Maps รวม", "#2563EB").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnGoogleMaps.setOnClickListener { openGoogleMapsMultiStop() }

        bottomNavRow.addView(btnVoiceNav)
        bottomNavRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(12, 1) })
        bottomNavRow.addView(btnGoogleMaps)
        controlPanel.addView(bottomNavRow)

        rootLayout.addView(controlPanel)
        return rootLayout
    }

    private fun createStyledButton(label: String, hexColor: String, onClick: (View) -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            setPadding(24, 14, 24, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 20f
            }
            setOnClickListener(onClick)
        }
    }

    private fun checkLocationPermission() {
        val fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                LOCATION_PERMISSION_CODE
            )
        } else {
            enableMyLocationOverlay()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_CODE && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            enableMyLocationOverlay()
        }
    }

    private fun enableMyLocationOverlay() {
        try {
            myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(this), mapView).apply {
                enableMyLocation()
            }
            mapView.overlays.add(myLocationOverlay)
        } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    private fun setStartToCurrentLocation() {
        try {
            val loc = myLocationOverlay?.myLocation
            if (loc != null) {
                applyStartLocation(loc.latitude, loc.longitude)
                return
            }
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = lm.allProviders
            val lastKnown = (if (providers.contains(LocationManager.GPS_PROVIDER)) lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) else null)
                ?: (if (providers.contains(LocationManager.NETWORK_PROVIDER)) lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) else null)
            if (lastKnown != null) {
                applyStartLocation(lastKnown.latitude, lastKnown.longitude)
            } else {
                Toast.makeText(this, "กำลังจับสัญญาณ GPS กรุณารอสักครู่แล้วกดอีกครั้ง", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, "กรุณาอนุญาตสิทธิ์ตำแหน่ง GPS ในการตั้งค่าแอป", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyStartLocation(lat: Double, lng: Double) {
        if (stops.isNotEmpty() && stops[0].isStart) {
            stops[0].lat = lat
            stops[0].lng = lng
            stops[0].name = "ตำแหน่งปัจจุบันของฉัน (Start)"
        } else {
            stops.forEach { it.isStart = false }
            stops.add(0, DeliveryStop(name = "ตำแหน่งปัจจุบันของฉัน (Start)", lat = lat, lng = lng, isStart = true))
        }
        mapView.controller.animateTo(GeoPoint(lat, lng))
        saveStopsToStorage()
        renderAll()
        Toast.makeText(this, "ตั้งจุดเริ่มต้นเป็นตำแหน่งปัจจุบันแล้ว", Toast.LENGTH_SHORT).show()
    }

    private fun searchLocation() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) return

        val coordRegex = Regex("^(-?\\d+(\\.\\d+)?)\\s*,\\s*(-?\\d+(\\.\\d+)?)$")
        val match = coordRegex.find(query)
        if (match != null) {
            val lat = match.groupValues[1].toDouble()
            val lng = match.groupValues[3].toDouble()
            val isFirst = stops.isEmpty()
            addStop(DeliveryStop(name = "พิกัด ($lat, $lng)", lat = lat, lng = lng, isStart = isFirst))
            mapView.controller.animateTo(GeoPoint(lat, lng))
            searchInput.text.clear()
            return
        }

        Toast.makeText(this, "กำลังค้นหา...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = URL("https://nominatim.openstreetmap.org/search?format=json&q=$encoded&countrycodes=th&limit=5")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", packageName)
                    setRequestProperty("Accept-Language", "th")
                }
                val response = conn.inputStream.bufferedReader().readText()
                val jsonArray = JSONArray(response)

                runOnUiThread {
                    if (jsonArray.length() == 0) {
                        Toast.makeText(this@MainActivity, "ไม่พบสถานที่ดังกล่าว", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    val names = Array(jsonArray.length()) { i ->
                        jsonArray.getJSONObject(i).getString("display_name")
                    }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("เลือกสถานที่ที่ต้องการเพิ่ม")
                        .setItems(names) { _, which ->
                            val item = jsonArray.getJSONObject(which)
                            val shortName = item.getString("display_name").split(",")[0]
                            val lat = item.getDouble("lat")
                            val lng = item.getDouble("lon")
                            val isFirst = stops.isEmpty()
                            addStop(DeliveryStop(name = shortName, lat = lat, lng = lng, isStart = isFirst))
                            mapView.controller.animateTo(GeoPoint(lat, lng))
                            searchInput.text.clear()
                        }
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "ค้นหาไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun reverseGeocodeAsync(stop: DeliveryStop) {
        Thread {
            try {
                val url = URL("https://nominatim.openstreetmap.org/reverse?format=json&lat=${stop.lat}&lon=${stop.lng}&zoom=18")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", packageName)
                    setRequestProperty("Accept-Language", "th")
                }
                val obj = JSONObject(conn.inputStream.bufferedReader().readText())
                val displayName = obj.optString("display_name", "")
                if (displayName.isNotEmpty()) {
                    val shortName = displayName.split(",").take(2).joinToString(", ")
                    runOnUiThread {
                        stop.name = if (stop.isStart) "จุดเริ่มต้น ($shortName)" else shortName
                        saveStopsToStorage()
                        renderAll()
                    }
                }
            } catch (_: Exception) { }
        }.start()
    }
                val response = conn.inputStream.bufferedReader().readText()
                val jsonArray = JSONArray(response)

                withContext(Dispatchers.Main) {
                    if (jsonArray.length() == 0) {
                        Toast.makeText(this@MainActivity, "ไม่พบสถานที่ดังกล่าว", Toast.LENGTH_SHORT).show()
                        return@withContext
                    }
                    val names = Array(jsonArray.length()) { i ->
                        jsonArray.getJSONObject(i).getString("display_name")
                    }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("เลือกสถานที่ที่ต้องการเพิ่ม")
                        .setItems(names) { _, which ->
                            val item = jsonArray.getJSONObject(which)
                            val shortName = item.getString("display_name").split(",")[0]
                            val lat = item.getDouble("lat")
                            val lng = item.getDouble("lon")
                            val isFirst = stops.isEmpty()
                            addStop(DeliveryStop(name = shortName, lat = lat, lng = lng, isStart = isFirst))
                            mapView.controller.animateTo(GeoPoint(lat, lng))
                            searchInput.text.clear()
                        }
                        .show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "ค้นหาไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun reverseGeocodeAsync(stop: DeliveryStop) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val url = URL("https://nominatim.openstreetmap.org/reverse?format=json&lat=${stop.lat}&lon=${stop.lng}&zoom=18")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", packageName)
                    setRequestProperty("Accept-Language", "th")
                }
                val obj = JSONObject(conn.inputStream.bufferedReader().readText())
                val displayName = obj.optString("display_name", "")
                if (displayName.isNotEmpty()) {
                    val shortName = displayName.split(",").take(2).joinToString(", ")
                    withContext(Dispatchers.Main) {
                        stop.name = if (stop.isStart) "จุดเริ่มต้น ($shortName)" else shortName
                        saveStopsToStorage()
                        renderAll()
                    }
                }
            } catch (_: Exception) { }
        }
    }

    private fun optimizeRoute() {
        if (stops.size < 3) {
            Toast.makeText(this, "ต้องมีอย่างน้อย 3 จุดขึ้นไปจึงจะจัดลำดับได้", Toast.LENGTH_SHORT).show()
            return
        }

        val startStop = stops[0]
        val unvisited = stops.drop(1).toMutableList()
        val optimized = mutableListOf(startStop)
        var current = startStop

        while (unvisited.isNotEmpty()) {
            var nearestIdx = 0
            var minDist = Double.MAX_VALUE
            for (i in unvisited.indices) {
                val d = haversineKm(current.lat, current.lng, unvisited[i].lat, unvisited[i].lng)
                if (d < minDist) {
                    minDist = d
                    nearestIdx = i
                }
            }
            current = unvisited.removeAt(nearestIdx)
            optimized.add(current)
        }

        var improved = true
        while (improved) {
            improved = false
            for (i in 1 until optimized.size - 2) {
                for (j in i + 1 until optimized.size - 1) {
                    val d1 = haversineKm(optimized[i - 1].lat, optimized[i - 1].lng, optimized[i].lat, optimized[i].lng) +
                            haversineKm(optimized[j].lat, optimized[j].lng, optimized[j + 1].lat, optimized[j + 1].lng)
                    val d2 = haversineKm(optimized[i - 1].lat, optimized[i - 1].lng, optimized[j].lat, optimized[j].lng) +
                            haversineKm(optimized[i].lat, optimized[i].lng, optimized[j + 1].lat, optimized[j + 1].lng)
                    if (d2 < d1 - 0.01) {
                        optimized.subList(i, j + 1).reverse()
                        improved = true
                    }
                }
            }
        }

        stops.clear()
        stops.addAll(optimized)
        updateStartFlags()
        saveStopsToStorage()
        renderAll()
        fitMapToBounds()
        Toast.makeText(this, "จัดลำดับเส้นทางใกล้และสั้นที่สุดเรียบร้อย!", Toast.LENGTH_SHORT).show()
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    private fun drawActualRoadRoute() {
        routePolyline?.let { mapView.overlays.remove(it) }
        if (stops.size < 2) {
            summaryText.text = "[$currentRouteName] จุดส่ง: ${stops.size} จุด (เพิ่มอย่างน้อย 2 จุดเพื่อคำนวณเส้นทาง)"
            mapView.invalidate()
            return
        }

        val routePoints = stops.toMutableList()
        if (isRoundTrip && stops.size > 2) {
            routePoints.add(stops[0])
        }

        val coords = routePoints.joinToString(";") { "${it.lng},${it.lat}" }
        val osrmUrl = "https://router.project-osrm.org/route/v1/driving/$coords?overview=full&geometries=geojson"

        Thread {
            try {
                val response = URL(osrmUrl).readText()
                val json = JSONObject(response)
                if (json.getString("code") == "Ok") {
                    val route = json.getJSONArray("routes").getJSONObject(0)
                    val distanceKm = route.getDouble("distance") / 1000.0
                    val durationMin = (route.getDouble("duration") / 60.0).roundToInt()
                    val geoCoords = route.getJSONObject("geometry").getJSONArray("coordinates")

                    val geoPoints = ArrayList<GeoPoint>()
                    for (i in 0 until geoCoords.length()) {
                        val pt = geoCoords.getJSONArray(i)
                        geoPoints.add(GeoPoint(pt.getDouble(1), pt.getDouble(0)))
                    }

                    runOnUiThread {
                        routePolyline = Polyline().apply {
                            setPoints(geoPoints)
                            outlinePaint.color = Color.parseColor("#F97316")
                            outlinePaint.strokeWidth = 12f
                        }
                        mapView.overlays.add(routePolyline)
                        mapView.invalidate()
                        summaryText.text = String.format(
                            "[%s] %d จุด | ระยะทาง: %.1f กม. | เวลา: %d นาที",
                            currentRouteName, stops.size, distanceKm, durationMin
                        )
                    }
                }
            } catch (_: Exception) { }
        }.start()
    }
    private val navLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!isNavigating) return
            val target = stops.drop(1).firstOrNull { !it.completed } ?: run {
                speakThai("คุณส่งครบทุกจุดหมายเรียบร้อยแล้ว")
                stopInAppNavigation()
                return
            }

            mapView.controller.animateTo(GeoPoint(location.latitude, location.longitude))
            val distKm = haversineKm(location.latitude, location.longitude, target.lat, target.lng)

            if (distKm <= 0.04) {
                val msg = "ถึงจุดหมาย ${target.name} แล้วครับ"
                navInstructionText.text = msg
                if (lastSpokenInstruction != msg) {
                    speakThai(msg)
                    lastSpokenInstruction = msg
                }
                return
            }

            Thread {
                try {
                    val url = "https://router.project-osrm.org/route/v1/driving/${location.longitude},${location.latitude};${target.lng},${target.lat}?steps=true&overview=false"
                    val json = JSONObject(URL(url).readText())
                    if (json.getString("code") == "Ok") {
                        val step = json.getJSONArray("routes").getJSONObject(0)
                            .getJSONArray("legs").getJSONObject(0)
                            .getJSONArray("steps").getJSONObject(0)
                        val modifier = step.getJSONObject("maneuver").optString("modifier", "")
                        val distMeters = step.getDouble("distance").roundToInt()
                        val dirThai = when {
                            modifier.contains("left") -> "เลี้ยวซ้าย"
                            modifier.contains("right") -> "เลี้ยวขวา"
                            modifier.contains("uturn") -> "กลับรถ"
                            else -> "ตรงไปตามเส้นทาง"
                        }
                        val instruction = "อีก $distMeters เมตร $dirThai (เหลือ ${String.format("%.1f", distKm)} กม.)"
                        runOnUiThread {
                            navInstructionText.text = instruction
                            if (distMeters <= 150 && lastSpokenInstruction != instruction) {
                                speakThai(instruction)
                                lastSpokenInstruction = instruction
                            }
                        }
                    }
                } catch (_: Exception) { }
            }.start()
        }
    }

    private fun renderAll() {
        mapView.overlays.removeAll { it is Marker }

        stops.forEachIndexed { index, stop ->
            val marker = Marker(mapView).apply {
                position = GeoPoint(stop.lat, stop.lng)
                title = if (index == 0) "จุดเริ่มต้น: ${stop.name}" else "จุดที่ $index: ${stop.name}"
                subDescription = stop.note
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                isDraggable = true
                setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
                    override fun onMarkerDrag(m: Marker?) {}
                    override fun onMarkerDragStart(m: Marker?) {}
                    override fun onMarkerDragEnd(m: Marker) {
                        stop.lat = m.position.latitude
                        stop.lng = m.position.longitude
                        saveStopsToStorage()
                        drawActualRoadRoute()
                    }
                })
            }
            mapView.overlays.add(marker)
        }

        stopAdapter.notifyDataSetChanged()
        drawActualRoadRoute()
        mapView.invalidate()
    }

    private fun fitMapToBounds() {
        if (stops.isEmpty()) return
        val points = stops.map { GeoPoint(it.lat, it.lng) }
        if (points.size == 1) {
            mapView.controller.animateTo(points[0])
        } else {
            val box = BoundingBox.fromGeoPoints(points)
            mapView.zoomToBoundingBox(box, true, 80)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            try {
                tts?.language = Locale("th", "TH")
            } catch (_: Exception) { }
        }
    }

    private fun speakThai(text: String) {
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
        } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    private fun startInAppNavigation() {
        val nextStop = stops.drop(1).firstOrNull { !it.completed }
        if (nextStop == null) {
            Toast.makeText(this, "กรุณาเพิ่มจุดส่งที่ยังไม่เสร็จอย่างน้อย 1 จุด", Toast.LENGTH_SHORT).show()
            return
        }

        isNavigating = true
        navBanner.visibility = View.VISIBLE
        navInstructionText.text = "กำลังนำทางไปยัง: ${nextStop.name}"
        speakThai("เริ่มนำทางไปยัง ${nextStop.name}")

        try {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = locationManager?.allProviders ?: emptyList()
            if (providers.contains(LocationManager.GPS_PROVIDER)) {
                locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2500L, 5f, navLocationListener)
            }
            if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
                locationManager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 5f, navLocationListener)
            }
        } catch (_: Exception) {
            Toast.makeText(this, "กรุณาอนุญาตสิทธิ์ GPS เพื่อติดตามตำแหน่งอัตโนมัติ", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopInAppNavigation() {
        isNavigating = false
        navBanner.visibility = View.GONE
        try {
            locationManager?.removeUpdates(navLocationListener)
            tts?.stop()
        } catch (_: Exception) { }
    }

    private fun completeCurrentAndGoNext() {
        val currentTarget = stops.drop(1).firstOrNull { !it.completed }
        if (currentTarget == null) {
            Toast.makeText(this, "ส่งครบทุกจุดแล้ว!", Toast.LENGTH_SHORT).show()
            return
        }
        completeStopAndGoNext(currentTarget)
    }

    private fun completeStopAndGoNext(stop: DeliveryStop) {
        stop.completed = true
        saveStopsToStorage()
        renderAll()

        val nextStop = stops.drop(1).firstOrNull { !it.completed }
        if (nextStop == null) {
            Toast.makeText(this, "จัดส่งครบทุกจุดหมายเรียบร้อยแล้ว!", Toast.LENGTH_LONG).show()
            speakThai("จัดส่งครบทุกจุดหมายเรียบร้อยแล้วครับ")
            if (isNavigating) stopInAppNavigation()
            return
        }

        lastSpokenInstruction = ""
        mapView.controller.animateTo(GeoPoint(nextStop.lat, nextStop.lng))
        Toast.makeText(this, "ส่งสำเร็จ! เป้าหมายถัดไป: ${nextStop.name}", Toast.LENGTH_SHORT).show()

        if (!isNavigating) {
            startInAppNavigation()
        } else {
            navInstructionText.text = "กำลังนำทางไปยัง: ${nextStop.name}"
            speakThai("ส่งสำเร็จ เป้าหมายถัดไป ${nextStop.name}")
        }
    }

    private val navLocationListener = LocationListener { location: Location ->
        if (!isNavigating) return@LocationListener
        val target = stops.drop(1).firstOrNull { !it.completed } ?: run {
            speakThai("คุณส่งครบทุกจุดหมายเรียบร้อยแล้ว")
            stopInAppNavigation()
            return@LocationListener
        }

        mapView.controller.animateTo(GeoPoint(location.latitude, location.longitude))
        val distKm = haversineKm(location.latitude, location.longitude, target.lat, target.lng)

        if (distKm <= 0.04) {
            val msg = "ถึงจุดหมาย ${target.name} แล้วครับ"
            navInstructionText.text = msg
            if (lastSpokenInstruction != msg) {
                speakThai(msg)
                lastSpokenInstruction = msg
            }
            return@LocationListener
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val url = "https://router.project-osrm.org/route/v1/driving/${location.longitude},${location.latitude};${target.lng},${target.lat}?steps=true&overview=false"
                val json = JSONObject(URL(url).readText())
                if (json.getString("code") == "Ok") {
                    val step = json.getJSONArray("routes").getJSONObject(0)
                        .getJSONArray("legs").getJSONObject(0)
                        .getJSONArray("steps").getJSONObject(0)
                    val modifier = step.getJSONObject("maneuver").optString("modifier", "")
                    val distMeters = step.getDouble("distance").roundToInt()
                    val dirThai = when {
                        modifier.contains("left") -> "เลี้ยวซ้าย"
                        modifier.contains("right") -> "เลี้ยวขวา"
                        modifier.contains("uturn") -> "กลับรถ"
                        else -> "ตรงไปตามเส้นทาง"
                    }
                    val instruction = "อีก $distMeters เมตร $dirThai (เหลือ ${String.format("%.1f", distKm)} กม.)"
                    withContext(Dispatchers.Main) {
                        navInstructionText.text = instruction
                        if (distMeters <= 150 && lastSpokenInstruction != instruction) {
                            speakThai(instruction)
                            lastSpokenInstruction = instruction
                        }
                    }
                }
            } catch (_: Exception) { }
        }
    }

    private fun openGoogleMapsSingle(stop: DeliveryStop) {
        try {
            val uri = Uri.parse("google.navigation:q=${stop.lat},${stop.lng}&mode=d")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.google.android.apps.maps")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${stop.lat},${stop.lng}")))
            } catch (_: Exception) {
                Toast.makeText(this, "ไม่พบแอปแผนที่ในเครื่อง", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openGoogleMapsMultiStop() {
        val active = stops.filterIndexed { idx, s -> idx == 0 || !s.completed }
        if (active.size < 2) {
            Toast.makeText(this, "ต้องมีจุดส่งอย่างน้อย 2 จุด", Toast.LENGTH_SHORT).show()
            return
        }
        val origin = "${active.first().lat},${active.first().lng}"
        val dest = if (isRoundTrip) origin else "${active.last().lat},${active.last().lng}"
        val waypoints = (if (isRoundTrip) active.drop(1) else active.drop(1).dropLast(1))
            .take(9).joinToString("|") { "${it.lat},${it.lng}" }

        var url = "https://www.google.com/maps/dir/?api=1&origin=$origin&destination=$dest&travelmode=driving"
        if (waypoints.isNotEmpty()) url += "&waypoints=$waypoints"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "ไม่สามารถเปิดเบราว์เซอร์หรือ Google Maps ได้", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addStop(stop: DeliveryStop) {
        if (stop.isStart) {
            stops.forEach { it.isStart = false }
            stops.add(0, stop)
        } else {
            stops.add(stop)
        }
        saveStopsToStorage()
        renderAll()
    }

    private fun updateStartFlags() {
        stops.forEachIndexed { index, s -> s.isStart = (index == 0) }
    }

    private fun clearAllStops() {
        AlertDialog.Builder(this)
            .setTitle("ล้างจุดส่งใน \"$currentRouteName\"")
            .setMessage("ต้องการลบจุดส่งทั้งหมดของสายนี้ใช่หรือไม่? (สายวันอื่นจะยังอยู่ครบ)")
            .setPositiveButton("ล้างข้อมูล") { _, _ ->
                stops.clear()
                saveStopsToStorage()
                renderAll()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun resetCompletedInCurrentRoute() {
        if (stops.isEmpty()) return
        stops.forEach { it.completed = false }
        saveStopsToStorage()
        renderAll()
        Toast.makeText(this, "รีเซ็ตสถานะส่งสำเร็จของ $currentRouteName พร้อมวิ่งรอบใหม่แล้ว!", Toast.LENGTH_SHORT).show()
    }

    private fun refreshRouteSpinner() {
        val names = routeLists.keys.toList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        routeSpinner.adapter = adapter
        val selectedIndex = names.indexOf(currentRouteName).coerceAtLeast(0)
        routeSpinner.setSelection(selectedIndex)

        routeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = names[position]
                if (selected != currentRouteName) {
                    currentRouteName = selected
                    saveStopsToStorage()
                    renderAll()
                    fitMapToBounds()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun showAddRouteDialog() {
        val input = EditText(this).apply {
            hint = "เช่น สายแม่สาย, วันเสาร์, รอบบ่าย"
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("สร้างสายส่ง / วันใหม่")
            .setView(input)
            .setPositiveButton("สร้าง") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && !routeLists.containsKey(newName)) {
                    routeLists[newName] = mutableListOf()
                    currentRouteName = newName
                    saveStopsToStorage()
                    refreshRouteSpinner()
                    renderAll()
                    Toast.makeText(this, "สร้างสาย \"$newName\" เรียบร้อย", Toast.LENGTH_SHORT).show()
                } else if (routeLists.containsKey(newName)) {
                    Toast.makeText(this, "มีชื่อสายนี้อยู่แล้ว", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun deleteCurrentRoute() {
        if (routeLists.size <= 1) {
            Toast.makeText(this, "ต้องเหลือสายส่งอย่างน้อย 1 สาย", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("ลบสายส่ง \"$currentRouteName\"")
            .setMessage("ต้องการลบสายส่งนี้และจุดส่งทั้งหมดในสายนี้หรือไม่?")
            .setPositiveButton("ลบสายนี้") { _, _ ->
                routeLists.remove(currentRouteName)
                currentRouteName = routeLists.keys.first()
                saveStopsToStorage()
                refreshRouteSpinner()
                renderAll()
                fitMapToBounds()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showEditDialog(stop: DeliveryStop) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val nameEdit = EditText(this).apply { setText(stop.name); hint = "ชื่อจุดส่ง" }
        val noteEdit = EditText(this).apply { setText(stop.note); hint = "หมายเหตุ (เบอร์โทร / บ้านเลขที่)" }
        layout.addView(nameEdit)
        layout.addView(noteEdit)

        AlertDialog.Builder(this)
            .setTitle("แก้ไขรายละเอียดจุดส่ง")
            .setView(layout)
            .setPositiveButton("บันทึก") { _, _ ->
                if (nameEdit.text.isNotBlank()) stop.name = nameEdit.text.toString().trim()
                stop.note = noteEdit.text.toString().trim()
                saveStopsToStorage()
                renderAll()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun saveStopsToStorage() {
        val rootObj = JSONObject()
        routeLists.forEach { (routeName, stopList) ->
            val arr = JSONArray()
            stopList.forEach { s ->
                arr.put(JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("note", s.note)
                    put("lat", s.lat)
                    put("lng", s.lng)
                    put("isStart", s.isStart)
                    put("completed", s.completed)
                })
            }
            rootObj.put(routeName, arr)
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ALL_ROUTES, rootObj.toString())
            .putString(KEY_ACTIVE_ROUTE, currentRouteName)
            .apply()
    }

    private fun loadStopsFromStorage() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val jsonStr = prefs.getString(KEY_ALL_ROUTES, null)
        routeLists.clear()

        if (jsonStr != null) {
            try {
                val rootObj = JSONObject(jsonStr)
                val keys = rootObj.keys()
                while (keys.hasNext()) {
                    val routeName = keys.next()
                    val arr = rootObj.getJSONArray(routeName)
                    val list = mutableListOf<DeliveryStop>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        list.add(
                            DeliveryStop(
                                id = obj.getString("id"),
                                name = obj.getString("name"),
                                note = obj.optString("note", ""),
                                lat = obj.getDouble("lat"),
                                lng = obj.getDouble("lng"),
                                isStart = obj.getBoolean("isStart"),
                                completed = obj.getBoolean("completed")
                            )
                        )
                    }
                    routeLists[routeName] = list
                }
            } catch (_: Exception) { }
        }

        if (routeLists.isEmpty()) {
            listOf("วันจันทร์", "วันอังคาร", "วันพุธ", "วันพฤหัสบดี", "วันศุกร์", "วันเสาร์", "วันอาทิตย์").forEach { day ->
                routeLists[day] = mutableListOf()
            }
        }

        val savedActive = prefs.getString(KEY_ACTIVE_ROUTE, null)
        currentRouteName = if (savedActive != null && routeLists.containsKey(savedActive)) {
            savedActive
        } else {
            routeLists.keys.first()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::mapView.isInitialized) mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (::mapView.isInitialized) mapView.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            tts?.shutdown()
            locationManager?.removeUpdates(navLocationListener)
        } catch (_: Exception) { }
    }

    inner class StopAdapter(
        private val onToggleComplete: (DeliveryStop) -> Unit,
        private val onCompleteAndNext: (DeliveryStop) -> Unit,
        private val onNavigateSingle: (DeliveryStop) -> Unit,
        private val onMoveUp: (Int) -> Unit,
        private val onMoveDown: (Int) -> Unit,
        private val onEdit: (DeliveryStop) -> Unit,
        private val onDelete: (DeliveryStop) -> Unit
    ) : RecyclerView.Adapter<StopAdapter.StopViewHolder>() {

        inner class StopViewHolder(val container: LinearLayout) : RecyclerView.ViewHolder(container) {
            val badge: TextView = container.getChildAt(0) as TextView
            val infoCol: LinearLayout = container.getChildAt(1) as LinearLayout
            val nameText: TextView = infoCol.getChildAt(0) as TextView
            val noteText: TextView = infoCol.getChildAt(1) as TextView
            val actionsRow: LinearLayout = container.getChildAt(2) as LinearLayout
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StopViewHolder {
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 18, 20, 18)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F8FAFC"))
                    setStroke(2, Color.parseColor("#E2E8F0"))
                    cornerRadius = 20f
                }
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 6, 0, 6) }
            }

            val badge = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(76, 76).apply { setMargins(0, 0, 18, 0) }
            }

            val infoCol = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val nameTv = TextView(parent.context).apply {
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#1E293B"))
            }
            val noteTv = TextView(parent.context).apply {
                textSize = 12f
                setTextColor(Color.parseColor("#EA580C"))
            }
            infoCol.addView(nameTv)
            infoCol.addView(noteTv)

            val actionsRow = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            row.addView(badge)
            row.addView(infoCol)
            row.addView(actionsRow)
            return StopViewHolder(row)
        }

        override fun onBindViewHolder(holder: StopViewHolder, position: Int) {
            val stop = stops[position]
            val isStart = position == 0

            holder.badge.text = when {
                stop.completed -> "✓"
                isStart -> "เริ่ม"
                else -> position.toString()
            }
            holder.badge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    when {
                        stop.completed -> Color.parseColor("#94A3B8")
                        isStart -> Color.parseColor("#10B981")
                        else -> Color.parseColor("#F97316")
                    }
                )
            }
            holder.badge.setOnClickListener { onToggleComplete(stop) }

            holder.nameText.text = stop.name
            holder.noteText.text = if (stop.note.isNotEmpty()) stop.note else String.format("%.4f, %.4f", stop.lat, stop.lng)
            holder.infoCol.setOnClickListener { onEdit(stop) }

            holder.actionsRow.removeAllViews()
            if (!isStart && !stop.completed) {
                holder.actionsRow.addView(createMiniBtn("✓ ถัดไป", "#059669") { onCompleteAndNext(stop) })
            }
            holder.actionsRow.addView(createMiniBtn("นำทาง", "#2563EB") { onNavigateSingle(stop) })
            holder.actionsRow.addView(createMiniBtn("▲", "#64748B") { onMoveUp(position) })
            holder.actionsRow.addView(createMiniBtn("▼", "#64748B") { onMoveDown(position) })
            holder.actionsRow.addView(createMiniBtn("✕", "#E11D48") { onDelete(stop) })
        }

        private fun createMiniBtn(text: String, colorHex: String, onClick: () -> Unit): TextView {
            return TextView(this@MainActivity).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 11f
                setPadding(16, 10, 16, 10)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(colorHex))
                    cornerRadius = 12f
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(6, 0, 0, 0) }
                setOnClickListener { onClick() }
            }
        }

        override fun getItemCount(): Int = stops.size
    }
}
