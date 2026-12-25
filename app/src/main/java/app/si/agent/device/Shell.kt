package app.si.agent.device

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class ShellResult(val code: Int, val out: String)

private const val MAX_OUT = 64 * 1024

sealed interface RootState {
    data object Unknown : RootState
    data object Asking : RootState
    data object Granted : RootState
    data class Failed(val why: String) : RootState
}

/**
 * Root through one long-lived `su` shell (Magisk, KernelSU, APatch).
 * One shell means one prompt, one "granted" toast, and no process start for every command.
 */
object RootShell {
    val state = MutableStateFlow<RootState>(RootState.Unknown)
    val granted get() = state.value == RootState.Granted
    @Volatile var su = "su"; private set
    private val paths = listOf("su", "/system/bin/su", "/debug_ramdisk/su", "/system/xbin/su", "/sbin/su", "/product/bin/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su")
    private val lock = Mutex()
    private var shell: Process? = null

    /** Opens the shell. The root manager shows its prompt now, the first time. */
    suspend fun request(): Boolean = lock.withLock {
        if (granted && shell?.isAlive == true) return true
        state.value = RootState.Asking
        val seen = ArrayList<String>()
        for (path in paths) {
            val p = withContext(Dispatchers.IO) { runCatching { ProcessBuilder(path).redirectErrorStream(true).start() }.getOrNull() } ?: continue
            val r = talk(p, "id", 60_000)
            if (r != null && "uid=0" in r.out) { su = path; shell = p; state.value = RootState.Granted; return true }
            val gone = r == null && !p.isAlive
            seen += "$path: " + (r?.out?.take(80) ?: if (gone) "closed, exit ${p.exitValue()}" else "no answer")
            p.destroyForcibly()
            if (!gone) break // it exists and ignored us; another path would only ask twice
        }
        state.value = RootState.Failed(
            if (seen.isEmpty()) "This phone doesn't look rooted, and Quadro works without it: switch on the items below instead. If it is rooted: in KernelSU or APatch, open the manager and switch Quadro on under Superuser. In Magisk, make sure Quadro is not on the DenyList."
            else "Your root manager did not grant it (${seen.joinToString("; ")}). Open the manager, go to Superuser, and switch Quadro on. If Quadro isn't listed, set Superuser access to \"Apps and ADB\" and Automatic response to \"Prompt\".")
        false
    }

    suspend fun run(cmd: String, timeoutMs: Long = 30_000): ShellResult = lock.withLock {
        repeat(2) { attempt ->
            val p = shell?.takeIf { it.isAlive } ?: withContext(Dispatchers.IO) { runCatching { ProcessBuilder(su).redirectErrorStream(true).start() }.getOrNull() }?.also { shell = it }
                ?: return@withLock ShellResult(127, "root is not available")
            // `timeout` stops the command itself; the extra seconds here only cover a dead shell.
            val r = talk(p, "timeout -k 2 ${timeoutMs / 1000 + 1} sh -c ${quote(cmd)}", timeoutMs + 6000)
            if (r != null) return@withLock if (r.code == 124) ShellResult(124, r.out + "\n(timed out)") else r
            shell = null
            if (attempt == 1 || p.isAlive) { p.destroyForcibly(); return@withLock ShellResult(124, "the root shell stopped answering") }
        }
        ShellResult(1, "root shell closed")
    }

    /** Sends one command and reads up to a one-off marker. Null if the shell died or went silent. */
    private suspend fun talk(p: Process, cmd: String, timeoutMs: Long): ShellResult? = withContext(Dispatchers.IO) {
        val mark = "__si" + System.nanoTime() + "_"
        var done = false
        coroutineScope {
            val dog = launch { try { delay(timeoutMs) } finally { if (!done) p.destroyForcibly() } }
            val r = runCatching {
                p.outputStream.write("$cmd </dev/null 2>&1; __c=\$?; echo; echo $mark\$__c\n".toByteArray()); p.outputStream.flush()
                val out = StringBuilder(); val line = ByteArrayOutputStream()
                while (true) {
                    val c = p.inputStream.read()
                    if (c < 0) return@runCatching null
                    if (c != 10) { line.write(c); continue }
                    val l = line.toString("UTF-8"); line.reset()
                    if (l.startsWith(mark)) return@runCatching ShellResult(l.removePrefix(mark).trim().toIntOrNull() ?: 1, out.toString().trim())
                    if (out.length < MAX_OUT) out.appendLine(l)
                }
                @Suppress("UNREACHABLE_CODE") null
            }.getOrNull()
            done = true; dog.cancel(); r
        }
    }

    /** A separate root process, for programs that stream or run for long. */
    fun start(cmd: String): Process = ProcessBuilder(su, "-c", cmd).start()

