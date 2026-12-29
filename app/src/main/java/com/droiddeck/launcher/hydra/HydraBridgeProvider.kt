package com.droiddeck.launcher.hydra

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.core.FexPreset
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.core.GameResolution
import com.droiddeck.launcher.frontend.AddedGameEdits
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.frontend.AddedGamesPublisher
import com.droiddeck.launcher.frontend.GameIdentifier
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.session.ArmorManager
import com.droiddeck.launcher.session.ComponentsManager
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.NoSteamLaunch
import com.droiddeck.launcher.session.ProtonDefault
import com.droiddeck.launcher.session.SessionPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class HydraBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = requireNotNull(context)
        val payload = parseRequest(arg, extras)
        val response = try {
            val token = Binder.clearCallingIdentity()
            try {
                dispatch(context, method, payload, extras)
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        } catch (e: Exception) {
            err("COMMAND_FAILED", e.message ?: e.javaClass.simpleName)
        }
        return Bundle().apply { putString(RESULT_JSON, response.toString()) }
    }

    private fun parseRequest(arg: String?, extras: Bundle?): JSONObject {
        val out = arg?.takeIf { it.trim().startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        if (!arg.isNullOrBlank() && !arg.trim().startsWith("{") && !out.has("hostPath")) {
            out.put("hostPath", arg.trim())
        }
        if (extras != null) {
            for (key in extras.keySet()) {
                if (out.has(key)) continue
                @Suppress("DEPRECATION")
                when (val v = extras.get(key)) {
                    null -> Unit
                    is String, is Boolean, is Int, is Long, is Double -> out.put(key, v)
                }
            }
        }
        return out
    }

    private fun dispatch(context: Context, method: String, req: JSONObject, extras: Bundle?): JSONObject = when (method) {
        "resolve_path" -> resolvePath(context, req.optString("hostPath").ifBlank { req.optString("path") })
        "list_capabilities" -> listCapabilities(context)
        "get_game_info" -> getGameInfo(context, req)
        "set_game_config" -> setGameConfig(context, req, extras)
        "export_prefix_saves" -> exportPrefixSaves(context, req)
        "prepare_prefix_import" -> preparePrefixImport(context, req)
        "apply_prefix_saves" -> applyPrefixSaves(context, req)
        "register_game_root" -> registerGameRoot(context, req)
        "refresh_library" -> {
            AddedGamesPublisher.later(context)
            JSONObject().put("ok", true)
        }
        else -> err("UNKNOWN_METHOD", "Unknown method: $method")
    }

    private fun resolvePath(context: Context, rawPath: String): JSONObject {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return err("INVALID_PATH", "hostPath is empty")
        val file = runCatching { File(trimmed).canonicalFile }.getOrNull()
            ?: return err("INVALID_PATH", "Cannot canonicalize path")
        if (!file.isAbsolute) return err("INVALID_PATH", "Path must be absolute")
        val privateRoots = listOfNotNull(
            runCatching { LinuxRuntime.rootDir(context).canonicalPath }.getOrNull(),
            runCatching { context.filesDir.canonicalPath }.getOrNull(),
            runCatching { context.dataDir.canonicalPath }.getOrNull(),
        )
        if (privateRoots.any { root -> file.path == root || file.path.startsWith("$root/") }) {
            return err("FORBIDDEN_PATH", "Private app path is not accessible")
        }
        val guest = AddedGames.guestPath(context, file)
            ?: return err("UNMAPPED_PATH", "Path is not mounted in DroidDeck")
        val windows = "Z:" + guest.replace('/', '\\')
        return JSONObject()
            .put("ok", true)
            .put("hostPath", file.path)
            .put("guestPath", guest)
            .put("windowsPath", windows)
    }

    private fun listCapabilities(context: Context): JSONObject {
        val protons = ComponentsManager.protons(context)
        val defaultChoice = ProtonDefault.defaultChoice(context)
        val defaultId = defaultChoice?.let { pick ->
            protons.firstOrNull { it.valve == pick.first && it.dir.name == pick.second }?.id
        }
        val protonArr = JSONArray().apply {
            protons.forEach { p ->
                put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("dir", p.dir.name)
                        .put("guestPath", p.guestPath)
                        .put("version", p.version)
                        .put("valve", p.valve)
                )
            }
        }
        val fexArr = JSONArray().apply {
            FexPreset.all.forEach { p ->
                put(JSONObject().put("id", p.id).put("label", if (p.label != 0) context.getString(p.label) else "Default"))
            }
        }
        val syncArr = JSONArray().apply {
            GameEnvironment.syncBackends.forEach { put(it) }
        }
        val resArr = JSONArray().apply {
            GameResolution.aspects.forEach { aspect ->
                aspect.sizes.forEach { s -> put(GameResolution.format(s)) }
            }
            GameResolution.scales.forEach { scale ->
                put(GameResolution.format(GameResolution.Scaled(scale)))
            }
        }
        val rootsArr = JSONArray().apply {
            AddedGames.roots(context).forEach { r ->
                put(JSONObject().put("host", r.host.absolutePath).put("guest", r.guest))
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("versionName", BuildConfig.VERSION_NAME)
            .put("defaultProtonId", defaultId ?: JSONObject.NULL)
            .put("protons", protonArr)
            .put("fexPresets", fexArr)
            .put("windowsTranslators", JSONArray(com.droiddeck.launcher.core.WindowsTranslator.all))
            .put("defaultWindowsTranslator", SessionPrefs.windowsTranslator(context))
            .put("armorInstalled", ArmorManager.isInstalled(context))
            .put("armorVersion", ArmorManager.installedVersion(context) ?: JSONObject.NULL)
            .put("armorSupported", ArmorManager.isHostSupported())
            .put("syncBackends", syncArr)
            .put("resolutions", resArr)
            .put("roots", rootsArr)
            .put("mangoapp", SessionPrefs.mangoapp(context))
            .put("mangoappScope", "global")
    }

    private fun findGame(context: Context, req: JSONObject): AddedGames.Game? {
        val rawFolder = req.optString("folder").trim()
        if (rawFolder.isNotEmpty()) {
            val folder = runCatching { File(rawFolder).canonicalPath }.getOrDefault(rawFolder)
            AddedGames.single(context, folder, reuse = true)?.let { return it }
            AddedGames.single(context, folder, reuse = false)?.let { return it }
        }
        val shop = req.optString("shop").trim().lowercase()
        val objectId = req.optString("objectId").trim()
        if (shop.isEmpty() || objectId.isEmpty()) return null
        return AddedGames.scan(context).firstOrNull { game ->
            val meta = GameIdentifier.readHydraMeta(game.folder)
            meta != null && meta.shop?.equals(shop, ignoreCase = true) == true && meta.objectId == objectId
        }
    }

    private fun getGameInfo(context: Context, req: JSONObject): JSONObject {
        val game = findGame(context, req) ?: return JSONObject().put("ok", true).put("found", false)
        val settingsId = NoSteamLaunch.settingsId(game)
        val scope = settingsId.toString()
        val cfg = GameEnvironmentStore.read(context)
        val protons = ComponentsManager.protons(context)
        val choice = ProtonDefault.gameChoice(context, scope)
        val protonId = choice?.let { c -> protons.firstOrNull { it.valve == c.valve && it.dir.name == c.dir }?.id }
        val prefix = Library.compatdata(context, settingsId)?.absolutePath
        val envJson = JSONObject().apply {
            cfg.games[scope].orEmpty().forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
        }
        val roots = AddedGames.roots(context).map { runCatching { it.host.canonicalPath }.getOrDefault(it.host.absolutePath).trimEnd('/') + "/" }
        val folderCanon = runCatching { game.folder.canonicalPath }.getOrDefault(game.folder.absolutePath)
        val inLibrary = roots.any { folderCanon.startsWith(it) }
        return JSONObject()
            .put("ok", true)
            .put("found", true)
            .put("inLibrary", inLibrary)
            .put("name", game.name)
            .put("folder", game.folder.absolutePath)
            .put("exe", game.exe.absolutePath)
            .put("guestDir", game.guestDir)
            .put("guestExe", game.guestExe)
            .put("appId", game.appId)
            .put("steamAppId", game.steamAppId ?: JSONObject.NULL)
            .put("scope", scope)
            .put("launchOptions", game.launchOptions)
            .put("protonPrefix", prefix ?: JSONObject.NULL)
            .put("protonId", protonId ?: JSONObject.NULL)
            .put("fexPreset", GameEnvironment.gameFexPreset(cfg, scope) ?: JSONObject.NULL)
            .put("windowsTranslator", GameEnvironment.gameWindowsTranslator(cfg, scope) ?: JSONObject.NULL)
            .put("syncBackend", GameEnvironment.gameSync(cfg, scope) ?: JSONObject.NULL)
            .put("resolution", GameEnvironment.gameResolution(cfg, scope)?.let(GameResolution::format) ?: JSONObject.NULL)
            .put("noSteam", GameEnvironment.gameNoSteam(cfg, scope))
            .put("directController", GameEnvironment.gameDirectController(cfg, scope))
            .put("mangoapp", SessionPrefs.mangoapp(context))
            .put("mangoappScope", "global")
            .put("env", envJson)
    }

    private fun setGameConfig(context: Context, req: JSONObject, extras: Bundle?): JSONObject {
        val game = findGame(context, req) ?: return err("GAME_NOT_FOUND", "Game not indexed in DroidDeck")
        val scope = NoSteamLaunch.settingsId(game).toString()
        if (!GameEnvironment.validScope(scope)) return err("INVALID_SCOPE", "Invalid game scope")
        var changed = false

        if (req.has("protonId")) {
            val wanted = req.optString("protonId").trim()
            val proton = if (wanted.isEmpty()) null else ComponentsManager.protons(context).firstOrNull { it.id == wanted }
                ?: return err("UNKNOWN_PROTON", "Proton not installed: $wanted")
            ProtonDefault.requestGame(context, scope, proton)
            changed = true
        }
        if (req.has("fexPreset")) {
            val preset = req.optString("fexPreset").trim().ifEmpty { null }
            if (preset != null && FexPreset.all.none { it.id == preset }) {
                return err("INVALID_FEX_PRESET", "Unknown FEX preset: $preset")
            }
            GameEnvironmentStore.setGameFexPreset(context, scope, preset)
            changed = true
        }
        if (req.has("windowsTranslator")) {
            val raw = req.optString("windowsTranslator").trim()
            val translator = if (raw.isEmpty()) null else com.droiddeck.launcher.core.WindowsTranslator.validOverride(raw)
                ?: return err("INVALID_TRANSLATOR", "Unknown Windows translator: $raw")
            GameEnvironmentStore.setGameWindowsTranslator(context, scope, translator)
            changed = true
        }
        if (req.has("syncBackend")) {
            val backend = req.optString("syncBackend").trim().ifEmpty { null }
            if (backend != null && backend !in GameEnvironment.syncBackends) {
                return err("INVALID_SYNC_BACKEND", "Unknown sync backend: $backend")
            }
            GameEnvironmentStore.setGameSync(context, scope, backend)
            changed = true
        }
        if (req.has("resolution")) {
            val raw = req.optString("resolution").trim()
            val choice = if (raw.isEmpty()) null else GameResolution.parse(raw)
                ?: return err("INVALID_RESOLUTION", "Invalid resolution: $raw")
            GameEnvironmentStore.setGameResolution(context, scope, choice)
            changed = true
        }
        if (req.has("noSteam")) {
            GameEnvironmentStore.setGameNoSteam(context, scope, req.optBoolean("noSteam"))
            changed = true
        }
        if (req.has("directController")) {
            GameEnvironmentStore.setGameDirectController(context, scope, req.optBoolean("directController"))
            changed = true
        }
        if (req.has("mangoapp")) {
            SessionPrefs.setMangoapp(context, req.optBoolean("mangoapp"))
            changed = true
        }
        if (req.has("launchOptions")) {
            AddedGameEdits.setLaunchOptions(context, game.folder.absolutePath, req.optString("launchOptions"))
            changed = true
        }
        val envObj = req.optJSONObject("env") ?: extras?.getString("env")?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (envObj != null) {
            var cfg = GameEnvironmentStore.read(context)
            envObj.keys().forEach { key ->
                if (!GameEnvironment.validName(key)) return@forEach
                val value = if (envObj.isNull(key)) null else envObj.optString(key)
                if (value != null && !GameEnvironment.validValue(value)) return@forEach
                cfg = GameEnvironment.withScopeValue(cfg, scope, key, value)
            }
            GameEnvironmentStore.save(context, cfg)
            changed = true
        }
        if (changed) AddedGamesPublisher.later(context)
        return getGameInfo(context, req)
    }

    private fun registerGameRoot(context: Context, req: JSONObject): JSONObject {
        val raw = req.optString("folder").trim().ifEmpty { req.optString("path").trim() }
        if (raw.isEmpty()) return err("INVALID_PATH", "folder is empty")
        val dir = runCatching { File(raw).canonicalFile }.getOrNull()
            ?: return err("INVALID_PATH", "Cannot canonicalize path")
        if (!dir.isDirectory || !dir.canRead()) return err("INVALID_PATH", "Folder not accessible")
        val privateRoots = listOfNotNull(
            runCatching { LinuxRuntime.rootDir(context).canonicalPath }.getOrNull(),
            runCatching { context.filesDir.canonicalPath }.getOrNull(),
            runCatching { context.dataDir.canonicalPath }.getOrNull(),
        )
        if (privateRoots.any { root -> dir.path == root || dir.path.startsWith("$root/") }) {
            return err("FORBIDDEN_PATH", "Private app path is not accessible")
        }
        val res = AddedGames.addFolder(context, dir)
        return JSONObject()
            .put("ok", true)
            .put("folder", dir.path)
            .put("added", res.added.size)
            .put("already", res.already)
    }

    private fun resolveGamePrefix(context: Context, settingsId: Long): File? {
        val compat = Library.compatdata(context, settingsId) ?: return null
        val pfx = File(compat, "pfx")
        return when {
            pfx.isDirectory && File(pfx, "drive_c").isDirectory -> pfx
            File(compat, "drive_c").isDirectory -> compat
            else -> null
        }
    }

    private fun stagingDir(context: Context): File =
        File(context.cacheDir, "hydra_bridge").apply { if (!exists()) mkdirs() }

    private fun saveZipFile(context: Context, scope: String, kind: String): File {
        require(SCOPE_REGEX.matches(scope))
        require(kind == "export" || kind == "import")
        return File(stagingDir(context), "${scope}_$kind.zip")
    }

    private fun saveZipUri(context: Context, scope: String, kind: String): String =
        "content://${context.packageName}.hydra/saves/${scope}_$kind.zip"

    private fun exportPrefixSaves(context: Context, req: JSONObject): JSONObject {
        val game = findGame(context, req) ?: return err("GAME_NOT_FOUND", "Game not indexed in DroidDeck")
        val settingsId = NoSteamLaunch.settingsId(game)
        val scope = settingsId.toString()
        if (!SCOPE_REGEX.matches(scope)) return err("INVALID_SCOPE", "Invalid game scope")
        val pfx = resolveGamePrefix(context, settingsId)
            ?: return JSONObject().put("ok", true).put("scope", scope).put("exists", false).put("fileCount", 0).put("totalBytes", 0L)

        val outZip = saveZipFile(context, scope, "export")
        val tmpZip = File(outZip.parentFile, "${outZip.name}.tmp")
        var fileCount = 0
        var totalBytes = 0L
        var truncated = false
        val pfxCanon = pfx.canonicalPath.trimEnd('/') + "/"

        ZipOutputStream(FileOutputStream(tmpZip)).use { zos ->
            for (relRoot in ALLOWED_PREFIX_ROOTS) {
                if (truncated) break
                val rootDir = File(pfx, relRoot)
                if (!rootDir.isDirectory) continue
                val stack = ArrayDeque<File>()
                stack.add(rootDir)
                while (stack.isNotEmpty() && !truncated) {
                    val dir = stack.removeLast()
                    val children = dir.listFiles() ?: continue
                    for (child in children) {
                        if (java.nio.file.Files.isSymbolicLink(child.toPath())) continue
                        val nameLower = child.name.lowercase()
                        if (child.isDirectory) {
                            if (nameLower !in SKIP_DIRS) stack.add(child)
                            continue
                        }
                        if (!child.isFile) continue
                        val ext = child.extension.lowercase()
                        if (ext in SKIP_EXTS) continue
                        val len = child.length()
                        if (len <= 0L || len > MAX_SINGLE_FILE_BYTES) continue
                        if (fileCount >= MAX_FILES || totalBytes + len > MAX_TOTAL_BYTES) {
                            truncated = true
                            break
                        }
                        val canon = runCatching { child.canonicalPath }.getOrNull() ?: continue
                        if (!canon.startsWith(pfxCanon)) continue
                        val entryName = canon.removePrefix(pfxCanon).replace('\\', '/')
                        runCatching {
                            zos.putNextEntry(ZipEntry(entryName))
                            FileInputStream(child).use { it.copyTo(zos) }
                            zos.closeEntry()
                            fileCount++
                            totalBytes += len
                        }
                    }
                }
            }
        }
        if (!tmpZip.renameTo(outZip)) {
            tmpZip.copyTo(outZip, overwrite = true)
            tmpZip.delete()
        }
        return JSONObject()
            .put("ok", true)
            .put("scope", scope)
            .put("exists", true)
            .put("prefixPath", pfx.absolutePath)
            .put("zipUri", saveZipUri(context, scope, "export"))
            .put("fileCount", fileCount)
            .put("totalBytes", totalBytes)
            .put("truncated", truncated)
    }

    private fun preparePrefixImport(context: Context, req: JSONObject): JSONObject {
        val game = findGame(context, req) ?: return err("GAME_NOT_FOUND", "Game not indexed in DroidDeck")
        val scope = NoSteamLaunch.settingsId(game).toString()
        if (!SCOPE_REGEX.matches(scope)) return err("INVALID_SCOPE", "Invalid game scope")
        val zipFile = saveZipFile(context, scope, "import")
        if (zipFile.exists()) zipFile.delete()
        return JSONObject()
            .put("ok", true)
            .put("scope", scope)
            .put("zipUri", saveZipUri(context, scope, "import"))
    }

    private fun applyPrefixSaves(context: Context, req: JSONObject): JSONObject {
        val game = findGame(context, req) ?: return err("GAME_NOT_FOUND", "Game not indexed in DroidDeck")
        val settingsId = NoSteamLaunch.settingsId(game)
        val scope = settingsId.toString()
        if (!SCOPE_REGEX.matches(scope)) return err("INVALID_SCOPE", "Invalid game scope")
        val pfx = resolveGamePrefix(context, settingsId)
            ?: return err("PREFIX_MISSING", "Proton prefix not created yet")
        val zipFile = saveZipFile(context, scope, "import")
        if (!zipFile.isFile) return err("MISSING_ARCHIVE", "Upload save archive first")

        val pfxCanon = pfx.canonicalPath.trimEnd('/') + "/"
        var restoredFiles = 0
        var restoredBytes = 0L
        try {
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val norm = entry.name.replace('\\', '/').trimStart('/')
                    val allowed = ALLOWED_PREFIX_ROOTS.any { root -> norm.startsWith("$root/") }
                    if (!allowed || norm.split('/').any { it == ".." }) {
                        zis.closeEntry()
                        continue
                    }
                    val target = File(pfx, norm)
                    val targetCanon = runCatching { target.canonicalPath }.getOrNull()
                    if (targetCanon == null || !targetCanon.startsWith(pfxCanon)) {
                        zis.closeEntry()
                        continue
                    }
                    if (restoredFiles >= MAX_FILES || restoredBytes >= MAX_TOTAL_BYTES) {
                        zis.closeEntry()
                        break
                    }
                    target.parentFile?.mkdirs()
                    var written = 0L
                    FileOutputStream(target).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            written += n
                            if (written > MAX_SINGLE_FILE_BYTES || restoredBytes + written > MAX_TOTAL_BYTES) break
                            out.write(buf, 0, n)
                        }
                    }
                    restoredBytes += written
                    restoredFiles++
                    zis.closeEntry()
                }
            }
        } finally {
            zipFile.delete()
        }
        return JSONObject()
            .put("ok", true)
            .put("scope", scope)
            .put("restoredFiles", restoredFiles)
            .put("restoredBytes", restoredBytes)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = requireNotNull(context)
        val segs = uri.pathSegments
        if (segs.size != 2 || segs[0] != "saves") throw SecurityException("Disallowed bridge URI")
        val m = ZIP_NAME_REGEX.matchEntire(segs[1]) ?: throw SecurityException("Disallowed archive name")
        val scope = m.groupValues[1]
        val kind = m.groupValues[2]
        val dir = stagingDir(context)
        val target = File(dir, "${scope}_$kind.zip")
        val dirCanon = dir.canonicalPath.trimEnd('/') + "/"
        if (!target.canonicalPath.startsWith(dirCanon)) throw SecurityException("Invalid path")
        return when {
            kind == "export" && mode == "r" -> {
                if (!target.isFile) throw FileNotFoundException("Export archive missing")
                ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            kind == "import" && mode.startsWith("w") -> {
                ParcelFileDescriptor.open(
                    target,
                    ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
                )
            }
            else -> throw SecurityException("Unsupported mode $mode for $kind")
        }
    }

    private fun err(code: String, message: String): JSONObject =
        JSONObject().put("ok", false).put("error", code).put("message", message)

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    companion object {
        const val RESULT_JSON = "json"
        private val SCOPE_REGEX = Regex("^[0-9]{1,20}$")
        private val ZIP_NAME_REGEX = Regex("^([0-9]{1,20})_(export|import)\\.zip$")
        private const val MAX_SINGLE_FILE_BYTES = 64L * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
        private const val MAX_FILES = 4000
        private val ALLOWED_PREFIX_ROOTS = listOf(
            "drive_c/users/steamuser/Documents",
            "drive_c/users/steamuser/Saved Games",
            "drive_c/users/steamuser/AppData/Roaming",
            "drive_c/users/steamuser/AppData/Local",
            "drive_c/users/steamuser/AppData/LocalLow",
            "drive_c/users/Public/Documents",
            "drive_c/ProgramData",
        )
        private val SKIP_DIRS = setOf(
            "cache", "shadercache", "shader_cache", "gpucache", "code cache",
            "diskcache", "fex-emu", "dxvk", "vkd3d", "fossilize", "mesa", "mesa_shader_cache",
            "temp", "tmp", "crashdumps", "crashes", "logs", "fontconfig",
            "inetcache", "history", "cookies", "microsoft", "package cache",
        )
        private val SKIP_EXTS = setOf("dmp", "log", "tmp", "bak", "old", "pak", "etl")
    }
}
