package com.droiddeck.launcher.frontend

import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale

object GameLaunchIntent {
    const val ACTION = "com.droiddeck.launcher.LAUNCH_GAME"
    const val ACTION_RUN_INSTALLER = "com.droiddeck.launcher.RUN_INSTALLER"
    const val EXTRA_APP_ID = "app_id"
    const val EXTRA_GAME_SOURCE = "game_source"
    const val EXTRA_PROGRAM = "program"
    const val EXTRA_WINDOW = "window"
    const val EXTRA_ARGS = "args"
    const val EXTRA_DIR = "dir"
    const val EXTRA_ENV = "env"
    const val EXTRA_HYDRA_SHOP = "hydra_shop"
    const val EXTRA_HYDRA_OBJECT_ID = "hydra_object_id"
    const val EXTRA_CALLBACK_PACKAGE = "callback_package"
    const val EXTRA_RETURN_ON_FAILURE = "return_on_failure"
    const val ACTION_SESSION_ENDED = "com.hydralauncher.android.ACTION_DROIDDECK_SESSION_ENDED"
    private const val GAMENATIVE_ACTION = "app.gamenative.LAUNCH_GAME"
    private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

    fun accepts(action: String?): Boolean =
        action == Intent.ACTION_VIEW || action == ACTION || action == GAMENATIVE_ACTION || action == ACTION_RUN_INSTALLER

    fun replayed(intent: Intent, restored: Boolean, savedProcess: String?, process: String): Boolean =
        !(intent.data?.scheme == "droiddeck" && intent.data?.host == "settings") &&
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 || restored && savedProcess != process)

    fun read(context: Context, intent: Intent): GameRequest? = when (intent.action) {
        Intent.ACTION_VIEW -> GameFiles.readIntent(context, intent)?.let { withBridgeExtras(it, intent) }
        ACTION, GAMENATIVE_ACTION -> readExtras(intent)?.let { withBridgeExtras(it, intent) }
        ACTION_RUN_INSTALLER -> readInstaller(context, intent)
        else -> null
    }

    internal fun sanitizedEnv(intent: Intent): List<String> = intent.getStringArrayExtra(EXTRA_ENV)
        ?.mapNotNull { raw ->
            val eq = raw.indexOf('=')
            if (eq <= 0 || '\u0000' in raw) return@mapNotNull null
            val key = raw.substring(0, eq).trim()
            if (!ENV_NAME.matches(key) || raw.length > 8192) return@mapNotNull null
            "$key=${raw.substring(eq + 1)}"
        }
        ?.take(32)
        .orEmpty()

    private fun withBridgeExtras(base: GameRequest, intent: Intent): GameRequest {
        val dir = intent.getStringExtra(EXTRA_DIR)?.trim()?.takeIf { it.isNotEmpty() }
        val env = sanitizedEnv(intent)
        val shop = intent.getStringExtra(EXTRA_HYDRA_SHOP)?.trim()?.takeIf { it.isNotEmpty() }
        val oid = intent.getStringExtra(EXTRA_HYDRA_OBJECT_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val cb = intent.getStringExtra(EXTRA_CALLBACK_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() }
        val retFail = intent.getBooleanExtra(EXTRA_RETURN_ON_FAILURE, false)
        if (dir == null && env.isEmpty() && shop == null && oid == null && cb == null && !retFail) return base
        return GameRequest(
            id = base.id,
            source = base.source,
            title = base.title,
            program = base.program,
            installer = base.installer,
            window = base.window,
            args = base.args,
            dir = dir,
            env = env,
            hydraShop = shop,
            hydraObjectId = oid,
            callbackPackage = cb,
            returnOnFailure = retFail,
        )
    }

    internal fun readInstaller(context: Context, intent: Intent): GameRequest? = runCatching {
        if (intent.action != ACTION_RUN_INSTALLER) return null
        val window = intent.getBooleanExtra(EXTRA_WINDOW, true)
        val args = intent.getStringArrayExtra(EXTRA_ARGS)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.take(16)
            .orEmpty()
        val dir = intent.getStringExtra(EXTRA_DIR)?.trim()?.takeIf { it.isNotEmpty() }
        val env = sanitizedEnv(intent)
        val shop = intent.getStringExtra(EXTRA_HYDRA_SHOP)?.trim()?.takeIf { it.isNotEmpty() }
        val oid = intent.getStringExtra(EXTRA_HYDRA_OBJECT_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val cb = intent.getStringExtra(EXTRA_CALLBACK_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() }
        val retFail = intent.getBooleanExtra(EXTRA_RETURN_ON_FAILURE, false)
        intent.data?.let { uri ->
            return GameFiles.readProgram(
                context, uri, installer = true, window = window, args = args,
                dir = dir, env = env, hydraShop = shop, hydraObjectId = oid,
                callbackPackage = cb, returnOnFailure = retFail,
            )
        }
        val path = intent.getStringExtra(EXTRA_PROGRAM)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val file = File(path).takeIf { it.isAbsolute && it.isFile } ?: return null
        if (file.extension.lowercase(Locale.ROOT) !in GameRequest.PROGRAMS) return null
        GameRequest(
            title = file.nameWithoutExtension.ifEmpty { file.name },
            program = file.canonicalFile,
            installer = true,
            window = window,
            args = args,
            dir = dir,
            env = env,
            hydraShop = shop,
            hydraObjectId = oid,
            callbackPackage = cb,
            returnOnFailure = retFail,
        )
    }.getOrNull()

    @Suppress("DEPRECATION")
    internal fun readExtras(intent: Intent): GameRequest? = runCatching {
        if (intent.action != ACTION && intent.action != GAMENATIVE_ACTION) return null
        val source = when (val value = intent.extras?.get(EXTRA_GAME_SOURCE)) {
            null -> Library.SOURCE_STEAM
            is String -> GameRequest.sourceNamed(value) ?: return null
            else -> return null
        }
        val id = when (val value = intent.extras?.get(EXTRA_APP_ID)) {
            is Int -> value.takeIf { it > 0 }?.toString()
            is Long -> value.takeIf { it != 0L }?.let(java.lang.Long::toUnsignedString)
            is String -> value.takeIf(GameLaunchLink::validId)
            else -> null
        } ?: return null
        GameRequest(id, source)
    }.getOrNull()
}
