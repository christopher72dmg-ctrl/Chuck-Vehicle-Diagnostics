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
import androidx.compose.ui.viewinterop.AndroidView
import android.webkit.WebView
import android.webkit.WebViewClient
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
    var oilFinderOpen by remember { mutableStateOf(false) }
    var oilFinderStatus by remember { mutableStateOf("Choose the exact year, make, model and engine in the finder below.") }
    var oilFinderWebView by remember { mutableStateOf<WebView?>(null) }
    var oilFinderUrl by remember { mutableStateOf("about:blank") }
    var oilImportNote by remember { mutableStateOf("") }
    var oilPageText by remember { mutableStateOf("") }
    var oilViscosity by remember { mutableStateOf(prefs.getString("oil_viscosity_$vinValue", "") ?: "") }
    var oilCapacity by remember { mutableStateOf(prefs.getString("oil_capacity_$vinValue", "") ?: "") }
    var wixFilter by remember { mutableStateOf(prefs.getString("oil_wix_$vinValue", "") ?: "") }
    var oilSpec by remember { mutableStateOf(prefs.getString("oil_spec_$vinValue", "") ?: "") }
    var oilType by remember { mutableStateOf(prefs.getString("oil_type_$vinValue", "") ?: "") }
    var oilInterval by remember { mutableStateOf(prefs.getString("oil_interval_$vinValue", "") ?: "") }
    var selectedPanel by remember { mutableStateOf("vehicle") }
    fun loadOilReference(vin: String) {
        // Only restore information explicitly saved for this VIN.
        // Do not infer oil specifications from make/model or reuse another engine's data.
        oilViscosity = prefs.getString("oil_viscosity_$vin", "") ?: ""
        oilCapacity = prefs.getString("oil_capacity_$vin", "") ?: ""
        wixFilter = prefs.getString("oil_wix_$vin", "") ?: ""
        oilSpec = prefs.getString("oil_spec_$vin", "") ?: ""
        oilType = prefs.getString("oil_type_$vin", "") ?: ""
        oilInterval = prefs.getString("oil_interval_$vin", "") ?: ""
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
        if (vinValue.isBlank()) {
            oilFinderStatus = "Read or scan a VIN before looking up oil specifications."
            return
        }
        val vinForLookup = vinValue
        val vehicle = vehicleSummary.ifBlank { VinTools.summary(vinForLookup) }
        oilFinderOpen = true
        oilFinderStatus = "Checking multiple reference searches quietly in the background…"
        thread(name = "ChuckOilLookup") {
            fun fetchText(urlText: String, host: String): String {
                var connection: java.net.HttpURLConnection? = null
                return try {
                    connection = (java.net.URL(urlText).openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 9000
                        readTimeout = 12000
                        requestMethod = "GET"
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
                        setRequestProperty("Accept", "text/html,application/xhtml+xml")
                        setRequestProperty("Accept-Language", "en-CA,en;q=0.9")
                    }
                    if (connection.responseCode !in 200..299) "" else {
                        val html = connection.inputStream.bufferedReader().use { it.readText() }
                        html.replace(Regex("(?is)<script[^>]*>.*?</script>|<style[^>]*>.*?</style>"), " ")
                            .replace(Regex("(?i)<br\\s*/?>|</(div|p|li|h[1-6]|article|section)>"), "\n")
                            .replace(Regex("<[^>]+>"), " ")
                            .replace("&nbsp;", " ").replace("&#39;", "'").replace("&quot;", "\"")
                            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                            .replace("&#x27;", "'").replace("&ndash;", "-").replace("&mdash;", "-")
                            .replace(Regex("[ \\t\\x0B\\f]+"), " ")
                            .replace(Regex(" *\\n *"), "\\n").trim()
                    }
                } catch (_: Exception) {
                    ""
                } finally {
                    connection?.disconnect()
                }
            }
            val queries = listOf(
                "\"$vinForLookup\" engine oil viscosity capacity",
                "\"$vehicle\" oil capacity with filter viscosity WIX oil filter",
                "\"$vehicle\" WIX oil filter part number exact engine",
                "$vehicle owner's manual engine oil grade capacity"
            )
            val chunks = mutableListOf<String>()
            for (q in queries) {
                val encoded = android.net.Uri.encode(q)
                val google = fetchText("https://www.google.com/search?q=$encoded", "google")
                if (google.length > 250) chunks.add(google)
                if (google.length < 250) {
                    val bing = fetchText("https://www.bing.com/search?q=$encoded", "bing")
                    if (bing.length > 250) chunks.add(bing)
                }
            }
            val resultText = chunks.joinToString("\n")
            Handler(Looper.getMainLooper()).post {
                oilFinderOpen = false
                if (vinValue != vinForLookup) return@post
                if (resultText.isBlank()) {
                    oilFinderStatus = "Reference search is unavailable right now. No specifications were guessed; try again when connected."
                } else {
                    oilPageText = resultText
                    val viscosity = Regex("(?i)\\b(?:SAE\\s*)?(?:0W|5W|10W|15W|20W|25W)-\\d{2}\\b").find(resultText)?.value.orEmpty()
                    // Use the same labelled-capacity parser as the hidden WebView and OilEyes import.
                    val capacity = extractOilCapacity(resultText)
                    val wix = extractWixFilter(resultText)
                    val foundOilType = Regex("(?i)\\b(?:API\\s*(?:SP|SN|SM|SL)|ILSAC\\s*GF-\\d[A-Z]?)\\b").find(resultText)?.value.orEmpty()
                    val spec = Regex("(?i)\\b(?:MS-\\d{4,5}|dexos\\s*[12](?:\\s*Gen\\s*\\d)?)\\b").find(resultText)?.value.orEmpty()
                    if (viscosity.isNotBlank()) oilViscosity = viscosity.uppercase()
                    if (capacity.isNotBlank()) oilCapacity = capacity
                    if (wix.isNotBlank()) wixFilter = wix.uppercase()
                    if (foundOilType.isNotBlank()) oilType = foundOilType.uppercase()
                    if (spec.isNotBlank()) oilSpec = spec.uppercase()
                    val found = listOf(viscosity, capacity, wix, foundOilType, spec).count { it.isNotBlank() }
                    oilFinderStatus = if (found > 0)
                        "Search found $found possible value(s). Results are candidates only—verify against the exact engine before saving."
                    else
                        "Search ran, but did not find clearly labelled specifications. Nothing was guessed; use EDIT OIL DATA for confirmed values."
                }
            }
        }
    }
    fun openOilEyesFinder() {
        oilFinderUrl = "https://oileyes.com/finder/"
        oilFinderOpen = true
        oilFinderStatus = "Loading OilEyes inside CHUK…"
        oilFinderWebView?.loadUrl(oilFinderUrl)
    }
    fun importOilEyesResult() {
        val browser = oilFinderWebView
        if (browser == null) {
            oilFinderStatus = "Finder is still loading. Try again in a moment."
            return
        }
        oilFinderStatus = "Reading the displayed result…"
        browser.evaluateJavascript("(function(){return document.body ? document.body.innerText : '';})()") { encoded ->
            val pageText = runCatching { org.json.JSONTokener(encoded).nextValue() as? String }.getOrNull().orEmpty()
            if (pageText.isBlank()) {
                oilFinderStatus = "No result text was available. Make sure the specification result is open."
            } else {
                oilPageText = pageText
                val viscosity = oilTextValue(pageText, listOf("viscosity", "SAE grade", "oil grade"))
                val capacity = extractOilCapacity(pageText)
                val spec = oilTextValue(pageText, listOf("performance standard", "manufacturer specification", "oil specification", "approval"))
                val filter = extractWixFilter(pageText)
                if (viscosity.isNotBlank()) oilViscosity = viscosity
                if (capacity.isNotBlank()) oilCapacity = capacity
                if (spec.isNotBlank()) oilSpec = spec
                if (filter.isNotBlank()) wixFilter = filter
                oilImportNote = "Captured from ${browser.url ?: "OilEyes"}. Review every field before saving. WIX filter, oil type and service interval are left blank unless the page explicitly provides them."
                oilFinderStatus = if (viscosity.isNotBlank() || capacity.isNotBlank() || spec.isNotBlank())
                    "Result imported into the existing oil fields. Check the values and tap EDIT OIL DATA / SAVE if anything needs correcting."
                else "The result page was captured, but CHUK could not safely identify its specification fields. Nothing was guessed; use the displayed result to enter the values manually."
            }
        }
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
                        // Load any saved VIN-specific reference, then quietly search if key oil fields are still missing.
                        loadOilReference(vin)
                        vinStatus = "Vehicle details decoded from the NHTSA VIN database."
                        if (oilViscosity.isBlank() || oilCapacity.isBlank() || wixFilter.isBlank()) {
                            searchOilOnline()
                        }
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

            // Invisible WebView: performs the lookup without ever displaying a browser/search page.
            AndroidView(
                modifier = Modifier.size(1.dp),
                factory = { ctx ->
                    WebView(ctx).apply {
                        visibility = android.view.View.INVISIBLE
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = false
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                if (!url.contains("google.com/search")) return
                                view.evaluateJavascript("(function(){return document.body ? document.body.innerText : '';})()") { encoded ->
                                    val pageText = runCatching {
                                        org.json.JSONTokener(encoded).nextValue() as? String
                                    }.getOrNull().orEmpty()
                                    oilPageText = pageText
                                    val lines = pageText.lines().map { it.trim() }.filter { it.isNotBlank() }
                                    val viscosity = Regex("(?i)\\b(?:SAE\\s*)?(?:0W|5W|10W|15W|20W|25W)-\\d{2}\\b").find(pageText)?.value.orEmpty()
                                    // Parse the full extracted text, not just one search-result line.
                                    val capacity = extractOilCapacity(pageText)
                                    val wix = extractWixFilter(pageText)
                                    val foundOilType = Regex("(?i)\\b(?:API\\s*(?:SP|SN|SM|SL)|ILSAC\\s*GF-\\d[A-Z]?)\\b").find(pageText)?.value.orEmpty()
                                    val spec = Regex("(?i)\\b(?:MS-\\d{4,5}|dexos\\s*[12](?:\\s*Gen\\s*\\d)?)\\b").find(pageText)?.value.orEmpty()
                                    val intervalLine = lines.firstOrNull {
                                        Regex("(?i)(oil change interval|change interval|every \\d[\\d,]*\\s*miles|every \\d[\\d,]*\\s*km)").containsMatchIn(it)
                                    }.orEmpty()
                                    if (viscosity.isNotBlank()) oilViscosity = viscosity.uppercase()
                                    if (capacity.isNotBlank()) oilCapacity = capacity
                                    if (wix.isNotBlank()) wixFilter = wix.uppercase()
                                    if (foundOilType.isNotBlank()) oilType = foundOilType
                                    if (spec.isNotBlank()) oilSpec = spec.uppercase()
                                    if (intervalLine.isNotBlank()) oilInterval = intervalLine.take(100)
                                    val found = listOf(viscosity, capacity, wix, foundOilType, spec, intervalLine).count { it.isNotBlank() }
                                    oilFinderStatus = if (found > 0) {
                                        "Oil data found: $found field(s) identified. Check the values and save only after verifying the exact engine."
                                    } else {
                                        "Search completed, but no oil values could be reliably identified. Nothing was guessed; use EDIT OIL DATA for confirmed information."
                                    }
                                    oilFinderOpen = false
                                }
                            }
                        }
                        oilFinderWebView = this
                        loadUrl("about:blank")
                    }
                },
                update = { view ->
                    oilFinderWebView = view
                    if (oilFinderOpen && view.url != oilFinderUrl) view.loadUrl(oilFinderUrl)
                }
            )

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
                    if (oilFinderStatus.isNotBlank()) {
                        Text(oilFinderStatus, color = if (oilFinderStatus.startsWith("Background search found")) Accent else Muted, fontSize = 10.sp)
                    }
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
                            Text("CHUK searches for the exact vehicle and engine in the background. Only values it can identify are added to the reference; anything uncertain stays blank.",
                                color = Muted, fontSize = 11.sp)
                            Button(
                                enabled = vinValue.isNotBlank() && !oilFinderOpen,
                                onClick = { searchOilOnline() },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(8.dp)
                            ) {
                                Text(if (oilFinderOpen) "SEARCHING…" else "LOOK UP OIL DATA", fontSize = 11.sp)
                            }
                            if (oilFinderStatus.isNotBlank()) {
                                Text(oilFinderStatus, color = if (oilFinderStatus.startsWith("Oil data found")) Accent else Muted, fontSize = 10.sp)
                            }
                            Text("Review the values in the reference above. Use EDIT OIL DATA to correct or save them for this VIN. No browser or search-results page is shown.",
                                color = Color.White, fontSize = 11.sp)
                            Text("Capacity is a reference, not a fill instruction. Add oil in stages and confirm the final level on the dipstick.",
                                color = Muted, fontSize = 10.sp)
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


 // Oil capacity must follow an explicit oil-capacity label. The short bounded gap
 // allows punctuation and wording such as "with filter", but avoids treating an
 // unrelated engine displacement elsewhere in the search result as oil volume.
