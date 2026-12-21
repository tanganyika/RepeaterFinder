package io.github.tanganyika.repeaterfinder

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger

/** Where the paths start from. */
data class Place(val lat: Double, val lon: Double, val accuracyM: Double?, val typed: Boolean) {
    val locator get() = Geo.toLocator(lat, lon)
}

/** Everything the screens show, and the work behind it. */
@OptIn(ExperimentalCoroutinesApi::class)
class Finder(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app.getSharedPreferences("settings", Context.MODE_PRIVATE))
    private val store = ListStore(File(app.filesDir, "list"), Http::get)
    // kept in files, not the cache, so that Android doesn't clear it before a trip with no signal
    private val terrain = Terrain(File(app.filesDir, "terrain"), Http::get)
    private val predictor = Predictor(terrain)
    /** Eight at once: enough to keep a phone's cores and its connection busy. */
    private val workers = Dispatchers.IO.limitedParallelism(8)

    var settings by mutableStateOf(prefs.settings()); private set
    var filter by mutableStateOf(prefs.filter()); private set
    var list by mutableStateOf<ListStore.Saved?>(null); private set
    var loading by mutableStateOf(true); private set
    var refreshing by mutableStateOf(false); private set
    /** something to tell the user about the list, until dismissed or put right */
    var notice by mutableStateOf<String?>(null)
    private var noticeIsOffline = false
    var place by mutableStateOf<Place?>(null); private set
    var locationProblem by mutableStateOf<String?>(null); private set
    var predictions by mutableStateOf<Map<String, Prediction>>(emptyMap()); private set
    /** 0 to 1 while paths are being worked out, else null */
    var progress by mutableStateOf<Float?>(null); private set
    var terrainDownload by mutableStateOf<String?>(null); private set

    /** What the list on the main screen shows. */
    val shown by derivedStateOf {
        val f = filter
        (list?.listings ?: emptyList()).mapNotNull { l ->
            val p = predictions[l.id] ?: return@mapNotNull null
            if (f.accepts(l) && f.reaches(p)) l to p else null
        }.sortedWith(f.order())
    }

    /** How many the "out of reach" switch is hiding. */
    val hidden by derivedStateOf {
        val f = filter
        (list?.listings ?: emptyList()).count { l -> f.accepts(l) && predictions[l.id]?.let { !f.reaches(it) } == true }
    }

    val bands by derivedStateOf {
        (list?.listings ?: emptyList()).filter { filter.kinds.isEmpty() || it.kind in filter.kinds }.map { it.band }.distinct().sortedBy(Listing::bandOrder)
    }
    val modes by derivedStateOf {
        (list?.listings ?: emptyList()).filter { filter.kinds.isEmpty() || it.kind in filter.kinds }.flatMap { it.modes }.distinct().sorted()
    }

    val listDate: String get() = list?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it.fetchedAt)) } ?: ""

    // ---------------------------------------------------------------- the list

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch { connectionIsBack() }
        }
    }

    init {
        viewModelScope.launch {
            list = withContext(Dispatchers.IO) { store.load() }
            loading = false
            usePlace()
            if (store.isOld(list)) refresh(asked = false) else predict()
            connectivity.registerDefaultNetworkCallback(network)
        }
    }

    override fun onCleared() {
        runCatching { connectivity.unregisterNetworkCallback(network) }
        stopLocating()
    }

    private fun connectionIsBack() {
        if (loading) return
        if (noticeIsOffline) notice = null
        noticeIsOffline = false
        if (store.isOld(list)) refresh(asked = false)
        if (progress == null && predictions.values.any { it.margins == null && it.problem?.contains("terrain") == true }) predict()
    }

    /** Called whenever the app comes to the front: the list may have aged while it was away. */
    fun onResume() {
        if (!loading && store.isOld(list)) refresh(asked = false)
        startLocating()
    }

    fun refresh(asked: Boolean) {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                use(withContext(Dispatchers.IO) { store.refresh() })
                notice = null
            } catch (e: IOException) {
                noticeIsOffline = connectivity.activeNetwork == null
                val why = if (noticeIsOffline) "there is no internet connection" else e.message ?: "the download failed"
                notice = when {
                    list == null -> "The repeater list couldn't be downloaded: $why."
                    asked -> "The list couldn't be refreshed: $why. Still using the copy from $listDate."
                    else -> "The list is over 30 days old and couldn't be refreshed: $why. Using the copy from $listDate."
                }
                if (list != null && predictions.isEmpty()) predict()
            } finally {
                refreshing = false
            }
        }
    }

    fun import(uri: Uri) {
        viewModelScope.launch {
            try {
                use(withContext(Dispatchers.IO) {
                    val text = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("it couldn't be opened")
                    store.import(text.toString(Charsets.UTF_8))
                })
                notice = "Using ${list?.listings?.size} repeaters from the file."
            } catch (e: IOException) {
                notice = "That file wasn't used: ${e.message}."
            } catch (e: SecurityException) {
                notice = "That file wasn't used: Android didn't allow it to be read."
            }
        }
    }

    private fun use(s: ListStore.Saved) {
        noticeIsOffline = false
        list = s
        predictions = emptyMap()
        predict()
    }

    // ---------------------------------------------------------------- settings

    fun change(f: Filter) {
        filter = f
        prefs.save(f)
    }

    private var settling: Job? = null

    fun change(s: Settings) {
        val old = settings
        if (s == old) return
        settings = s
        prefs.save(s)
        if (s.fixedPlace != old.fixedPlace) {
            predictions = emptyMap()
            usePlace()
            if (s.fixedPlace.isEmpty()) startLocating() else stopLocating()
        }
        // wait for a slider or a number being typed to come to rest
        settling?.cancel()
        settling = viewModelScope.launch {
            delay(300)
            predict()
        }
    }

    // ---------------------------------------------------------------- where we are

    private val locations = app.getSystemService(LocationManager::class.java)
    private var fix: Location? = null
    private var locating = false
    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) = found(l)
        override fun onProviderEnabled(provider: String) = startLocating()
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Android 9 and earlier crash without it")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    }

    private fun allowed(permission: String) = getApplication<Application>().checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    val mayLocate get() = allowed(Manifest.permission.ACCESS_COARSE_LOCATION) || allowed(Manifest.permission.ACCESS_FINE_LOCATION)

    fun startLocating() {
        if (settings.fixedPlace.isNotEmpty()) return
        if (!mayLocate) {
            locationProblem = "Allow location, or type a place, to see the repeaters near you."
            return
        }
        try {
            val providers = locations.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
            if (providers.isEmpty()) {
                locationProblem = "Location is switched off. Turn it on, or type a place."
                return
            }
            locationProblem = null
            providers.mapNotNull { locations.getLastKnownLocation(it) }.minByOrNull { ageS(it) }?.let(::found)
            if (locating) return
            locating = true
            for (p in providers) locations.requestLocationUpdates(p, 15_000L, 200f, listener)
        } catch (e: SecurityException) {
            locationProblem = "Allow location, or type a place, to see the repeaters near you."
        }
    }

    fun stopLocating() {
        locations.removeUpdates(listener)
        locating = false
    }

    private fun ageS(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000_000

    private fun found(l: Location) {
        val old = fix
        // a rough network fix mustn't push out a good recent one from GPS
        if (old != null && l !== old && ageS(old) - ageS(l) < 60 && l.accuracy > old.accuracy * 2) return
        fix = l
        if (settings.fixedPlace.isEmpty()) usePlace()
    }

    private fun usePlace() {
        val typed = Geo.parsePlace(settings.fixedPlace)
        val now = when {
            typed != null -> Place(typed.lat, typed.lon, null, true)
            else -> fix?.let { Place(it.latitude, it.longitude, it.accuracy.toDouble(), false) }
        }
        place = now
        if (now != null) locationProblem = null
        // paths over real hills change little in a few hundred metres
        val from = predictedFrom
        if (now != null && (from == null || Geo.distanceBearing(from.lat, from.lon, now.lat, now.lon).first > 300)) predict()
    }

    // ---------------------------------------------------------------- the predictions

    private var predicting: Job? = null
    private var predictedFrom: Place? = null

    private fun predict() {
        val from = place ?: return
        val all = list?.listings ?: return
        val s = settings
        predictedFrom = from
        predicting?.cancel()
        predicting = viewModelScope.launch {
            terrain.offline = false
            progress = 0f
            try {
                // the nearest first, as their terrain arrives first and is on the way to the others
                val near = withContext(Dispatchers.Default) {
                    all.map { it to Geo.distanceBearing(from.lat, from.lon, it.area.lat, it.area.lon).first }
                        .filter { it.second <= s.rangeKm * 1000.0 }.sortedBy { it.second }.map { it.first }
                }
                val ids = near.map { it.id }.toSet()
                val results = HashMap(predictions.filterKeys { it in ids })
                val done = AtomicInteger()
                for (some in near.chunked(48)) {
                    val part = some.map { l ->
                        async(workers) {
                            ensureActive()
                            val p = try {
                                predictor.predict(from.lat, from.lon, s.station, l, s.extraLossDb)
                            } catch (e: IOException) {
                                Prediction(l.distanceKm(from), 0.0, problem = "The terrain couldn't be read")
                            }
                            l.id to p
                        }
                    }.awaitAll()
                    results.putAll(part)
                    predictions = HashMap(results)
                    progress = done.addAndGet(some.size).toFloat() / near.size
                }
                if (near.isEmpty()) predictions = emptyMap()
            } finally {
                if (isActive) progress = null
            }
        }
    }

    private fun Listing.distanceKm(from: Place) = Geo.distanceBearing(from.lat, from.lon, area.lat, area.lon).first / 1000

    suspend fun typicalSpot(l: Listing): Margins? {
        val from = place ?: return null
        val s = settings
        return withContext(workers) { runCatching { predictor.typicalSpot(from.lat, from.lon, s.station, l, s.extraLossDb) }.getOrNull() }
    }

    private var terrainJob: Job? = null

    /** Gets all the terrain within range of here, to use where there is no signal. */
    fun downloadTerrain() {
        val from = place ?: return
        if (terrainJob?.isActive == true) {
            terrainJob?.cancel()
            terrainDownload = "Stopped. What was downloaded is kept."
            return
        }
        val range = settings.rangeKm
        terrainJob = viewModelScope.launch {
            val tiles = withContext(Dispatchers.IO) { Terrain.tilesAround(from.lat, from.lon, range * 1000.0).filter { !terrain.has(it.first, it.second) } }
            terrain.offline = false
            val done = AtomicInteger()
            try {
                for (some in tiles.chunked(16)) {
                    some.map { (x, y) -> async(workers) { terrain.store(x, y) } }.awaitAll()
                    terrainDownload = "${done.addAndGet(some.size)} of ${tiles.size} squares…"
                }
                terrainDownload = "All the terrain within $range km of ${from.locator} is on the phone."
            } catch (e: IOException) {
                terrainDownload = "The download stopped after ${done.get()} of ${tiles.size} squares. Try again when the connection is better."
            }
        }
    }

    val downloadingTerrain get() = terrainJob?.isActive == true
}
