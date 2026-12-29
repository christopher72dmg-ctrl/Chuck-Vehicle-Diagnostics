package ca.vehicle.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

data class ElmConnectionResult(
    val success: Boolean,
    val message: String,
    val adapterInfo: String = "",
    val supportedPids: String = ""
)

data class ElmLiveDataResult(
    val success: Boolean,
    val message: String,
    val rpm: String = "—",
    val coolant: String = "—",
    val volts: String = "—",
    val readings: Map<String,String> = emptyMap(),
    val tips: List<String> = emptyList(),
    val trimPoint: TrimPoint? = null
)

data class ElmTroubleCodeResult(
    val success: Boolean,
    val message: String,
    val codes: List<String> = emptyList()
)

data class ElmVinResult(
    val success: Boolean,
    val message: String,
    val vin: String = ""
)

object WifiElm327 {
    private var activePort = 35000
    private fun wifiNetwork(context: Context) =
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
            .allNetworks.firstOrNull { candidate ->
                context.getSystemService(Context.CONNECTIVITY_SERVICE)
                    .let { it as ConnectivityManager }
                    .getNetworkCapabilities(candidate)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }

    @Synchronized
    fun connectAndIdentify(context: Context): ElmConnectionResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return ElmConnectionResult(false, "No Wi-Fi network found. Connect to the OBD adapter Wi-Fi first.")
        var lastError = "No supported TCP port responded."
        for (port in listOf(activePort, 35000, 23).distinct()) {
            try {
                network.socketFactory.createSocket().use { socket ->
                    socket.connect(InetSocketAddress("192.168.0.10", port), 2500)
                    socket.soTimeout = 1800
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val output = socket.getOutputStream()
                    val reset = exchange(reader, output, "ATZ")
                    exchange(reader, output, "ATE0")
                    exchange(reader, output, "ATL0")
                    exchange(reader, output, "ATS0")
                    exchange(reader, output, "ATH0")
                    exchange(reader, output, "ATSP0")
                    val identity = exchange(reader, output, "ATI")
                    val pids = exchange(reader, output, "0100", 15000)
                    val identityText = identity.ifBlank { reset }.take(240)
                    val ok = identityText.isNotBlank() || pids.contains("4100", true)
                    if (!ok) return@use
                    activePort = port
                    return ElmConnectionResult(
                        ok,
                        if (pids.contains("4100", true)) "Vehicle ECU responded • TCP $port" else "Adapter only • TCP $port. ECU unconfirmed. Check ignition and try Read Codes.",
                        identityText,
                        pids.take(240)
                    )
                }
            } catch (e: Exception) {
                lastError = "Port $port: ${e.message ?: "connection failed"}"
            }
        }
        return ElmConnectionResult(false, "Could not reach 192.168.0.10 on ports 35000 or 23. $lastError")
    }

    @Synchronized
    fun readLiveData(context: Context, trimTest: Boolean = false): ElmLiveDataResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return ElmLiveDataResult(false, "Connect to the adapter's Wi-Fi first.")
        return try {
            network.socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress("192.168.0.10", activePort), 3500)
                socket.soTimeout = 7000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val output = socket.getOutputStream()

                exchange(reader, output, "ATZ", 2500)
                exchange(reader, output, "ATE0")
                exchange(reader, output, "ATL0")
                exchange(reader, output, "ATS1")
                exchange(reader, output, "ATH0")
                exchange(reader, output, "ATSP0")
                exchange(reader, output, "ATCAF1")

                fun query(pid: Int, count: Int): List<IntArray> {
                    val id = "%02X".format(pid)
                    val reply = exchange(reader, output, "01$id", if (pid == 0) 15000 else 3500, lines = true)
                    return reply.uppercase().lines().mapNotNull { line ->
                        val hex = line.replace(" ", "").removePrefix("SEARCHING...")
                        if (!hex.startsWith("41$id") || hex.length != 4 + count*2) null
                        else hex.drop(4).chunked(2).map { it.toInt(16) }.toIntArray()
                    }
                }
                if (trimTest) {
                    fun one(pid: Int, count: Int) = query(pid, count).distinctBy { it.toList() }.singleOrNull()
                    fun rpmNow() = one(12,2)?.let { (it[0]*256+it[1])/4 }
                    fun fail(reason: String) = ElmLiveDataResult(false, reason)
                    if (query(0,4).isEmpty()) return fail("No ECU response.")
                    val status = one(1,4) ?: return fail("Cannot confirm ignition type.")
                    if ((status[1] and 8) != 0) return fail("This test is for gasoline engines.")
                    val temp = one(5,1)?.get(0)?.minus(40) ?: return fail("Coolant temperature unavailable.")
                    if (temp !in 75..105) return fail("Coolant $temp °C outside test window (75–105 °C).")
                    fun stationary() = one(13,1)?.get(0) == 0
                    if (!stationary()) return fail("Stationary vehicle required. Check speed data.")
                    val points = mutableListOf<Pair<Int,Map<Int,Double>>>()
                    repeat(3) {
                        val speed = rpmNow() ?: return fail("RPM unavailable.")
                        val loops = one(3,2) ?: return fail("Fuel feedback status unavailable.")
                        if (loops[0] != 2 || loops[1] !in listOf(0,2)) return fail("Closed-loop operation required.")
                        val banks = mutableMapOf<Int,Double>()
                        for (bank in 1..2) {
                            val short = one(4+bank*2,1)?.get(0) ?: continue
                            val long = one(5+bank*2,1)?.get(0) ?: continue
                            banks[bank] = (short+long-256)/1.28
                        }
                        if (banks.isEmpty()) return fail("No paired short and long trims.")
                        points.add(speed to banks)
                    }
                    val end = rpmNow() ?: return fail("Final RPM unavailable.")
                    val speeds = points.map { it.first } + end
                    if (!stationary() || speeds.maxOrNull()!! - speeds.minOrNull()!! > 150)
                        return fail("Speed changed during sampling. Discarded.")
                    val means = mutableMapOf<Int,Double>()
                    for (bank in 1..2) {
                        val values = points.mapNotNull { it.second[bank] }
                        if (values.size == 3) means[bank] = values.average()
                    }
                    if (means.isEmpty()) return fail("No bank returned three complete samples.")
                    return ElmLiveDataResult(true, "Three samples", trimPoint = TrimPoint(speeds.average().toInt(),temp,means))
                }
                val supported = mutableSetOf<Int>()
                for (base in listOf(0,32,64)) {
                    if (base > 0 && base !in supported) break
                    for (mask in query(base,4)) for (i in 0..31) {
                        if ((mask[i/8] and (128 shr (i%8))) != 0) supported.add(base+i+1)
                    }
                }
                val data = mutableMapOf<Int,IntArray>()
                val sizes = mapOf(1 to 4, 3 to 2, 12 to 2, 16 to 2, 31 to 2, 35 to 2, 49 to 2, 65 to 4, 66 to 2, 68 to 2)
                for (pid in listOf(12,5,66,3,6,7,8,9,4,11,13,14,15,16,17,10,35,44,46,47,51,68,70,92,31,48,49,1,65) + (20..27) + (36..43) + (52..59)) {
                    if (pid !in supported && pid !in listOf(12,5,66)) continue
                    val size = when(pid) { in 20..27 -> 2; in 36..43, in 52..59 -> 4; else -> sizes[pid] ?: 1 }
                    val values = query(pid,size).distinctBy { it.toList() }
                    if (values.size == 1) data[pid] = values.first()
                }
                describeLive(data)
            }
        } catch (e: Exception) {
            ElmLiveDataResult(false, "Live-data request failed: ${e.message ?: "connection error"}")
        }
    }


    // Mode 09 PID 02 requests the vehicle identification number. Read-only.
    @Synchronized
    fun readVin(context: Context): ElmVinResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return ElmVinResult(false, "Connect to the adapter's Wi-Fi first.")
        return try {
            network.socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress("192.168.0.10", activePort), 2500)
                socket.soTimeout = 3500
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val output = socket.getOutputStream()
                exchange(reader, output, "ATZ")
                exchange(reader, output, "ATE0")
                exchange(reader, output, "ATL0")
                exchange(reader, output, "ATS1")
                exchange(reader, output, "ATH0")
                exchange(reader, output, "ATSP0")
                exchange(reader, output, "ATCAF1")
                val response = exchange(reader, output, "0902", timeoutMs = 12000)
                val vin = extractVin(response)
                if (vin != null) ElmVinResult(true, "VIN received from the vehicle ECU.", vin)
                else ElmVinResult(false, "The ECU or adapter did not provide a readable VIN. Raw response: ${response.ifBlank { "(empty)" }}")
            }
        } catch (e: Exception) {
            ElmVinResult(false, "VIN request failed: ${e.message ?: "connection error"}")
        }
    }

    private fun extractVin(response: String): String? {
        // Some Wi-Fi ELM adapters print multi-frame CAN data as rows such as
        // "014 0: 49 02 01 32 ..." and "1: 52 ...". Extract byte-sized
        // hex tokens so row counters and adapter labels cannot contaminate the VIN.
        val byteTokens = Regex("(?i)(?<![A-F0-9])([A-F0-9]{2})(?![A-F0-9])")
            .findAll(response)
            .map { it.groupValues[1].uppercase() }
            .toList()

        fun findVin(bytes: List<String>): String? {
            val marker = bytes.indices.firstOrNull { i ->
                i + 2 < bytes.size && bytes[i] == "49" && bytes[i + 1] == "02"
            } ?: return null
            val payload = bytes.drop(marker + 3) // skip 49 02 and VIN record number 01
            val decoded = payload.mapNotNull { it.toIntOrNull(16)?.toChar() }.joinToString("")
            return Regex("[A-HJ-NPR-Z0-9]{17}").find(decoded)?.value
        }

        findVin(byteTokens)?.let { return it }

        // Fallback for adapters that return a compact, unspaced hex response.
        val compact = response.uppercase().filter { it in "0123456789ABCDEF" }
        val marker = compact.indexOf("4902")
        if (marker < 0) return null
        val payload = compact.substring(marker + 6)
        val decoded = payload.chunked(2).takeWhile { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16)?.toChar() }.joinToString("")
        return Regex("[A-HJ-NPR-Z0-9]{17}").find(decoded)?.value
    }

    // Mode 03 only reads stored emissions-related trouble codes. No clear/reset command is sent.
    @Synchronized
    fun readStoredCodes(context: Context) = storedCodeSession(context, null)

    @Synchronized
    fun clearEmissionsCodes(context: Context, confirmed: List<String>): ElmTroubleCodeResult {
        if (confirmed.isEmpty()) return ElmTroubleCodeResult(false, "Scan for codes first.")
        return storedCodeSession(context, confirmed)
    }

    private fun storedCodeSession(context: Context, confirmed: List<String>?): ElmTroubleCodeResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return ElmTroubleCodeResult(false, "Connect to the adapter's Wi-Fi first.")

        var lastError = "No response from the adapter."
        for (port in listOf(activePort, 35000, 23).distinct()) {
            try {
                network.socketFactory.createSocket().use { socket ->
                    socket.connect(InetSocketAddress("192.168.0.10", port), 3500)
                    socket.soTimeout = 9000
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val output = socket.getOutputStream()

                    // Reset and configure the ELM, then allow extra time for ECU protocol search.
                    exchange(reader, output, "ATZ", 3000)
                    exchange(reader, output, "ATE0", 1800)
                    exchange(reader, output, "ATL0", 1800)
                    exchange(reader, output, "ATS0", 1800)
                    exchange(reader, output, "ATH0", 1800)
                    exchange(reader, output, "ATAT1", 1800)
                    exchange(reader, output, "ATST64", 1800)
                    exchange(reader, output, "ATSP0", 1800)
                    exchange(reader, output, "ATCAF1", 1800)

                    val response = exchange(reader, output, "03", timeoutMs = 15000)
                    val protocol = if ("43" in response) exchange(reader, output, "ATDPN").trim().uppercase().removePrefix("A") else ""
                    val current = parseStoredCodes(response, protocol)
                    if (confirmed == null) return current
                    if (!current.success || current.codes.toSet() != confirmed.toSet())
                        return ElmTroubleCodeResult(false, "Scan changed or could not be verified. Nothing sent. Read codes again.")
                    val rpm = exchange(reader, output, "010C", 5000).replace(" ", "").uppercase()
                    if (!rpm.matches(Regex("(410C0000)+")))
                        return ElmTroubleCodeResult(false, "Zero RPM not confirmed. Park with ignition on and engine off, then rescan.")
                    // Send once. Never retry on another port after an uncertain response.
                    val reply = exchange(reader, output, "04", 12000).replace(" ", "").uppercase()
                    if (!reply.matches(Regex("(44)+"))) {
                        val reason = if (reply.startsWith("7F04")) "ECU rejected the request or did not complete it." else "Clear not confirmed."
                        return ElmTroubleCodeResult(false, "$reason Read codes again. Reply: ${reply.take(64)}")
                    }
                    Thread.sleep(1000)
                    val after = parseStoredCodes(exchange(reader, output, "03", 12000), protocol)
                    return when {
                        !after.success -> ElmTroubleCodeResult(false, "Clear acknowledged. Rescan failed. Read codes again.")
                        after.codes.isEmpty() -> ElmTroubleCodeResult(true, "Clear acknowledged. No stored emissions codes on rescan.")
                        else -> after.copy(message = "Clear acknowledged. Codes still reported on rescan:")
                    }
                }
            } catch (e: Exception) {
                if (confirmed != null) return ElmTroubleCodeResult(false, "Connection lost. Clear status unknown. Read codes again.")
                lastError = "Port $port code-read error: ${e.message ?: "connection error"}"
            }
        }
        return ElmTroubleCodeResult(false, lastError)
    }

    internal fun parseStoredCodes(response: String, protocol: String = ""): ElmTroubleCodeResult {
        fun failed(reason: String) = ElmTroubleCodeResult(false, "$reason • Stored codes unknown. Reply: ${response.take(180)}")
        val replies = mutableListOf<String>()
        var expected = 0
        var nextFrame = 0
        for (raw in response.uppercase().lines()) {
            val line = raw.replace(" ", "").removePrefix("SEARCHING...")
            if (line.isEmpty() || line == "03") continue
            if (line == "NODATA") return failed("No ECU data. Check ignition and retry")
            if (line.matches(Regex("[0-9A-F]{3}"))) {
                if (expected != 0) return failed("Incomplete response")
                expected = line.toInt(16) * 2
                nextFrame = 0
                continue
            }
            val bytes = line.substringAfter(':')
            if (!bytes.matches(Regex("([0-9A-F]{2})+"))) return failed("Unexpected adapter reply")
            if (expected > 0) {
                if (!line.startsWith("${nextFrame.toString(16).uppercase()}:")) return failed("Missing frame")
                if (nextFrame == 0) replies.add(bytes) else replies[replies.lastIndex] += bytes
                nextFrame = (nextFrame + 1) % 16
                expected -= bytes.length
                if (expected < 0) return failed("Invalid length")
            } else if (line == bytes) replies.add(bytes)
            else return failed("Missing length")
        }
        if (expected != 0 || replies.isEmpty()) return failed("Incomplete response")
        val codes = linkedSetOf<String>()
        for (reply in replies) {
            if (!reply.startsWith("43") || reply.length < 4) return failed("Invalid Mode 03 response")
            var data = reply.drop(2)
            // CAN includes a count byte. Older protocols return only two-byte pairs.
            val counted = data.length % 4 == 2
            if (protocol in listOf("6", "7", "8", "9") && !counted) return failed("Incomplete CAN reply")
            if (protocol in listOf("1", "2", "3", "4", "5") && counted) return failed("Incomplete code pair")
            if (counted) {
                val count = data.take(2).toInt(16)
                data = data.drop(2)
                if (data.length != count * 4) return failed("Code count mismatch")
            }
            for (pair in data.chunked(4)) {
                if (pair == "0000") {
                    if (counted) return failed("Empty code")
                    continue
                }
                codes.add(decodeDtc(pair.take(2).toInt(16), pair.takeLast(2).toInt(16)))
            }
        }
        return ElmTroubleCodeResult(true, if (codes.isEmpty()) "No stored Mode 03 codes reported."
            else "${codes.size} stored code(s) reported.", codes.toList())
    }

    private fun decodeDtc(a: Int, b: Int): String {
        val system = when ((a shr 6) and 0x03) {
            0 -> "P"
            1 -> "C"
            2 -> "B"
            else -> "U"
        }
        val second = (a shr 4) and 0x03
        return system + second.toString() +
            ((a shr 0) and 0x0F).toString(16).uppercase() +
            ((b shr 4) and 0x0F).toString(16).uppercase() +
            (b and 0x0F).toString(16).uppercase()
    }

    private fun responseBytes(response: String, header: String, byteCount: Int): IntArray? {
        // Ignore adapter status text such as SEARCHING... and parse actual
        // two-character hex bytes, whether the ELM prints spaces or not.
        val cleaned = response.uppercase()
            .replace(Regex("SEARCHING\\.{0,3}|NO DATA|STOPPED|UNABLE TO CONNECT"), " ")
        val wanted = header.chunked(2)

        val tokens = Regex("(?<![A-Z0-9])([0-9A-F]{2})(?![A-Z0-9])")
            .findAll(cleaned)
            .map { it.groupValues[1] }
            .toList()
        val tokenStart = tokens.indices.firstOrNull { index ->
            index + wanted.size <= tokens.size &&
                wanted.indices.all { offset -> tokens[index + offset] == wanted[offset] }
        }
        if (tokenStart != null && tokenStart + wanted.size + byteCount <= tokens.size) {
            return (0 until byteCount).map { offset ->
                tokens[tokenStart + wanted.size + offset].toInt(16)
            }.toIntArray()
        }

        // Compact fallback for adapters that return an unspaced hex stream.
        val compact = cleaned.filter { it in "0123456789ABCDEF" }
        val start = compact.indexOf(header)
        if (start < 0) return null
        val dataStart = start + header.length
        val needed = byteCount * 2
        if (compact.length < dataStart + needed) return null
        return (0 until byteCount).map { offset ->
            compact.substring(dataStart + offset * 2, dataStart + offset * 2 + 2).toInt(16)
        }.toIntArray()
    }

    private fun exchange(reader: BufferedReader, output: OutputStream, command: String, timeoutMs: Long = 1400, lines: Boolean = false): String {
        output.write((command + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
        val result = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                if (!reader.ready()) {
                    Thread.sleep(40)
                    continue
                }
                val ch = reader.read()
                if (ch < 0) break
                if (ch == '>'.code) return result.toString().trim()
                if ((command == "03" || lines) && ch.toChar() == '\r') result.append('\n')
                if (ch.toChar() != '\r' && ch.toChar() != '\n') result.append(ch.toChar())
            } catch (_: Exception) {
                break
            }
        }
        if (command.startsWith("01") || command in listOf("03", "04")) return "Incomplete reply (timeout)"
        return result.toString().trim()
    }
}

