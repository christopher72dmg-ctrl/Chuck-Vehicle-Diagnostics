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
    var complaint by remember { mutableStateOf("") }
    var investigation by remember { mutableStateOf("Tell me what the vehicle is doing. We'll work through the evidence before suggesting parts.") }
    var adapterStatus by remember { mutableStateOf("NOT CONNECTED") }
    var adapterDetails by remember { mutableStateOf("Join the ELM327 Wi-Fi in Android settings, then tap CONNECT.") }
    var adapterBusy by remember { mutableStateOf(false) }
    var adapterConnected by remember { mutableStateOf(false) }
    var liveBusy by remember { mutableStateOf(false) }
    var liveRunning by remember { mutableStateOf(false) }
    var liveUpdated by remember { mutableStateOf("") }
    var liveStatus by remember { mutableStateOf("Live readings have not been requested yet.") }
    var rpmValue by remember { mutableStateOf("—") }
    var coolantValue by remember { mutableStateOf("—") }
    var voltsValue by remember { mutableStateOf("—") }
    var codeBusy by remember { mutableStateOf(false) }
    var codeStatus by remember { mutableStateOf("Stored trouble codes have not been read.") }
    var codeResultOk by remember { mutableStateOf(false) }
    var storedCodes by remember { mutableStateOf(emptyList<String>()) }
    var vinBusy by remember { mutableStateOf(false) }
    var vinStatus by remember { mutableStateOf("Vehicle VIN has not been requested.") }
    val prefs = remember { context.getSharedPreferences("chuck_vehicle", Context.MODE_PRIVATE) }
    var vinValue by remember { mutableStateOf(prefs.getString("vin", "") ?: "") }
    var vinSource by remember { mutableStateOf(if (vinValue.isBlank()) "" else "SAVED • RECHECK WHEN CONNECTED") }
    var vehicleSummary by remember { mutableStateOf(if (vinValue.isBlank()) "" else VinTools.summary(vinValue)) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showClearInfoConfirm by remember { mutableStateOf(false) }
    var showOilEditor by remember { mutableStateOf(false) }
    var oilViscosity by remember { mutableStateOf(prefs.getString("oil_viscosity_$vinValue", "") ?: "") }
    var oilCapacity by remember { mutableStateOf(prefs.getString("oil_capacity_$vinValue", "") ?: "") }
    var wixFilter by remember { mutableStateOf(prefs.getString("oil_wix_$vinValue", "") ?: "") }
    var oilSpec by remember { mutableStateOf(prefs.getString("oil_spec_$vinValue", "") ?: "") }
    var oilType by remember { mutableStateOf(prefs.getString("oil_type_$vinValue", "") ?: "") }
    var oilInterval by remember { mutableStateOf(prefs.getString("oil_interval_$vinValue", "") ?: "") }
    var selectedPanel by remember { mutableStateOf("vehicle") }
    fun loadOilReference(vin: String) {
        val savedViscosity = prefs.getString("oil_viscosity_$vin", "") ?: ""
        val savedCapacity = prefs.getString("oil_capacity_$vin", "") ?: ""
        val savedWix = prefs.getString("oil_wix_$vin", "") ?: ""
        val savedSpec = prefs.getString("oil_spec_$vin", "") ?: ""
        val savedType = prefs.getString("oil_type_$vin", "") ?: ""
        val savedInterval = prefs.getString("oil_interval_$vin", "") ?: ""
        val vehicle = (vehicleSummary + " " + VinTools.summary(vin)).uppercase()
            .replace(Regex("\\s+"), " ").trim()
        // Match against the completed NHTSA VIN description as well as the local VIN summary.
        // 2011 Grand Caravan 3.6L factory guide: SAE 5W-30, 6 US qt / 5.6 L with filter,
        // API-certified oil meeting Chrysler MS-6395. WIX catalog fitment: 57526.
        val has36L = vehicle.contains("3.6")
        val is2011Caravan = vehicle.contains("2011 DODGE GRAND CARAVAN") && has36L
        val is2012Chrysler200 = vehicle.contains("2012 CHRYSLER 200") && has36L
        val supported = is2011Caravan || is2012Chrysler200
        val defaultViscosity = if (supported) "SAE 5W-30" else ""
        val defaultCapacity = if (supported) "6 US qt (5.6 L), with filter" else ""
        val defaultWix = if (supported) "WIX 57526" else ""
        val defaultSpec = if (supported) "Chrysler MS-6395" else ""
        val defaultType = if (supported) "API-certified engine oil meeting Chrysler MS-6395" else ""
        val defaultInterval = if (is2011Caravan) "Follow the vehicle Oil Change Indicator; see owner's guide" else ""
        oilViscosity = savedViscosity.ifBlank { defaultViscosity }
        oilCapacity = savedCapacity.ifBlank { defaultCapacity }
        wixFilter = savedWix.ifBlank { defaultWix }
        oilSpec = savedSpec.ifBlank { defaultSpec }
        oilType = savedType.ifBlank { defaultType }
        oilInterval = savedInterval.ifBlank { defaultInterval }
        if (supported) prefs.edit()
            .putString("oil_viscosity_$vin", oilViscosity)
            .putString("oil_capacity_$vin", oilCapacity)
            .putString("oil_wix_$vin", wixFilter)
            .putString("oil_spec_$vin", oilSpec)
            .putString("oil_type_$vin", oilType)
            .putString("oil_interval_$vin", oilInterval)
            .apply()
    }
    LaunchedEffect(vinValue, vehicleSummary) {
        if (vinValue.isNotBlank()) loadOilReference(vinValue)
    }
    fun saveOilReference() {
        prefs.edit()
            .putString("oil_viscosity_$vinValue", oilViscosity.trim())
            .putString("oil_capacity_$vinValue", oilCapacity.trim())
            .putString("oil_wix_$vinValue", wixFilter.trim())
            .putString("oil_spec_$vinValue", oilSpec.trim())
            .putString("oil_type_$vinValue", oilType.trim())
            .putString("oil_interval_$vinValue", oilInterval.trim())
            .apply()
        showOilEditor = false
    }
    fun searchOilOnline() {
        val vehicle = vehicleSummary.ifBlank { VinTools.summary(vinValue) }
        val query = "$vehicle VIN $vinValue engine oil viscosity capacity oil filter WIX"
        val url = "https://www.google.com/search?q=" + android.net.Uri.encode(query)
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    }
    LaunchedEffect(liveRunning, adapterConnected) {
        if (liveRunning && adapterConnected) {
            while (liveRunning && adapterConnected) {
                if (!liveBusy) {
                    liveBusy = true
                    val result = withContext(Dispatchers.IO) {
                        try { WifiElm327.readLiveData(context) }
                        catch (e: Exception) { ElmLiveDataResult(false, "LIVE READ FAILED • ${e.message ?: "Communication error"}", "—", "—", "—") }
                    }
                    rpmValue = result.rpm
                    coolantValue = result.coolant
                    voltsValue = result.volts
                    liveStatus = result.message
                    liveUpdated = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                    liveBusy = false
                }
                delay(2500)
            }
        }
    }
    fun lookupVehicleDetails(vin: String) {
        vehicleSummary = VinTools.summary(vin)
        loadOilReference(vin)
        vinStatus = "VIN received. Decoding year, make, model and engine…"
        thread(name = "ChuckVinLookup") {
            val decoded = VinTools.decodeOnline(vin)
            Handler(Looper.getMainLooper()).post {
                if (vinValue == vin) {
                    if (!decoded.isNullOrBlank()) {
                        vehicleSummary = decoded
                        // Re-run the vehicle-specific reference after NHTSA supplies the model and engine.
                        loadOilReference(vin)
                        vinStatus = "Vehicle details decoded from the NHTSA VIN database."
                    } else {
                        vinStatus = "VIN is valid, but the online decoder did not return vehicle details. Check internet access or try again."
                    }
                }
            }
        }
    }

    // Also decode a VIN restored from saved preferences when CHUK is opened again.
    // Scanner and ECU callbacks only update vinValue; this effect owns the lookup.
    LaunchedEffect(vinValue) {
        if (vinValue.isNotBlank()) lookupVehicleDetails(vinValue)
    }
    val scannerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val scanned = result.data?.getStringExtra(VinScannerActivity.EXTRA_VIN).orEmpty()
            if (VinTools.isValidVin(scanned)) {
                vinValue = scanned
                vinSource = "SCANNED • VERIFIED"
                prefs.edit().putString("vin", scanned).apply()
            }
        }
    }
    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Accent,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Column(Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("CHUK", fontSize = 27.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("A better way to find the cause.", color = Muted, fontSize = 12.sp)
                }
                IconButton(onClick = { showInfoDialog = true }) { Text("ⓘ", color = Accent, fontSize = 25.sp) }
            }
            Surface(color = if (adapterConnected) Color(0xFF173D35) else Color(0xFF493A22), shape = RoundedCornerShape(18.dp)) {
                Text(if (adapterConnected) "● ADAPTER CONNECTED" else "● $adapterStatus",
                    color = if (adapterConnected) Accent else Color(0xFFFFD18A),
                    fontSize = 10.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                Button(enabled = !adapterBusy, onClick = {
                    adapterBusy = true; adapterConnected = false; adapterStatus = "CONNECTING"
                    adapterDetails = "Checking adapter connection…"
                    thread(name = "ChuckElmConnect") {
                        val result = WifiElm327.connectAndIdentify(context)
                        Handler(Looper.getMainLooper()).post {
                            adapterBusy = false; adapterConnected = result.success
                            adapterStatus = if (result.success) "CONNECTED" else "CONNECTION FAILED"
                            adapterDetails = result.message
                        }
                    }
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text(if (adapterBusy) "CONNECT…" else "CONNECT", fontSize = 10.sp)
                }
                OutlinedButton(enabled = adapterConnected && !vinBusy, onClick = {
                    vinBusy = true; vinStatus = "Requesting VIN from vehicle ECU…"
                    thread(name = "ChuckReadVin") {
                        val result = WifiElm327.readVin(context)
                        Handler(Looper.getMainLooper()).post {
                            vinBusy = false
                            if (VinTools.isValidVin(result.vin)) {
                                vinValue = result.vin; vinSource = "ECU • VERIFIED"
                                prefs.edit().putString("vin", result.vin).apply()
                                lookupVehicleDetails(result.vin)
                            }
                            vinStatus = result.message
                        }
                    }
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text(if (vinBusy) "READING…" else "READ VIN", fontSize = 10.sp)
                }
                OutlinedButton(onClick = { scannerLauncher.launch(Intent(context, VinScannerActivity::class.java)) },
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text("VIN CAMERA", fontSize = 10.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                Button(enabled = adapterConnected, onClick = {
                    selectedPanel = "live"
                    liveRunning = !liveRunning
                    liveStatus = if (!liveRunning) "Live data stopped." else "Starting repeated ECU readings…"
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text(if (liveRunning) "STOP LIVE" else "LIVE DATA", fontSize = 10.sp)
                }
                OutlinedButton(enabled = adapterConnected && !codeBusy, onClick = {
                    selectedPanel = "codes"; codeBusy = true; codeResultOk = false
                    storedCodes = emptyList(); codeStatus = "STARTING • Requesting ECU Mode 03 response…"
                    thread(name = "ChuckReadCodes") {
                        val result = try { WifiElm327.readStoredCodes(context) }
                        catch (e: Exception) { ElmTroubleCodeResult(false, "SCAN ERROR • ${e.message ?: "Unexpected communication error"}") }
                        Handler(Looper.getMainLooper()).post {
                            codeBusy = false; codeResultOk = result.success; storedCodes = result.codes
                            codeStatus = (if (result.success) "COMPLETE • " else "FAILED • ") + result.message
                        }
                    }
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text(if (codeBusy) "SCANNING…" else "READ CODES", fontSize = 10.sp)
                }
                OutlinedButton(onClick = { selectedPanel = "oil" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text("OIL SPECS", fontSize = 10.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { selectedPanel = "symptoms" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text("SYMPTOMS", fontSize = 10.sp)
                }
                OutlinedButton(enabled = vinValue.isNotBlank(), onClick = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("VIN", vinValue))
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) { Text("COPY VIN", fontSize = 10.sp) }
                OutlinedButton(enabled = vinValue.isNotBlank(), onClick = { showClearInfoConfirm = true },
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) { Text("CLEAR INFO", fontSize = 10.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { showOilEditor = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) {
                    Text("EDIT OIL DATA", fontSize = 10.sp)
                }
                OutlinedButton(onClick = {
                    val info = "Vehicle: ${vehicleSummary.ifBlank { VinTools.summary(vinValue) }}\nVIN: $vinValue\nViscosity: $oilViscosity\nCapacity: $oilCapacity\nWIX: $wixFilter\nOil type: $oilType\nSpecification: $oilSpec\nInterval: $oilInterval"
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("CHUK oil reference", info))
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) { Text("COPY OIL INFO", fontSize = 10.sp) }
                OutlinedButton(onClick = {
                    selectedPanel = "symptoms"
                    investigation = if (complaint.isBlank())
                        "Start with the symptom: what does the vehicle do, and under what conditions?"
                    else "Complaint recorded: $complaint\n\nNext step: establish when it happens and what changes it. No parts will be recommended until there is evidence."
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(3.dp)) { Text("START CASE", fontSize = 10.sp) }
            }
            Text(adapterDetails, color = if (adapterConnected) Accent else Muted, fontSize = 10.sp)

            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("VEHICLE IDENTITY", color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(if (vinValue.isBlank()) "No vehicle identified yet" else vehicleSummary.ifBlank { VinTools.summary(vinValue) },
                        color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(if (vinValue.isBlank()) "Connect and read VIN, or use VIN CAMERA." else "VIN  $vinValue",
                        color = Muted, fontSize = 11.sp)
                    if (vinSource.isNotBlank()) Text(vinSource, color = Accent, fontSize = 9.sp)
                    Divider(color = Color(0xFF34434D))
                    Text("OIL & FILTER REFERENCE", color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    InfoLine("Viscosity", oilViscosity)
                    InfoLine("Capacity with filter", oilCapacity)
                    InfoLine("WIX filter", wixFilter)
                    InfoLine("Oil type", oilType)
                    InfoLine("Specification", oilSpec)
                    InfoLine("Change interval", oilInterval)
                    Text(if (oilViscosity.isBlank() && oilCapacity.isBlank() && wixFilter.isBlank())
                        "No verified oil reference matched this VIN. Use EDIT OIL DATA to enter confirmed specifications."
                        else "Confirm the oil-filler-cap grade and owner's guide before servicing. Check the dipstick after filling.",
                        color = Muted, fontSize = 10.sp)
                    Divider(color = Color(0xFF34434D))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(when (selectedPanel) {
                            "live" -> "LIVE ENGINE DATA"
                            "codes" -> "TROUBLE CODES"
                            "oil" -> "OIL SERVICE DETAILS"
                            "symptoms" -> "DIAGNOSTIC INVESTIGATION"
                            else -> "CHUK INFORMATION"
                        }, color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text("READ-ONLY", color = Muted, fontSize = 9.sp)
                    }
                    when (selectedPanel) {
                        "live" -> {
                            Text(liveStatus, color = Muted, fontSize = 11.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                MetricCard("ENGINE RPM", rpmValue, Modifier.weight(1f))
                                MetricCard("COOLANT", coolantValue, Modifier.weight(1f))
                                MetricCard("SYSTEM VOLTS", voltsValue, Modifier.weight(1f))
                            }
                            Text("Live readings refresh while LIVE DATA is running.", color = Muted, fontSize = 10.sp)
                        }
                        "codes" -> {
                            Text(codeStatus, color = if (codeResultOk) Accent else Muted, fontSize = 11.sp)
                            if (codeBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Accent)
                            if (storedCodes.isEmpty() && codeResultOk) Text("No stored Mode 03 codes were reported.", color = Color.White, fontSize = 13.sp)
                            storedCodes.forEach { Text(it, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold) }
                            Text("Read-only: CHUK does not erase codes.", color = Muted, fontSize = 10.sp)
                        }
                        "oil" -> {
                            Text("Oil data stays visible above. This panel keeps the service guidance together.",
                                color = Muted, fontSize = 11.sp)
                            Text("Use the stated capacity as a starting fill, then verify the level on the dipstick. Oil records are saved separately for each VIN.",
                                color = Color.White, fontSize = 12.sp)
                        }
                        "symptoms" -> {
                            Text("Describe what the vehicle is doing. CHUK separates observations from possible causes.",
                                color = Muted, fontSize = 11.sp)
                            OutlinedTextField(value = complaint, onValueChange = { complaint = it },
                                modifier = Modifier.fillMaxWidth(), minLines = 3,
                                placeholder = { Text("What happens, when does it happen, and what changes it?") })
                            Text("CURRENT INVESTIGATION", color = Accent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            Text(investigation, color = Color.White, fontSize = 13.sp)
                        }
                        else -> {
                            Text("Choose a command above. Vehicle identity and oil specifications stay visible while this workspace changes.",
                                color = Muted, fontSize = 12.sp)
                            Text(vinStatus, color = Muted, fontSize = 10.sp)
                        }
                    }
                }
            }

            if (showOilEditor) {
                AlertDialog(onDismissRequest = { showOilEditor = false }, title = { Text("Oil & Filter Reference") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            OutlinedTextField(value = oilViscosity, onValueChange = { oilViscosity = it }, label = { Text("Viscosity (e.g. 5W-30)") }, singleLine = true)
                            OutlinedTextField(value = oilCapacity, onValueChange = { oilCapacity = it }, label = { Text("Capacity with filter (L / qt)") }, singleLine = true)
                            OutlinedTextField(value = wixFilter, onValueChange = { wixFilter = it }, label = { Text("WIX filter number") }, singleLine = true)
                            OutlinedTextField(value = oilType, onValueChange = { oilType = it }, label = { Text("Oil type / API specification") }, singleLine = true)
                            OutlinedTextField(value = oilSpec, onValueChange = { oilSpec = it }, label = { Text("Manufacturer specification") }, singleLine = true)
                            OutlinedTextField(value = oilInterval, onValueChange = { oilInterval = it }, label = { Text("Change interval / reminder") }, singleLine = true)
                            Text("Saved separately for this VIN. Enter only specifications verified for the exact engine.", color = Muted, fontSize = 10.sp)
                        }
                    },
                    confirmButton = { TextButton(onClick = { saveOilReference() }) { Text("SAVE") } },
                    dismissButton = { TextButton(onClick = { showOilEditor = false }) { Text("CANCEL") } })
            }
            if (showClearInfoConfirm) {
                AlertDialog(onDismissRequest = { showClearInfoConfirm = false }, title = { Text("Clear vehicle information?") },
                    text = { Text("This clears the VIN and current display. Saved oil references remain stored for that VIN. It does not erase vehicle trouble codes.") },
                    confirmButton = { TextButton(onClick = {
                        prefs.edit().remove("vin").apply()
                        vinValue = ""; vinSource = ""; vehicleSummary = ""
                        vinStatus = "Vehicle VIN has not been requested."
                        liveRunning = false; liveBusy = false; liveUpdated = ""
                        liveStatus = "Live readings have not been requested yet."
                        rpmValue = "—"; coolantValue = "—"; voltsValue = "—"
                        codeBusy = false; codeStatus = "Stored trouble codes have not been read."
                        codeResultOk = false; storedCodes = emptyList()
                        oilViscosity = ""; oilCapacity = ""; wixFilter = ""; oilSpec = ""
                        oilType = ""; oilInterval = ""; selectedPanel = "vehicle"
                        showClearInfoConfirm = false
                    }) { Text("CLEAR") } },
                    dismissButton = { TextButton(onClick = { showClearInfoConfirm = false }) { Text("CANCEL") } })
            }
            if (showInfoDialog) {
                AlertDialog(onDismissRequest = { showInfoDialog = false }, title = { Text("About CHUK") },
                    text = { Text("CHUK reads vehicle information and diagnostic data. VIN reading, live data and fault-code checks are read-only. CHUK does not erase trouble codes or change vehicle settings.") },
                    confirmButton = { TextButton(onClick = { showInfoDialog = false }) { Text("CLOSE") } })
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(value.ifBlank { "Not available" }, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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

@Composable
private fun SmallPanel(title: String, detail: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, color = Accent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text(detail, color = Muted, fontSize = 11.sp)
        }
    }
}
