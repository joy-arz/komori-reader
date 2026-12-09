from contextlib import closing
import json
import sqlite3
import unittest

from device_acceptance import BOOK, CHAPTER, CHAPTER_KEY, ROOT, continue_preference, seed_room, seeded_preferences


class DeviceAcceptanceFixtureTest(unittest.TestCase):
    def test_seeds_data_store_without_discarding_existing_map_entries(self):
        existing = b"\x0a\x09\x0a\x03key\x12\x02\x08\x01"
        self.assertIsNone(continue_preference(existing))
        seeded = seeded_preferences(existing)
        self.assertTrue(seeded.startswith(existing))
        self.assertEqual(0, continue_preference(seeded))
        with self.assertRaises(ValueError):
            seeded_preferences(seeded)

    def test_room_seed_is_valid_for_legacy_and_stable(self):
        directory = ROOT / "app/schemas/app.komori.data.LibraryDatabase"
        for version in (5, 8):
            with self.subTest(version=version), closing(sqlite3.connect(":memory:")) as db:
                schema = json.loads((directory / f"{version}.json").read_text())["database"]
                for entity in schema["entities"]:
                    db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
                seed_room(db, version)
                self.assertEqual((1, 1), db.execute("SELECT saved,liked FROM shelf WHERE mangaId=?", (BOOK,)).fetchone())
                self.assertEqual((1,), db.execute("SELECT page FROM progress WHERE chapterKey=?", (CHAPTER_KEY,)).fetchone())
                self.assertEqual((3, 3, "Complete"), db.execute(
                    "SELECT total,done,state FROM downloads WHERE releaseId=?", (CHAPTER,)).fetchone())
                if version == 8:
                    self.assertEqual((1,), db.execute(
                        "SELECT active FROM chapter_index WHERE releaseId=?", (CHAPTER,)).fetchone())
