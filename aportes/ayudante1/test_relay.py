#!/usr/bin/env python3
"""Pruebas locales: auth, token inválido/revocado, ida y vuelta evento→acción, RAM."""

from __future__ import annotations

import http.client
import json
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent
EJEMPLOS = Path("/workspace/acompanante/aportes/acompanante/ejemplos")
sys.path.insert(0, str(ROOT))

import relay  # noqa: E402


def rss_kb(pid: int) -> int:
    for line in Path(f"/proc/{pid}/status").read_text(encoding="utf-8").splitlines():
        if line.startswith("VmRSS:"):
            return int(line.split()[1])
    raise RuntimeError("no VmRSS")


def make_cert(dirpath: Path) -> tuple[Path, Path]:
    cert = dirpath / "cert.pem"
    key = dirpath / "key.pem"
    subprocess.check_call(
        [
            "openssl", "req", "-x509", "-newkey", "rsa:2048",
            "-keyout", str(key), "-out", str(cert),
            "-days", "1", "-nodes", "-subj", "/CN=localhost",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    return cert, key


def load_ejemplo(name: str) -> dict:
    return json.loads((EJEMPLOS / name).read_text(encoding="utf-8"))


def port_open(port: int) -> bool:
    with socket.socket() as s:
        s.settimeout(0.2)
        return s.connect_ex(("127.0.0.1", port)) == 0


class Client:
    def __init__(self, host: str, port: int, ssl_ctx: ssl.SSLContext) -> None:
        self.host = host
        self.port = port
        self.ssl_ctx = ssl_ctx

    def request(
        self,
        method: str,
        path: str,
        token: str | None = None,
        body: dict | None = None,
        headers: dict | None = None,
        timeout: float = 30,
    ) -> tuple[int, dict]:
        conn = http.client.HTTPSConnection(self.host, self.port, context=self.ssl_ctx, timeout=timeout)
        try:
            hdrs = {"Accept": "application/json"}
            raw = None
            if body is not None:
                raw = json.dumps(body).encode("utf-8")
                hdrs["Content-Type"] = "application/json"
                hdrs["Content-Length"] = str(len(raw))
            if token:
                hdrs["Authorization"] = f"Bearer {token}"
            if headers:
                hdrs.update(headers)
            conn.request(method, path, body=raw, headers=hdrs)
            resp = conn.getresponse()
            data = resp.read()
            parsed = json.loads(data.decode("utf-8")) if data else {}
            return resp.status, parsed
        finally:
            conn.close()


class RelayTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.tmp = Path(tempfile.mkdtemp(prefix="acompanante-relay-"))
        cert, key = make_cert(cls.tmp)
        cls.bot_token = relay.new_token()
        cfg = {
            "host": "127.0.0.1",
            "port": 0,
            "data_dir": str(cls.tmp / "data"),
            "db_path": str(cls.tmp / "data" / "relay.db"),
            "bot_token": cls.bot_token,
            "bot_url": "",
            "forward_auth": True,
            "tls": True,
            "tls_cert": str(cert),
            "tls_key": str(key),
            "max_body": 65536,
            "poll": 25,
            "timeout_inter": 8,
            "timeout_normal": 15,
            "log_level": "WARNING",
        }
        cls.httpd = relay.serve(cfg)
        cls.port = cls.httpd.server_address[1]
        cls.thread = threading.Thread(
            target=cls.httpd.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True
        )
        cls.thread.start()
        time.sleep(0.2)
        ctx = ssl.create_default_context(cafile=str(cert))
        ctx.check_hostname = False
        cls.client = Client("127.0.0.1", cls.port, ctx)

    @classmethod
    def tearDownClass(cls) -> None:
        try:
            cls.httpd.relay_state.inbox.stop()
            cls.httpd.shutdown()
            cls.httpd.server_close()
            cls.httpd.relay_state.close()
        finally:
            shutil.rmtree(cls.tmp, ignore_errors=True)

    def _alta(self, device_id: str, etiqueta: str = "prueba") -> str:
        st, created = self.client.request(
            "POST",
            "/v1/dispositivos",
            token=self.bot_token,
            body={"id_dispositivo": device_id, "etiqueta": etiqueta},
        )
        self.assertEqual(st, 201, created)
        return created["token"]

    def test_health_sin_auth(self) -> None:
        status, body = self.client.request("GET", "/health")
        self.assertEqual(status, 200)
        self.assertTrue(body.get("ok"))
        self.assertEqual(body.get("protocolo"), "acompanante.v1")
        self.assertEqual(body.get("modo"), "bandeja")

    def test_bot_token_invalido_rechazado(self) -> None:
        status, body = self.client.request("GET", "/v1/dispositivos", token="token-falso")
        self.assertEqual(status, 401)
        self.assertEqual(body.get("tipo"), "error")
        self.assertEqual(body["cuerpo"]["codigo"], "no_autorizado")

    def test_sin_token_rechazado(self) -> None:
        evento = load_ejemplo("evento_latido.json")
        status, body = self.client.request("POST", "/v1/eventos", body=evento)
        self.assertEqual(status, 401)
        self.assertEqual(body["cuerpo"]["codigo"], "no_autorizado")

    def test_alta_token_rechazo_invalido_y_revocado(self) -> None:
        device_id = "dev_pixel_auth_01"
        token = self._alta(device_id, "Pixel auth")

        st, again = self.client.request(
            "POST",
            "/v1/dispositivos",
            token=self.bot_token,
            body={"id_dispositivo": device_id},
        )
        self.assertEqual(st, 409)

        evento = load_ejemplo("evento_latido.json")
        evento["id_dispositivo"] = device_id
        evento["id_mensaje"] = str(uuid.uuid4())
        evento["id_idempotencia"] = "idem_auth_latido_1"

        # Token válido: el bot no responderá; esperamos 504 (eso ya prueba que pasó el auth).
        # Para no esperar 15 s, usamos un evento y comprobamos auth con un POST que
        # sí rechaza al instante si el token es malo. Aquí un GET no existe para la app,
        # así que lanzamos el POST con timeout corto... mejor: token inválido / revocado.

        st, body = self.client.request(
            "POST",
            "/v1/eventos",
            token="otro-token-inventado",
            body=evento,
            headers={
                "X-Acompanante-Device-Id": device_id,
                "X-Acompanante-Protocolo": "acompanante.v1",
                "X-Acompanante-Idempotency-Key": evento["id_idempotencia"],
            },
        )
        self.assertEqual(st, 401)
        self.assertEqual(body["cuerpo"]["codigo"], "no_autorizado")

        st, rev = self.client.request(
            "DELETE", f"/v1/dispositivos/{device_id}", token=self.bot_token
        )
        self.assertEqual(st, 200, rev)
        self.assertTrue(rev["revocado"])

        st, body = self.client.request(
            "POST",
            "/v1/eventos",
            token=token,
            body=evento,
            headers={
                "X-Acompanante-Device-Id": device_id,
                "X-Acompanante-Protocolo": "acompanante.v1",
                "X-Acompanante-Idempotency-Key": evento["id_idempotencia"],
            },
        )
        self.assertEqual(st, 401, "el token revocado debe rechazarse igual que uno inválido")
        self.assertEqual(body["cuerpo"]["codigo"], "no_autorizado")

    def test_ida_y_vuelta_evento_accion(self) -> None:
        device_id = "dev_pixel_sebas_01"
        device_token = self._alta(device_id, "Pixel de Sebas")

        evento = load_ejemplo("evento_geofence_entrada.json")
        evento["id_dispositivo"] = device_id
        evento["id_mensaje"] = str(uuid.uuid4())
        evento["id_idempotencia"] = "idem_roundtrip_" + evento["id_mensaje"]

        accion = load_ejemplo("acciones_preguntar_por_voz.json")
        accion["id_dispositivo"] = device_id
        accion["id_mensaje"] = str(uuid.uuid4())
        accion["id_correlacion"] = evento["id_mensaje"]
        accion["id_idempotencia"] = "idem_resp_" + evento["id_mensaje"]

        box: dict = {}

        def bot_worker() -> None:
            st, pend = self.client.request(
                "GET", "/v1/bot/pendientes?timeout=8", token=self.bot_token, timeout=15
            )
            box["pend_status"] = st
            box["pend"] = pend
            if st != 200 or not pend.get("pendiente"):
                return
            st2, acc = self.client.request(
                "POST",
                "/v1/bot/respuestas",
                token=self.bot_token,
                body={"id_mensaje": pend["pendiente"]["id_mensaje"], "sobre": accion},
            )
            box["resp_status"] = st2
            box["resp"] = acc

        t = threading.Thread(target=bot_worker, daemon=True)
        t.start()
        time.sleep(0.25)

        st, body = self.client.request(
            "POST",
            "/v1/eventos",
            token=device_token,
            body=evento,
            headers={
                "X-Acompanante-Device-Id": device_id,
                "X-Acompanante-Protocolo": "acompanante.v1",
                "X-Acompanante-Idempotency-Key": evento["id_idempotencia"],
            },
            timeout=15,
        )
        t.join(timeout=10)
        self.assertFalse(t.is_alive())
        self.assertEqual(st, 200, body)
        self.assertEqual(body["tipo"], "acciones")
        self.assertEqual(body["id_correlacion"], evento["id_mensaje"])
        self.assertEqual(body["cuerpo"]["acciones"][0]["tipo_accion"], "preguntar_por_voz")
        self.assertEqual(box.get("pend_status"), 200)
        self.assertEqual(box["pend"]["pendiente"]["tipo_evento"], "geofence_entrada")
        self.assertEqual(box.get("resp_status"), 202)

        # Reintento idempotente: misma clave y cuerpo, sin que el bot intervenga.
        st2, body2 = self.client.request(
            "POST",
            "/v1/eventos",
            token=device_token,
            body=evento,
            headers={
                "X-Acompanante-Device-Id": device_id,
                "X-Acompanante-Protocolo": "acompanante.v1",
                "X-Acompanante-Idempotency-Key": evento["id_idempotencia"],
            },
            timeout=5,
        )
        self.assertEqual(st2, 200, body2)
        self.assertEqual(body2["id_mensaje"], body["id_mensaje"])
        self.assertEqual(body2["cuerpo"]["acciones"][0]["id_accion"], body["cuerpo"]["acciones"][0]["id_accion"])

        # Misma clave, cuerpo distinto → 409
        otro = dict(evento)
        otro["marca_tiempo"] = "2026-12-03T16:06:00+01:00"
        st3, body3 = self.client.request(
            "POST",
            "/v1/eventos",
            token=device_token,
            body=otro,
            headers={
                "X-Acompanante-Device-Id": device_id,
                "X-Acompanante-Protocolo": "acompanante.v1",
                "X-Acompanante-Idempotency-Key": evento["id_idempotencia"],
            },
            timeout=5,
        )
        self.assertEqual(st3, 409, body3)
        self.assertEqual(body3["cuerpo"]["codigo"], "idempotencia_conflicto")

    def test_protocolo_desconocido_422(self) -> None:
        device_id = "dev_proto_check_01"
        token = self._alta(device_id)
        evento = load_ejemplo("evento_latido.json")
        evento["id_dispositivo"] = device_id
        evento["id_mensaje"] = str(uuid.uuid4())
        evento["protocolo"] = "acompanante.v0"
        st, body = self.client.request(
            "POST",
            "/v1/eventos",
            token=token,
            body=evento,
            headers={"X-Acompanante-Protocolo": "acompanante.v0"},
        )
        self.assertEqual(st, 422, body)
        self.assertEqual(body["cuerpo"]["codigo"], "protocolo_no_soportado")

    def test_device_id_ajeno_403(self) -> None:
        token = self._alta("dev_alpha_01")
        self._alta("dev_beta_01")
        evento = load_ejemplo("evento_latido.json")
        evento["id_dispositivo"] = "dev_beta_01"
        evento["id_mensaje"] = str(uuid.uuid4())
        evento["id_idempotencia"] = "idem_ajeno_" + evento["id_mensaje"]
        st, body = self.client.request(
            "POST",
            "/v1/eventos",
            token=token,
            body=evento,
            headers={"X-Acompanante-Device-Id": "dev_alpha_01"},
        )
        self.assertEqual(st, 403, body)


class ReenvioTests(unittest.TestCase):
    """Modo RELAY_BOT_URL: el relé reenvía el POST al webhook del bot."""

    def test_reenvio_transparente(self) -> None:
        received: dict = {}

        class BotHandler(BaseHTTPRequestHandler):
            def log_message(self, *args):  # noqa: ANN002
                return

            def do_POST(self) -> None:
                length = int(self.headers.get("Content-Length") or 0)
                raw = self.rfile.read(length)
                received["path"] = self.path
                received["auth"] = self.headers.get("Authorization")
                received["device"] = self.headers.get("X-Acompanante-Device-Id")
                sobre = json.loads(raw.decode("utf-8"))
                received["id_mensaje"] = sobre["id_mensaje"]
                resp = load_ejemplo("acciones_nada.json")
                resp["id_dispositivo"] = sobre["id_dispositivo"]
                resp["id_correlacion"] = sobre["id_mensaje"]
                resp["id_mensaje"] = str(uuid.uuid4())
                blob = json.dumps(resp).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(blob)))
                self.end_headers()
                self.wfile.write(blob)

        bot_httpd = HTTPServer(("127.0.0.1", 0), BotHandler)
        bot_port = bot_httpd.server_address[1]
        t = threading.Thread(target=bot_httpd.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True)
        t.start()

        tmp = Path(tempfile.mkdtemp(prefix="acompanante-fw-"))
        cert, key = make_cert(tmp)
        bot_token = relay.new_token()
        cfg = {
            "host": "127.0.0.1",
            "port": 0,
            "data_dir": str(tmp / "data"),
            "db_path": str(tmp / "data" / "relay.db"),
            "bot_token": bot_token,
            "bot_url": f"http://127.0.0.1:{bot_port}",
            "forward_auth": True,
            "tls": True,
            "tls_cert": str(cert),
            "tls_key": str(key),
            "max_body": 65536,
            "poll": 25,
            "timeout_inter": 8,
            "timeout_normal": 15,
            "log_level": "WARNING",
        }
        httpd = relay.serve(cfg)
        thread = threading.Thread(target=httpd.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True)
        thread.start()
        time.sleep(0.2)
        try:
            ctx = ssl.create_default_context(cafile=str(cert))
            ctx.check_hostname = False
            client = Client("127.0.0.1", httpd.server_address[1], ctx)
            st, created = client.request(
                "POST",
                "/v1/dispositivos",
                token=bot_token,
                body={"id_dispositivo": "dev_fw_01"},
            )
            self.assertEqual(st, 201, created)
            evento = load_ejemplo("evento_latido.json")
            evento["id_dispositivo"] = "dev_fw_01"
            evento["id_mensaje"] = str(uuid.uuid4())
            st, body = client.request(
                "POST",
                "/v1/eventos",
                token=created["token"],
                body=evento,
                headers={
                    "X-Acompanante-Device-Id": "dev_fw_01",
                    "X-Acompanante-Protocolo": "acompanante.v1",
                    "X-Acompanante-Idempotency-Key": evento["id_idempotencia"],
                },
            )
            self.assertEqual(st, 200, body)
            self.assertEqual(body["tipo"], "acciones")
            self.assertEqual(body["id_correlacion"], evento["id_mensaje"])
            self.assertEqual(body["cuerpo"]["acciones"][0]["tipo_accion"], "nada")
            self.assertEqual(received.get("path"), "/v1/eventos")
            self.assertEqual(received.get("device"), "dev_fw_01")
            self.assertTrue(received.get("auth", "").startswith("Bearer "))
        finally:
            httpd.relay_state.inbox.stop()
            httpd.shutdown()
            httpd.server_close()
            httpd.relay_state.close()
            bot_httpd.shutdown()
            bot_httpd.server_close()
            shutil.rmtree(tmp, ignore_errors=True)


