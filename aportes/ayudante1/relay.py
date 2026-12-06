#!/usr/bin/env python3
"""Relé HTTPS ligero entre la app Acompañante y el bot Acompañante.

Protocolo oficial: /workspace/acompanante/aportes/acompanante/PROTOCOLO.md
(acompanante.v1). La app hace POST /v1/eventos y espera un sobre de acciones
en la misma respuesta. Este proceso no interpreta tareas ni payloads.

Dos modos hacia el bot (Byte elige uno):
  - Bandeja (por defecto): el bot recoge el evento con long poll y publica
    la respuesta. Pensado para un bot sin URL pública.
  - Reenvío: si RELAY_BOT_URL está definido, se reenvían cabeceras y cuerpo
    al webhook del bot y se devuelve su respuesta (relé transparente).

Solo biblioteca estándar. Persistencia: dispositivos + caché de idempotencia
(24 h) en SQLite. Los cuerpos de eventos con ubicación viven en memoria solo
mientras la petición está en vuelo.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import signal
import sqlite3
import ssl
import threading
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Optional
from urllib.parse import parse_qs, urlparse
from zoneinfo import ZoneInfo

VERSION = "0.2.0-proto"
PROTOCOLO = "acompanante.v1"
PROTO_VERSION = "1.0.0"
TZ_NOMBRE = "Europe/Madrid"
TZ = ZoneInfo(TZ_NOMBRE)
IDEMP_TTL = timedelta(hours=24)
DEVICE_RE = re.compile(r"^dev_[A-Za-z0-9._-]{1,64}$")
UUID_RE = re.compile(
    r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
)

# Timeouts de la app esperando al bot (PROTOCOLO.md §5.1).
INTERACTIVOS = frozenset(
    {
        "geofence_entrada",
        "geofence_salida",
        "coche_fin",
        "respuesta_voz",
        "nueva_tarea_por_voz",
        "movimiento_iniciado",
    }
)

log = logging.getLogger("acompanante-relay")


def now_iso() -> str:
    return datetime.now(TZ).isoformat(timespec="seconds")


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


def sha256_hex(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def consteq(a: str, b: str) -> bool:
    return hmac.compare_digest(a.encode("utf-8"), b.encode("utf-8"))


def new_token() -> str:
    return secrets.token_urlsafe(32)


def new_id() -> str:
    return str(uuid.uuid4())


def env_int(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if raw is None or raw == "":
        return default
    try:
        return int(raw)
    except ValueError as exc:
        raise SystemExit(f"{name} inválido") from exc


def load_config() -> dict[str, Any]:
    data_dir = os.environ.get(
        "RELAY_DATA_DIR",
        os.path.join(os.path.dirname(os.path.abspath(__file__)), "data"),
    )
    bot_token = os.environ.get("RELAY_BOT_TOKEN", "").strip()
    token_file = os.environ.get("RELAY_BOT_TOKEN_FILE", "").strip()
    if not bot_token and token_file:
        with open(token_file, "r", encoding="utf-8") as fh:
            bot_token = fh.read().strip()
    tls_cert = os.environ.get("RELAY_TLS_CERT", "").strip()
    tls_key = os.environ.get("RELAY_TLS_KEY", "").strip()
    tls = os.environ.get("RELAY_TLS", "").strip().lower()
    if tls in ("1", "true", "yes", "on"):
        use_tls = True
    elif tls in ("0", "false", "no", "off"):
        use_tls = False
    else:
        use_tls = bool(tls_cert and tls_key)
    return {
        "host": os.environ.get("RELAY_HOST", "127.0.0.1"),
        "port": env_int("RELAY_PORT", 8443),
        "data_dir": data_dir,
        "db_path": os.path.join(data_dir, "relay.db"),
        "bot_token": bot_token,
        "bot_url": os.environ.get("RELAY_BOT_URL", "").strip().rstrip("/"),
        "forward_auth": os.environ.get("RELAY_FORWARD_AUTH", "1").strip().lower()
        in ("1", "true", "yes", "on"),
        "tls": use_tls,
        "tls_cert": tls_cert,
        "tls_key": tls_key,
        "max_body": env_int("RELAY_MAX_BODY", 65536),
        "poll": max(1, min(60, env_int("RELAY_LONGPOLL_SEC", 25))),
        "timeout_inter": max(1, min(12, env_int("RELAY_TIMEOUT_INTERACTIVO", 8))),
        "timeout_normal": max(1, min(30, env_int("RELAY_TIMEOUT_NORMAL", 15))),
        "log_level": os.environ.get("RELAY_LOG_LEVEL", "INFO").upper(),
    }


def timeout_for(sobre: dict[str, Any], cfg: dict[str, Any]) -> int:
    tipo = ""
    cuerpo = sobre.get("cuerpo")
    if isinstance(cuerpo, dict):
        tipo = str(cuerpo.get("tipo_evento") or "")
    if tipo in INTERACTIVOS:
        return cfg["timeout_inter"]
    return cfg["timeout_normal"]


class Store:
    def __init__(self, path: str) -> None:
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        self._lock = threading.Lock()
        self._conn = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self._conn.row_factory = sqlite3.Row
        self._conn.execute("PRAGMA journal_mode=WAL")
        self._conn.execute("PRAGMA synchronous=NORMAL")
        self._conn.execute("PRAGMA busy_timeout=5000")
        self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS devices (
                device_id TEXT PRIMARY KEY,
                token_hash TEXT NOT NULL,
                label TEXT,
                created_at TEXT NOT NULL,
                revoked_at TEXT
            );
            CREATE TABLE IF NOT EXISTS idempotencia (
                id_dispositivo TEXT NOT NULL,
                id_idempotencia TEXT NOT NULL,
                body_hash TEXT NOT NULL,
                http_status INTEGER NOT NULL,
                respuesta TEXT NOT NULL,
                created_at TEXT NOT NULL,
                PRIMARY KEY (id_dispositivo, id_idempotencia)
            );
            """
        )

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def register_device(self, device_id: str, label: Optional[str]) -> tuple[str, bool]:
        now = now_iso()
        token = new_token()
        token_hash = sha256_hex(token)
        with self._lock:
            row = self._conn.execute(
                "SELECT revoked_at FROM devices WHERE device_id = ?",
                (device_id,),
            ).fetchone()
            if row and not row["revoked_at"]:
                return "", True
            if row:
                self._conn.execute(
                    "UPDATE devices SET token_hash = ?, label = ?, created_at = ?, revoked_at = NULL WHERE device_id = ?",
                    (token_hash, label, now, device_id),
                )
            else:
                self._conn.execute(
                    "INSERT INTO devices (device_id, token_hash, label, created_at, revoked_at) VALUES (?, ?, ?, ?, NULL)",
                    (device_id, token_hash, label, now),
                )
            return token, False

    def revoke_device(self, device_id: str) -> bool:
        now = now_iso()
        with self._lock:
            cur = self._conn.execute(
                "UPDATE devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL",
                (now, device_id),
            )
            return cur.rowcount > 0

    def list_devices(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT device_id, label, created_at, revoked_at FROM devices ORDER BY created_at"
            ).fetchall()
        return [dict(r) for r in rows]

    def lookup_device_by_token(self, presented: str) -> Optional[str]:
        presented_hash = sha256_hex(presented)
        with self._lock:
            rows = self._conn.execute(
                "SELECT device_id, token_hash FROM devices WHERE revoked_at IS NULL"
            ).fetchall()
        matched: Optional[str] = None
        for row in rows:
            if consteq(presented_hash, row["token_hash"]):
                matched = row["device_id"]
        return matched

    def purge_idem(self) -> None:
        limite = (utcnow() - IDEMP_TTL).isoformat()
        with self._lock:
            self._conn.execute(
                "DELETE FROM idempotencia WHERE created_at < ?",
                (limite,),
            )

    def get_idem(
        self, device_id: str, key: str
    ) -> Optional[tuple[str, int, dict[str, Any]]]:
        self.purge_idem()
        with self._lock:
            row = self._conn.execute(
                "SELECT body_hash, http_status, respuesta FROM idempotencia WHERE id_dispositivo = ? AND id_idempotencia = ?",
                (device_id, key),
            ).fetchone()
        if not row:
            return None
        try:
            resp = json.loads(row["respuesta"])
        except json.JSONDecodeError:
            return None
        return row["body_hash"], int(row["http_status"]), resp

    def put_idem(
        self,
        device_id: str,
        key: str,
        body_hash: str,
        status: int,
        respuesta: dict[str, Any],
    ) -> None:
        raw = json.dumps(respuesta, ensure_ascii=False, separators=(",", ":"))
        with self._lock:
            self._conn.execute(
                "INSERT OR REPLACE INTO idempotencia (id_dispositivo, id_idempotencia, body_hash, http_status, respuesta, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                (device_id, key, body_hash, status, raw, utcnow().isoformat()),
            )