private fun extractOilCapacity(text: String): String {
    val pattern = Regex(
        """(?i)\b(?:oil\s+capacity|refill\s+capacity|capacity\s+with\s+filter|oil\s+change\s+capacity)(?:\s*\(\s*with\s+filter\s*\))?\b[^\d]{0,32}(\d+(?:[.,]\d+)?\s*(?:L\b|litres?\b|liters?\b|qt\b|quarts?\b))"""
    )
    return pattern.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
}

// Accept a WIX catalogue number only when it is explicitly attached to the WIX name.
 // Preserve common suffixes such as XP; never mistake an unlabelled number for a filter.
private fun extractWixFilter(text: String): String {
    val pattern = Regex(
        """(?i)\bWIX\b(?:\s+(?:oil\s+)?filter)?\s*(?:part\s*(?:number|no\.?)?\s*)?[:#-]?\s*(\d{4,5}(?:\s*(?:XP|XE))?)\b"""
    )
    val match = pattern.find(text) ?: return ""
    val number = match.groupValues.getOrNull(1)?.replace(Regex("\\s+"), "")?.uppercase().orEmpty()
    return if (number.isBlank()) "" else "WIX $number"
}

private fun oilTextValue(page: String, labels: List<String>): String {
    val lines = page.lines().map { it.trim() }
    for (label in labels) {
        val index = lines.indexOfFirst { it.startsWith(label, ignoreCase = true) }
        if (index < 0) continue
        val sameLine = lines[index].substring(label.length)
            .trim().trimStart(':', '-', '–', '—').trim()
            .removePrefix("is ").removePrefix("Is ").trim()
        if (sameLine.isNotBlank()) return sameLine
        val nextLine = lines.drop(index + 1).firstOrNull { it.isNotBlank() }.orEmpty()
        if (nextLine.isNotBlank()) return nextLine
    }
    return ""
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
