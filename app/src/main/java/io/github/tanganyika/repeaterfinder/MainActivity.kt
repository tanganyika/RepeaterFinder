package io.github.tanganyika.repeaterfinder

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val finder: Finder by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { App(finder) } }
    }

    override fun onResume() {
        super.onResume()
        finder.onResume()
    }

    override fun onPause() {
        super.onPause()
        finder.stopLocating()
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colours = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF5EEAD4))
        else -> lightColorScheme(primary = Color(0xFF0F766E))
    }
    MaterialTheme(colours, content = content)
}

@Composable
private fun App(finder: Finder) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finder.startLocating() }
    val askLocation = { ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
    LaunchedEffect(Unit) { if (!finder.mayLocate && finder.settings.fixedPlace.isEmpty()) askLocation() }
    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsScreen(finder) { showSettings = false }
    } else {
        MainScreen(finder, askLocation) { showSettings = true }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(finder: Finder, askLocation: () -> Unit, openSettings: () -> Unit) {
    var editPlace by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Repeater Finder") },
            actions = {
                if (finder.refreshing) {
                    CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                } else {
                    IconButton({ finder.refresh(asked = true) }) { Icon(Icons.Default.Refresh, "Refresh the repeater list") }
                }
                IconButton(openSettings) { Icon(Icons.Default.Settings, "Settings") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            PlaceRow(finder) { editPlace = true }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Profile.entries.forEachIndexed { i, p ->
                    SegmentedButton(
                        selected = finder.settings.profile == p,
                        onClick = { finder.change(finder.settings.copy(profile = p)) },
                        shape = SegmentedButtonDefaults.itemShape(i, Profile.entries.size),
                    ) { Text(p.label) }
                }
            }
            QuickFilters(finder) { showFilters = true }
            finder.notice?.let { Notice(it) { finder.notice = null } }
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                finder.progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) }
            }
            Results(finder, Modifier.weight(1f), askLocation, { editPlace = true }) { openId = it }
            StatusLine(finder)
        }
    }

    if (editPlace) PlaceDialog(finder, askLocation) { editPlace = false }
    if (showFilters) FilterSheet(finder) { showFilters = false }
    val open = openId?.let { id -> finder.list?.listings?.find { it.id == id } }
    val prediction = open?.let { finder.predictions[it.id] }
    if (open != null && prediction != null) DetailSheet(finder, open, prediction) { openId = null }
}

@Composable
private fun PlaceRow(finder: Finder, edit: () -> Unit) {
    val p = finder.place
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Change place", onClick = edit).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                p == null -> "Finding where you are…"
                p.typed -> "${finder.settings.fixedPlace} (typed in)"
                else -> "${p.locator}, here" + (p.accuracyM?.let { " (±${it.roundToInt()} m)" } ?: "")
            },
            Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text("Change", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
}

