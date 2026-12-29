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

        // Verified factory reference for the 2012 Chrysler 200 3.6L V6.
        // Owner's guide: SAE 5W-30, 6 US qt (5.6 L) with filter, MS-6395.
        // Canadian WIX fitment listing: 57526.
        val vehicle = (vehicleSummary + " " + VinTools.summary(vin)).uppercase()
        val is2012Chrysler200V6 = vehicle.contains("2012 CHRYSLER 200") &&
            (vehicle.contains("3.6 L") || vehicle.contains("3.6L"))
        val defaultViscosity = if (is2012Chrysler200V6) "SAE 5W-30" else ""
        val defaultCapacity = if (is2012Chrysler200V6) "6 US qt (5.6 L) with filter" else ""
        val defaultWix = if (is2012Chrysler200V6) "WIX 57526" else ""
        val defaultSpec = if (is2012Chrysler200V6) "Chrysler MS-6395" else ""

        oilViscosity = savedViscosity.ifBlank { defaultViscosity }
        oilCapacity = savedCapacity.ifBlank { defaultCapacity }
        wixFilter = savedWix.ifBlank { defaultWix }
        oilSpec = savedSpec.ifBlank { defaultSpec }

        if (is2012Chrysler200V6 &&
            (savedViscosity.isBlank() || savedCapacity.isBlank() || savedWix.isBlank() || savedSpec.isBlank())
        ) {
            prefs.edit()
                .putString("oil_viscosity_$vin", oilViscosity)
                .putString("oil_capacity_$vin", oilCapacity)
                .putString("oil_wix_$vin", wixFilter)
                .putString("oil_spec_$vin", oilSpec)
                .apply()
        }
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
                    try {
                    val result = withContext(Dispatchers.IO) {
                        try { WifiElm327.readLiveData(context) }
                        catch (e: Exception) { ElmLiveDataResult(false, "LIVE READ FAILED • ${e.message ?: "Communication error"}", "—", "—", "—") }
                    }
                    rpmValue = result.rpm
                    coolantValue = result.coolant
                    voltsValue = result.volts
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
            liveUpdated = ""
            liveStatus = "Ready for live data."
            complaint = ""
            investigation = ""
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
    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Accent,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Column(
            Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("CHUCK", fontSize = 27.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("A better way to find the cause.", color = Muted, fontSize = 13.sp)
                }
                IconButton(onClick = { showInfoDialog = true }) {
                    Text("ⓘ", color = Accent, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                }

            }
            Surface(color = if (adapterConnected) Color(0xFF173D35) else Color(0xFF493A22), shape = RoundedCornerShape(20.dp)) {
                Text(if (adapterConnected) "●  ADAPTER CONNECTED" else "●  $adapterStatus", color = if (adapterConnected) Accent else Color(0xFFFFD18A), fontSize = 10.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !adapterBusy && !liveRunning && !liveBusy && !codeBusy && !vinBusy,
                    onClick = {
                        adapterBusy = true
                        adapterConnected = false
                        storedCodes = emptyList()
                        codeResultOk = false
                        codeStatus = "Read codes for this connection."
                        rpmValue = "—"
                        coolantValue = "—"
                        voltsValue = "—"
                        liveUpdated = ""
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
                    enabled = adapterConnected && !vinBusy && !codeBusy && !liveRunning && !liveBusy,
                    onClick = {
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
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(if (vinBusy) "READING…" else "READ VIN") }
            }
            Text(vinStatus, color = Muted, fontSize = 11.sp)
            var manual by remember { mutableStateOf(false) }
            var entry by remember { mutableStateOf("") }
            val idle = !adapterBusy && !vinBusy && !codeBusy && !liveRunning && !liveBusy
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = idle, onClick = { entry = ""; manual = true }, modifier = Modifier.weight(1f)) { Text("ENTER VIN") }
                OutlinedButton(enabled = idle, onClick = { scannerLauncher.launch(Intent(context, VinScannerActivity::class.java)) }, modifier = Modifier.weight(1f)) { Text("SCAN VIN") }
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
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("DIAGNOSTICS", color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text("VIN optional • Read-only engine diagnostics", color = Muted, fontSize = 12.sp)
                    OutlinedButton(
                        enabled = adapterConnected && idle,
                        onClick = {
                            codeBusy = true
                            codeResultOk = false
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
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (codeBusy) "SCANNING ECU…" else "READ STORED TROUBLE CODES") }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            color = when {
                                codeBusy -> Color(0xFF493A22)
                                codeResultOk -> Color(0xFF173D35)
                                codeStatus.startsWith("FAILED") -> Color(0xFF512B2B)
                                else -> Color(0xFF293640)
                            },
                            shape = RoundedCornerShape(20.dp)
                        ) {
                            Text(
                                when {
                                    codeBusy -> "●  SCAN IN PROGRESS"
                                    codeResultOk -> "●  ECU RESPONDED"
                                    codeStatus.startsWith("FAILED") -> "●  SCAN FAILED"
                                    else -> "●  WAITING"
                                },
                                color = when {
                                    codeBusy -> Color(0xFFFFD18A)
                                    codeResultOk -> Accent
                                    codeStatus.startsWith("FAILED") -> Color(0xFFFF9999)
                                    else -> Muted
                                },
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                        if (codeBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Accent,
                                strokeWidth = 2.dp
                            )
                        }
                    }
                    if (codeBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = Accent,
                            trackColor = Color(0xFF34434D)
                        )
                    }
                    Text(codeStatus, color = if (codeResultOk) Accent else Muted, fontSize = 11.sp)
                    if (storedCodes.isNotEmpty()) {
                        storedCodes.forEach { code ->
                            Text(code, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        enabled = adapterConnected && (liveRunning || idle),
                        onClick = {
                            liveRunning = !liveRunning
                            liveStatus = if (!liveRunning) "Live data stopped." else "Starting repeated ECU readings…"
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (liveRunning) "STOP LIVE DATA" else "START LIVE DATA") }
                    Text(liveStatus, color = Muted, fontSize = 11.sp)
                    if (liveUpdated.isNotBlank()) Text("LAST UPDATED • $liveUpdated", color = Accent, fontSize = 10.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCard("ENGINE RPM", rpmValue, Modifier.weight(1f))
                MetricCard("COOLANT", coolantValue, Modifier.weight(1f))
                MetricCard("SYSTEM VOLTS", voltsValue, Modifier.weight(1f))
            }
            Text(adapterDetails, color = if (adapterConnected) Accent else Muted, fontSize = 11.sp)
            if (showOilEditor) {
                AlertDialog(
                    onDismissRequest = { showOilEditor = false },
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
                    dismissButton = { TextButton(onClick = { showOilEditor = false }) { Text("CANCEL") } }
                )
            }
            if (showClearInfoConfirm) {
                AlertDialog(
                    onDismissRequest = { showClearInfoConfirm = false },
                    title = { Text("Clear vehicle information?") },
                    text = { Text("This clears the VIN and current vehicle/live-data display. Saved oil and filter references for this VIN will remain saved. It will not erase trouble codes from the vehicle.") },
                    confirmButton = { TextButton(onClick = {
                        prefs.edit().remove("vin").apply()
                        vinValue = ""
                        vinSource = ""
                        vehicleSummary = ""
                        vinStatus = "Vehicle VIN has not been requested."
                        liveRunning = false
                        liveBusy = false
                        liveUpdated = ""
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
                    text = { Text("Chuck reads vehicle information and diagnostic data. VIN reading, live data and fault-code checks are read-only. Chuck does not erase trouble codes or change vehicle settings.") },
                    confirmButton = { TextButton(onClick = { showInfoDialog = false }) { Text("CLOSE") } }
                )
            }
            if (vinValue.isNotBlank()) {
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("VEHICLE IDENTIFICATION", color = Accent, fontWeight = FontWeight.Bold, fontSize = 11.sp, modifier = Modifier.weight(1f))
                            Text(vinSource, color = Muted, fontSize = 9.sp)
                        }
                        Text(vehicleSummary.ifBlank { VinTools.summary(vinValue) }, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        if (lookupNote.isNotBlank()) Text(lookupNote, color = Muted, fontSize = 12.sp)
                    TextButton(enabled = !lookingUp, onClick = { lookupVehicleDetails(vinValue) }) { Text("LOOK UP VIN ONLINE") }
                    Text(vinValue, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                    .setPrimaryClip(ClipData.newPlainText("VIN", vinValue))
                            }, modifier = Modifier.weight(1f)) { Text("COPY VIN") }
                            Button(onClick = {
                                val all = (vehicleSummary.ifBlank { VinTools.summary(vinValue) }) + "\nVIN: " + vinValue
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                    .setPrimaryClip(ClipData.newPlainText("Vehicle details", all))
                            }, modifier = Modifier.weight(1f)) { Text("COPY ALL") }
                        }
                        OutlinedButton(enabled = idle, onClick = { showClearInfoConfirm = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF8A80))) {
                            Text("CLEAR INFO")
                        }
                        Divider(color = Color(0xFF34434D))
                        Text("OIL & FILTER QUICK REFERENCE", color = Accent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Viscosity", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(oilViscosity.ifBlank { "Not saved yet" }, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (oilViscosity.isNotBlank()) IconButton(onClick = {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Oil viscosity", oilViscosity))
                            }) { Text("⧉", color = Accent) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Capacity (with filter)", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(oilCapacity.ifBlank { "Not saved yet" }, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (oilCapacity.isNotBlank()) IconButton(onClick = {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Oil capacity", oilCapacity))
                            }) { Text("⧉", color = Accent) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("WIX filter", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(wixFilter.ifBlank { "Not saved yet" }, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (wixFilter.isNotBlank()) IconButton(onClick = {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("WIX filter", wixFilter))
                            }) { Text("⧉", color = Accent) }
                        }
                        if (oilSpec.isNotBlank()) Text("Specification: $oilSpec", color = Muted, fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { showOilEditor = true }, modifier = Modifier.weight(1f)) { Text("EDIT / SAVE") }
                            Button(onClick = { searchOilOnline() }, modifier = Modifier.weight(1f)) { Text("SEARCH ONLINE") }
                        }
                        OutlinedButton(onClick = {
                            val reference = "Vehicle: ${vehicleSummary.ifBlank { VinTools.summary(vinValue) }}\nVIN: $vinValue\nOil viscosity: ${oilViscosity.ifBlank { "Not saved" }}\nCapacity (with filter): ${oilCapacity.ifBlank { "Not saved" }}\nWIX filter: ${wixFilter.ifBlank { "Not saved" }}\nOil specification: ${oilSpec.ifBlank { "Not saved" }}"
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Oil and filter reference", reference))
                        }, modifier = Modifier.fillMaxWidth()) { Text("COPY OIL & FILTER INFO") }
                    }
                }
            }
            Button(enabled = idle, onClick = { context.startActivity(Intent(context, DeviceBenchActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) { Text("RUN DEVICE BENCH TEST") }
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("WHAT'S THE SYMPTOM?", color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    OutlinedTextField(
                        value = complaint, onValueChange = { complaint = it },
                        modifier = Modifier.fillMaxWidth(), minLines = 3,
                        placeholder = { Text("Describe what happens, when it happens, and anything you've noticed…") }
                    )
                    Button(onClick = {
                        investigation = if (complaint.isBlank()) "Start with the symptom: what does the vehicle do, and under what conditions?" else
                            "Complaint recorded: $complaint\n\nNext step: establish when it happens and what changes it. No parts will be recommended until we have a reason."
                    }, modifier = Modifier.fillMaxWidth()) { Text("START INVESTIGATION") }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("CURRENT INVESTIGATION", color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(investigation, color = Color.White, fontSize = 14.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallPanel("CASE HISTORY", "Keep what works", Modifier.weight(1f))
                SmallPanel("RESEARCH", "Docs and real-world cases", Modifier.weight(1f))
            }
            Text("Experience is data, even when it isn't proof.", color = Muted, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp))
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

@Composable
private fun SmallPanel(title: String, detail: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, color = Accent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            Text(detail, color = Muted, fontSize = 11.sp)
        }
    }
}

