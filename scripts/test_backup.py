import os
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

import backup


class BackupTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.put("backend/data/db/inksight.mv.db", "db1")
        self.put("backend/data/exams/1.json", "exam1")
        for p in (mock.patch.object(backup, "server_running", return_value=False), mock.patch.dict(os.environ, {}, clear=True)):
            p.start()
            self.addCleanup(p.stop)

    def put(self, name, text):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)

    def read(self, name):
        return (self.root / name).read_text()

    def test_restore_brings_back_the_files_and_keeps_the_current_ones(self):
        saved = backup.backup(self.root)
        self.put("backend/data/exams/1.json", "changed")
        self.put("backend/data/exams/2.json", "new")
        backup.restore(self.root, saved)
        self.assertEqual(self.read("backend/data/exams/1.json"), "exam1")
        self.assertFalse((self.root / "backend/data/exams/2.json").exists())
        [kept] = self.root.glob("backend/data.before-restore-*")
        self.assertEqual((kept / "exams/2.json").read_text(), "new")
        self.assertEqual(len(list((self.root / "backups").glob("*.zip"))), 2)  # 복원 직전 상태도 남는다

    def test_key_is_not_stored_and_a_different_key_is_refused(self):
        self.put(".env", "INKSIGHT_CRYPTO_KEY=secret-key-a\n")
        saved = backup.backup(self.root)
        with zipfile.ZipFile(saved) as z:
            self.assertFalse(any(b"secret-key-a" in z.read(n) for n in z.namelist()))
        self.put(".env", "INKSIGHT_CRYPTO_KEY=secret-key-b\n")
        with self.assertRaisesRegex(backup.Failed, "키"):
            backup.restore(self.root, saved)
        self.assertEqual(self.read("backend/data/exams/1.json"), "exam1")

    def test_refuses_while_the_server_is_running(self):
        with mock.patch.object(backup, "server_running", return_value=True):
            with self.assertRaisesRegex(backup.Failed, "백엔드"):
                backup.backup(self.root)

    def test_mysql_password_goes_through_the_environment_and_failures_leave_no_backup(self):
        self.put(".env", "SPRING_PROFILES_ACTIVE=local\nDB_PASSWORD=pw123\nDB_PORT=3310\n")
        calls = []

        def fake(cmd, **kw):
            calls.append((cmd, kw["env"]))
            kw["stdout"].write(b"-- Dump completed")

        with mock.patch.object(subprocess, "run", side_effect=fake):
            saved = backup.backup(self.root)
        cmd, env = calls[0]
        self.assertEqual(env["MYSQL_PWD"], "pw123")
        self.assertNotIn("pw123", " ".join(cmd))
        self.assertIn("--port=3310", cmd)
        with zipfile.ZipFile(saved) as z:
            self.assertEqual(z.read("mysql.sql"), b"-- Dump completed")

        saved.unlink()
        with mock.patch.object(subprocess, "run", side_effect=lambda cmd, **kw: kw["stdout"].write(b"-- half")):
            with self.assertRaisesRegex(backup.Failed, "끝까지"):
                backup.backup(self.root)
        with mock.patch.object(subprocess, "run", side_effect=subprocess.CalledProcessError(2, "mysqldump")):
            with self.assertRaises(backup.Failed):
                backup.backup(self.root)
        self.assertEqual(list((self.root / "backups").iterdir()), [])


if __name__ == "__main__":
    unittest.main()