    suspend fun bytes(cmd: String): ByteArray = withContext(Dispatchers.IO) {
        val p = runCatching { start(cmd) }.getOrNull() ?: return@withContext ByteArray(0)
        val dog = launch { delay(10_000); p.destroyForcibly() }
        try { p.outputStream.close(); p.inputStream.readBytes() } catch (e: java.io.IOException) { ByteArray(0) } finally { dog.cancel() }
    }

    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private val managers = listOf("com.topjohnwu.magisk", "io.github.vvb2060.magisk", "io.github.huskydg.magisk", "me.weishu.kernelsu", "com.rifsxd.ksunext", "com.sukisu.ultra", "me.bmax.apatch")
    fun manager(ctx: Context) = managers.firstNotNullOfOrNull { ctx.packageManager.getLaunchIntentForPackage(it) }
}

/** Shell over Android's own Wireless debugging, for when there is no root. */
class AdbShell private constructor(ctx: Context) : AbsAdbConnectionManager() {
    private val key: PrivateKey
    private val cert: Certificate

    init {
        api = Build.VERSION.SDK_INT
        setTimeout(15, TimeUnit.SECONDS)
        val kf = File(ctx.noBackupFilesDir, "adb.key")
        val cf = File(ctx.noBackupFilesDir, "adb.crt")
        if (!kf.exists() || !cf.exists()) {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val name = X500Name("CN=Si")
            val now = System.currentTimeMillis()
            val holder = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 86_400_000), Date(now + 3650L * 86_400_000), name, kp.public)
                .build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
            kf.writeBytes(kp.private.encoded); cf.writeBytes(holder.encoded)
        }
        key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
        cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cf.readBytes()))
    }

    override fun getPrivateKey() = key
    override fun getCertificate() = cert
    override fun getDeviceName() = "Quadro"

    companion object {
        @Volatile private var inst: AdbShell? = null
        fun get(ctx: Context) = inst ?: synchronized(this) { inst ?: AdbShell(ctx.applicationContext).also { inst = it } }

        suspend fun pair(ctx: Context, code: String): String = withContext(Dispatchers.IO) {
            val port = discover(ctx, "_adb-tls-pairing._tcp") ?: return@withContext "No pairing screen found. Keep \"Pair device with pairing code\" open."
            runCatching { if (get(ctx).pair("127.0.0.1", port, code)) "Paired" else "Pairing was refused" }.getOrElse { "Pairing failed: ${it.message}" }
        }

        suspend fun connect(ctx: Context): Boolean = withContext(Dispatchers.IO) {
            val m = get(ctx)
            if (m.isConnected) return@withContext true
            val port = discover(ctx, "_adb-tls-connect._tcp") ?: return@withContext false
            runCatching { m.connect("127.0.0.1", port) }.getOrDefault(false)
        }

        suspend fun run(ctx: Context, cmd: String, timeoutMs: Long = 30_000): ShellResult {
            if (!connect(ctx)) return ShellResult(127, "Wireless ADB is not connected. Turn on Wireless debugging and pair Quadro in Setup.")
            return withContext(Dispatchers.IO) {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine { k ->
                        val stream = runCatching { get(ctx).openStream("shell:$cmd\n__c=\$?; echo; echo __si:\$__c") }.getOrElse { k.resume(ShellResult(1, "adb: ${it.message}")); return@suspendCancellableCoroutine }
                        k.invokeOnCancellation { runCatching { stream.close() } }
                        val out = StringBuilder()
                        runCatching { stream.openInputStream().reader().use { r -> val b = CharArray(4096); while (out.length < MAX_OUT) { val n = r.read(b); if (n < 0) break; out.appendRange(b, 0, n) } } }
                        val text = out.toString()
                        val code = Regex("__si:(\\d+)").findAll(text).lastOrNull()?.groupValues?.get(1)?.toInt() ?: 1
                        if (k.isActive) k.resume(ShellResult(code, text.replace(Regex("\\n?__si:\\d+\\s*$"), "").trim()))
                    }
                } ?: ShellResult(124, "timed out")
            }
        }

        /** Only answers from this phone's own addresses are accepted, so another device on the Wi-Fi can't pose as it. */
        @Suppress("DEPRECATION")
        private suspend fun discover(ctx: Context, type: String): Int? = withTimeoutOrNull(8000) {
            val nsd = ctx.getSystemService(NsdManager::class.java)
            val mine = java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.map { it.hostAddress?.substringBefore('%') }.toSet()
            suspendCancellableCoroutine { k ->
                lateinit var stop: NsdManager.DiscoveryListener
                val l = object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(i: NsdServiceInfo) = nsd.resolveService(i, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            if (r.host?.hostAddress?.substringBefore('%') in mine && k.isActive) { runCatching { nsd.stopServiceDiscovery(stop) }; k.resume(r.port) }
                        }
                        override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                    })
                    override fun onServiceLost(i: NsdServiceInfo) {}
                    override fun onDiscoveryStarted(t: String) {}
                    override fun onDiscoveryStopped(t: String) {}
                    override fun onStartDiscoveryFailed(t: String, e: Int) { if (k.isActive) k.resume(-1) }
                    override fun onStopDiscoveryFailed(t: String, e: Int) {}
                }
                stop = l
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l)
                k.invokeOnCancellation { runCatching { nsd.stopServiceDiscovery(l) } }
            }.takeIf { it > 0 }
        }
    }
}
