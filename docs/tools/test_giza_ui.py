#!/usr/bin/env python3
"""Unit and mock-transport integration tests for docs/tools/giza-ui."""

from __future__ import annotations

import base64
import http.server
import importlib.machinery
import importlib.util
import io
import json
import os
import socket
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

TOOL_PATH = Path(__file__).resolve().parent / "giza-ui"
_loader = importlib.machinery.SourceFileLoader("giza_ui_cli", str(TOOL_PATH))
_spec = importlib.util.spec_from_loader(_loader.name, _loader)
assert _spec is not None
giza_ui = importlib.util.module_from_spec(_spec)
_loader.exec_module(giza_ui)

SAMPLE_PNG = (
    b"\x89PNG\r\n\x1a\n"
    b"\x00\x00\x00\rIHDR"
    b"\x00\x00\x00\x10\x00\x00\x00\x10\x08\x06\x00\x00\x00\x1f\xf3\xffa"
    b"\x00\x00\x00\x00IEND\xaeB`\x82"
)


class DesktopSocketBackendTest(unittest.TestCase):
    def test_unix_socket_roundtrip_and_errors(self) -> None:
        with tempfile.TemporaryDirectory(dir="/tmp", prefix="giza-py-") as tmp:
            sock_path = Path(tmp) / "drv.sock"
            shot_out = Path(tmp) / "shot.png"
            received: list[dict] = []

            srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            srv.bind(str(sock_path))
            srv.listen(4)

            stop = threading.Event()

            def serve() -> None:
                while not stop.is_set():
                    srv.settimeout(0.1)
                    try:
                        conn, _ = srv.accept()
                    except TimeoutError:
                        continue
                    except OSError:
                        break
                    with conn:
                        line = conn.makefile("r", encoding="utf-8").readline()
                        req = json.loads(line)
                        received.append(req)
                        cmd = req["cmd"]
                        if cmd == "ping":
                            resp = {"ok": True, "info": {"mode": "headless", "unlocked": True, "route": "Home", "width": 1100, "height": 800, "pid": 42}}
                        elif cmd == "tree":
                            resp = {"ok": True, "nodes": [{"id": 1, "tag": "chat-send-button", "text": ["Send"], "bounds": {"left": 0, "top": 0, "right": 50, "bottom": 40}, "actions": ["click"]}]}
                        elif cmd == "screenshot":
                            Path(req["path"]).write_bytes(SAMPLE_PNG)
                            resp = {"ok": True, "screenshotPath": req["path"], "width": 16, "height": 16, "bytes": len(SAMPLE_PNG)}
                        else:
                            resp = {"ok": True, "matched": 1}
                        conn.sendall((json.dumps(resp) + "\n").encode("utf-8"))

            thread = threading.Thread(target=serve, daemon=True)
            thread.start()
            try:
                backend = giza_ui.DesktopSocketBackend(sock_path)
                ping = backend.execute({"cmd": "ping"}, 5.0)
                self.assertTrue(ping["ok"])
                self.assertEqual(ping["info"]["mode"], "headless")

                rc = giza_ui.main(["--socket", str(sock_path), "screenshot", str(shot_out)])
                self.assertEqual(rc, 0)
                self.assertEqual(shot_out.read_bytes(), SAMPLE_PNG)

                buf = io.StringIO()
                with mock.patch("sys.stdout", buf):
                    rc_json = giza_ui.main(["--socket", str(sock_path), "tree", "--json"])
                self.assertEqual(rc_json, 0)
                self.assertEqual(json.loads(buf.getvalue())["nodes"][0]["tag"], "chat-send-button")

                missing = giza_ui.DesktopSocketBackend(Path(tmp) / "missing.sock")
                with self.assertRaises(RuntimeError):
                    missing.execute({"cmd": "ping"}, 1.0)
            finally:
                stop.set()
                srv.close()
                thread.join(timeout=2.0)


