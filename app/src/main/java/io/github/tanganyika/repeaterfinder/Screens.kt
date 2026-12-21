package io.github.tanganyika.repeaterfinder

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailSheet(finder: Finder, l: Listing, p: Prediction, close: () -> Unit) {
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SelectionContainer {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Text(l.callsign, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(l.town, style = MaterialTheme.typography.titleMedium)
                if (!l.operational) Text("Listed as not operational", color = MaterialTheme.colorScheme.error)
                if (l.reducedOutput) Text("Listed as on reduced output")
                Spacer(Modifier.height(8.dp))

                p.margins?.let { m ->
                    MarginRow("You hear it", m.hear)
                    m.work?.let { MarginRow("It hears you", it) }
                    var typical by remember(l.id, p) { mutableStateOf<Margins?>(null) }
                    LaunchedEffect(l.id, p) { typical = finder.typicalSpot(l) }
                    typical?.let {
                        if (m.both - it.both >= 6) {
                            Note("This takes it to be on the highest ground in its square. At a typical spot there the worse direction would be ${db(it.both)} (${Chance.of(it.both).label}).")
                        }
                    }
                }
                p.problem?.let { Note(it) }

                Section("On the radio")
                Fact("Receive on", "${Listing.mhz(l.txMhz)} MHz")
                Fact("Shift", l.shiftText)
                if (l.rxMhz > 0 && l.rxMhz != l.txMhz) Fact("Transmit on", "${Listing.mhz(l.rxMhz)} MHz")
                l.ctcss?.let { Fact("CTCSS", "${Listing.trim(it, 1)} Hz") }
                l.colourCode?.let { Fact("DMR colour code", "$it") }
                Fact("Modes", l.modesText)

                Section("The path")
                Fact("Distance", km(p.distanceKm))
                Fact("Bearing", "${p.bearing.roundToInt() % 360}° true (${Geo.compass(p.bearing)})")
                p.margins?.let {
                    Fact("Path loss", "${p.lossDb.roundToInt()} dB, ${p.mode.label}")
                    Fact(
                        "Line of sight",
                        when {
                            p.clearance < 0 -> "blocked, worst ${km(p.blockedAtKm)} from you"
                            p.clearance < 0.6 -> "clear, but only just at ${km(p.blockedAtKm)}"
                            else -> "clear"
                        },
                    )
                    if (p.clearance < 0 && p.mode == Itm.Mode.LINE_OF_SIGHT) {
                        Note("Terrain blocks this path but Longley-Rice treats it as line of sight, so it may be optimistic.")
                    }
                }

                Section("The station")
                Fact("Type", l.kind.single)
                Fact("Locator", l.locator)
                Fact("Radiated power", l.erpDbw?.let { "${watts(it)} ERP" } ?: "not listed; 25 W ERP assumed")
                Fact("Aerial height", l.antennaHeightM?.let { "${it.roundToInt()} m" } ?: "not listed; ${Predictor.ASSUMED_HEIGHT_M.roundToInt()} m assumed")
                if (l.horizontal) Fact("Polarisation", "horizontal")
                Fact("Keeper", l.keeper)
                if (l.doubtfulPlace) Note("The list's grid reference and locator for this one disagree. The grid reference was used, so check the distance looks right for ${l.town}.")
            }
        }
    }
}

private fun watts(dbw: Double): String {
    val w = Math.pow(10.0, dbw / 10)
    return if (w >= 10) "${w.roundToInt()} W" else "${Listing.trim(w, 1)} W"
}

@Composable
private fun MarginRow(what: String, margin: Double) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(what, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(db(margin), Modifier.padding(end = 12.dp))
        ChanceLabel(margin)
    }
}

