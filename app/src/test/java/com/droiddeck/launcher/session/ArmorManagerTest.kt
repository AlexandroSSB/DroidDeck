package com.droiddeck.launcher.session

import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.core.WindowsTranslator
import com.droiddeck.launcher.frontend.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ArmorManagerTest {
    private val ecSha = "792399807d9848408933aece6ea9084c4db645a16b29015a12467e73a0294880"
    private val wowSha = "25dbef4906634a89d6034e73803e6560a28da600571b8f604e3529a83d71ba7e"
    private val base = "https://github.com/turnipos/armor/releases/download/v0.3.4"

    private fun releaseJson(
        tag: String = "v0.3.4",
        ecUrl: String = "$base/libarm64ecarmor.dll",
        wowUrl: String = "$base/libwow64armor.dll",
        sumsUrl: String = "$base/SHA256SUMS.txt",
        ecDigest: String = "sha256:$ecSha",
        wowDigest: String = "sha256:$wowSha",
    ) = """
        {
          "tag_name": "$tag",
          "assets": [
            {"name": "libarm64ecarmor.dll", "browser_download_url": "$ecUrl", "digest": "$ecDigest"},
            {"name": "libwow64armor.dll", "browser_download_url": "$wowUrl", "digest": "$wowDigest"},
            {"name": "SHA256SUMS.txt", "browser_download_url": "$sumsUrl"}
          ]
        }
    """.trimIndent()

    @Test fun parsesLatestReleaseAssetsAndDigests() {
        val release = ArmorManager.parseRelease(releaseJson())
        assertNotNull(release)
        assertEquals("v0.3.4", release!!.tag)
        assertEquals("$base/libarm64ecarmor.dll", release.arm64ecUrl)
        assertEquals("$base/libwow64armor.dll", release.wow64Url)
        assertEquals("$base/SHA256SUMS.txt", release.sha256SumsUrl)
        assertEquals(ecSha, release.arm64ecDigest)
        assertEquals(wowSha, release.wow64Digest)
    }

    @Test fun rejectsReleaseAssetsOutsideTurniposArmorRepo() {
        assertNull(ArmorManager.parseRelease(releaseJson(ecUrl = "https://example.com/libarm64ecarmor.dll")))
        assertNull(ArmorManager.parseRelease(releaseJson(tag = "invalid")))
        assertNull(ArmorManager.parseRelease("not json"))
    }

    @Test fun parsesSha256SumsFile() {
        val text = """
            $ecSha  libarm64ecarmor.dll
            $wowSha *out/libwow64armor.dll
            # comment
            badhash  ignored.dll
        """.trimIndent()
        val sums = ArmorManager.parseSha256Sums(text)
        assertEquals(ecSha, sums["libarm64ecarmor.dll"])
        assertEquals(wowSha, sums["libwow64armor.dll"])
        assertNull(sums["ignored.dll"])
    }

    @Test fun detectsInstalledDllsAndVersionUnderRootDir() {
        val root = Files.createTempDirectory("armor-root").toFile()
        try {
            assertFalse(ArmorManager.isInstalled(root))
            assertNull(ArmorManager.installedVersion(root))
            val dir = ArmorManager.installDir(root)
            dir.mkdirs()
            File(dir, ArmorManager.ARM64EC_DLL).writeBytes(byteArrayOf(0x4d, 0x5a))
            assertFalse(ArmorManager.isInstalled(root))
            File(dir, ArmorManager.WOW64_DLL).writeBytes(byteArrayOf(0x4d, 0x5a))
            File(dir, ".version").writeText("v0.3.4\n")
            assertTrue(ArmorManager.isInstalled(root))
            assertEquals("v0.3.4", ArmorManager.installedVersion(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun gameEnvironmentResolvesGlobalAndPerGameTranslator() {
        val defaultsFex = GameEnvironment.defaults("PERFORMANCE_TSO")
        assertNull(defaultsFex[GameEnvironment.WINDOWS_TRANSLATOR])

        val defaultsArmor = GameEnvironment.defaults("PERFORMANCE_TSO", windowsTranslator = WindowsTranslator.ARMOR)
        assertEquals(WindowsTranslator.ARMOR, defaultsArmor[GameEnvironment.WINDOWS_TRANSLATOR])

        val cfg = GameEnvironment.withGameWindowsTranslator(GameEnvironment.Config(), "3527290", WindowsTranslator.ARMOR)
        assertEquals(WindowsTranslator.ARMOR, GameEnvironment.gameWindowsTranslator(cfg, "3527290"))
        val eff = GameEnvironment.effective(cfg, "PERFORMANCE_TSO", "3527290", windowsTranslator = WindowsTranslator.FEX)
        assertEquals(WindowsTranslator.ARMOR, eff[GameEnvironment.WINDOWS_TRANSLATOR])

        val forcedFex = GameEnvironment.withGameWindowsTranslator(cfg, "3527290", WindowsTranslator.FEX)
        val effFex = GameEnvironment.effective(forcedFex, "PERFORMANCE_TSO", "3527290", windowsTranslator = WindowsTranslator.ARMOR)
        assertEquals(WindowsTranslator.FEX, effFex[GameEnvironment.WINDOWS_TRANSLATOR])

        val cleared = GameEnvironment.withGameWindowsTranslator(forcedFex, "3527290", null)
        assertNull(GameEnvironment.gameWindowsTranslator(cleared, "3527290"))
    }

    @Test fun selectedGameProfileTracksTranslatorInheritanceAndOverrides() {
        val game = Library.SteamGame(appId = 3527290, name = "PEAK", art = null, library = "/tmp")
        val snapshot = ComponentsManager.Snapshot(protons = emptyList(), packages = emptyList())

        val inherited = SelectedGameProfile.resolve(
            selectedAppId = 3527290L,
            games = listOf(game),
            generalFexPreset = "PERFORMANCE_TSO",
            environment = GameEnvironment.Config(),
            snapshot = snapshot,
            generalProtonId = null,
            gameProtonChoice = null,
            gameProtonId = null,
            gameComponents = emptyMap(),
            gameWindowsComponents = emptyList(),
            generalWindowsTranslator = WindowsTranslator.ARMOR,
        )!!
        assertEquals(WindowsTranslator.ARMOR, inherited.windowsTranslator.value)
        assertTrue(inherited.windowsTranslator.inherited)
        assertFalse(inherited.hasOverrides)
        assertEquals(0, inherited.environmentOverrides)

        val overridden = SelectedGameProfile.resolve(
            selectedAppId = 3527290L,
            games = listOf(game),
            generalFexPreset = "PERFORMANCE_TSO",
            environment = GameEnvironment.withGameWindowsTranslator(GameEnvironment.Config(), "3527290", WindowsTranslator.ARMOR),
            snapshot = snapshot,
            generalProtonId = null,
            gameProtonChoice = null,
            gameProtonId = null,
            gameComponents = emptyMap(),
            gameWindowsComponents = emptyList(),
            generalWindowsTranslator = WindowsTranslator.FEX,
        )!!
        assertEquals(WindowsTranslator.ARMOR, overridden.windowsTranslator.value)
        assertFalse(overridden.windowsTranslator.inherited)
        assertTrue(overridden.hasOverrides)
        assertEquals(0, overridden.environmentOverrides)
    }
}
