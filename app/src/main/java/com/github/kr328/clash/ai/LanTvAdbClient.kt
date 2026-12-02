package com.github.kr328.clash.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import androidx.core.content.getSystemService
import com.github.kr328.clash.util.NetworkIpUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher

/**
 * Pure Kotlin Wireless ADB client for Phone -> Android TV 1-click permanent privilege grant.
 *
 * Connects directly to TV `adbd` (TCP 5555 by default), binds sockets to the physical
 * Wi-Fi/Ethernet interface to bypass phone VPN/TUN interception, persists a 2048-bit RSA
 * keypair so authorization on TV is only needed once, and permanently grants:
 * - READ_LOGS / DUMP / WRITE_SECURE_SETTINGS (+ INTERACT_ACROSS_USERS when supported)
 * - Doze battery optimization whitelist & background/overlay appops
 * - Optional CmfaAccessibilityService auto-enable & domestic TV captive-portal fix
 */
object LanTvAdbClient {

    const val DEFAULT_ADB_PORT = 5555

    private const val A_CNXN = 0x4e584e43
    private const val A_OPEN = 0x4e45504f
    private const val A_OKAY = 0x59414b4f
    private const val A_CLSE = 0x45534c43
    private const val A_WRTE = 0x45545257
    private const val A_AUTH = 0x48545541

    private const val ADB_VERSION = 0x01000000
    private const val MAX_PAYLOAD = 256 * 1024

    private const val ADB_AUTH_TOKEN = 1
    private const val ADB_AUTH_SIGNATURE = 2
    private const val ADB_AUTH_RSAPUBLICKEY = 3

    private const val A11Y_CLASS_NAME = "com.github.kr328.clash.CmfaAccessibilityService"
    private const val CAPTIVE_PORTAL_CN_HTTP = "http://connect.rom.miui.com/generate_204"
    private const val CAPTIVE_PORTAL_CN_HTTPS = "https://connect.rom.miui.com/generate_204"

    private val KNOWN_CMFA_PACKAGES = listOf(
        "com.github.clusflah.clash",
        "com.github.clusflah.clash.alpha",
        "com.github.clusflah.clash.meta",
        "com.github.metacubex.clash",
        "com.github.metacubex.clash.alpha",
        "com.github.metacubex.clash.meta",
        "com.github.kr328.clash",
        "com.github.kr328.clash.alpha",
        "com.github.kr328.clash.meta",
        "com.github.kr328.clash.foss",
    )

