package com.droiddeck.launcher.session

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.core.Hashes
import com.droiddeck.launcher.runtime.LinuxRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object ArmorManager {
    private const val TAG = "ArmorManager"
    const val REPO = "turnipos/armor"
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val ARM64EC_DLL = "libarm64ecarmor.dll"
    const val WOW64_DLL = "libwow64armor.dll"
    private const val SHA256SUMS = "SHA256SUMS.txt"
    private const val INSTALL_REL = "usr/local/share/droiddeck-armor"
    private const val VERSION_FILE = ".version"
    private const val REQUIRED_PAGE_SIZE = 4096L
    private val SHA256_RE = Regex("^[0-9a-f]{64}$")
    private val TAG_RE = Regex("^v[0-9A-Za-z._-]+$")
    private val RELEASE_ASSET_PREFIX = "https://github.com/$REPO/releases/download/"

    data class Release(
        val tag: String,
        val arm64ecUrl: String,
        val wow64Url: String,
        val sha256SumsUrl: String?,
        val arm64ecDigest: String? = null,
        val wow64Digest: String? = null,
    )

    data class Status(
        val supported: Boolean,
        val installed: Boolean,
        val version: String?,
    )

    private val lock = Any()

    // ARMOR's ARM64EC and WoW64 runtimes require 4 KiB host pages.
    fun isHostSupported(): Boolean = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) == REQUIRED_PAGE_SIZE }.getOrDefault(false)

    fun installDir(context: Context): File = File(LinuxRuntime.rootDir(context), INSTALL_REL)

    fun installDir(rootDir: File): File = File(rootDir, INSTALL_REL)

    fun isInstalled(context: Context): Boolean = isInstalled(LinuxRuntime.rootDir(context))

    fun isInstalled(rootDir: File): Boolean {
        val dir = installDir(rootDir)
        val ec = File(dir, ARM64EC_DLL)
        val wow = File(dir, WOW64_DLL)
        return ec.isFile && ec.length() > 0 && wow.isFile && wow.length() > 0
    }

    fun installedVersion(context: Context): String? = installedVersion(LinuxRuntime.rootDir(context))

    fun installedVersion(rootDir: File): String? {
        if (!isInstalled(rootDir)) return null
        return runCatching { File(installDir(rootDir), VERSION_FILE).readText().trim().ifEmpty { null } }.getOrNull()
    }

    fun status(context: Context): Status = Status(
        supported = isHostSupported(),
        installed = isInstalled(context),
        version = installedVersion(context),
    )

    internal fun parseRelease(text: String): Release? = runCatching {
        val o = JSONObject(text)
        val tag = o.optString("tag_name").trim()
        if (!TAG_RE.matches(tag)) return@runCatching null
        val assets = o.optJSONArray("assets") ?: JSONArray()
        var ecUrl: String? = null
        var wowUrl: String? = null
        var sumsUrl: String? = null
        var ecDigest: String? = null
        var wowDigest: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (!url.startsWith(RELEASE_ASSET_PREFIX)) continue
            val digest = Hashes.githubSha256(asset.optString("digest").ifBlank { null })?.lowercase()
            when (name) {
                ARM64EC_DLL -> {
                    ecUrl = url
                    ecDigest = digest
                }
                WOW64_DLL -> {
                    wowUrl = url
                    wowDigest = digest
                }
                SHA256SUMS -> sumsUrl = url
            }
        }
        if (ecUrl == null || wowUrl == null) return@runCatching null
        Release(tag, ecUrl, wowUrl, sumsUrl, ecDigest, wowDigest)
    }.getOrNull()

    internal fun parseSha256Sums(text: String): Map<String, String> = buildMap {
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) return@forEach
            val hash = parts[0].lowercase()
            val name = parts[1].removePrefix("*").substringAfterLast('/')
            if (SHA256_RE.matches(hash) && name.isNotEmpty()) put(name, hash)
        }
    }

    fun fetchLatest(): Release? {
        val body = Downloader.downloadDirect(LATEST_RELEASE_URL) ?: return null
        return parseRelease(body)
    }

    fun installLatest(context: Context, onProgress: (Float) -> Unit = {}): Result<String> = synchronized(lock) {
        if (!isHostSupported()) {
            return Result.failure(IllegalStateException("ARMOR requires a 4 KiB page size kernel"))
        }
        val release = fetchLatest() ?: return Result.failure(IllegalStateException("Could not fetch latest ARMOR release"))
        val sums = release.sha256SumsUrl?.let { Downloader.downloadDirect(it) }?.let(::parseSha256Sums).orEmpty()
        val ecHash = sums[ARM64EC_DLL] ?: release.arm64ecDigest
        val wowHash = sums[WOW64_DLL] ?: release.wow64Digest
        if (ecHash == null || wowHash == null) {
            return Result.failure(IllegalStateException("Missing SHA-256 checksum for ARMOR release ${release.tag}"))
        }
        val dir = installDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return Result.failure(IllegalStateException("Could not create ${dir.path}"))
        }
        val ecTmp = File(dir, "$ARM64EC_DLL.tmp")
        val wowTmp = File(dir, "$WOW64_DLL.tmp")
        val verTmp = File(dir, "$VERSION_FILE.tmp")
        return try {
            val okEc = Downloader.downloadFile(release.arm64ecUrl, ecTmp, false, ecHash) { p -> onProgress(p * 0.5f) }
            if (!okEc) return Result.failure(IllegalStateException(Downloader.lastFailure() ?: "Failed to download $ARM64EC_DLL"))
            val okWow = Downloader.downloadFile(release.wow64Url, wowTmp, false, wowHash) { p -> onProgress(0.5f + p * 0.5f) }
            if (!okWow) return Result.failure(IllegalStateException(Downloader.lastFailure() ?: "Failed to download $WOW64_DLL"))
            ecTmp.setReadable(true, false)
            wowTmp.setReadable(true, false)
            verTmp.writeText(release.tag + "\n")
            verTmp.setReadable(true, false)
            val ecDst = File(dir, ARM64EC_DLL)
            val wowDst = File(dir, WOW64_DLL)
            val verDst = File(dir, VERSION_FILE)
            if (!ecTmp.renameTo(ecDst) || !wowTmp.renameTo(wowDst) || !verTmp.renameTo(verDst)) {
                return Result.failure(IllegalStateException("Failed to finalize ARMOR installation"))
            }
            Log.i(TAG, "Installed ARMOR ${release.tag} in ${dir.path}")
            Result.success(release.tag)
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            ecTmp.delete()
            wowTmp.delete()
            verTmp.delete()
        }
    }
}