internal fun describeLive(d: Map<Int,IntArray>): ElmLiveDataResult {
    if (d.isEmpty()) return ElmLiveDataResult(false, "No unambiguous sensor replies. Check ignition and connection.")
    val rows = linkedMapOf<String,String>()
    val tips = mutableListOf<String>()
    fun fmt(v: Double) = String.format(java.util.Locale.US, "%.1f", v)
    fun word(b: IntArray) = b[0]*256+b[1]
    fun bit(v: Int, i: Int) = (v and (1 shl i)) != 0
    val rpm = d[12]?.let { (word(it)/4).toString() } ?: "—"
    val coolant = d[5]?.let { "${it[0]-40} °C" } ?: "—"
    val volts = d[66]?.let { fmt(word(it)/1000.0)+" V" } ?: "—"
    val loop = d[3]?.get(0)
    rows["Fuel system 1"] = when(loop) {
        2 -> "Closed loop"; 1,4 -> "Open loop"; 8,16 -> "Feedback fault"; else -> "Unknown"
    }
    val gas = d[1]?.let { !bit(it[1],3) } == true
    for (bank in 1..2) {
        val first = 4+bank*2
        fun trim(pid: Int) = d[pid]?.let { (it[0]-128)/1.28 }
        val st = trim(first)
        val lt = trim(first+1)
        if (st != null) rows["Bank $bank short trim"] = fmt(st)+"%"
        if (lt != null) rows["Bank $bank long trim"] = fmt(lt)+"%"
        if (st == null || lt == null || !gas || loop != 2 || (d[5]?.get(0) ?: 0) < 110 || (rpm.toIntOrNull() ?: 0) < 400) continue
        val total = st+lt
        val hint = when {
            total > 10 -> "Adding fuel. If this drops toward zero above idle, check intake and PCV leaks. If persistent, compare fuel pressure and air metering. Exhaust leaks and misfires can mimic lean O₂."
            total < -10 -> "Removing fuel. Check purge flow, injector leakage, fuel pressure and coolant temperature plausibility."
            else -> "Within the rough ±10% screening band. Watch the trend."
        }
        tips.add("Bank $bank combined trim ${fmt(total)}%. $hint")
    }
    if (tips.isEmpty()) tips.add("Compare trims on a warm gasoline engine in closed loop. Combined short and long trim should hover near zero. A single sample cannot identify a failed part.")
    for ((p,b) in d) {
        val a = b[0]
        val percent = fmt(a*100.0/255)+"%"
        when(p) {
            4 -> rows["Calculated load"] = percent
            10 -> rows["Fuel pressure"] = "${a*3} kPa"
            11 -> rows["Manifold absolute"] = "$a kPa"
            13 -> rows["Speed"] = "$a km/h"
            14 -> rows["Timing advance"] = "${a/2.0-64}°"
            15 -> rows["Intake air"] = "${a-40} °C"
            16 -> rows["Airflow"] = "${word(b)/100.0} g/s"
            17 -> rows["Throttle"] = percent
            in 20..27 -> rows["O₂ slot ${p-19}"] = "${a/200.0} V"
            31 -> rows["Engine run time"] = "${word(b)} s"
            35 -> rows["Rail pressure"] = "${word(b)*10} kPa"
            in 36..43, in 52..59 -> rows["Wideband ratio ${(p-36)%16+1}"] = "%.3f".format(word(b)/32768.0)
            44 -> rows["Commanded EGR"] = percent
            46 -> rows["Commanded purge"] = percent
            47 -> rows["Fuel level"] = percent
            48 -> rows["Warm-ups since clear"] = "$a"
            49 -> rows["Since clear"] = "${word(b)} km"
            51 -> rows["Barometric"] = "$a kPa"
            68 -> rows["Commanded ratio"] = "%.3f".format(word(b)/32768.0)
            70 -> rows["Ambient"] = "${a-40} °C"
            92 -> rows["Oil temperature"] = "${a-40} °C"
        }
    }
    for (p in listOf(1,65)) {
        val b = d[p] ?: continue
        val names = if (bit(b[1],3)) listOf("NMHC","NOx/SCR","","Boost","","Exhaust sensor","DPF","EGR/VVT")
            else listOf("Catalyst","Heated catalyst","EVAP","Secondary air","A/C or GPF","O₂","O₂ heater","EGR/VVT")
        val ready = mutableListOf<String>()
        val waiting = mutableListOf<String>()
        fun monitor(name: String, enabled: Boolean, incomplete: Boolean) {
            if (enabled && name.isNotBlank()) (if (incomplete) waiting else ready).add(name)
        }
        listOf("Misfire","Fuel","Components").forEachIndexed { i,n -> monitor(n,bit(b[1],i),bit(b[1],i+4)) }
        names.forEachIndexed { i,n -> monitor(n,bit(b[2],i),bit(b[3],i)) }
        val scope = if (p == 1) "Since reset" else "This trip"
        if (waiting.isNotEmpty()) rows["$scope • incomplete"] = waiting.joinToString()
        if (ready.isNotEmpty()) rows["$scope • complete"] = ready.joinToString()
    }
    return ElmLiveDataResult(true,"Sequential readings • supported values only",rpm,coolant,volts,rows,tips)
}

data class TrimPoint(val rpm: Int, val coolant: Int, val banks: Map<Int,Double>)
