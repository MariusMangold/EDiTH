import contextlib
import io
import tempfile
import threading
import unittest

import edith_sync

PLAN = "EDITH_PLAN_V2\nstart_epoch=1\nmanual_start=true\nsmall_cal_minutes=1\nbig_cal_minutes=1\nsample_minutes=1\n"


class SyncServerTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        edith_sync.app.config["DATA_DIR"] = directory.name
        self.http = edith_sync.app.test_client()
        self.code = self.run_command("add-code", "lab").split(": ")[1].strip()

    @staticmethod
    def run_command(*arguments):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            edith_sync.main(arguments)
        return output.getvalue()

    def get(self, code=None):
        return self.http.get("/v1/plan", headers={"X-EDiTH-Code": code or self.code})

    def put(self, plan=PLAN, base=0, device="Phone A", code=None):
        return self.http.put("/v1/plan", headers={"X-EDiTH-Code": code or self.code},
                             json={"plan": plan, "device": device, "base_version": base})

    def test_uploaded_plan_can_be_downloaded(self):
        self.assertEqual(404, self.get().status_code)
        plan = PLAN + "entry=BIG_CAL||||Prüfgas | 5\n"
        uploaded = self.put(plan, device="Jürgen\n")
        self.assertEqual((200, 1), (uploaded.status_code, uploaded.json["version"]))
        downloaded = self.get().json
        self.assertEqual((plan, "Jürgen", 1), (downloaded["plan"], downloaded["device"], downloaded["version"]))
        self.assertEqual(uploaded.json["uploaded_at"], downloaded["uploaded_at"])

    def test_code_is_required_but_forgiving_about_typing(self):
        self.put()
        for wrong in ("wrong", "ü", " ", self.code[:-1]):
            self.assertEqual(401, self.get(wrong).status_code)
        self.assertEqual(401, self.http.get("/v1/plan").status_code)
        self.assertEqual(401, self.put(code="wrong").status_code)
        self.assertEqual(200, self.get(self.code.upper().replace("-", " ")).status_code)

    def test_groups_do_not_see_each_other(self):
        other = self.run_command("add-code", "other").split(": ")[1].strip()
        self.put()
        self.assertEqual(404, self.get(other).status_code)

    def test_newer_upload_is_not_overwritten_unnoticed(self):
        self.put(PLAN + "a")
        self.assertEqual(2, self.put(PLAN + "b", base=1, device="Phone B").json["version"])
        conflict = self.put(PLAN + "c", base=1)
        self.assertEqual(409, conflict.status_code)
        self.assertEqual((2, "Phone B"), (conflict.json["version"], conflict.json["device"]))
        self.assertNotIn("plan", conflict.json)
        self.assertEqual(PLAN + "b", self.get().json["plan"])
        # Having seen the conflict, the user may replace exactly that version.
        self.assertEqual(3, self.put(PLAN + "c", base=2).json["version"])

    def test_repeated_upload_is_not_a_conflict(self):
        self.put()
        repeated = self.put(base=0)
        self.assertEqual((200, 1), (repeated.status_code, repeated.json["version"]))

    def test_simultaneous_uploads_accept_only_one(self):
        self.put()
        statuses = []

        def upload(name):
            response = edith_sync.app.test_client().put(
                "/v1/plan", headers={"X-EDiTH-Code": self.code},
                json={"plan": PLAN + name, "device": name, "base_version": 1})
            statuses.append(response.status_code)

        threads = [threading.Thread(target=upload, args=(str(number),)) for number in range(8)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual([200] + [409] * 7, sorted(statuses))

    def test_invalid_uploads_are_rejected(self):
        for body in ([], {}, {"plan": "hello", "device": "A", "base_version": 0},
                     {"plan": PLAN, "device": "A"}, {"plan": PLAN, "device": 1, "base_version": 0},
                     {"plan": PLAN, "device": "A", "base_version": True},
                     {"plan": PLAN + "\ud800", "device": "A", "base_version": 0}):
            response = self.http.put("/v1/plan", headers={"X-EDiTH-Code": self.code}, json=body)
            self.assertEqual(400, response.status_code, body)
        self.assertEqual(413, self.put(PLAN + "x" * edith_sync.MAX_PLAN_BYTES).status_code)
        self.assertIn(self.put(PLAN + "x" * 3_000_000).status_code, (400, 413))
        self.assertEqual(404, self.get().status_code)

    def test_old_versions_are_kept_and_can_be_restored(self):
        for version in range(25):
            self.assertEqual(200, self.put(PLAN + str(version), base=version).status_code)
        history = self.run_command("history", "lab").splitlines()
        self.assertEqual(edith_sync.KEEP_VERSIONS, len(history))
        self.assertTrue(history[0].strip().startswith("25 "))
        self.run_command("restore", "lab", "10")
        self.assertEqual((26, PLAN + "9"), (self.get().json["version"], self.get().json["plan"]))

    def test_removed_code_stops_working(self):
        self.put()
        self.run_command("remove-code", "lab")
        self.assertEqual(401, self.get().status_code)
        self.code = self.run_command("add-code", "lab").split(": ")[1].strip()
        self.assertEqual(200, self.get().status_code)


if __name__ == "__main__":
    unittest.main()