class AndroidAdbBackendTest(unittest.TestCase):
    SAMPLE_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node index="0" text="" resource-id="" class="android.widget.FrameLayout" bounds="[0,0][1080,2400]" enabled="true" clickable="false" scrollable="false">
    <node index="0" text="secret123" resource-id="ist.civil.android.debug:id/passphrase-input" class="android.widget.EditText" password="true" bounds="[40,300][1040,420]" enabled="true" clickable="true" focusable="true" focused="true"/>
    <node index="1" text="" resource-id="chat-composer-input" class="android.widget.EditText" password="false" bounds="[40,2100][900,2220]" enabled="true" clickable="true" focusable="true"/>
    <node index="2" text="Send" resource-id="ist.civil.android.debug:id/chat-send-button" class="android.widget.Button" content-desc="Send message" password="false" bounds="[920,2100][1040,2220]" enabled="true" clickable="true" scrollable="false"/>
  </node>
</hierarchy>
"""

    def test_xml_parsing_redaction_and_commands(self) -> None:
        backend = giza_ui.AndroidAdbBackend(serial="R5CY23WCEZJ", package="ist.civil.android.debug")
        nodes = backend.parse_uiautomator_xml("noise before\n" + self.SAMPLE_XML + "\nUI hierchary dumped to: /dev/tty")

        pw_node = next(n for n in nodes if n["tag"] == "passphrase-input")
        self.assertTrue(pw_node["isPassword"])
        self.assertEqual(pw_node["text"], ["***"])
        self.assertEqual(pw_node["editableText"], "***")
        # Password nodes must not match --text or --text-contains
        self.assertEqual(giza_ui.filter_nodes(nodes, {"text": "secret123"}), [])
        self.assertEqual(giza_ui.filter_nodes(nodes, {"text": "***"}), [])

        send_node = next(n for n in nodes if n["tag"] == "chat-send-button")
        self.assertEqual(send_node["bounds"], {"left": 920.0, "top": 2100.0, "right": 1040.0, "bottom": 2220.0})
        self.assertEqual(send_node["role"], "Button")
        self.assertIn("click", send_node["actions"])

        calls: list[tuple[list[str], object]] = []

        def fake_run(cmd, capture_output=True, text=True, timeout=20.0, input=None):
            calls.append((cmd, input))
            joined = " ".join(cmd)
            cp = mock.Mock()
            cp.returncode = 0
            cp.stderr = "" if text else b""
            if "uiautomator dump" in joined:
                cp.stdout = self.SAMPLE_XML
            elif "wm size" in joined:
                cp.stdout = "Physical size: 1080x2400\n"
            elif "screencap" in joined:
                cp.stdout = SAMPLE_PNG
            else:
                cp.stdout = ""
            return cp

        with mock.patch("subprocess.run", side_effect=fake_run):
            tap_res = backend.execute({"cmd": "tap", "tag": "chat-send-button"}, 10.0)
            self.assertTrue(tap_res["ok"])
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "input", "tap", "980", "2160"], None), calls)

            type_res = backend.execute(
                {"cmd": "type", "tag": "chat-composer-input", "text": "hello world", "replace": True, "submit": True},
                10.0,
            )
            self.assertTrue(type_res["ok"])
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "input", "tap", "470", "2160"], None), calls)
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "input", "keycombination", "113", "29"], None), calls)
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell"], "input text hello%sworld\n"), calls)
            self.assertTrue(all("hello" not in " ".join(cmd) for cmd, _ in calls))
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "input", "keyevent", "66"], None), calls)

            scroll_res = backend.execute({"cmd": "scroll", "dx": 0.0, "dy": 400.0}, 10.0)
            self.assertTrue(scroll_res["ok"])
            # Positive dy scrolls down -> finger swipes upward (y1=1400 -> y2=1000)
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "input", "swipe", "540", "1400", "540", "1000", "250"], None), calls)

            key_res = backend.execute({"cmd": "key", "key": "back"}, 10.0)
            self.assertTrue(key_res["ok"])
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "input", "keyevent", "4"], None), calls)

            wait_ok = backend.execute({"cmd": "wait", "tag": "chat-send-button", "timeoutMs": 500}, 10.0)
            self.assertTrue(wait_ok["ok"])
            wait_absent = backend.execute({"cmd": "wait", "tag": "nonexistent", "absent": True, "timeoutMs": 500}, 10.0)
            self.assertTrue(wait_absent["ok"])

            quit_res = backend.execute({"cmd": "quit"}, 10.0)
            self.assertTrue(quit_res["ok"])
            self.assertIn((["adb", "-s", "R5CY23WCEZJ", "shell", "am force-stop ist.civil.android.debug"], None), calls)

    def test_android_fallback_dump_uses_private_tmp_and_type_redacts_canary(self) -> None:
        backend = giza_ui.AndroidAdbBackend(serial="R5CY23WCEZJ", package="ist.civil.android.debug")
        dump_calls: list[tuple[list[str], float | None]] = []

        def fake_dump(cmd, capture_output=True, text=True, timeout=None, input=None):
            dump_calls.append((cmd, timeout))
            joined = " ".join(cmd)
            cp = mock.Mock()
            if "/dev/tty" in joined:
                cp.returncode = 1
                cp.stdout = ""
                cp.stderr = "ERROR: could not dump to /dev/tty"
                return cp
            if "exec-out cat" in joined:
                cp.returncode = 1
                cp.stdout = ""
                cp.stderr = "cat failed"
                return cp
            cp.returncode = 0
            cp.stdout = ""
            cp.stderr = ""
            return cp

        with mock.patch("subprocess.run", side_effect=fake_dump):
            with self.assertRaises(RuntimeError):
                backend._dump_xml()

        joined_all = "\n".join(" ".join(c) for c, _ in dump_calls)
        self.assertNotIn("/sdcard", joined_all)
        self.assertIn("/data/local/tmp/giza-ui-dump-", joined_all)
        self.assertIn("umask 077", joined_all)
        self.assertIn("chmod 600", joined_all)
        self.assertIn("rm -f /data/local/tmp/giza-ui-dump-", joined_all)
        umask_cmd = next(c for c, _ in dump_calls if "umask 077" in " ".join(c))
        self.assertEqual(umask_cmd[-2], "shell")
        self.assertTrue(umask_cmd[-1].startswith("umask 077 && "))
        rm_timeouts = [t for c, t in dump_calls if "rm" in c]
        self.assertEqual(rm_timeouts, [10.0])

        # Secret canary must never appear in argv or error messages when adb fails
        canary = "canary-secret-phrase-987"
        seen_cmds: list[list[str]] = []

        def fake_offline(cmd, capture_output=True, text=True, timeout=20.0, input=None):
            seen_cmds.append(cmd)
            cp = mock.Mock()
            cp.returncode = 1
            cp.stdout = ""
            cp.stderr = f"adb: device 'R5CY23WCEZJ' not found while running {canary}"
            return cp

        with mock.patch("subprocess.run", side_effect=fake_offline):
            with self.assertRaises(RuntimeError) as ctx:
                backend.execute({"cmd": "type", "text": canary}, 5.0)
        self.assertNotIn(canary, str(ctx.exception))
        self.assertIn("<redacted>", str(ctx.exception))
        self.assertTrue(all(canary not in " ".join(c) for c in seen_cmds))

        # Verify --text-stdin and --text-env CLI wiring
        stderr_buf = io.StringIO()
        with mock.patch("sys.stdin", io.StringIO(f"{canary}\n")), \
             mock.patch("subprocess.run", side_effect=fake_offline), \
             mock.patch("sys.stderr", stderr_buf):
            rc = giza_ui.main(["--android", "--serial", "R5CY23WCEZJ", "type", "--text-stdin"])
        self.assertEqual(rc, 1)
        self.assertNotIn(canary, stderr_buf.getvalue())

        stderr_env = io.StringIO()
        with mock.patch.dict(os.environ, {"GIZA_TEST_CANARY": canary}), \
             mock.patch("subprocess.run", side_effect=fake_offline), \
             mock.patch("sys.stderr", stderr_env):
            rc_env = giza_ui.main(["--android", "--serial", "R5CY23WCEZJ", "type", "--text-env", "GIZA_TEST_CANARY"])
        self.assertEqual(rc_env, 1)
        self.assertNotIn(canary, stderr_env.getvalue())


class IosWdaBackendTest(unittest.TestCase):
    SAMPLE_WDA_XML = """<?xml version="1.0" encoding="UTF-8"?>