/** One-tap bands and modes; everything else is behind "Filters". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickFilters(finder: Finder, more: () -> Unit) {
    val f = finder.filter
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        AssistChip(more, { Text("Filters") }, leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) })
        if (f.text.isNotBlank()) {
            InputChip(true, { finder.change(f.copy(text = "")) }, { Text("“${f.text.trim()}”") }, trailingIcon = { Icon(Icons.Default.Close, "Clear the search", Modifier.size(18.dp)) })
        }
        finder.bands.forEach { b -> Chip(Listing.bandLabel(b), b in f.bands) { finder.change(f.copy(bands = f.bands.toggle(b))) } }
        VerticalDivider(Modifier.height(24.dp))
        finder.modes.forEach { m -> Chip(m.label, m in f.modes) { finder.change(f.copy(modes = f.modes.toggle(m))) } }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, toggle: () -> Unit) = FilterChip(on, toggle, { Text(label) })

private fun <T> Set<T>.toggle(x: T) = if (x in this) this - x else this + x

@Composable
private fun Notice(text: String, dismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.bodyMedium)
        IconButton(dismiss) { Icon(Icons.Default.Close, "Dismiss", tint = MaterialTheme.colorScheme.onSecondaryContainer) }
    }
}

@Composable
private fun Results(finder: Finder, modifier: Modifier, askLocation: () -> Unit, typePlace: () -> Unit, open: (String) -> Unit) {
    val shown = finder.shown
    if (shown.isEmpty()) {
        Column(modifier.fillMaxWidth().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            val problem = finder.locationProblem
            when {
                finder.place == null && problem != null -> {
                    Text(problem)
                    Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
                        if (!finder.mayLocate) Button(askLocation) { Text("Allow location") }
                        OutlinedButton(typePlace) { Text("Type a place") }
                    }
                }
                finder.place == null -> Text("Waiting for your position…")
                finder.list == null && (finder.loading || finder.refreshing) -> Text("Downloading the repeater list…")
                finder.list == null -> Button({ finder.refresh(asked = true) }) { Text("Try again") }
                finder.progress != null -> Text("Working out the paths…")
                finder.hidden > 0 -> {
                    Text("Nothing in reach matches. ${finder.hidden} more are out of reach.")
                    TextButton({ finder.change(finder.filter.copy(hideOutOfReach = false)) }) { Text("Show them") }
                }
                else -> Text("Nothing within ${finder.settings.rangeKm} km matches these filters.")
            }
        }
        return
    }
    val state = rememberLazyListState()
    // a new order should be read from its top
    LaunchedEffect(finder.filter, finder.settings.profile) { state.scrollToItem(0) }
    LazyColumn(modifier, state) {
        items(shown, key = { it.first.id }) { (l, p) -> ListingRow(l, p, finder.filter.sort) { open(l.id) } }
        if (finder.hidden > 0) item {
            TextButton({ finder.change(finder.filter.copy(hideOutOfReach = false)) }, Modifier.fillMaxWidth()) { Text("Show ${finder.hidden} more that are out of reach") }
        }
    }
}

@Composable
private fun ListingRow(l: Listing, p: Prediction, sort: SortBy, open: () -> Unit) {
    val margin = p.margins?.let { if (sort == SortBy.HEAR) it.hear else it.both }
    Row(Modifier.fillMaxWidth().clickable(onClick = open).height(IntrinsicSize.Min)) {
        Box(Modifier.width(6.dp).fillMaxHeight().background(margin?.let { Color(Chance.of(it).colour) } ?: Color.Transparent))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(l.callsign, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("  ${Listing.mhz(l.txMhz)}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (margin != null) ChanceLabel(margin)
            }
            val small = MaterialTheme.typography.bodyMedium
            Text(
                "${l.town} · ${km(p.distanceKm)} ${Geo.compass(p.bearing)}" + (if (l.operational) "" else " · OFF AIR"),
                style = small, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(l.modesText, l.accessText).filter { it.isNotEmpty() }.joinToString(" · "),
                style = small, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            p.problem?.let { Text(it, style = small, color = MaterialTheme.colorScheme.error) }
        }
    }
    HorizontalDivider()
}

@Composable
fun ChanceLabel(margin: Double) {
    val c = Chance.of(margin)
    Text(
        c.label, Modifier.clip(RoundedCornerShape(6.dp)).background(Color(c.colour)).padding(horizontal = 8.dp, vertical = 2.dp),
        color = Color.White, style = MaterialTheme.typography.labelLarge,
    )
}

fun km(v: Double) = if (v < 10) String.format(java.util.Locale.UK, "%.1f km", v) else "${v.roundToInt()} km"
fun db(v: Double) = "${if (v < 0) "−" else "+"}${kotlin.math.abs(v).roundToInt()} dB"

@Composable
private fun StatusLine(finder: Finder) {
    val list = finder.list ?: return
    Text(
        "${finder.shown.size} shown · list of ${finder.listDate}" + if (list.imported) " (from a file)" else "",
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun PlaceDialog(finder: Finder, askLocation: () -> Unit, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(finder.settings.fixedPlace) }
    val good = Geo.parsePlace(text) != null
    val use = {
        finder.change(finder.settings.copy(fixedPlace = text.trim()))
        close()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Where from?") },
        text = {
            OutlinedTextField(
                text, { text = it }, label = { Text("Locator, grid reference or lat, lon") }, singleLine = true,
                isError = text.isNotBlank() && !good,
                supportingText = { Text("Such as IO91wm, SU 207 764 or 51.50, -0.12") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions { if (good) use() },
            )
        },
        confirmButton = { TextButton(use, enabled = good) { Text("Use this") } },
        dismissButton = {
            TextButton({
                finder.change(finder.settings.copy(fixedPlace = ""))
                if (!finder.mayLocate) askLocation()
                close()
            }) { Text("Use my position") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(finder: Finder, close: () -> Unit) {
    val f = finder.filter
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            OutlinedTextField(
                f.text, { finder.change(f.copy(text = it)) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Callsign, town, locator or frequency") },
                trailingIcon = { if (f.text.isNotEmpty()) IconButton({ finder.change(f.copy(text = "")) }) { Icon(Icons.Default.Close, "Clear") } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            )
            Section("Band")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                finder.bands.forEach { b -> Chip(Listing.bandLabel(b), b in f.bands) { finder.change(f.copy(bands = f.bands.toggle(b))) } }
            }
            Section("Mode")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                finder.modes.forEach { m -> Chip(m.label, m in f.modes) { finder.change(f.copy(modes = f.modes.toggle(m))) } }
            }
            Section("Type")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Kind.entries.forEach { k ->
                    Chip(k.label, k in f.kinds) {
                        // a band or mode that the new types don't have would be a filter nobody can see
                        finder.change(f.copy(kinds = f.kinds.toggle(k)))
                        finder.change(finder.filter.let { n -> n.copy(bands = n.bands.intersect(finder.bands.toSet()), modes = n.modes.intersect(finder.modes.toSet())) })
                    }
                }
            }
            Section("Order")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortBy.entries.forEach { s -> Chip(s.label, s == f.sort) { finder.change(f.copy(sort = s)) } }
            }
            Spacer(Modifier.height(8.dp))
            Toggle("Hide what is out of reach", f.hideOutOfReach) { finder.change(f.copy(hideOutOfReach = it)) }
            Toggle("Hide what is off the air", f.hideOffAir) { finder.change(f.copy(hideOffAir = it)) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween) {
                TextButton({ finder.change(Filter()) }) { Text("Reset") }
                Button(close) { Text("Show ${finder.shown.size}") }
            }
        }
    }
}

@Composable
fun Section(text: String) = Text(text, Modifier.padding(top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Toggle(text: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        Switch(on, null)
    }
}
