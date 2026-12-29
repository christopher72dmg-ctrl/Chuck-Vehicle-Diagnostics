package ca.vehicle.diagnostics

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Ink = Color(0xFF101820)
private val Panel = Color(0xFF1B2933)
private val Accent = Color(0xFF63C7B2)
private val Muted = Color(0xFFAAB8C2)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ChuckApp(this) }
    }
}

@Composable
private fun ChuckApp(context: Context) {
    var enteredCode by remember { mutableStateOf("") }
    var offline by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("Home") }
    var complaint by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf("") }
    var adapterStatus by remember { mutableStateOf("NOT CONNECTED") }
    var adapterDetails by remember { mutableStateOf("Join the ELM327 Wi-Fi in Android settings, then tap CONNECT.") }
    var adapterBusy by remember { mutableStateOf(false) }
    var adapterConnected by remember { mutableStateOf(false) }
    var liveBusy by remember { mutableStateOf(false) }
    var liveRunning by remember { mutableStateOf(false) }
    var baseline by remember { mutableStateOf<TrimPoint?>(null) }
    var comparison by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf<ElmLiveDataResult?>(null) }
    var liveUpdated by remember { mutableStateOf("") }
    var liveStatus by remember { mutableStateOf("Live readings have not been requested yet.") }
    var rpmValue by remember { mutableStateOf("—") }
    var coolantValue by remember { mutableStateOf("—") }
    var voltsValue by remember { mutableStateOf("—") }
    var confirmCodes by remember { mutableStateOf<List<String>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var codeBusy by remember { mutableStateOf(false) }
    var codeStatus by remember { mutableStateOf("Stored trouble codes have not been read.") }
    var codeResultOk by remember { mutableStateOf(false) }
    var storedCodes by remember { mutableStateOf(emptyList<String>()) }
    var vinBusy by remember { mutableStateOf(false) }
    var vinStatus by remember { mutableStateOf("Vehicle VIN has not been requested.") }
    val prefs = remember { context.getSharedPreferences("chuck_vehicle", Context.MODE_PRIVATE) }
    var vinValue by remember { mutableStateOf(prefs.getString("vin", "") ?: "") }
    var vinSource by remember { mutableStateOf(if (vinValue.isBlank()) "" else if (VinTools.isValidVin(vinValue)) "SAVED • RECHECK" else "SAVED • UNVERIFIED") }
    var vehicleSummary by remember { mutableStateOf(if (vinValue.isBlank()) "" else (prefs.getString("vehicle_$vinValue", null) ?: VinTools.summary(vinValue))) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showClearInfoConfirm by remember { mutableStateOf(false) }
    var showOilEditor by remember { mutableStateOf(false) }
    var oilViscosity by remember { mutableStateOf(prefs.getString("oil_viscosity_$vinValue", "") ?: "") }
    var oilCapacity by remember { mutableStateOf(prefs.getString("oil_capacity_$vinValue", "") ?: "") }
    var wixFilter by remember { mutableStateOf(prefs.getString("oil_wix_$vinValue", "") ?: "") }
    var oilSpec by remember { mutableStateOf(prefs.getString("oil_spec_$vinValue", "") ?: "") }
    fun loadOilReference(vin: String) {
        val savedViscosity = prefs.getString("oil_viscosity_$vin", "") ?: ""
        val savedCapacity = prefs.getString("oil_capacity_$vin", "") ?: ""
        val savedWix = prefs.getString("oil_wix_$vin", "") ?: ""
        val savedSpec = prefs.getString("oil_spec_$vin", "") ?: ""

        val car = compactVehicle(vehicleSummary).uppercase()
        // North American applications. Honda owner's manual and AMSOIL Canada fitment catalog.
        val reference = when {
            !VinTools.isValidVin(vin) -> null
            car.startsWith("2008 HONDA FIT •") && "L15A1" in car -> listOf("5W-20", "3.6 L", "57356", "API certified")
            car.startsWith("2011 DODGE GRAND CARAVAN •") && vin[7] == 'G' && "3.6 L" in car -> listOf("5W-30", "5.6 L", "57526", "")
            car.startsWith("2010 DODGE GRAND CARAVAN •") && vin[7] == 'E' && "3.3 L" in car -> listOf("5W-20", "4.7 L", "51348", "")
            car.startsWith("2012 CHRYSLER 200 •") && "3.6 L" in car -> listOf("5W-30", "5.6 L", "57526", "Chrysler MS-6395")
            else -> null
        }
        oilViscosity = savedViscosity.ifBlank { reference?.get(0).orEmpty() }
        oilCapacity = savedCapacity.ifBlank { reference?.get(1).orEmpty() }
        wixFilter = savedWix.ifBlank { reference?.get(2).orEmpty() }
        oilSpec = savedSpec.ifBlank { reference?.get(3).orEmpty() }
    }
    LaunchedEffect(vinValue, vehicleSummary) {
        if (vinValue.isNotBlank() && !showOilEditor) loadOilReference(vinValue)
    }
    fun saveOilReference() {
        prefs.edit()
            .putString("oil_viscosity_$vinValue", oilViscosity.trim())
            .putString("oil_capacity_$vinValue", oilCapacity.trim())
            .putString("oil_wix_$vinValue", wixFilter.trim())
            .putString("oil_spec_$vinValue", oilSpec.trim())
            .apply()
        loadOilReference(vinValue)
        showOilEditor = false
    }
    LaunchedEffect(liveRunning, adapterConnected) {
        if (liveRunning && adapterConnected) {
            while (liveRunning && adapterConnected) {
                if (!liveBusy) {
                    liveBusy = true
                    try {
                    val result = withContext(Dispatchers.IO) {
                        try { WifiElm327.readLiveData(context) }
                        catch (e: Exception) { ElmLiveDataResult(false, "LIVE READ FAILED • ${e.message ?: "Communication error"}", "—", "—", "—") }
                    }
                    rpmValue = result.rpm
                    coolantValue = result.coolant
                    voltsValue = result.volts
                    sample = result.takeIf { it.success }
                    liveStatus = result.message
                    liveUpdated = if (!result.success) "" else java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                    } finally { liveBusy = false }
                }
                delay(2500)
            }
        }
    }
    var lookingUp by remember { mutableStateOf(false) }
    var lookupNote by remember { mutableStateOf("") }
    var lookupId by remember { mutableStateOf(0) }
    fun lookupVehicleDetails(vin: String) {
        val request = ++lookupId
        lookingUp = true
        lookupNote = "Checking NHTSA…"
        vehicleSummary = prefs.getString("vehicle_$vin", null) ?: VinTools.summary(vin)
        loadOilReference(vin)
        thread(name = "ChuckVinLookup") {
            val decoded = VinTools.decodeOnline(vin)
            Handler(Looper.getMainLooper()).post {
                if (request != lookupId || vinValue != vin) return@post
                lookingUp = false
                lookupNote = if (decoded.isNullOrBlank()) "No new details. Retry with internet access." else "NHTSA details saved for offline use."
                if (!decoded.isNullOrBlank()) {
                    vehicleSummary = decoded
                    prefs.edit().putString("vehicle_$vin", decoded).apply()
                }
            }
        }
    }
    fun selectVin(value: String, source: String) {
        if (value != vinValue) {
            storedCodes = emptyList()
            codeResultOk = false
            codeStatus = "Read codes for this vehicle."
            rpmValue = "—"
            coolantValue = "—"
            voltsValue = "—"
            liveUpdated = ""; sample = null; baseline = null; comparison = ""
            liveStatus = "Ready for live data."
            complaint = ""
            finding = ""
        }
        vinValue = value
        vinSource = source
        prefs.edit().putString("vin", value).apply()
        lookupVehicleDetails(value)
    }
    val scannerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val scanned = result.data?.getStringExtra(VinScannerActivity.EXTRA_VIN).orEmpty()
            if (VinTools.isValidVin(scanned)) {
                selectVin(scanned, "SCANNED • CHECK DIGIT OK")
                vinStatus = "VIN scanned."
            }
        }
    }
            var manual by remember { mutableStateOf(false) }
            var entry by remember { mutableStateOf("") }
            val idle = !adapterBusy && !vinBusy && !codeBusy && !liveRunning && !liveBusy
    fun copy(label: String, value: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(label, value))
    }
    val vehicle = compactVehicle(vehicleSummary)
    val sharedCause = when {
        "P0457" in storedCodes && "P0456" in storedCodes -> "One EVAP leak could explain both codes. Check the cap seal and filler neck first, then hoses and purge sealing."
        "P0171" in storedCodes && "P0174" in storedCodes -> "Both banks lean. Check shared intake leaks, air measurement and fuel delivery before suspecting both oxygen sensors."
        else -> ""
    }
    val reference = "Cold soak • Coolant and intake air should be close to ambient before starting.\nKey on, engine off • MAP should be close to barometric pressure.\nWarm gasoline • Look for changing upstream narrowband O₂ voltage in closed loop. These snapshots are too slow to judge switching speed."
    val cycle = "Drive cycles • Incomplete means the test has not finished. Check again after normal driving and an overnight soak. EVAP may need a particular fuel level and temperature. Exact conditions vary by vehicle. Clearing restarts readiness."
    val plan = checkPlan(complaint, storedCodes, sample, comparison, finding)
    fun copyReport() {
        copy("CHUCK report", buildString {
            appendLine(vehicle)
            appendLine("VIN: ${vinValue.ifBlank { "unavailable" }} • $vinSource")
            appendLine(java.util.Date().toString())
            appendLine(codeStatus)
            if (comparison.isNotBlank()) appendLine(comparison)
            storedCodes.forEach { appendLine("$it • ${definition(it)}") }
            if (sharedCause.isNotEmpty()) appendLine(sharedCause)
            if (complaint.isNotBlank()) appendLine("Complaint: $complaint")
            if (complaint.isNotBlank() || finding.isNotBlank() || page == "Notes") {
                appendLine("Offline checks")
                appendLine(plan.text)
                if (finding in plan.options) appendLine("Observation: $finding")
            }
            sample?.let { s ->
                appendLine("Last sample $liveUpdated • ${s.rpm} rpm • coolant ${s.coolant} • ${s.volts}")
                s.readings.forEach { (key,value) -> appendLine("$key: $value") }
                s.tips.forEach { appendLine(it) }
                appendLine(reference)
                appendLine(cycle)
            }
        })
    }
    val scope = rememberCoroutineScope()
    fun captureTrim() {
        if (!idle || testing) return
        val low = baseline
        testing = true
        liveBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { WifiElm327.readLiveData(context, true) }
                val point = result.trimPoint
                comparison = when {
                    point == null -> result.message
                    low == null && point.rpm !in 500..1050 -> "Outside idle window. No baseline saved."
                    low == null -> {
                        baseline = point
                        "Idle saved at ${point.rpm} rpm • ${point.coolant} °C\n" + point.banks.entries.joinToString("\n") {
                            "Bank ${it.key} combined: " + "%+.1f%%".format(it.value)
                        }
                    }
                    point.rpm !in 2350..2650 -> "Outside comparison window. Release throttle. No result."
                    else -> {
                        baseline = null
                        trimComparison(low, point)
                    }
                }
            } finally {
                testing = false
                liveBusy = false
            }
        }
    }
    val vinActions: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = idle, onClick = { entry = ""; manual = true }, modifier = Modifier.weight(1f)) { Text("ENTER VIN") }
                OutlinedButton(enabled = idle, onClick = { scannerLauncher.launch(Intent(context, VinScannerActivity::class.java)) }, modifier = Modifier.weight(1f)) { Text("SCAN VIN") }
            }
    }
    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Accent,
        onBackground = Color.White, onSurface = Color.White
    )) {
        if (offline) {
            OfflineBench({ offline = false }) { copy("CHUCK offline", it) }
            return@MaterialTheme
        }
        Column(
            Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("CHUCK", fontSize = 27.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(adapterStatus, color = if (adapterConnected) Accent else Muted, fontSize = 12.sp)
                }
                IconButton(onClick = { showInfoDialog = true }) {
                    Text("ⓘ", color = Accent, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                }

            }
            if (vinValue.isNotEmpty()) {
                Text(vehicle.substringBefore(" • "), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                val details = vehicle.substringAfter(" • ", "")
                if (details.isNotBlank() && !details.startsWith("Model details")) Text(details, color = Color.White)
                Text("$vinValue  •  $vinSource", color = Muted, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !adapterBusy && !liveRunning && !liveBusy && !codeBusy && !vinBusy,
                    onClick = {
                        page = "Home"
                        adapterBusy = true
                        finding = ""
                        adapterConnected = false
                        storedCodes = emptyList()
                        codeResultOk = false
                        codeStatus = "Read codes for this connection."
                        rpmValue = "—"
                        coolantValue = "—"
                        voltsValue = "—"
                        liveUpdated = ""; sample = null; baseline = null; comparison = ""
                        liveStatus = "Ready for live data."
                        if (vinValue.isNotBlank()) {
                            vinSource = if (VinTools.isValidVin(vinValue)) "SAVED • RECHECK" else "SAVED • UNVERIFIED"
                            vinStatus = "Confirm the saved VIN for this vehicle."
                        }
                        adapterStatus = "CONNECTING"
                        adapterDetails = "Checking adapter connection…"
                        thread(name = "ChuckElmConnect") {
                            val result = WifiElm327.connectAndIdentify(context)
                            Handler(Looper.getMainLooper()).post {
                                adapterBusy = false
                                adapterConnected = result.success
                                adapterStatus = if (result.success) "CONNECTED" else "CONNECTION FAILED"
                                adapterDetails = result.message
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(if (adapterBusy) "CONNECTING…" else "CONNECT") }
                OutlinedButton(
                    enabled = idle,
                    onClick = {
                        page = "VIN"
                        if (adapterConnected) {
                        vinBusy = true
                        vinStatus = "Requesting VIN from the vehicle ECU…"
                        thread(name = "ChuckReadVin") {
                            val result = WifiElm327.readVin(context)
                            Handler(Looper.getMainLooper()).post {
                                vinBusy = false
                                if (VinTools.isValidVin(result.vin)) {
                                    selectVin(result.vin, "ECU • VERIFIED THIS SESSION")
                                }
                                vinStatus = if (result.success && !VinTools.isValidVin(result.vin)) "Check VIN manually • ${result.vin}" else result.message
                            }
                        }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(if (vinBusy) "READING…" else "READ VIN") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = idle,
                        onClick = {
                            page = "Codes"
                            enteredCode = ""
                            if (adapterConnected) {
                            codeBusy = true
                            codeResultOk = false
                            finding = ""
                            storedCodes = emptyList()
                            codeStatus = "STARTING • Connecting to adapter and requesting ECU Mode 03 response…"
                            thread(name = "ChuckReadCodes") {
                                val result = try {
                                    WifiElm327.readStoredCodes(context)
                                } catch (e: Exception) {
                                    ElmTroubleCodeResult(false, "SCAN ERROR • ${e.message ?: "Unexpected communication error"}")
                                }
                                Handler(Looper.getMainLooper()).post {
                                    codeBusy = false
                                    codeResultOk = result.success
                                    storedCodes = result.codes
                                    codeStatus = (if (result.success) "COMPLETE • " else "FAILED • ") + result.message
                                }
                            }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(if (clearing) "CLEARING…" else if (codeBusy) "SCANNING…" else "READ CODES") }
                    Button(
                        enabled = adapterConnected && (liveRunning || idle),
                        onClick = {
                            page = "Live"
                            liveRunning = !liveRunning
                            liveStatus = if (!liveRunning) "Live data stopped." else "Starting repeated ECU readings…"
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(if (liveRunning) "STOP LIVE" else "LIVE DATA") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = idle, onClick = { page = "Oil" }, modifier = Modifier.weight(1f)) { Text("OIL INFO") }
                OutlinedButton(enabled = idle, onClick = { showClearInfoConfirm = true }, modifier = Modifier.weight(1f)) { Text("CLEAR INFO", color = Color(0xFFFFA798)) }
            }
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (page == "Codes" || page == "Live") {
                        TextButton(enabled = !codeBusy, onClick = { copyReport() }) { Text("COPY REPORT + VIN") }
                    }
                    when (page) {
                        "VIN" -> {
                            Text(if (adapterConnected) vinStatus else "Connect to read the VIN, or enter or scan it here.", color = Muted)
                            vinActions()
                            if (vinValue.isNotBlank()) {
                                if (lookupNote.isNotEmpty()) Text(lookupNote, color = Muted)
                                Row {
                                    TextButton(onClick = { copy("VIN", vinValue) }) { Text("Copy VIN") }
                                    TextButton(onClick = { copyReport() }) { Text("Copy all") }
                                    TextButton(enabled = !lookingUp, onClick = { lookupVehicleDetails(vinValue) }) { Text("Retry lookup") }
                                }
                            }
                        }
                        "Codes" -> {
                            Text(if (adapterConnected) "Stored engine codes" else "Connect to scan, or enter a code below.", color = Accent)
                            if (codeBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (adapterConnected) Text(codeStatus, color = if (codeResultOk || codeBusy) Color.White else Color(0xFFFFA798))
                            if (adapterConnected && codeResultOk && storedCodes.isNotEmpty()) {
                                Button(enabled = idle, modifier = Modifier.fillMaxWidth(),
                                    onClick = { confirmCodes = storedCodes.toList() },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB89A), contentColor = Ink)
                                ) { Text("CLEAR CODES") }
                            }
                            if (sharedCause.isNotBlank()) Text(sharedCause, color = Accent)
                            storedCodes.forEach { CodeDetail(it) }
                            if (idle) TextButton(onClick = { page = "Notes" }) { Text("What should I check?") }
                            OutlinedTextField(
                                value = enteredCode,
                                onValueChange = { enteredCode = it.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(5) },
                                label = { Text("Offline code lookup") },
                                placeholder = { Text("Enter code") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (enteredCode.length == 5) CodeDetail(enteredCode)
                            if (idle) TextButton(onClick = { offline = true }) { Text("Compare module codes offline") }
                        }
                        "Live" -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard("ENGINE RPM", rpmValue, Modifier.weight(1f))
                MetricCard("COOLANT", coolantValue, Modifier.weight(1f))
                MetricCard("SYSTEM VOLTS", voltsValue, Modifier.weight(1f))
            }
                    Text(liveStatus, color = Muted, fontSize = 11.sp)
                    if (liveUpdated.isNotBlank()) Text("LIVE SNAPSHOT • $liveUpdated", color = Accent, fontSize = 10.sp)
                            if (!liveRunning) {
                                Text("Fuel trim test • gasoline", color = Accent, fontWeight = FontWeight.Bold)
                                Text("Outdoors, parking brake set, Park or Neutral. Use a helper for the phone. Only where the service procedure permits a no-load test.", fontSize = 13.sp)
                                Text(if (baseline == null) "Warm engine, steady idle, accessories off."
                                    else "Compare at steady 2,500 rpm. Release after sampling or within 20 seconds, even if the app is waiting.", fontSize = 14.sp)
                                if (testing) LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (comparison.isNotBlank()) Text(comparison, color = Color.White)
                                Row {
                                    Button(enabled = idle, onClick = { captureTrim() }) {
                                        Text(if (baseline == null) "Capture idle" else "Compare at 2,500")
                                    }
                                    if (baseline != null) TextButton(enabled = idle, onClick = { baseline = null; comparison = "" }) { Text("Reset") }
                                }
                            } else Text("Stop live data to run the fuel trim test.", color = Accent)
                            sample?.let { s ->
                                s.tips.forEach { Text(it, color = Accent) }
                                Text("Drive cycle", fontWeight = FontWeight.Bold)
                                val monitors = s.readings.filterKeys { " • " in it }
                                if (monitors.isEmpty()) Text("Monitor status unavailable.", color = Muted)
                                monitors.forEach { (k,v) -> Text("$k\n$v") }
                                Text(cycle, color = Muted, fontSize = 13.sp)
                                Text("Sensor readings", fontWeight = FontWeight.Bold)
                                s.readings.filterKeys { " • " !in it }.forEach { (k,v) ->
                                    Row(Modifier.fillMaxWidth()) {
                                        Text(k, Modifier.weight(1f), color = Muted)
                                        Text(v, color = Color.White)
                                    }
                                }
                                Text(reference, color = Muted, fontSize = 13.sp)
                            }
                        }
                        "Oil" -> {
                            Text("Oil & filter", color = Accent, fontWeight = FontWeight.Bold)
                            if (vinValue.isEmpty()) {
                                Text("Read, enter or scan a VIN to see its oil reference.")
                                vinActions()
                            } else {
                                val rows = listOf("Viscosity" to oilViscosity, "With filter" to oilCapacity, "WIX filter" to wixFilter, "Specification" to oilSpec).filter { it.second.isNotBlank() }
                                if (rows.isEmpty()) Text(if (lookingUp) "Checking vehicle details…" else "No oil reference saved for this VIN.")
                                rows.forEach { (label, value) ->
                                    Row(Modifier.fillMaxWidth()) {
                                        Text(label, Modifier.weight(1f), color = Muted)
                                        Text(value, Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                }
                                if (rows.isNotEmpty()) Text("Confirm the vehicle and engine before service.", fontSize = 12.sp, color = Muted)
                                Row {
                                    TextButton(onClick = { showOilEditor = true }) { Text(if (rows.isEmpty()) "Add details" else "Edit details") }
                                    if (rows.isNotEmpty()) TextButton(onClick = { copy("Oil", "$vehicle\nVIN: $vinValue • $vinSource\n" + rows.joinToString("\n") { it.first + ": " + it.second }) }) { Text("Copy") }
                                }
                                if (rows.isEmpty() && !lookingUp) TextButton(onClick = { lookupVehicleDetails(vinValue) }) { Text("Check VIN with NHTSA") }
                            }
                        }
                        "Notes" -> {
                            Text("What happens and when?", color = Accent)
                            OutlinedTextField(value = complaint, onValueChange = { complaint = it; finding = "" },
                                modifier = Modifier.fillMaxWidth(), minLines = 2,
                                placeholder = { Text("Runs rough when cold, or enter P0457 P0456") })
                            Text(if (storedCodes.isEmpty()) "Offline guide • enter symptoms or codes" else
                                "Also using stored codes: " + storedCodes.joinToString(), color = Muted)
                            Text(plan.text, color = Color.White)
                            if (plan.options.isNotEmpty()) {
                                Text("What did you find?", color = Accent)
                                plan.options.forEach { choice ->
                                    OutlinedButton(onClick = { finding = if (finding == choice) "" else choice },
                                        modifier = Modifier.fillMaxWidth()) {
                                        Text(if (finding == choice) "✓ $choice" else choice)
                                    }
                                }
                            }
                            TextButton(onClick = { copyReport() }) { Text("COPY REPORT + VIN") }
                        }
                        else -> {
                            Text(adapterDetails, color = Color.White)
                            if (idle) TextButton(onClick = { page = "Notes" }) { Text("Describe a symptom") }
                            if (!adapterConnected && idle) OutlinedButton(onClick = { offline = true },
                                modifier = Modifier.fillMaxWidth()) { Text("TRY OFFLINE DEMO") }
                        }
                    }
                }
            }
            if (manual) {
                val valid = VinTools.isValidVin(entry)
                val formatted = entry.matches(Regex("[A-HJ-NPR-Z0-9]{17}")) && entry.toSet().size > 1
                AlertDialog(onDismissRequest = { manual = false }, title = { Text("Enter VIN") },
                    text = { Column {
                        OutlinedTextField(value = entry, onValueChange = { entry = it.uppercase().filterNot { c -> c.isWhitespace() || c == '-' } }, singleLine = true, label = { Text("VIN • ${entry.length}/17") })
                        Text(when {
                            !formatted -> "Enter 17 letters or digits excluding I, O and Q. You can read codes without a VIN."
                            !valid -> "Check digit does not match. Verify every character. Some markets use a different VIN format. This VIN will be marked unverified."
                            else -> "Check digit matches."
                        })
                        Text("Saving requests vehicle details from NHTSA when online.", fontSize = 12.sp)
                    } },
                    confirmButton = { TextButton(enabled = formatted, onClick = {
                        selectVin(entry, if (valid) "MANUAL • CHECK DIGIT OK" else "MANUAL • UNVERIFIED")
                        vinStatus = "VIN entered manually."
                        manual = false
                    }) { Text(if (valid) "SAVE" else "SAVE UNVERIFIED") } },
                    dismissButton = { TextButton(onClick = { manual = false }) { Text("CANCEL") } })
            }
            if (showOilEditor) {
                AlertDialog(
                    onDismissRequest = { showOilEditor = false; loadOilReference(vinValue) },
                    title = { Text("Oil & Filter Reference") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = oilViscosity, onValueChange = { oilViscosity = it }, label = { Text("Oil viscosity (e.g. 5W-30)") }, singleLine = true)
                            OutlinedTextField(value = oilCapacity, onValueChange = { oilCapacity = it }, label = { Text("Capacity with filter (e.g. 5.7 L)") }, singleLine = true)
                            OutlinedTextField(value = wixFilter, onValueChange = { wixFilter = it }, label = { Text("WIX filter number") }, singleLine = true)
                            OutlinedTextField(value = oilSpec, onValueChange = { oilSpec = it }, label = { Text("Oil specification (optional)") }, singleLine = true)
                            Text("Saved separately for this VIN. Confirm specs for the exact engine before servicing.", color = Muted, fontSize = 11.sp)
                        }
                    },
                    confirmButton = { TextButton(onClick = { saveOilReference() }) { Text("SAVE") } },
                    dismissButton = { TextButton(onClick = { showOilEditor = false; loadOilReference(vinValue) }) { Text("CANCEL") } }
                )
            }
            confirmCodes?.let { snapshot ->
                AlertDialog(
                    onDismissRequest = { confirmCodes = null },
                    title = { Text("Clear all emissions codes?") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(snapshot.joinToString())
                            Text("Park first. Ignition ON, engine OFF.")
                            Text("This erases freeze-frame data and resets emissions readiness. ABS and permanent codes stay.")
                            Text("Continue?")
                        }
                    },
                    dismissButton = { TextButton(onClick = { confirmCodes = null }) { Text("NO") } },
                    confirmButton = {
                        TextButton(enabled = idle && adapterConnected && !clearing, onClick = {
                            if (confirmCodes != null && !codeBusy) {
                                confirmCodes = null
                                sample = null; baseline = null; comparison = ""
                                liveUpdated = ""
                                clearing = true
                                codeBusy = true
                                codeResultOk = false
                                codeStatus = "Checking codes and RPM before clearing…"
                                thread(name = "ChuckClearCodes") {
                                    val result = try {
                                        WifiElm327.clearEmissionsCodes(context, snapshot)
                                    } catch (e: Exception) {
                                        ElmTroubleCodeResult(false, "Clear status unknown. Read codes again.")
                                    }
                                    Handler(Looper.getMainLooper()).post {
                                        storedCodes = result.codes
                                        codeResultOk = result.success
                                        codeStatus = result.message + "\nBefore request: " + snapshot.joinToString()
                                        clearing = false
                                        codeBusy = false
                                    }
                                }
                            }
                        }) { Text("YES") }
                    }
                )
            }
            if (showClearInfoConfirm) {
                AlertDialog(
                    onDismissRequest = { showClearInfoConfirm = false },
                    title = { Text("Clear vehicle information?") },
                    text = { Text("This clears the VIN and current vehicle/live-data display. Saved oil and filter references for this VIN will remain saved. It will not erase trouble codes from the vehicle.") },
                    confirmButton = { TextButton(onClick = {
                        page = "Home"
                        enteredCode = ""
                        complaint = ""
                        finding = ""
                        prefs.edit().remove("vin").apply()
                        vinValue = ""
                        vinSource = ""
                        vehicleSummary = ""
                        vinStatus = "Vehicle VIN has not been requested."
                        liveRunning = false
                        liveBusy = false
                        liveUpdated = ""; sample = null; baseline = null; comparison = ""
                        liveStatus = "Live readings have not been requested yet."
                        rpmValue = "—"
                        coolantValue = "—"
                        voltsValue = "—"
                        codeBusy = false
                        codeStatus = "Stored trouble codes have not been read."
                        codeResultOk = false
                        storedCodes = emptyList()
                        oilViscosity = ""
                        oilCapacity = ""
                        wixFilter = ""
                        oilSpec = ""
                        showClearInfoConfirm = false
                    }) { Text("CLEAR") } },
                    dismissButton = { TextButton(onClick = { showClearInfoConfirm = false }) { Text("CANCEL") } }
                )
            }
            if (showInfoDialog) {
                AlertDialog(
                    onDismissRequest = { showInfoDialog = false },
                    title = { Text("About Chuck") },
                    text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("Join the adapter Wi-Fi and tap Connect. Read VIN also offers camera and keyboard entry. VIN decoding uses NHTSA. Oil references stay on this device. Clear Info only resets the display. Clear Codes requests an emissions reset after confirmation.")
                        TextButton(enabled = idle, onClick = { showInfoDialog = false; page = "Notes" }) { Text("Symptoms & notes") }
                        TextButton(enabled = idle, onClick = { showInfoDialog = false; context.startActivity(Intent(context, DeviceBenchActivity::class.java)) }) { Text("Device bench test") }
                    } },
                    confirmButton = { TextButton(onClick = { showInfoDialog = false }) { Text("CLOSE") } }
                )
            }
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Text(value, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}


private fun compactVehicle(summary: String): String =
    Regex("""\b(\d+\.\d+)\s*L\b""").replace(summary) {
        String.format(java.util.Locale.US, "%.1f L", it.groupValues[1].toDouble())
    }.replace("FWD/Front-Wheel Drive", "FWD").replace("RWD/Rear-Wheel Drive", "RWD")

private fun definition(code: String): String {
    val number = code.drop(1).toIntOrNull()
    val detail = when {
        !code.matches(Regex("[PBCU][0-3][0-9A-F]{3}")) -> "Check the format, e.g. P0302."
        code in networkTargets -> "Lost communication with ${networkTargets[code]}. Verify whether the fault is current and whether the module responds now."
        code == "P0300" -> "Random or multiple misfires. Compare cylinder counts, fuel trims and freeze-frame load."
        code.startsWith("P") && number != null && number in 301..312 ->
            "Cylinder ${number - 300} misfire. Compare ignition (gasoline), injector operation and compression with other cylinders."
        code.startsWith("P") && number != null && number in 201..212 ->
            "Cylinder ${number - 200} injector circuit. Inspect the connector and harness. Check for shared supply faults."
        code.startsWith("P") && number != null && number in 351..359 ->
            "Ignition coil ${'A' + (number - 351)} circuit. Confirm coil location from the engine diagram before testing."
        else -> when (code) {
            "P0101" -> "Airflow reading outside expected range. Inspect the intake duct and compare measured airflow with engine load."
            "P0128" -> "Coolant below expected thermostat temperature. Compare cold sensor readings with ambient temperature and review warm-up."
            "P0171", "P0174" -> "Lean mixture, bank ${if (code == "P0171") 1 else 2}. Compare fuel trims at idle and under load. Check for unmetered air."
            "P0172", "P0175" -> "Rich mixture, bank ${if (code == "P0172") 1 else 2}. Check fuel trims, fuel pressure data and purge operation."
            "P0420", "P0430" -> "Low catalyst efficiency, bank ${if (code == "P0420") 1 else 2}. Review misfires, exhaust leaks and oxygen sensor data first."
            "P0457" -> "EVAP leak. Check for a loose or missing fuel cap and inspect the seal."
            "P0442", "P0455", "P0456" -> "EVAP leak (${when (code) { "P0455" -> "large"; "P0456" -> "very small"; else -> "small" }}). Inspect filler seal, hoses and purge valve."
            "P0700" -> "Transmission controller requested the warning light. Read the transmission module for the underlying fault."
            "P0299" -> "Boost below target. Compare requested and actual boost and inspect charge-air hoses."
            "P0087" -> "Fuel rail pressure below target. Compare commanded and measured pressure and review fuel supply history."
            else -> "No offline definition yet. Verify the vehicle, module and manufacturer description."
        }
    }
    return detail
}

@Composable
private fun CodeDetail(code: String) {
    val detail = definition(code)
    Text(code, color = Accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Text(detail, color = Color.White)
}

internal fun trimComparison(low: TrimPoint, high: TrimPoint): String = buildString {
    appendLine("Release throttle. Combined short + long trim")
    appendLine("Expected near 0% • ±10% is a screening guide, not a factory limit.")
    appendLine("${low.rpm} rpm / ${low.coolant} °C → ${high.rpm} rpm / ${high.coolant} °C")
    for (bank in low.banks.keys + high.banks.keys) {
        val a = low.banks[bank]
        val b = high.banks[bank]
        if (a == null || b == null) {
            appendLine("Bank $bank • incomplete pair, no comparison.")
            continue
        }
        appendLine("Bank $bank • " + "%+.1f%% → %+.1f%% (%+.1f points)".format(a,b,b-a))
        appendLine(when {
            a >= 20 && a-b > 15 && b >= -10 -> "Large idle correction falls with RPM. Check intake and PCV leaks first. Confirm with a leak test before replacing an O₂ sensor."
            a > 10 && b > 10 -> "Adding fuel at both speeds. Check fuel delivery, air metering and upstream exhaust leaks."
            a < -10 || b < -10 -> "Removing fuel. Check purge flow, injector leakage and fuel pressure."
            a > 10 -> "High idle correction. Recheck intake sealing and purge operation."
            b > 10 -> "Correction rises above idle. Check air metering and fuel delivery."
            else -> "Both averages within the screening band. Review freeze-frame conditions if the fault returns."
        })
    }
}


private val networkTargets = mapOf(
    "U0100" to "engine controller (PCM/ECM)",
    "U0101" to "transmission controller (TCM)",
    "U0121" to "anti-lock brakes (ABS)",
    "U0140" to "body controller (BCM)",
    "U0151" to "restraints controller (SRS)"
)

private const val exampleNetwork = "PCM U0121\nTCM U0121\nBCM U0121\nABS NO REPLY\nSRS OK"

@Composable
private fun OfflineBench(close: () -> Unit, copyText: (String) -> Unit) {
    androidx.activity.compose.BackHandler { close() }
    var manual by remember { mutableStateOf(false) }
    var notes by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var recovered by remember { mutableStateOf(false) }
    var trim by remember { mutableStateOf(false) }
    var improved by remember { mutableStateOf(true) }
    val title = when {
        manual -> "MANUAL NOTES • NO SCAN"
        trim -> "DEMO • FUEL TRIM"
        else -> "DEMO • MODULES"
    }
    Column(Modifier.fillMaxSize().background(Ink).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Color(0xFFFFD18A), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = close) { Text("BACK") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { manual = false; trim = false }) { Text("Modules") }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { manual = false; trim = true }) { Text("Trims") }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = { manual = true; trim = false }) { Text("My data") }
            }
            if (trim) {
                Text("P0171 • Lean bank 1", fontSize = 20.sp, color = Accent)
                Text("Simulated averages from a warm engine in closed loop.")
                val result = trimComparison(TrimPoint(725,90,mapOf(1 to 24.0)),
                    TrimPoint(2500,91,mapOf(1 to if (improved) 4.0 else 23.0)))
                Text(result)
                Button(onClick = { improved = !improved }) {
                    Text(if (improved) "What if it stays high?" else "Show correction dropping")
                }
            } else {
                if (manual) {
                    Text("Enter one reporting module per line, then a code or status. Use the same name each time. This stays separate from vehicle scans.", color = Muted)
                    OutlinedTextField(value = notes, onValueChange = { notes = it.take(3000) },
                        label = { Text("Module reports") }, minLines = 3, maxLines = 7,
                        placeholder = { Text("PCM U0121\nBCM U0121\nABS NO REPLY") },
                        modifier = Modifier.fillMaxWidth())
                    Text("Status options: OK, NO REPLY, UNKNOWN. Code example: PCM U0121 STORED.", color = Muted, fontSize = 12.sp)
                } else {
                    Text("Simulated scan • tap the button to change the ABS response.")
                    Button(onClick = { recovered = !recovered }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (recovered) "Simulate lost ABS reply" else "Simulate ABS responding again")
                    }
                }
                val input = if (manual) notes else if (recovered)
                    exampleNetwork.replace("NO REPLY","OK").replace("U0121","U0121 STORED") else exampleNetwork
                val lines = input.uppercase().lines().filter { it.isNotBlank() }.map { it.trim().replace(Regex("\\s+")," ") }
                val grouped = linkedMapOf<String,MutableSet<String>>()
                val statuses = mutableMapOf<String,String>()
                val report = mutableListOf<String>()
                for (line in lines) {
                    val from = line.substringBefore(' ')
                    val data = line.substringAfter(' ', "")
                    val code = data.substringBefore(' ')
                    val color = when {
                        data in listOf("OK","NO REPLY","UNKNOWN") -> {
                            statuses[from] = if (statuses[from] == null || statuses[from] == data) data else "CONFLICT"
                            when(data) {
                                "OK" -> Accent
                                "NO REPLY" -> Color(0xFFFFA798)
                                else -> Muted
                            }
                        }
                        data.matches(Regex("[PBCU][0-3][0-9A-F]{3}( STORED| ACTIVE)?")) -> {
                            if (code in networkTargets) grouped.getOrPut(code) { linkedSetOf() }.add(from)
                            Color(0xFFFFD18A)
                        }
                        else -> Muted
                    }
                    val label = when {
                        data in listOf("OK","NO REPLY","UNKNOWN") -> "$from • $data"
                        data.matches(Regex("[PBCU][0-3][0-9A-F]{3}( STORED| ACTIVE)?")) ->
                            "$from → $data\n" + (networkTargets[code] ?: definition(code))
                        else -> "Check format • $line"
                    }
                    report.add(label)
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Text(label, Modifier.padding(12.dp), color = color, fontWeight = FontWeight.SemiBold)
                    }
                }
                for ((code, sources) in grouped) {
                    val target = networkTargets.getValue(code)
                    val aliases = target.substringAfter('(').substringBefore(')').split('/')
                    val status = aliases.mapNotNull { statuses[it] }.distinct()
                    val next = when {
                        status.size > 1 || "CONFLICT" in status -> "Conflicting responses. Separate the scans by time."
                        "OK" in status -> "Responding now. Check whether complaints are stored or active. Review voltage history and intermittent connections."
                        "NO REPLY" in status -> "No reply reported. Verify tool coverage and access, then check the wiring diagram for shared power, grounds and network connections."
                        else -> "Current response unknown. Confirm module fitment, tool coverage and communication first."
                    }
                    val finding = "${sources.size} reporting • ${sources.joinToString()}\n$target\n$next"
                    report.add(finding)
                    Text(finding, color = Accent)
                }
                if (lines.isNotEmpty()) {
                    Text("Arrows show reported faults, not physical wiring. A communication code alone does not prove a failed module.", fontSize = 13.sp, color = Muted)
                    Row {
                        TextButton(onClick = { copyText(title + "\n" + report.joinToString("\n")) }) { Text("Copy summary") }
                        if (manual) TextButton(onClick = { notes = "" }) { Text("Clear notes") }
                    }
                }
            }
        }
    }
}