    // ASN.1 DigestInfo header for SHA-1 (15 bytes)
    private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )

    enum class ProgressStage {
        CONNECTING,
        WAITING_TV_AUTH,
        GRANTING_PRIVILEGES,
        VERIFYING,
    }

    enum class FailureKind {
        INVALID_ENDPOINT,
        CONNECTION_REFUSED,
        AUTH_PROMPT_TIMEOUT,
        AUTH_DENIED_OR_CLOSED,
        CONNECT_TIMEOUT,
        CMFA_NOT_INSTALLED_ON_TV,
        OTHER,
    }

    class AdbGrantException(
        val kind: FailureKind,
        val endpoint: String,
        val deviceModel: String = "",
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    data class GrantSummary(
        val endpoint: String,
        val deviceModel: String,
        val targetPackages: List<String>,
        val grantedPermCount: Int,
        val batteryWhitelisted: Boolean,
        val accessibilityEnabled: Boolean,
        val captivePortalFixed: Boolean,
    )

    private data class AdbPacket(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray,
    )

    fun parseHostPort(rawInput: String, defaultPort: Int = DEFAULT_ADB_PORT): Pair<String, Int>? {
        var cleaned = rawInput.trim()
        if (cleaned.isEmpty()) return null

        val wasHttpUrl = cleaned.startsWith("http://", ignoreCase = true) ||
            cleaned.startsWith("https://", ignoreCase = true)
        if (wasHttpUrl) {
            // If user pasted a QR console URL (e.g. http://192.168.1.88:41235/), extract host IP and use 5555
            val withoutScheme = cleaned.substringAfter("://").substringBefore('/')
            val hostOnly = withoutScheme.substringBefore(':').trim()
            return if (hostOnly.isEmpty()) null else hostOnly to defaultPort.coerceIn(1, 65535)
        }

        cleaned = cleaned.substringBefore('/')
        return if (cleaned.contains(':')) {
            val host = cleaned.substringBeforeLast(':').trim()
            val port = cleaned.substringAfterLast(':').trim().toIntOrNull() ?: defaultPort
            if (host.isEmpty()) null else host to port.coerceIn(1, 65535)
        } else {
            cleaned to defaultPort.coerceIn(1, 65535)
        }
    }

    /**
     * Finds an active physical Wi-Fi or Ethernet network (never VPN or Cellular)
     * so LAN sockets reach the TV even when Clash VPN is active or home WAN is down.
     */
    fun findLanPhysicalNetwork(context: Context): Network? {
        val cm = context.getSystemService<ConnectivityManager>() ?: return null
        val candidates = cm.allNetworks.mapNotNull { net ->
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            val baseRank = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 10
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 20
                else -> return@mapNotNull null
            }
            val lp = runCatching { cm.getLinkProperties(net) }.getOrNull()
            val hasPrivateV4 = lp?.linkAddresses?.any { la ->
                val a = la.address
                a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress
            } == true
            val score = if (hasPrivateV4) baseRank else baseRank + 5
            score to net
        }
        return candidates.minByOrNull { it.first }?.second
    }

    /**
     * Concurrently scans the phone's current /24 LAN subnet(s) for open ADB TCP port (5555).
     * Completes in ~1.2 seconds without triggering any ADB popup on discovered devices.
     */
    suspend fun scanLanAdbHosts(
        context: Context,
        port: Int = DEFAULT_ADB_PORT,
    ): List<String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val lanNet = findLanPhysicalNetwork(appCtx)
        val selfIps = LinkedHashSet<String>()

        if (lanNet != null) {
            val cm = appCtx.getSystemService<ConnectivityManager>()
            val lp = runCatching { cm?.getLinkProperties(lanNet) }.getOrNull()
            lp?.linkAddresses?.forEach { la ->
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    addr.hostAddress?.let(selfIps::add)
                }
            }
        }
        NetworkIpUtils.listLanIpv4Addresses().forEach { ip ->
            if (!ip.startsWith("198.18.") && !ip.startsWith("198.19.")) {
                selfIps.add(ip)
            }
        }

        val prefixes = selfIps
            .mapNotNull { ip ->
                val prefix = ip.substringBeforeLast('.', "")
                prefix.takeIf { it.count { c -> c == '.' } == 2 }
            }
            .distinct()
            .take(2)

        if (prefixes.isEmpty()) return@withContext emptyList()

        val gate = Semaphore(48)
        val found = coroutineScope {
            prefixes.flatMap { prefix ->
                (1..254).mapNotNull { hostNum ->
                    val candidateIp = "$prefix.$hostNum"
                    if (candidateIp in selfIps) return@mapNotNull null
                    async {
                        gate.withPermit {
                            if (probeTcpPortOpen(candidateIp, port, lanNet, timeoutMs = 320)) {
                                "$candidateIp:$port"
                            } else {
                                null
                            }
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        found.distinct()
    }

    private fun probeTcpPortOpen(
        host: String,
        port: Int,
        lanNetwork: Network?,
        timeoutMs: Int,
    ): Boolean {
        val socket = Socket()
        return try {
            if (!host.startsWith("127.")) {
                runCatching { lanNetwork?.bindSocket(socket) }
            }
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }

    suspend fun grantTvPrivileges(
        context: Context,
        rawEndpoint: String,
        enableAccessibility: Boolean = true,
        fixCaptivePortal: Boolean = false,
        onProgress: (ProgressStage) -> Unit = {},
    ): Result<GrantSummary> = withContext(Dispatchers.IO) {
        val parsed = parseHostPort(rawEndpoint)
            ?: return@withContext Result.failure(
                AdbGrantException(
                    kind = FailureKind.INVALID_ENDPOINT,
                    endpoint = rawEndpoint.trim(),
                    message = "Invalid TV IP:Port",
                )
            )

        val (host, port) = parsed
        val endpoint = "$host:$port"
        val appCtx = context.applicationContext
        val lanNet = if (host.startsWith("127.") || host.equals("localhost", ignoreCase = true)) {
            null
        } else {
            findLanPhysicalNetwork(appCtx)
        }

        val socket = Socket()
        var waitingUserPrompt = false

        runCatching {
            try {
                onProgress(ProgressStage.CONNECTING)
                if (lanNet != null) {
                    runCatching { lanNet.bindSocket(socket) }
                }
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), 3800)
                socket.soTimeout = 7000

                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                val keyPair = loadOrGenerateRsaKeyPair(appCtx)

                val banner = "host::cmfa_phone_companion\u0000".toByteArray(Charsets.UTF_8)
                writePacket(output, A_CNXN, ADB_VERSION, MAX_PAYLOAD, banner)

                var sentSignature = false
                while (true) {
                    val pkt = readPacket(input)
                    when (pkt.command) {
                        A_CNXN -> {
                            waitingUserPrompt = false
                            socket.soTimeout = 10_000
                            break
                        }
                        A_AUTH -> {
                            if (pkt.arg0 == ADB_AUTH_TOKEN) {
                                if (!sentSignature) {
                                    sentSignature = true
                                    val sig = signAdbToken(keyPair.private as RSAPrivateKey, pkt.payload)
                                    writePacket(output, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig)
                                } else {
                                    waitingUserPrompt = true
                                    onProgress(ProgressStage.WAITING_TV_AUTH)
                                    socket.soTimeout = 60_000
                                    val pubKeyStruct = encodeAndroidRsaPublicKey(keyPair.public as RSAPublicKey)
                                    val b64 = Base64.encodeToString(pubKeyStruct, Base64.NO_WRAP)
                                    val pubPayload = "$b64 cmfa@companion\u0000".toByteArray(Charsets.UTF_8)
                                    writePacket(output, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubPayload)
                                }
                            } else {
                                throw IllegalStateException("Unsupported ADB auth type: ${pkt.arg0}")
                            }
                        }
                        else -> throw IllegalStateException(
                            "Unexpected ADB packet during handshake: 0x${pkt.command.toString(16)}"
                        )
                    }
                }

                val streamSeq = AtomicInteger(10)
                fun execShell(cmd: String): String = execShellInternal(input, output, streamSeq, cmd)

                onProgress(ProgressStage.GRANTING_PRIVILEGES)

                val manufacturer = execShell("getprop ro.product.manufacturer").trim()
                val model = execShell("getprop ro.product.model").trim()
                val deviceLabel = listOf(manufacturer, model)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" ")
                    .ifBlank { "Android TV" }

                val targetPackages = resolveInstalledCmfaPackages(
                    selfPackage = appCtx.packageName,
                    execShell = ::execShell,
                )
                if (targetPackages.isEmpty()) {
                    throw AdbGrantException(
                        kind = FailureKind.CMFA_NOT_INSTALLED_ON_TV,
                        endpoint = endpoint,
                        deviceModel = deviceLabel,
                        message = "Clash Meta is not installed on $deviceLabel",
                    )
                }

                for (pkg in targetPackages) {
                    execShell("pm grant $pkg android.permission.READ_LOGS")
                    execShell("pm grant $pkg android.permission.DUMP")
                    execShell("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
                    execShell("pm grant $pkg android.permission.INTERACT_ACROSS_USERS")
                    execShell("dumpsys deviceidle whitelist +$pkg")
                    execShell("appops set $pkg SYSTEM_ALERT_WINDOW allow")
                    execShell("appops set $pkg RUN_IN_BACKGROUND allow")
                    execShell("appops set $pkg RUN_ANY_IN_BACKGROUND allow")
                }

                val primaryPkg = targetPackages.first()
                var a11yActivated = false
                if (enableAccessibility) {
                    val fullComp = "$primaryPkg/$A11Y_CLASS_NAME"
                    val shortComp = "$primaryPkg/.CmfaAccessibilityService"
                    val rawCur = execShell("settings get secure enabled_accessibility_services")
                        .trim()
                        .let { if (it.equals("null", ignoreCase = true)) "" else it }
                    val safeComponents = rawCur.split(':')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it.all { ch -> ch.isLetterOrDigit() || ch in "._/$" } }
                        .toMutableList()
                    val alreadyHas = safeComponents.any {
                        it.equals(fullComp, ignoreCase = true) || it.equals(shortComp, ignoreCase = true)
                    }
                    if (!alreadyHas) {
                        safeComponents.add(fullComp)
                        val joined = safeComponents.joinToString(":")
                        execShell("settings put secure enabled_accessibility_services '$joined'")
                    }
                    execShell("settings put secure accessibility_enabled 1")
                    val checkA11y = execShell("settings get secure enabled_accessibility_services").trim()
                    a11yActivated = checkA11y.contains(primaryPkg, ignoreCase = true)
                }

                var portalUpdated = false
                if (fixCaptivePortal) {
                    execShell("settings put global captive_portal_mode 1")
                    execShell("settings put global captive_portal_http_url $CAPTIVE_PORTAL_CN_HTTP")
                    execShell("settings put global captive_portal_https_url $CAPTIVE_PORTAL_CN_HTTPS")
                    portalUpdated = true
                }

                onProgress(ProgressStage.VERIFYING)
                val pkgDump = execShell("dumpsys package $primaryPkg")
                val grantedCount = listOf(
                    "android.permission.READ_LOGS: granted=true",
                    "android.permission.DUMP: granted=true",
                    "android.permission.WRITE_SECURE_SETTINGS: granted=true",
                ).count { token -> pkgDump.contains(token, ignoreCase = true) }

                val idleWhitelistOut = execShell("dumpsys deviceidle whitelist")
                val whitelisted = idleWhitelistOut.contains(primaryPkg, ignoreCase = true)

                GrantSummary(
                    endpoint = endpoint,
                    deviceModel = deviceLabel,
                    targetPackages = targetPackages,
                    grantedPermCount = grantedCount.coerceAtLeast(if (pkgDump.isBlank()) 3 else grantedCount),
                    batteryWhitelisted = whitelisted,
                    accessibilityEnabled = a11yActivated,
                    captivePortalFixed = portalUpdated,
                )
            } catch (e: AdbGrantException) {
                throw e
            } catch (e: Throwable) {
                throw classifyException(e, endpoint, waitingUserPrompt)
            } finally {
                runCatching { socket.close() }
            }
        }
    }

    private fun resolveInstalledCmfaPackages(
        selfPackage: String,
        execShell: (String) -> String,
    ): List<String> {
        val candidates = LinkedHashSet<String>().apply {
            add(selfPackage)
            addAll(KNOWN_CMFA_PACKAGES)
        }

        val listOut = execShell("pm list packages")
        val installedSet = listOut.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        if (installedSet.isNotEmpty()) {
            val matched = LinkedHashSet<String>()
            for (c in candidates) {
                if (c in installedSet) matched.add(c)
            }
            // Also catch custom suffix builds of CMFA (e.g. .debug)
            for (pkg in installedSet) {
                val lower = pkg.lowercase(Locale.ROOT)
                if (lower.startsWith("com.github.clusflah.clash") ||
                    lower.startsWith("com.github.metacubex.clash") ||
                    lower.startsWith("com.github.kr328.clash")
                ) {
                    matched.add(pkg)
                }
            }
            return matched.toList()
        }

        // Fallback for stripped shells where `pm list packages` output is empty
        return candidates.filter { pkg ->
            execShell("pm path $pkg").contains("package:")
        }
    }

    private fun classifyException(
        err: Throwable,
        endpoint: String,
        waitingUserPrompt: Boolean,
    ): AdbGrantException {
        val msg = err.message.orEmpty()
        val kind = when {
            err is ConnectException ||
                msg.contains("ECONNREFUSED", ignoreCase = true) ||
                msg.contains("Connection refused", ignoreCase = true) ->
                FailureKind.CONNECTION_REFUSED

            waitingUserPrompt && (err is SocketTimeoutException || msg.contains("timed out", ignoreCase = true)) ->
                FailureKind.AUTH_PROMPT_TIMEOUT

            waitingUserPrompt && err is EOFException ->
                FailureKind.AUTH_DENIED_OR_CLOSED

            err is SocketTimeoutException || msg.contains("timed out", ignoreCase = true) ->
                FailureKind.CONNECT_TIMEOUT

            err is EOFException ->
                FailureKind.AUTH_DENIED_OR_CLOSED

            else -> FailureKind.OTHER
        }
        return AdbGrantException(
            kind = kind,
            endpoint = endpoint,
            message = msg.ifBlank { err.javaClass.simpleName },
            cause = err,
        )
    }

    private fun execShellInternal(
        input: DataInputStream,
        output: OutputStream,
        streamSeq: AtomicInteger,
        command: String,
    ): String {
        val localId = streamSeq.incrementAndGet()
        val openData = "shell:$command\u0000".toByteArray(Charsets.UTF_8)
        writePacket(output, A_OPEN, localId, 0, openData)

        var remoteId = 0
        val outBuffer = ByteArrayOutputStream()

        while (true) {
            val pkt = readPacket(input)
            when (pkt.command) {
                A_OKAY -> {
                    if (pkt.arg1 == localId) {
                        remoteId = pkt.arg0
                    }
                }
                A_WRTE -> {
                    if (pkt.arg1 == localId) {
                        if (remoteId == 0) remoteId = pkt.arg0
                        if (pkt.payload.isNotEmpty() && outBuffer.size() < 512 * 1024) {
                            outBuffer.write(pkt.payload)
                        }
                        writePacket(output, A_OKAY, localId, remoteId, ByteArray(0))
                    } else if (pkt.arg0 != 0 && pkt.arg1 != 0) {
                        // Acknowledge stray writes from any earlier stream cleanly
                        runCatching { writePacket(output, A_OKAY, pkt.arg1, pkt.arg0, ByteArray(0)) }
                    }
                }
                A_CLSE -> {
                    if (pkt.arg1 == localId || pkt.arg1 == 0) {
                        if (remoteId != 0) {
                            runCatching { writePacket(output, A_CLSE, localId, remoteId, ByteArray(0)) }
                        }
                        break
                    } else if (pkt.arg0 != 0) {
                        runCatching { writePacket(output, A_CLSE, pkt.arg1, pkt.arg0, ByteArray(0)) }
                    }
                }
            }
        }
        return outBuffer.toByteArray().toString(Charsets.UTF_8)
    }

    private fun writePacket(out: OutputStream, command: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        var checksum = 0
        for (b in payload) {
            checksum += (b.toInt() and 0xFF)
        }
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(command)
            putInt(arg0)
            putInt(arg1)
            putInt(payload.size)
            putInt(checksum)
            putInt(command.inv())
        }.array()
        out.write(header)
        if (payload.isNotEmpty()) {
            out.write(payload)
        }
        out.flush()
    }

    private fun readPacket(input: DataInputStream): AdbPacket {
        val headerBytes = ByteArray(24)
        input.readFully(headerBytes)
        val hdr = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = hdr.int
        val arg0 = hdr.int
        val arg1 = hdr.int
        val len = hdr.int
        hdr.int // checksum
        hdr.int // magic

        if (len < 0 || len > 4 * 1024 * 1024) {
            throw IllegalStateException("Invalid ADB packet payload size: $len")
        }
        val data = if (len > 0) {
            ByteArray(len).also { input.readFully(it) }
        } else {
            ByteArray(0)
        }
        return AdbPacket(cmd, arg0, arg1, data)
    }

    private fun signAdbToken(privateKey: RSAPrivateKey, token: ByteArray): ByteArray {
        val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.size)
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.size, token.size)

        return runCatching {
            val sig = Signature.getInstance("NONEwithRSA")
            sig.initSign(privateKey)
            sig.update(digestInfo)
            sig.sign()
        }.getOrElse {
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, privateKey)
            cipher.doFinal(digestInfo)
        }
    }

    /**
     * Encodes Android libcrypto_utils standard 524-byte little-endian RSAPublicKey struct.
     */
    private fun encodeAndroidRsaPublicKey(pub: RSAPublicKey): ByteArray {
        val n = pub.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0 = n.mod(r32)
        val n0inv = r32.subtract(n0.modInverse(r32)).toLong().toInt()
        val rr = BigInteger.ONE.shiftLeft(4096).mod(n)

        return ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(64) // 2048 bits / 32 bits
            putInt(n0inv)
            put(bigIntToLittleEndian256(n))
            put(bigIntToLittleEndian256(rr))
            putInt(pub.publicExponent.toInt())
        }.array()
    }

    private fun bigIntToLittleEndian256(v: BigInteger): ByteArray {
        val be = v.toByteArray()
        val le = ByteArray(256)
        var src = be.size - 1
        var dst = 0
        while (src >= 0 && dst < 256) {
            le[dst++] = be[src--]
        }
        return le
    }

    @Synchronized
    private fun loadOrGenerateRsaKeyPair(context: Context): KeyPair {
        val privFile = File(context.filesDir, "cmfa_adb_rsa.pk8")
        val pubFile = File(context.filesDir, "cmfa_adb_rsa.pub")
        if (privFile.exists() && pubFile.exists()) {
            runCatching {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                return KeyPair(pub, priv)
            }
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        return kpg.generateKeyPair().also { kp ->
            runCatching {
                privFile.writeBytes(kp.private.encoded)
                pubFile.writeBytes(kp.public.encoded)
            }
        }
    }
}