class Pending:
    def __init__(
        self,
        device_id: str,
        sobre: dict[str, Any],
        raw: bytes,
        headers: dict[str, str],
        body_hash: str,
        wait_s: int,
    ) -> None:
        self.device_id = device_id
        self.sobre = sobre
        self.raw = raw
        self.headers = headers
        self.body_hash = body_hash
        self.wait_s = wait_s
        self.id_mensaje = str(sobre.get("id_mensaje") or "")
        self.id_idempotencia = str(sobre.get("id_idempotencia") or "")
        self.done = threading.Event()
        self.status = 504
        self.respuesta: Optional[dict[str, Any]] = None
        self.taken = False
        self.created = utcnow()


class Inbox:
    """Cola en memoria de eventos a la espera del bot (modo bandeja)."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._items: list[Pending] = []
        self._wake = threading.Event()
        self.stopping = threading.Event()

    def put(self, item: Pending) -> None:
        with self._lock:
            self._items.append(item)
        self._wake.set()

    def take(self, timeout: float) -> Optional[Pending]:
        deadline = utcnow().timestamp() + timeout
        while not self.stopping.is_set():
            with self._lock:
                for item in self._items:
                    if not item.taken and not item.done.is_set():
                        item.taken = True
                        return item
            remaining = deadline - utcnow().timestamp()
            if remaining <= 0:
                return None
            self._wake.clear()
            self._wake.wait(remaining)
        return None

    def get(self, id_mensaje: str) -> Optional[Pending]:
        with self._lock:
            for item in self._items:
                if item.id_mensaje == id_mensaje:
                    return item
        return None

    def drop(self, item: Pending) -> None:
        with self._lock:
            self._items = [i for i in self._items if i is not item]
        self._wake.set()

    def stop(self) -> None:
        self.stopping.set()
        self._wake.set()
        with self._lock:
            for item in self._items:
                item.done.set()


class RelayState:
    def __init__(self, cfg: dict[str, Any]) -> None:
        if not cfg["bot_token"]:
            raise SystemExit("Falta RELAY_BOT_TOKEN o RELAY_BOT_TOKEN_FILE")
        self.cfg = cfg
        self.store = Store(cfg["db_path"])
        self.inbox = Inbox()
        self.bot_token_hash = sha256_hex(cfg["bot_token"])
        cfg["bot_token"] = ""

    def check_bot(self, presented: Optional[str]) -> bool:
        if not presented:
            return False
        return consteq(sha256_hex(presented), self.bot_token_hash)

    def close(self) -> None:
        self.inbox.stop()
        self.store.close()


def parse_bearer(handler: BaseHTTPRequestHandler) -> Optional[str]:
    header = handler.headers.get("Authorization", "")
    if not header.startswith("Bearer "):
        return None
    token = header[7:].strip()
    return token or None


def header(handler: BaseHTTPRequestHandler, name: str) -> str:
    return (handler.headers.get(name) or "").strip()


def error_sobre(
    codigo: str,
    mensaje: str,
    *,
    device_id: str = "dev_desconocido",
    correlacion: Optional[str] = None,
    reintentable: bool = False,
) -> dict[str, Any]:
    return {
        "protocolo": PROTOCOLO,
        "version": PROTO_VERSION,
        "tipo": "error",
        "id_mensaje": new_id(),
        "id_correlacion": correlacion,
        "id_idempotencia": "idem_error_" + new_id(),
        "marca_tiempo": now_iso(),
        "zona_horaria": TZ_NOMBRE,
        "id_dispositivo": device_id if DEVICE_RE.match(device_id) else "dev_desconocido",
        "cuerpo": {
            "codigo": codigo,
            "mensaje": mensaje,
            "reintentable": reintentable,
        },
    }


def validar_sobre_evento(sobre: Any) -> Optional[str]:
    if not isinstance(sobre, dict):
        return "el cuerpo debe ser un objeto JSON"
    if sobre.get("protocolo") != PROTOCOLO:
        return "protocolo_no_soportado"
    if not isinstance(sobre.get("version"), str) or not re.match(
        r"^\d+\.\d+\.\d+$", sobre["version"]
    ):
        return "version inválida"
    if sobre.get("tipo") != "evento":
        return "tipo debe ser evento"
    if not isinstance(sobre.get("id_mensaje"), str) or not UUID_RE.match(sobre["id_mensaje"]):
        return "id_mensaje inválido"
    if not isinstance(sobre.get("id_idempotencia"), str) or len(sobre["id_idempotencia"]) < 8:
        return "id_idempotencia inválido"
    if not isinstance(sobre.get("marca_tiempo"), str) or not sobre["marca_tiempo"]:
        return "marca_tiempo inválida"
    if not isinstance(sobre.get("zona_horaria"), str) or not sobre["zona_horaria"]:
        return "zona_horaria inválida"
    if not isinstance(sobre.get("id_dispositivo"), str) or not DEVICE_RE.match(
        sobre["id_dispositivo"]
    ):
        return "id_dispositivo inválido"
    if not isinstance(sobre.get("cuerpo"), dict):
        return "cuerpo debe ser un objeto"
    return None


def validar_sobre_respuesta(sobre: Any) -> Optional[str]:
    if not isinstance(sobre, dict):
        return "el sobre debe ser un objeto JSON"
    if sobre.get("protocolo") != PROTOCOLO:
        return "protocolo_no_soportado"
    if sobre.get("tipo") not in ("acciones", "ack", "error"):
        return "tipo de respuesta inválido"
    if not isinstance(sobre.get("id_mensaje"), str) or not UUID_RE.match(sobre["id_mensaje"]):
        return "id_mensaje inválido"
    if not isinstance(sobre.get("cuerpo"), dict):
        return "cuerpo debe ser un objeto"
    return None


def make_handler(state: RelayState) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        timeout = 70

        def log_message(self, fmt: str, *args: Any) -> None:
            log.info("%s %s", self.address_string(), fmt % args)

        def _send(
            self,
            code: int,
            obj: Any,
            extra: Optional[dict[str, str]] = None,
        ) -> None:
            raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.close_connection = True
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Connection", "close")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("X-Acompanante-Protocolo", PROTOCOLO)
            if extra:
                for k, v in extra.items():
                    self.send_header(k, v)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(raw)

        def _error(
            self,
            code: int,
            codigo: str,
            mensaje: str,
            *,
            device_id: str = "dev_desconocido",
            correlacion: Optional[str] = None,
            reintentable: bool = False,
        ) -> None:
            extra = {"Retry-After": "3"} if code == 429 else None
            self._send(
                code,
                error_sobre(
                    codigo,
                    mensaje,
                    device_id=device_id,
                    correlacion=correlacion,
                    reintentable=reintentable,
                ),
                extra,
            )

        def _read_raw(self) -> Optional[bytes]:
            try:
                length = int(self.headers.get("Content-Length") or "0")
            except ValueError:
                self._error(400, "cuerpo_invalido", "Content-Length inválido")
                return None
            if length <= 0:
                self._error(400, "cuerpo_invalido", "cuerpo vacío")
                return None
            if length > state.cfg["max_body"]:
                self._error(413, "cuerpo_invalido", "cuerpo demasiado grande")
                return None
            ctype = (self.headers.get("Content-Type") or "").split(";")[0].strip().lower()
            if ctype != "application/json":
                self._error(415, "cuerpo_invalido", "Content-Type debe ser application/json")
                return None
            raw = self.rfile.read(length)
            if len(raw) != length:
                self._error(400, "cuerpo_invalido", "cuerpo incompleto")
                return None
            return raw

        def _read_json(self) -> Any:
            raw = self._read_raw()
            if raw is None:
                return None
            try:
                return json.loads(raw.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                self._error(400, "cuerpo_invalido", "JSON inválido")
                return None

        def _require_bot(self) -> bool:
            if state.check_bot(parse_bearer(self)):
                return True
            self._error(401, "no_autorizado", "unauthorized")
            return False

        def _require_device(self) -> Optional[str]:
            token = parse_bearer(self)
            if not token:
                self._error(401, "no_autorizado", "unauthorized")
                return None
            device_id = state.store.lookup_device_by_token(token)
            if not device_id:
                self._error(401, "no_autorizado", "unauthorized")
                return None
            return device_id

        def do_HEAD(self) -> None:
            self.do_GET()

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path.rstrip("/") or "/"
            qs = parse_qs(parsed.query)

            if path in ("/health", "/v1/health"):
                self._send(
                    200,
                    {
                        "ok": True,
                        "version": VERSION,
                        "protocolo": PROTOCOLO,
                        "modo": "reenvio" if state.cfg["bot_url"] else "bandeja",
                    },
                )
                return

            if path == "/v1/dispositivos":
                if not self._require_bot():
                    return
                self._send(200, {"dispositivos": state.store.list_devices()})
                return

            if path in ("/v1/bot/pendientes", "/v1/pendientes"):
                if not self._require_bot():
                    return
                if state.cfg["bot_url"]:
                    self._error(
                        409,
                        "error_interno",
                        "el relé está en modo reenvío (RELAY_BOT_URL); no hay bandeja",
                    )
                    return
                try:
                    timeout = int((qs.get("timeout") or [str(state.cfg["poll"])])[0])
                except ValueError:
                    self._error(400, "cuerpo_invalido", "timeout inválido")
                    return
                timeout = max(0, min(60, timeout))
                item = state.inbox.take(timeout)
                if item is None:
                    self._send(200, {"pendiente": None})
                    return
                tipo_ev = ""
                cuerpo = item.sobre.get("cuerpo")
                if isinstance(cuerpo, dict):
                    tipo_ev = str(cuerpo.get("tipo_evento") or "")
                restante = item.wait_s - (utcnow() - item.created).total_seconds()
                self._send(
                    200,
                    {
                        "pendiente": {
                            "id_mensaje": item.id_mensaje,
                            "id_dispositivo": item.device_id,
                            "id_idempotencia": item.id_idempotencia,
                            "tipo_evento": tipo_ev,
                            "timeout_restante_s": max(0, round(restante, 2)),
                            "cabeceras": item.headers,
                            "sobre": item.sobre,
                        }
                    },
                )
                return

            self._error(404, "cuerpo_invalido", "not found")

        def do_POST(self) -> None:
            path = urlparse(self.path).path.rstrip("/") or "/"

            if path in ("/v1/dispositivos", "/v1/devices"):
                if not self._require_bot():
                    return
                body = self._read_json()
                if body is None:
                    return
                if not isinstance(body, dict):
                    self._error(400, "cuerpo_invalido", "el cuerpo debe ser un objeto JSON")
                    return
                device_id = body.get("id_dispositivo") or body.get("device_id")
                if not device_id:
                    device_id = "dev_" + secrets.token_hex(8)
                if not isinstance(device_id, str) or not DEVICE_RE.match(device_id):
                    self._error(400, "cuerpo_invalido", "id_dispositivo inválido (debe ser dev_...)")
                    return
                label = body.get("etiqueta") if "etiqueta" in body else body.get("label")
                if label is not None and (not isinstance(label, str) or len(label) > 120):
                    self._error(400, "cuerpo_invalido", "etiqueta inválida")
                    return
                token, exists = state.store.register_device(device_id, label)
                if exists:
                    self._error(
                        409,
                        "idempotencia_conflicto",
                        "el dispositivo ya existe; revócalo para reemitir",
                        device_id=device_id,
                    )
                    return
                self._send(
                    201,
                    {
                        "id_dispositivo": device_id,
                        "token": token,
                        "creado": now_iso(),
                        "nota": "El token solo se muestra una vez. Guárdalo en el dispositivo y en el gestor de contraseñas de Google.",
                    },
                )
                return

            if path in ("/v1/eventos", "/v1/events"):
                self._handle_evento()
                return

            if path in ("/v1/bot/respuestas", "/v1/respuestas"):
                self._handle_respuesta_bot()
                return

            self._error(404, "cuerpo_invalido", "not found")

        def _handle_evento(self) -> None:
            device_id = self._require_device()
            if not device_id:
                return
            raw = self._read_raw()
            if raw is None:
                return
            try:
                sobre = json.loads(raw.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                self._error(400, "cuerpo_invalido", "JSON inválido", device_id=device_id)
                return

            proto_h = header(self, "X-Acompanante-Protocolo")
            if proto_h and proto_h != PROTOCOLO:
                self._error(422, "protocolo_no_soportado", "protocolo no soportado", device_id=device_id)
                return
            err = validar_sobre_evento(sobre)
            if err == "protocolo_no_soportado":
                self._error(422, "protocolo_no_soportado", "protocolo no soportado", device_id=device_id)
                return
            if err:
                self._error(400, "cuerpo_invalido", err, device_id=device_id)
                return

            if sobre["id_dispositivo"] != device_id:
                self._error(
                    403,
                    "dispositivo_desconocido",
                    "id_dispositivo no coincide con el token",
                    device_id=device_id,
                    correlacion=sobre.get("id_mensaje"),
                )
                return
            dev_h = header(self, "X-Acompanante-Device-Id")
            if dev_h and dev_h != device_id:
                self._error(
                    403,
                    "dispositivo_desconocido",
                    "X-Acompanante-Device-Id no coincide con el token",
                    device_id=device_id,
                    correlacion=sobre.get("id_mensaje"),
                )
                return
            idem_h = header(self, "X-Acompanante-Idempotency-Key")
            if idem_h and idem_h != sobre["id_idempotencia"]:
                self._error(
                    400,
                    "cuerpo_invalido",
                    "la cabecera X-Acompanante-Idempotency-Key no coincide con el sobre",
                    device_id=device_id,
                    correlacion=sobre.get("id_mensaje"),
                )
                return

            tipo_ev = ""
            if isinstance(sobre.get("cuerpo"), dict):
                tipo_ev = str(sobre["cuerpo"].get("tipo_evento") or "")
            log.info(
                "evento id_dispositivo=%s tipo_evento=%s id_mensaje=%s",
                device_id,
                tipo_ev or "?",
                sobre["id_mensaje"],
            )

            body_hash = sha256_bytes(raw)
            cached = state.store.get_idem(device_id, sobre["id_idempotencia"])
            if cached:
                old_hash, status, resp = cached
                if not consteq(old_hash, body_hash):
                    self._error(
                        409,
                        "idempotencia_conflicto",
                        "misma clave de idempotencia con cuerpo distinto",
                        device_id=device_id,
                        correlacion=sobre.get("id_mensaje"),
                    )
                    return
                self._send(status, resp)
                return

            headers = {}
            for name in (
                "X-Acompanante-Device-Id",
                "X-Acompanante-Protocolo",
                "X-Acompanante-Idempotency-Key",
            ):
                val = header(self, name)
                if val:
                    headers[name] = val
            if "X-Acompanante-Device-Id" not in headers:
                headers["X-Acompanante-Device-Id"] = device_id
            if "X-Acompanante-Protocolo" not in headers:
                headers["X-Acompanante-Protocolo"] = PROTOCOLO
            if "X-Acompanante-Idempotency-Key" not in headers:
                headers["X-Acompanante-Idempotency-Key"] = sobre["id_idempotencia"]

            wait_s = timeout_for(sobre, state.cfg)
            if state.cfg["bot_url"]:
                status, resp = self._reenviar(raw, headers, wait_s, parse_bearer(self))
            else:
                status, resp = self._via_bandeja(device_id, sobre, raw, headers, body_hash, wait_s)

            if resp is not None and status < 500:
                state.store.put_idem(device_id, sobre["id_idempotencia"], body_hash, status, resp)
            if resp is None:
                resp = error_sobre(
                    "error_interno",
                    "el bot no respondió a tiempo",
                    device_id=device_id,
                    correlacion=sobre.get("id_mensaje"),
                    reintentable=True,
                )
                status = 504
            self._send(status, resp)

        def _via_bandeja(
            self,
            device_id: str,
            sobre: dict[str, Any],
            raw: bytes,
            headers: dict[str, str],
            body_hash: str,
            wait_s: int,
        ) -> tuple[int, Optional[dict[str, Any]]]:
            item = Pending(device_id, sobre, raw, headers, body_hash, wait_s)
            state.inbox.put(item)
            item.done.wait(wait_s)
            state.inbox.drop(item)
            # El cuerpo del evento desaparece con el objeto Pending (solo memoria).
            if item.respuesta is None:
                return 504, error_sobre(
                    "error_interno",
                    "el bot no respondió a tiempo",
                    device_id=device_id,
                    correlacion=sobre.get("id_mensaje"),
                    reintentable=True,
                )
            return item.status, item.respuesta

        def _reenviar(
            self,
            raw: bytes,
            headers: dict[str, str],
            wait_s: int,
            device_token: Optional[str],
        ) -> tuple[int, Optional[dict[str, Any]]]:
            url = state.cfg["bot_url"] + "/v1/eventos"
            req_headers = {
                "Content-Type": "application/json",
                "Accept": "application/json",
                "X-Acompanante-Relay": VERSION,
            }
            req_headers.update(headers)
            if state.cfg["forward_auth"] and device_token:
                req_headers["Authorization"] = "Bearer " + device_token
            req = urllib.request.Request(url, data=raw, headers=req_headers, method="POST")
            try:
                with urllib.request.urlopen(req, timeout=wait_s) as resp:
                    data = resp.read()
                    try:
                        body = json.loads(data.decode("utf-8")) if data else {}
                    except (UnicodeDecodeError, json.JSONDecodeError):
                        return 502, error_sobre("error_interno", "respuesta del bot no es JSON", reintentable=True)
                    return int(resp.status), body
            except urllib.error.HTTPError as exc:
                data = exc.read()
                try:
                    body = json.loads(data.decode("utf-8")) if data else error_sobre(
                        "error_interno", f"bot HTTP {exc.code}", reintentable=exc.code >= 500
                    )
                except (UnicodeDecodeError, json.JSONDecodeError):
                    body = error_sobre("error_interno", f"bot HTTP {exc.code}", reintentable=True)
                return int(exc.code), body
            except urllib.error.URLError:
                log.warning("fallo de red al reenviar al bot")
                return 502, error_sobre("error_interno", "no se pudo contactar con el bot", reintentable=True)
            except TimeoutError:
                return 504, error_sobre("error_interno", "el bot no respondió a tiempo", reintentable=True)

        def _handle_respuesta_bot(self) -> None:
            if not self._require_bot():
                return
            if state.cfg["bot_url"]:
                self._error(
                    409,
                    "error_interno",
                    "el relé está en modo reenvío (RELAY_BOT_URL); no hay bandeja",
                )
                return
            body = self._read_json()
            if body is None:
                return
            if not isinstance(body, dict):
                self._error(400, "cuerpo_invalido", "el cuerpo debe ser un objeto JSON")
                return
            id_mensaje = body.get("id_mensaje") or body.get("id_correlacion")
            sobre = body.get("sobre")
            if not isinstance(id_mensaje, str) or not UUID_RE.match(id_mensaje):
                self._error(400, "cuerpo_invalido", "id_mensaje inválido")
                return
            err = validar_sobre_respuesta(sobre)
            if err:
                self._error(400, "cuerpo_invalido", err)
                return
            try:
                status = int(body.get("http_status") or 200)
            except (TypeError, ValueError):
                self._error(400, "cuerpo_invalido", "http_status inválido")
                return
            if status < 200 or status > 599:
                self._error(400, "cuerpo_invalido", "http_status inválido")
                return
            item = state.inbox.get(id_mensaje)
            if item is None or item.done.is_set():
                self._error(404, "cuerpo_invalido", "no hay petición en vuelo con ese id_mensaje")
                return
            if sobre.get("id_dispositivo") and sobre["id_dispositivo"] != item.device_id:
                self._error(
                    403,
                    "dispositivo_desconocido",
                    "id_dispositivo de la respuesta no coincide",
                    device_id=item.device_id,
                )
                return
            item.status = status
            item.respuesta = sobre
            item.done.set()
            self._send(202, {"aceptada": True, "id_mensaje": id_mensaje})

        def do_DELETE(self) -> None:
            path = urlparse(self.path).path.rstrip("/") or "/"
            for prefix in ("/v1/dispositivos/", "/v1/devices/"):
                if path.startswith(prefix):
                    break
            else:
                self._error(404, "cuerpo_invalido", "not found")
                return
            if not self._require_bot():
                return
            device_id = path.split("/", 3)[-1]
            # split /v1/dispositivos/dev_x -> need everything after prefix
            device_id = path[len(prefix):]
            if not DEVICE_RE.match(device_id):
                self._error(400, "cuerpo_invalido", "id_dispositivo inválido")
                return
            if not state.store.revoke_device(device_id):
                self._error(404, "dispositivo_desconocido", "dispositivo desconocido o ya revocado", device_id=device_id)
                return
            self._send(200, {"revocado": True, "id_dispositivo": device_id})

        def do_PUT(self) -> None:
            self._error(405, "cuerpo_invalido", "method not allowed")

    return Handler


class QuietServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 16


def wrap_tls(httpd: ThreadingHTTPServer, cfg: dict[str, Any]) -> None:
    if not cfg["tls"]:
        return
    if not cfg["tls_cert"] or not cfg["tls_key"]:
        raise SystemExit("RELAY_TLS está activo pero faltan RELAY_TLS_CERT y/o RELAY_TLS_KEY")
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(cfg["tls_cert"], cfg["tls_key"])
    httpd.socket = ctx.wrap_socket(httpd.socket, server_side=True)


def serve(cfg: dict[str, Any]) -> ThreadingHTTPServer:
    os.makedirs(cfg["data_dir"], exist_ok=True)
    state = RelayState(cfg)
    httpd = QuietServer((cfg["host"], cfg["port"]), make_handler(state))
    wrap_tls(httpd, cfg)
    httpd.relay_state = state  # type: ignore[attr-defined]
    return httpd


def run_forever(cfg: dict[str, Any]) -> None:
    logging.basicConfig(
        level=getattr(logging, cfg["log_level"], logging.INFO),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
        datefmt="%Y-%m-%dT%H:%M:%S",
    )
    httpd = serve(cfg)
    state: RelayState = httpd.relay_state  # type: ignore[attr-defined]
    scheme = "https" if cfg["tls"] else "http"
    log.info(
        "relé Acompañante %s %s://%s:%s modo=%s data=%s",
        VERSION,
        scheme,
        cfg["host"],
        cfg["port"],
        "reenvio" if cfg["bot_url"] else "bandeja",
        cfg["data_dir"],
    )

    def shutdown(*_args: Any) -> None:
        log.info("apagando")
        state.inbox.stop()
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, shutdown)
    signal.signal(signal.SIGINT, shutdown)
    try:
        httpd.serve_forever(poll_interval=0.5)
    finally:
        httpd.server_close()
        state.close()


def main() -> None:
    parser = argparse.ArgumentParser(description="Relé ligero Acompañante")
    parser.add_argument("--gen-bot-token", action="store_true", help="Genera un token de bot y sale")
    args = parser.parse_args()
    if args.gen_bot_token:
        print(new_token())
        return
    run_forever(load_config())


if __name__ == "__main__":
    main()
