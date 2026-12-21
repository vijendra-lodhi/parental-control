"""Regression test for a disposable local PocketNAS server with storage denied.

Forward the emulator's server port to localhost:15560. Set NAS_TEST_USER and
NAS_TEST_PASSWORD to the test account. Only use with a test device: a broken
permission check may create a test file.
"""
import json
import os
import unittest
from http.client import HTTPConnection
from uuid import uuid4


class StoragePermissionTest(unittest.TestCase):
    def request(self, path, expected, cookie="", body=None, headers=None):
        conn = HTTPConnection("127.0.0.1", 15560, timeout=10)
        try:
            conn.request("GET" if body is None else "POST", path, body,
                         {"Cookie": cookie, **(headers or {})})
            response = conn.getresponse()
            self.assertEqual(response.status, expected, path)
            return json.loads(response.read()), response.getheader("Set-Cookie", "").split(";")[0]
        finally:
            conn.close()

    def test_storage_denied(self):
        login = json.dumps({"name": os.environ["NAS_TEST_USER"], "pin": os.environ["NAS_TEST_PASSWORD"]})
        _, cookie = self.request("/api/login", 200, body=login)
        self.assertTrue(cookie)
        try:
            status, _ = self.request("/api/status", 200, cookie)
            self.assertFalse(status["storageAccess"], "Revoke storage permission on the test device first")
            for path in ("/api/files", "/api/browse?path=/", "/api/category?type=recent",
                         "/files/Download/test.txt", "/api/upload"):
                with self.subTest(path=path):
                    body = b"permission regression test" if path == "/api/upload" else None
                    headers = {"X-File-Name": f"permission-test-{uuid4()}.txt"}
                    self.request(path, 401, body=body, headers=headers)
                    result, _ = self.request(path, 403, cookie, body, headers)
                    self.assertEqual(result["error"], "storage_permission_required")
        finally:
            self.request("/api/logout", 200, cookie, b"")


if __name__ == "__main__":
    unittest.main()