@Composable
private fun Fact(name: String, value: String) {
    if (value.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(name, Modifier.width(140.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f))
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(finder: Finder, close: () -> Unit) {
    val s = finder.settings
    val uris = LocalUriHandler.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(finder::import) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Section("Your station: ${s.profile.label.lowercase()}")
            key(s.profile) {
                val st = s.station
                fun set(n: Station) = finder.change(finder.settings.let { it.copy(stations = it.stations + (it.profile to n)) })
                NumberField("Power (W)", st.powerW, 0.01..1500.0) { set(finder.settings.station.copy(powerW = it)) }
                NumberField("Aerial height above ground (m)", st.heightM, 0.5..200.0) { set(finder.settings.station.copy(heightM = it)) }
                NumberField("Aerial gain up to 2 m (dBi, free space)", st.gainLow, -30.0..30.0) { set(finder.settings.station.copy(gainLow = it)) }
                NumberField("Aerial gain on 70 cm and up (dBi, free space)", st.gainHigh, -30.0..40.0) { set(finder.settings.station.copy(gainHigh = it)) }
                NumberField(if (s.profile == Profile.HANDHELD) "Loss to your body (dB)" else "Feeder loss (dB)", st.lossDb, 0.0..40.0) { set(finder.settings.station.copy(lossDb = it)) }
            }
            Note("The other two kinds of station are set here when chosen on the main screen.")

            Section("Extra loss: ${s.extraLossDb.roundToInt()} dB")
            Slider(s.extraLossDb.toFloat(), { finder.change(finder.settings.copy(extraLossDb = it.roundToInt().toDouble())) }, valueRange = 0f..40f)
            Note("For trees, buildings and local noise, which the terrain model can't see. If you hear repeaters that are shown as out of reach, lower it; if you can't hear ones shown as likely, raise it.")

            Section("Look for repeaters within")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(50, 100, 150, 200).forEach { r -> FilterChip(s.rangeKm == r, { finder.change(finder.settings.copy(rangeKm = r)) }, { Text("$r km") }) }
            }

            Section("Terrain for use with no signal")
            Note("The terrain under each path is downloaded once and kept. Before a trip, type the place you are going to and get everything within ${s.rangeKm} km of it here. For 100 km that is about 20 MB.")
            OutlinedButton(finder::downloadTerrain, enabled = finder.place != null) {
                Text(if (finder.downloadingTerrain) "Stop" else "Download terrain around ${finder.place?.locator ?: "…"}")
            }
            finder.terrainDownload?.let { Note(it) }

            Section("The repeater list")
            Text(finder.list?.let { "${it.listings.size} entries, ${if (it.imported) "from a file on" else "downloaded"} ${finder.listDate}" } ?: "Not downloaded yet")
            Note("From the RSGB ETCC, who run ukrepeater.net. It is refreshed when it is over 30 days old, or whenever you ask.")
            finder.notice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ finder.refresh(asked = true) }, enabled = !finder.refreshing) { Text(if (finder.refreshing) "Refreshing…" else "Refresh now") }
                OutlinedButton({ pick.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream")) }) { Text("Open a CSV file") }
            }
            TextButton({ uris.openUri(ListStore.CSV_PAGE) }) { Text("Get the CSV from ukrepeater.net") }
            Note("Only needed if refreshing stops working. The CSV has no powers or aerial heights, so predictions from it are rougher.")

            Section("About")
            Note(
                "Version ${BuildConfig.VERSION_NAME}. Predictions use Coverant's method: the Longley-Rice terrain model (ITM 1.2.2), both ways, compared with what each receiver needs. " +
                    "They are medians, and can be 10 dB out either way.\n\nElevation: Terrain Tiles (Mapzen/Tilezen on AWS Open Data) from SRTM, EU-DEM, GMTED2010, ETOPO1 and national datasets.\n\nFree software under the GNU GPL, version 3 or later.",
            )
        }
    }
}

@Composable
private fun NumberField(label: String, value: Double, range: ClosedFloatingPointRange<Double>, set: (Double) -> Unit) {
    var text by remember { mutableStateOf(Listing.trim(value, 2)) }
    val good = text.trim().replace(',', '.').toDoubleOrNull()?.let { it in range } == true
    OutlinedTextField(
        text,
        { t ->
            text = t
            t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in range }?.let(set)
        },
        Modifier.fillMaxWidth().padding(bottom = 4.dp), label = { Text(label) }, singleLine = true, isError = !good,
        supportingText = if (good) null else { { Text("From ${Listing.trim(range.start, 2)} to ${Listing.trim(range.endInclusive, 2)}") } },
        // not Decimal: some keyboards leave the minus sign out of that
        keyboardOptions = KeyboardOptions(keyboardType = if (range.start < 0) KeyboardType.Text else KeyboardType.Decimal),
    )
}
