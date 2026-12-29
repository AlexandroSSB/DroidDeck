import os
from pathlib import Path
import runpy
import shutil
import tempfile
import unittest

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
MODULE = runpy.run_path(str(BIN / "droiddeck-game-env"))

SAMPLE_SYSTEM_REG = """WINE REGISTRY Version 2
;; All keys relative to \\\\Machine

[Software\\\\Microsoft\\\\Wow64\\\\amd64] 1798411408
#time=1dd9653b0e5a0be
@="libarm64ecfex.dll"

[Software\\\\Microsoft\\\\Wow64\\\\arm] 1798411408
#time=1dd9653b0e5a74d
@="xtajit64.dll"

[Software\\\\Microsoft\\\\Wow64\\\\x86] 1798411408
#time=1dd9653b0e5a74e
@="libwow64fex.dll"
"""


class ArmorTranslatorTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="dd-armor-"))
        self.armor_dir = self.root / "armor"
        self.armor_dir.mkdir()
        (self.armor_dir / "libarm64ecarmor.dll").write_bytes(b"MZ" + b"\x00" * 64)
        (self.armor_dir / "libwow64armor.dll").write_bytes(b"MZ" + b"\x00" * 64)
        (self.armor_dir / ".version").write_text("v0.3.4\n", encoding="utf-8")

        self.prefix = self.root / "compatdata/3527290"
        self.sys32 = self.prefix / "pfx/drive_c/windows/system32"
        self.sys32.mkdir(parents=True)
        self.reg = self.prefix / "pfx/system.reg"
        self.reg.write_text(SAMPLE_SYSTEM_REG, encoding="utf-8")

    def tearDown(self):
        shutil.rmtree(self.root, ignore_errors=True)

    def test_activates_armor_and_sets_defaults(self):
        env, note = MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor"},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        self.assertEqual(note, "Windows translator: ARMOR (v0.3.4)")
        self.assertEqual(env["ARMOR_PROFILE"], "game")
        self.assertEqual(env["ARMOR_CACHE"], "1")
        self.assertTrue((self.sys32 / "libarm64ecarmor.dll").exists())
        self.assertTrue((self.sys32 / "libwow64armor.dll").exists())
        reg_text = self.reg.read_text(encoding="utf-8")
        self.assertIn('@="libarm64ecarmor.dll"', reg_text)
        self.assertIn('@="libwow64armor.dll"', reg_text)
        self.assertIn('@="xtajit64.dll"', reg_text)

    def test_preserves_explicit_armor_tso_and_cache(self):
        env, _ = MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor", "ARMOR_TSO": "strict", "ARMOR_CACHE": "0"},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        self.assertNotIn("ARMOR_PROFILE", env)
        self.assertEqual(env["ARMOR_TSO"], "strict")
        self.assertEqual(env["ARMOR_CACHE"], "0")

    def test_restores_fex_when_switched_back(self):
        MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor"},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        _, note = MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "fex"},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        self.assertEqual(note, "Windows translator: restored FEX in prefix")
        reg_text = self.reg.read_text(encoding="utf-8")
        self.assertIn('@="libarm64ecfex.dll"', reg_text)
        self.assertIn('@="libwow64fex.dll"', reg_text)
        self.assertNotIn("libarm64ecarmor.dll", reg_text)

        _, second = MODULE["apply_windows_translator"](
            str(self.prefix),
            {},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        self.assertIsNone(second)

    def test_falls_back_to_fex_on_16k_pages_or_missing_dlls(self):
        MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor"},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        _, note_16k = MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor"},
            armor_dir=self.armor_dir,
            page_size=16384,
        )
        self.assertIn("4 KiB", note_16k)
        self.assertIn('@="libarm64ecfex.dll"', self.reg.read_text(encoding="utf-8"))

        empty = self.root / "missing-armor"
        _, note_missing = MODULE["apply_windows_translator"](
            str(self.prefix),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor"},
            armor_dir=empty,
            page_size=4096,
        )
        self.assertIn("not installed", note_missing)

    def test_defers_when_prefix_is_uninitialized(self):
        fresh = self.root / "compatdata/999"
        _, note = MODULE["apply_windows_translator"](
            str(fresh),
            {"DROIDDECK_WINDOWS_TRANSLATOR": "armor"},
            armor_dir=self.armor_dir,
            page_size=4096,
        )
        self.assertIn("deferred", note)


if __name__ == "__main__":
    unittest.main()