<XCUIElementTypeApplication type="XCUIElementTypeApplication" name="Giza" label="Giza" enabled="true" x="0" y="0" width="390" height="844">
  <XCUIElementTypeSecureTextField type="XCUIElementTypeSecureTextField" name="pin-input" label="PIN" value="topsecret" enabled="true" accessible="true" x="20" y="200" width="350" height="44"/>
  <XCUIElementTypeTextField type="XCUIElementTypeTextField" name="chat-composer-input" label="Say what now" value="draft" enabled="true" accessible="true" x="20" y="750" width="280" height="44"/>
  <XCUIElementTypeButton type="XCUIElementTypeButton" name="chat-send-button" label="Send" enabled="true" accessible="true" x="310" y="750" width="60" height="44"/>
</XCUIElementTypeApplication>
"""

    def test_wda_mock_server_end_to_end(self) -> None:
        recorded: list[tuple[str, str, dict | None]] = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format: str, *args) -> None:  # noqa: A002
                return

            def _send(self, code: int, payload: dict) -> None:
                raw = json.dumps(payload).encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self) -> None:  # noqa: N802
                recorded.append(("GET", self.path, None))
                if self.path == "/status":
                    self._send(200, {"value": {"ready": True}, "sessionId": None})
                elif self.path.startswith("/source"):
                    self._send(200, {"value": IosWdaBackendTest.SAMPLE_WDA_XML})
                elif self.path.endswith("/window/size"):
                    self._send(200, {"value": {"width": 390, "height": 844}})
                elif self.path == "/screenshot":
                    self._send(200, {"value": base64.b64encode(SAMPLE_PNG).decode("ascii")})
                else:
                    self._send(404, {"value": {"message": "not found"}})

            def do_POST(self) -> None:  # noqa: N802
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length).decode("utf-8")) if length else None
                recorded.append(("POST", self.path, body))
                if self.path == "/session":
                    self._send(200, {"sessionId": "sess-1", "value": {"sessionId": "sess-1"}})
                else:
                    self._send(200, {"value": None})

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()

        try:
            url = f"http://127.0.0.1:{port}"
            backend = giza_ui.IosWdaBackend(wda_url=url, bundle_id="ist.civil.giza.dev")

            ping = backend.execute({"cmd": "ping"}, 5.0)
            self.assertTrue(ping["ok"])
            self.assertEqual(ping["info"]["mode"], "ios-wda")
            self.assertEqual(ping["info"]["width"], 390)

            tree = backend.execute({"cmd": "tree"}, 5.0)
            nodes = tree["nodes"]
            pin = next(n for n in nodes if n["tag"] == "pin-input")
            self.assertTrue(pin["isPassword"])
            self.assertEqual(pin["editableText"], "***")
            self.assertEqual(pin["text"], ["***"])
            self.assertEqual(giza_ui.filter_nodes(nodes, {"textContains": "topsecret"}), [])

            tap = backend.execute({"cmd": "tap", "tag": "chat-send-button"}, 5.0)
            self.assertTrue(tap["ok"])
            action_post = next(b for m, p, b in recorded if m == "POST" and p == "/session/sess-1/actions")
            self.assertEqual(action_post["actions"][0]["actions"][0]["x"], 340)
            self.assertEqual(action_post["actions"][0]["actions"][0]["y"], 772)

            typ = backend.execute({"cmd": "type", "tag": "chat-composer-input", "text": "hi", "replace": True, "submit": True}, 5.0)
            self.assertTrue(typ["ok"])
            keys_post = next(b for m, p, b in recorded if m == "POST" and p == "/session/sess-1/wda/keys")
            self.assertEqual(keys_post["value"][-3:], ["h", "i", "\n"])

            scr = backend.execute({"cmd": "scroll", "dx": 0.0, "dy": 200.0}, 5.0)
            self.assertTrue(scr["ok"])

            with tempfile.TemporaryDirectory(dir="/tmp", prefix="giza-wda-") as tmp:
                shot_path = Path(tmp) / "ios.png"
                shot = backend.execute({"cmd": "screenshot", "path": str(shot_path)}, 5.0)
                self.assertTrue(shot["ok"])
                self.assertEqual(shot_path.read_bytes(), SAMPLE_PNG)

            quit_res = backend.execute({"cmd": "quit"}, 5.0)
            self.assertTrue(quit_res["ok"])
            term_post = next(b for m, p, b in recorded if m == "POST" and p == "/session/sess-1/wda/apps/terminate")
            self.assertEqual(term_post["bundleId"], "ist.civil.giza.dev")
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2.0)


class TargetConfigTest(unittest.TestCase):
    def test_target_resolution_from_targets_json(self) -> None:
        with tempfile.TemporaryDirectory(dir="/tmp", prefix="giza-cfg-") as tmp:
            cfg_path = Path(tmp) / "targets.json"
            cfg_path.write_text(
                json.dumps({
                    "flaco": {"backend": "desktop", "profile": "flaco"},
                    "mac": {"backend": "ssh-desktop", "ssh": "macmini@192.168.0.129", "profile": "mac-flaco"},
                    "android": {"backend": "android", "serial": "R5CY23WCEZJ", "package": "ist.civil.android.debug"},
                    "iphone12": {"backend": "ios-wda", "ios_ssh": "macmini@192.168.0.129", "wda_port": 8100, "bundle_id": "ist.civil.giza.dev"},
                }),
                encoding="utf-8",
            )
            parser = giza_ui.build_parser()

            b_desk = giza_ui.resolve_backend(parser.parse_args(["--targets-file", str(cfg_path), "--target", "flaco", "ping"]))
            self.assertIsInstance(b_desk, giza_ui.DesktopSocketBackend)
            self.assertTrue(str(b_desk.sock_path).endswith("giza-flaco/giza/ui-driver.sock"))

            b_ssh = giza_ui.resolve_backend(parser.parse_args(["--targets-file", str(cfg_path), "--target", "mac", "ping"]))
            self.assertIsInstance(b_ssh, giza_ui.SshDesktopBackend)
            self.assertEqual(b_ssh.ssh_host, "macmini@192.168.0.129")

            b_and = giza_ui.resolve_backend(parser.parse_args(["--targets-file", str(cfg_path), "--target", "android", "ping"]))
            self.assertIsInstance(b_and, giza_ui.AndroidAdbBackend)
            self.assertEqual(b_and.serial, "R5CY23WCEZJ")

            b_ios = giza_ui.resolve_backend(parser.parse_args(["--targets-file", str(cfg_path), "--target", "iphone12", "ping"]))
            self.assertIsInstance(b_ios, giza_ui.IosWdaBackend)
            self.assertEqual(b_ios.ios_ssh, "macmini@192.168.0.129")
            self.assertEqual(b_ios.wda_port, 8100)

    def test_resolve_backend_rejects_flag_injection_and_invalid_port(self) -> None:
        parser = giza_ui.build_parser()
        invalid_invocations = [
            ["--android", "--serial=--evil", "ping"],
            ["--android", "--package=-foo", "ping"],
            ["--android", "--package", "ist.civil.android;id", "ping"],
            ["--android", "--package", "ist.civil.$(id)", "ping"],
            ["--android", "--package", "ist.civil.android && touch /tmp/x", "ping"],
            ["--android", "--package", "singleword", "ping"],
            ["--ssh=-oProxyCommand=id", "ping"],
            ["--ios-ssh=-oProxyCommand=id", "ping"],
            ["--wda-url", "http://127.0.0.1:8100", "--bundle-id=-bad", "ping"],
            ["--wda-url", "http://127.0.0.1:8100", "--wda-port", "0", "ping"],
            ["--wda-url", "http://127.0.0.1:8100", "--wda-port", "70000", "ping"],
        ]
        for argv in invalid_invocations:
            with self.subTest(argv=argv):
                with self.assertRaises(RuntimeError):
                    giza_ui.resolve_backend(parser.parse_args(argv))

        for bad_pkg in ("ist.civil.android;id", "ist.civil.android\nid", "9bad.pkg", "no_dot"):
            with self.subTest(bad_pkg=bad_pkg):
                with self.assertRaises(RuntimeError):
                    giza_ui.AndroidAdbBackend(package=bad_pkg)


if __name__ == "__main__":
    unittest.main()