class StandaloneRamTest(unittest.TestCase):
    def test_ram_proceso_aislado(self) -> None:
        tmp = Path(tempfile.mkdtemp(prefix="acompanante-ram-"))
        try:
            cert, key = make_cert(tmp)
            token = relay.new_token()
            with socket.socket() as sock:
                sock.bind(("127.0.0.1", 0))
                port = sock.getsockname()[1]
            env = os.environ.copy()
            env.update(
                {
                    "RELAY_HOST": "127.0.0.1",
                    "RELAY_PORT": str(port),
                    "RELAY_DATA_DIR": str(tmp / "data"),
                    "RELAY_BOT_TOKEN": token,
                    "RELAY_TLS_CERT": str(cert),
                    "RELAY_TLS_KEY": str(key),
                    "RELAY_TLS": "1",
                    "RELAY_LOG_LEVEL": "WARNING",
                }
            )
            proc = subprocess.Popen(
                [sys.executable, str(ROOT / "relay.py")],
                env=env,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            try:
                deadline = time.time() + 5
                while time.time() < deadline:
                    if proc.poll() is not None:
                        self.fail(f"el relé hijo salió con {proc.returncode}")
                    if port_open(port):
                        break
                    time.sleep(0.1)
                else:
                    self.fail("el relé hijo no llegó a abrir el puerto")
                time.sleep(0.8)
                kb = rss_kb(proc.pid)
                line = (
                    f"RAM en reposo (proceso aislado, HTTPS, sin clientes): "
                    f"VmRSS={kb} KiB ({kb/1024:.2f} MiB)\n"
                )
                print("\n" + line.strip())
                (ROOT / "RAM.txt").write_text(line, encoding="utf-8")
                self.assertGreater(kb, 1000)
                self.assertLess(kb, 64 * 1024)
            finally:
                proc.terminate()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=3)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    unittest.main(verbosity=2)