private data class CheckPlan(val text: String, val options: List<String> = emptyList())

// Screening prompts only. No commands are sent and typed codes never enter the ECU scan.
private fun checkPlan(note: String, scanned: List<String>, live: ElmLiveDataResult?,
                      comparison: String, finding: String): CheckPlan {
    val words = note.lowercase()
    fun mentions(vararg phrases: String) = phrases.any { it in words }
    val typed = Regex("\\b[PBCU][0-3][0-9A-F]{3}\\b").findAll(note.uppercase()).map { it.value }.toList()
    val codes = (typed + scanned).distinct()
    val prompts = mutableListOf<String>()
    var choices = emptyList<String>()
    val cold = mentions("cold", "first start", "overnight", "morning")
    val misfires = codes.filter { it.matches(Regex("P03(0[0-9]|1[0-2])")) }
    val lean = codes.any { it == "P0171" || it == "P0174" } || mentions("lean", "vacuum leak")
    val rough = misfires.isNotEmpty() || mentions("rough", "misfir", "stumble", "shakes", "runs bad")
    val evap = codes.any { it in listOf("P0442","P0455","P0456","P0457") } ||
        mentions("gas cap", "fuel cap", "evap", "gascap")
    if (cold && (rough || mentions("hard start", "slow start", "hard to start"))) {
        prompts.add("Cold start\nBefore the first start after an overnight soak, compare coolant and intake air with actual outdoor temperature. They should be close unless the engine was heated. A biased temperature reading can change start-up fueling.")
        if (live?.rpm == "0") {
            val intake = live.readings["Intake air"] ?: "unavailable"
            prompts.add("Last stopped-engine sample • coolant ${live.coolant} • intake $intake. Confirm it was cold before comparing.")
        }
        choices = listOf("Temperatures agree", "One reading looks wrong")
        when (finding) {
            choices[0] -> prompts.add("Next • Record which cylinders misfire on the first start and whether the same fault persists warm. Compare the same conditions after repairs.")
            choices[1] -> prompts.add("Next • Rule out a block heater or residual heat. Repeat after a full soak. If the mismatch persists, check that sensor’s connector and wiring against service data.")
        }
    }
    if (misfires.isNotEmpty()) {
        val cylinders = misfires.filterNot { it == "P0300" }.map { it.takeLast(2).toInt() }
        prompts.add(if (cylinders.isEmpty()) "Multiple misfires • Look for shared air, fuel or ignition problems. Save freeze-frame data before clearing."
            else "Misfire on cylinder(s) " + cylinders.joinToString() + " • Compare injector operation, compression and spark where applicable with a good cylinder. Confirm cylinder numbering first.")
    } else if (rough && !cold) prompts.add("Rough running • Read codes before clearing. Record whether the symptom changes with temperature, load or engine speed.")
    if (lean || (rough && !cold)) {
        prompts.add("Mixture check • On warm gasoline engines in closed loop, compare combined trims at idle and higher RPM. A leak can have more effect at idle. A misfire can leave oxygen in the exhaust and mimic a lean mixture.")
        if (comparison.startsWith("Release throttle.")) prompts.add(comparison.substringAfter("Release throttle. "))
        else prompts.add("Use Live Data → Stop Live → Capture idle for the guided comparison.")
    }
    if (evap) {
        prompts.add("EVAP leak check • Inspect the filler seal and neck for damage or debris. Several leak codes can share one cause.")
        if (choices.isEmpty()) {
            choices = listOf("Filler seal looks good", "Loose or damaged cap")
            when (finding) {
                choices[0] -> prompts.add("Next • Inspect EVAP lines and connections. If nothing is visible, use the vehicle’s specified leak test and check purge sealing.")
                choices[1] -> prompts.add("Next • Correct the cap issue. Recheck codes after the EVAP monitor completes. A light going out immediately after clearing does not verify a repair.")
            }
        }
    }
    for (code in codes) if (code !in misfires && code !in listOf("P0442","P0455","P0456","P0457","P0171","P0174"))
        prompts.add(code + " • " + definition(code))
    if (prompts.isEmpty()) prompts.add("No matching guide yet. Try a rough cold start, misfire, lean mixture, gas cap issue or a five-character code.")
    return CheckPlan(prompts.joinToString("\n\n"), choices)
}
