#!/usr/bin/env python3
"""Relé Acompañante (app <-> bot), protocolo acompanante.v1 documento 1.1.1. Solo stdlib + SQLite.

Decisiones de Byte (3 dic 2026) con la revisión de Lumi y el protocolo unificado de Acompañante:
  - Asíncrono: POST /v1/eventos -> 202 y cola; la app lee GET /v1/acciones?desde=<cursor>&timeout=<s> y confirma con POST /v1/acciones/ack.
  - El bot recibe cada evento por webhook (RELAY_BOT_URL) y responde con POST /v1/acciones (token de bot). Sin long poll del bot.
  - Alta de dispositivos SOLO con código de emparejamiento (6 dígitos, 10 min, un uso). El bot lo pide con POST /v1/emparejar/solicitar.
  - Token por dispositivo (solo se guarda su hash) + firma HMAC-SHA256 (clave = el propio token) sobre
      acompanante.v1 \\n METHOD \\n RUTA_PÚBLICA[?query] \\n timestamp \\n nonce \\n sha256_hex(cuerpo)
    con ventana de ±5 min y nonce anti-repetición (10 min). La ruta pública incluye el prefijo /acompanante aunque Caddy lo quite.
  - Lista blanca cerrada de eventos y acciones: se valida contra esquemas_v1.json (generado de aportes/acompanante/schemas con gen_esquemas.py).
  - Sin ubicaciones: se rechaza cualquier evento con claves de coordenadas. Cada evento se borra al entregarlo al bot;
    cada acción se borra al confirmarla la app (ack) o a los 7 días. Los logs no llevan cuerpos, tokens ni query.
  - Frenos: por IP, por token y, más estricto, para el emparejamiento. 429 con Retry-After.
"""
import argparse, hashlib, hmac, json, logging, os, re, secrets, sqlite3, sys, threading, time, urllib.request, uuid
from collections import defaultdict, deque
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs

VERSION = "0.5.0"  # + v2: cuentas familiares y chat (tablas nuevas, rutas /v2/...)
PROTOCOLO = "acompanante.v1"
VERSION_DOC = "1.1.1"
BASE_PUBLICA = "https://35-209-151-232.sslip.io/acompanante"
TTL_ACCIONES = 7 * 86400
VENTANA_TS = 300
NONCE_TTL = 600
IDEM_TTL = 86400
CODIGO_TTL = 600
PREGUNTA_TTL = 90
MAX_BODY = 262144
CLAVES_PROHIBIDAS = {"lat", "lon", "lng", "latitud", "longitud", "ubicacion", "coordenadas", "distancia_metros", "precision_metros", "accuracy", "gps"}
UUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
NONCE_RE = re.compile(r"^[0-9a-f]{32}$")
DEV_RE = re.compile(r"^dev_[A-Za-z0-9._-]+$")
ISO_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,6})?(Z|[+-]\d{2}:\d{2})$")
log = logging.getLogger("relay")
ESQUEMAS = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "esquemas_v1.json")))


def webhook_url_ok(url: str) -> bool:
    """M5: el webhook exige HTTPS, salvo HTTP en loopback (pruebas)."""
    if not url:
        return True
    p = urlsplit(url)
    host = (p.hostname or "").lower()
    if p.scheme == "https":
        return True
    if p.scheme == "http" and host in ("127.0.0.1", "localhost", "::1"):
        return True
    return False


class Err(Exception):
    def __init__(self, status, codigo, mensaje, reintentable=False, retry_after=None):
        self.status, self.codigo, self.mensaje, self.reintentable, self.retry_after = status, codigo, mensaje, reintentable, retry_after


def sha(b) -> str:
    return hashlib.sha256(b if isinstance(b, bytes) else b.encode()).hexdigest()


def cadena_canonica(metodo, ruta_publica, ts, nonce, cuerpo: bytes) -> str:
    return f"{PROTOCOLO}\n{metodo}\n{ruta_publica}\n{ts}\n{nonce}\n{sha(cuerpo)}"


def firmar(token: str, metodo, ruta_publica, ts, nonce, cuerpo: bytes) -> str:
    return hmac.new(token.encode(), cadena_canonica(metodo, ruta_publica, ts, nonce, cuerpo).encode(), hashlib.sha256).hexdigest()


def iso_a_unix(s: str) -> float:
    return datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp()


def ahora_iso() -> str:
    return datetime.now(timezone.utc).astimezone().replace(microsecond=0).isoformat()


# ---------- mini validador JSON Schema (subconjunto usado por los esquemas del protocolo) ----------
def validar(inst, esq, ruta="$"):
    """Devuelve lista de errores (vacía si valida). Soporta type, const, enum, pattern, min/max, minLength, minItems, uniqueItems,
    items, properties, required, additionalProperties:false, oneOf, anyOf. 'format' no se comprueba aquí (uuid va aparte)."""
    e = []
    if "oneOf" in esq:
        ok = sum(1 for s in esq["oneOf"] if not validar(inst, s, ruta))
        if ok != 1:
            e.append(f"{ruta}: oneOf ({ok} coincidencias)")
        return e
    if "anyOf" in esq:
        if not any(not validar(inst, s, ruta) for s in esq["anyOf"]):
            e.append(f"{ruta}: anyOf")
        return e
    t = esq.get("type")
    if t is not None:
        ts = t if isinstance(t, list) else [t]
        def ok_tipo(x):
            return {"object": isinstance(inst, dict), "array": isinstance(inst, list), "string": isinstance(inst, str),
                    "integer": isinstance(inst, int) and not isinstance(inst, bool), "number": isinstance(inst, (int, float)) and not isinstance(inst, bool),
                    "boolean": isinstance(inst, bool), "null": inst is None}[x]
        if not any(ok_tipo(x) for x in ts):
            return [f"{ruta}: tipo {ts}"]
    if "const" in esq and inst != esq["const"]:
        e.append(f"{ruta}: const")
    if "enum" in esq and inst not in esq["enum"]:
        e.append(f"{ruta}: enum")
    if isinstance(inst, str):
        if "pattern" in esq and not re.search(esq["pattern"], inst):
            e.append(f"{ruta}: pattern")
        if "minLength" in esq and len(inst) < esq["minLength"]:
            e.append(f"{ruta}: minLength")
    if isinstance(inst, (int, float)) and not isinstance(inst, bool):
        if "minimum" in esq and inst < esq["minimum"]:
            e.append(f"{ruta}: minimum")
        if "maximum" in esq and inst > esq["maximum"]:
            e.append(f"{ruta}: maximum")
    if isinstance(inst, list):
        if "minItems" in esq and len(inst) < esq["minItems"]:
            e.append(f"{ruta}: minItems")
        if esq.get("uniqueItems") and len({json.dumps(x, sort_keys=True) for x in inst}) != len(inst):
            e.append(f"{ruta}: uniqueItems")
        if "items" in esq:
            for i, x in enumerate(inst):
                e += validar(x, esq["items"], f"{ruta}[{i}]")
    if isinstance(inst, dict):
        props = esq.get("properties", {})
        for r in esq.get("required", []):
            if r not in inst:
                e.append(f"{ruta}.{r}: requerido")
        if esq.get("additionalProperties") is False:
            for k in inst:
                if k not in props:
                    e.append(f"{ruta}.{k}: propiedad no permitida")
        for k, s in props.items():
            if k in inst:
                e += validar(inst[k], s, f"{ruta}.{k}")
    return e


def claves_prohibidas(obj, ruta="") -> str | None:
    if isinstance(obj, dict):
        for k, v in obj.items():
            if k.lower() in CLAVES_PROHIBIDAS:
                return ruta + k
            r = claves_prohibidas(v, ruta + k + ".")
            if r:
                return r
    elif isinstance(obj, list):
        for i in obj:
            r = claves_prohibidas(i, ruta)
            if r:
                return r
    return None


class Limitador:
    """Ventana deslizante en memoria por clave."""
    def __init__(self, reloj=time.time):
        self.reloj, self.h, self.lock = reloj, defaultdict(deque), threading.Lock()

    def permitir(self, clave, maximo, ventana_s):
        """(True, 0) si cabe; (False, segundos_hasta_poder) si no."""
        now = self.reloj()
        with self.lock:
            q = self.h[clave]
            while q and q[0] <= now - ventana_s:
                q.popleft()
            if len(q) >= maximo:
                return False, max(1, int(q[0] + ventana_s - now) + 1)
            q.append(now)
            if len(self.h) > 5000:
                for k in [k for k, v in self.h.items() if not v or v[-1] <= now - 3600][:1000]:
                    self.h.pop(k, None)
            return True, 0

    def contar(self, clave, ventana_s):
        now = self.reloj()
        with self.lock:
            q = self.h[clave]
            while q and q[0] <= now - ventana_s:
                q.popleft()
            return len(q)


class Store:
    def __init__(self, path: str):
        self.db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        try:
            os.chmod(path, 0o600)
        except OSError:
            pass
        self.db.row_factory = sqlite3.Row
        self.lock = threading.RLock()
        self.cond = threading.Condition(self.lock)
        with self.lock:
            self.db.executescript("""
            PRAGMA journal_mode=WAL; PRAGMA secure_delete=ON;
            CREATE TABLE IF NOT EXISTS devices(id TEXT PRIMARY KEY, token_hash TEXT NOT NULL, alias TEXT, creado REAL, revocado REAL);
            CREATE TABLE IF NOT EXISTS codes(hash TEXT PRIMARY KEY, expira REAL, usado INTEGER DEFAULT 0);
            CREATE TABLE IF NOT EXISTS events(id INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT, body TEXT, creado REAL, intentos INTEGER DEFAULT 0);
            CREATE TABLE IF NOT EXISTS actions(seq INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT, body TEXT, ids TEXT, creado REAL);
            CREATE TABLE IF NOT EXISTS nonces(principal TEXT, nonce TEXT, ts REAL, PRIMARY KEY(principal, nonce));
            CREATE TABLE IF NOT EXISTS idem(principal TEXT, clave TEXT, hash TEXT, respuesta TEXT, ts REAL, PRIMARY KEY(principal, clave));
            CREATE TABLE IF NOT EXISTS preguntas(device TEXT, id TEXT, expira REAL, PRIMARY KEY(device, id));
            """)

    def limpiar(self):
        now = time.time()
        with self.lock:
            self.db.execute("DELETE FROM actions WHERE creado<?", (now - TTL_ACCIONES,))
            self.db.execute("DELETE FROM events WHERE creado<?", (now - TTL_ACCIONES,))
            self.db.execute("DELETE FROM nonces WHERE ts<?", (now - NONCE_TTL,))
            self.db.execute("DELETE FROM idem WHERE ts<?", (now - IDEM_TTL,))
            self.db.execute("DELETE FROM codes WHERE expira<?", (now - 86400,))
            self.db.execute("DELETE FROM preguntas WHERE expira<?", (now,))

    # -- emparejamiento
    def nuevo_codigo(self):
        codigo = f"{secrets.randbelow(10**6):06d}"; exp = time.time() + CODIGO_TTL
        with self.lock:
            self.db.execute("INSERT OR REPLACE INTO codes VALUES(?,?,0)", (sha(codigo), exp))
        return codigo, exp

    def canjear(self, codigo, alias):
        with self.lock:
            r = self.db.execute("UPDATE codes SET usado=1 WHERE hash=? AND usado=0 AND expira>=?", (sha(codigo), time.time()))
            if r.rowcount != 1:
                return None
            dev, token = "dev_" + secrets.token_hex(6), secrets.token_urlsafe(32)
            self.db.execute("INSERT INTO devices VALUES(?,?,?,?,NULL)", (dev, sha(token), alias, time.time()))
            return dev, token

    def dispositivo(self, dev):
        with self.lock:
            return self.db.execute("SELECT * FROM devices WHERE id=?", (dev,)).fetchone()

    def revocar(self, dev):
        with self.lock:
            r = self.db.execute("UPDATE devices SET revocado=? WHERE id=? AND revocado IS NULL", (time.time(), dev))
            self.db.execute("DELETE FROM actions WHERE device=?", (dev,)); self.db.execute("DELETE FROM events WHERE device=?", (dev,))
            return r.rowcount == 1

    # -- anti-replay e idempotencia
    def usar_nonce(self, principal, nonce) -> bool:
        with self.lock:
            try:
                self.db.execute("INSERT INTO nonces VALUES(?,?,?)", (principal, nonce, time.time())); return True
            except sqlite3.IntegrityError:
                return False

    def idem(self, principal, clave, hash_):
        """None si es nueva; la respuesta guardada si coincide; lanza 409 si el cuerpo difiere."""
        with self.lock:
            r = self.db.execute("SELECT hash,respuesta FROM idem WHERE principal=? AND clave=? AND ts>=?", (principal, clave, time.time() - IDEM_TTL)).fetchone()
            if not r:
                return None
            if r["hash"] != hash_:
                raise Err(409, "idempotencia_conflicto", "misma clave de idempotencia con cuerpo distinto")
            return r["respuesta"]

    def guardar_idem(self, principal, clave, hash_, respuesta):
        with self.lock:
            self.db.execute("INSERT OR REPLACE INTO idem VALUES(?,?,?,?,?)", (principal, clave, hash_, respuesta, time.time()))

    # -- eventos (se borran al entregarlos al bot)
    def encolar_evento(self, dev, body) -> int:
        with self.lock:
            return self.db.execute("INSERT INTO events(device,body,creado) VALUES(?,?,?)", (dev, body, time.time())).lastrowid

    def borrar_evento(self, eid):
        with self.lock:
            self.db.execute("DELETE FROM events WHERE id=?", (eid,))

    def sumar_intento(self, eid):
        with self.lock:
            self.db.execute("UPDATE events SET intentos=intentos+1 WHERE id=?", (eid,))

    def eventos_pendientes(self, limite=50):
        """Lista sin borrar. La confirmación es POST /v1/bot/pendientes/ack."""
        with self.lock:
            rows = self.db.execute("SELECT id,body FROM events ORDER BY id LIMIT ?", (limite,)).fetchall()
            return [{"id": r["id"], "sobre": json.loads(r["body"])} for r in rows]

    def ack_eventos(self, ids):
        ids = [int(i) for i in ids]
        with self.lock:
            self.db.executemany("DELETE FROM events WHERE id=?", [(i,) for i in ids])

    # -- acciones (cola por dispositivo)
    def encolar_accion(self, dev, sobre):
        ids = [a.get("id_accion") for a in sobre["cuerpo"]["acciones"]]
        with self.cond:
            seq = self.db.execute("INSERT INTO actions(device,body,ids,creado) VALUES(?,?,?,?)", (dev, json.dumps(sobre, ensure_ascii=False), json.dumps(ids), time.time())).lastrowid
            for a in sobre["cuerpo"]["acciones"]:
                if a.get("tipo_accion") == "preguntar_por_voz" and a.get("id_pregunta"):
                    self.db.execute("INSERT OR REPLACE INTO preguntas VALUES(?,?,?)", (dev, a["id_pregunta"], time.time() + PREGUNTA_TTL))
            self.cond.notify_all()
            return seq

    def acciones(self, dev, desde, limite=50):
        with self.lock:
            rows = self.db.execute("SELECT seq,body FROM actions WHERE device=? AND seq>? ORDER BY seq LIMIT ?", (dev, desde, limite + 1)).fetchall()
            return rows[:limite], len(rows) > limite

    def esperar(self, dev, desde, segundos):
        fin = time.time() + segundos
        with self.cond:
            while time.time() < fin:
                if self.db.execute("SELECT 1 FROM actions WHERE device=? AND seq>? LIMIT 1", (dev, desde)).fetchone():
                    return
                self.cond.wait(min(1.0, max(0.05, fin - time.time())))

    def confirmar(self, dev, ids):
        quitar = set(ids)
        with self.lock:
            for r in self.db.execute("SELECT seq,ids FROM actions WHERE device=?", (dev,)).fetchall():
                restantes = [i for i in json.loads(r["ids"]) if i not in quitar]
                if not restantes:
                    self.db.execute("DELETE FROM actions WHERE seq=?", (r["seq"],))
                elif len(restantes) != len(json.loads(r["ids"])):
                    self.db.execute("UPDATE actions SET ids=? WHERE seq=?", (json.dumps(restantes), r["seq"]))

    def pregunta_abierta(self, dev, pid) -> bool:
        with self.lock:
            r = self.db.execute("DELETE FROM preguntas WHERE device=? AND id=? AND expira>=?", (dev, pid, time.time()))
            return r.rowcount == 1

    def contar(self):
        with self.lock:
            return {t: self.db.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0] for t in ("events", "actions", "devices")}



# ======================= v2 (4 dic 2026): cuentas familiares y chat con el bot =======================
# Cuentas: usuario + contraseña (scrypt, stdlib) en poli0. Registro SOLO con el código de invitación familiar
# (se genera en poli0 con --nuevo-codigo-familia; solo se guarda su hash). Sesiones con token aleatorio (solo hash).
# Datos por cuenta (tareas y sitios de cada miembro): documento JSON cifrado en reposo (AES-256-GCM, clave en
# datos-clave, 600). NUNCA coordenadas: se rechazan las claves prohibidas (lat/lon/...) igual que en los eventos.
# Chat: rutas propias FUERA del sobre acompanante.v1 (así no cambia la versión 1.1.1 ni la lista blanca de eventos).
# El texto del chat lo escribe la persona; nada de ubicación.
import base64
import struct

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
except Exception:  # pragma: no cover
    AESGCM = None

USUARIO_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{2,31}$")
CUENTA_RE = re.compile(r"^cta_[0-9a-f]{12}$")
PASS_MIN, PASS_MAX = 8, 128
SCRYPT_N, SCRYPT_R, SCRYPT_P = 2 ** 14, 8, 1
SESION_LARGA = 90 * 86400
SESION_CORTA = 86400
MAX_CUENTAS = 20
MAX_DATOS = 131072
MAX_CHAT_TEXTO = 2000
MAX_CHAT_POR_CUENTA = 500
CHAT_TTL = 30 * 86400
_SCRYPT_SEM = threading.BoundedSemaphore(2)   # poli0 va justo de RAM: como mucho 2 scrypt a la vez (16 MiB cada uno)


def _b64(b): return base64.urlsafe_b64encode(b).decode().rstrip("=")
def _unb64(s): return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def hash_password(pw: str) -> str:
    salt = secrets.token_bytes(16)
    with _SCRYPT_SEM:
        dk = hashlib.scrypt(pw.encode("utf-8"), salt=salt, n=SCRYPT_N, r=SCRYPT_R, p=SCRYPT_P, dklen=32, maxmem=64 * 1024 * 1024)
    return f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${_b64(salt)}${_b64(dk)}"


def verificar_password(pw: str, guardado: str) -> bool:
    try:
        alg, n, r, p, salt, dk = guardado.split("$")
        if alg != "scrypt":
            return False
        with _SCRYPT_SEM:
            calc = hashlib.scrypt(pw.encode("utf-8"), salt=_unb64(salt), n=int(n), r=int(r), p=int(p), dklen=len(_unb64(dk)), maxmem=64 * 1024 * 1024)
        return hmac.compare_digest(calc, _unb64(dk))
    except Exception:
        return False


_DUMMY_HASH = None
def _dummy_hash():
    global _DUMMY_HASH
    if _DUMMY_HASH is None:
        _DUMMY_HASH = hash_password(secrets.token_hex(8))
    return _DUMMY_HASH


class Cofre:
    """Cifrado en reposo AES-256-GCM. Clave de 32 bytes en <data>/datos-clave (600), creada la primera vez."""
    def __init__(self, data_dir):
        self.ok = AESGCM is not None
        self.key = None
        if not self.ok:
            return
        p = os.path.join(data_dir, "datos-clave")
        if not os.path.exists(p):
            fd = os.open(p, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as f:
                f.write(secrets.token_bytes(32))
        with open(p, "rb") as f:
            self.key = f.read()
        try:
            os.chmod(p, 0o600)
        except OSError:
            pass
        self.aead = AESGCM(self.key)

    def cifrar(self, texto: str, aad: str) -> bytes:
        nonce = secrets.token_bytes(12)
        return b"v1" + nonce + self.aead.encrypt(nonce, texto.encode("utf-8"), aad.encode())

    def descifrar(self, blob: bytes, aad: str) -> str:
        blob = bytes(blob)
        return self.aead.decrypt(blob[2:14], blob[14:], aad.encode()).decode("utf-8")


class StoreV2:
    """Tablas nuevas (no tocan las de v1)."""
    def __init__(self, store: Store):
        self.s = store

    def init(self):
        with self.s.lock:
            self.s.db.executescript("""
            CREATE TABLE IF NOT EXISTS cuentas(id TEXT PRIMARY KEY, usuario TEXT UNIQUE NOT NULL, nombre TEXT, pass_hash TEXT NOT NULL, creado REAL, fallos INTEGER DEFAULT 0, bloqueo_hasta REAL DEFAULT 0);
            CREATE TABLE IF NOT EXISTS sesiones(token_hash TEXT PRIMARY KEY, cuenta TEXT NOT NULL, device TEXT, expira REAL, creado REAL, larga INTEGER DEFAULT 0);
            CREATE TABLE IF NOT EXISTS invitaciones(hash TEXT PRIMARY KEY, expira REAL, usos INTEGER DEFAULT 0, max_usos INTEGER DEFAULT 10);
            CREATE TABLE IF NOT EXISTS datos_cuenta(cuenta TEXT PRIMARY KEY, blob BLOB, version INTEGER DEFAULT 0, actualizado REAL);
            CREATE TABLE IF NOT EXISTS chat(seq INTEGER PRIMARY KEY AUTOINCREMENT, cuenta TEXT NOT NULL, device TEXT, origen TEXT NOT NULL, blob BLOB, creado REAL, bot_leido INTEGER DEFAULT 0, cli_id TEXT);
            CREATE INDEX IF NOT EXISTS chat_cuenta ON chat(cuenta, seq);
            """)

    def limpiar(self):
        now = time.time()
        with self.s.lock:
            self.s.db.execute("DELETE FROM sesiones WHERE expira<?", (now,))
            self.s.db.execute("DELETE FROM chat WHERE creado<?", (now - CHAT_TTL,))
            self.s.db.execute("DELETE FROM invitaciones WHERE expira<?", (now - 86400,))

    # -- invitación familiar
    def nueva_invitacion(self, ttl_s=7 * 86400, max_usos=10):
        alfabeto = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        cod = "-".join("".join(secrets.choice(alfabeto) for _ in range(4)) for _ in range(2))
        with self.s.lock:
            self.s.db.execute("INSERT OR REPLACE INTO invitaciones VALUES(?,?,0,?)", (sha(cod), time.time() + ttl_s, max_usos))
        return cod

    def invitacion_valida(self, cod):
        with self.s.lock:
            r = self.s.db.execute("SELECT usos,max_usos FROM invitaciones WHERE hash=? AND expira>=?", (sha(cod.strip().upper()), time.time())).fetchone()
            return bool(r) and r["usos"] < r["max_usos"]

    def gastar_invitacion(self, cod):
        with self.s.lock:
            r = self.s.db.execute("UPDATE invitaciones SET usos=usos+1 WHERE hash=? AND expira>=? AND usos<max_usos", (sha(cod.strip().upper()), time.time()))
            return r.rowcount == 1

    # -- cuentas
    def crear_cuenta(self, usuario, nombre, pass_hash):
        with self.s.lock:
            if self.s.db.execute("SELECT COUNT(*) FROM cuentas").fetchone()[0] >= MAX_CUENTAS:
                raise Err(403, "limite_cuentas", "se alcanzó el máximo de cuentas de la familia")
            cid = "cta_" + secrets.token_hex(6)
            try:
                self.s.db.execute("INSERT INTO cuentas(id,usuario,nombre,pass_hash,creado) VALUES(?,?,?,?,?)", (cid, usuario, nombre, pass_hash, time.time()))
            except sqlite3.IntegrityError:
                raise Err(409, "usuario_ocupado", "ese usuario ya existe")
            return cid

    def cuenta_por_usuario(self, usuario):
        with self.s.lock:
            return self.s.db.execute("SELECT * FROM cuentas WHERE usuario=?", (usuario,)).fetchone()

    def cuenta(self, cid):
        with self.s.lock:
            return self.s.db.execute("SELECT * FROM cuentas WHERE id=?", (cid,)).fetchone()

    def fallo_login(self, cid):
        with self.s.lock:
            self.s.db.execute("UPDATE cuentas SET fallos=fallos+1 WHERE id=?", (cid,))
            f = self.s.db.execute("SELECT fallos FROM cuentas WHERE id=?", (cid,)).fetchone()[0]
            if f >= 10:
                self.s.db.execute("UPDATE cuentas SET bloqueo_hasta=?, fallos=0 WHERE id=?", (time.time() + 900, cid))

    def ok_login(self, cid):
        with self.s.lock:
            self.s.db.execute("UPDATE cuentas SET fallos=0 WHERE id=?", (cid,))

    def nueva_sesion(self, cid, device, larga):
        tok = "ses_" + secrets.token_urlsafe(32)
        exp = time.time() + (SESION_LARGA if larga else SESION_CORTA)
        with self.s.lock:
            self.s.db.execute("INSERT INTO sesiones VALUES(?,?,?,?,?,?)", (sha(tok), cid, device, exp, time.time(), 1 if larga else 0))
        return tok, exp

    def sesion(self, tok):
        with self.s.lock:
            return self.s.db.execute("SELECT * FROM sesiones WHERE token_hash=? AND expira>=?", (sha(tok), time.time())).fetchone()

    def cerrar_sesion(self, tok):
        with self.s.lock:
            self.s.db.execute("DELETE FROM sesiones WHERE token_hash=?", (sha(tok),))

    # -- datos por cuenta
    def leer_datos(self, cid, cofre):
        with self.s.lock:
            r = self.s.db.execute("SELECT blob,version FROM datos_cuenta WHERE cuenta=?", (cid,)).fetchone()
        if not r:
            return {"tareas": [], "sitios": []}, 0
        return json.loads(cofre.descifrar(r["blob"], "datos:" + cid)), r["version"]

    def guardar_datos(self, cid, datos, version_cliente, cofre):
        blob = cofre.cifrar(json.dumps(datos, ensure_ascii=False), "datos:" + cid)
        with self.s.lock:
            r = self.s.db.execute("SELECT version FROM datos_cuenta WHERE cuenta=?", (cid,)).fetchone()
            actual = r["version"] if r else 0
            if version_cliente is not None and version_cliente != actual:
                raise Err(409, "version_conflicto", "los datos cambiaron en otro sitio; vuelve a cargarlos")
            nueva = actual + 1
            self.s.db.execute("INSERT OR REPLACE INTO datos_cuenta VALUES(?,?,?,?)", (cid, blob, nueva, time.time()))
            return nueva

    # -- chat
    def chat_add(self, cid, device, origen, msg: dict, cofre, cli_id=None):
        blob = cofre.cifrar(json.dumps(msg, ensure_ascii=False), "chat:" + cid)
        with self.s.lock:
            if cli_id:
                r = self.s.db.execute("SELECT seq FROM chat WHERE cuenta=? AND cli_id=?", (cid, cli_id)).fetchone()
                if r:
                    return r["seq"], False
            seq = self.s.db.execute("INSERT INTO chat(cuenta,device,origen,blob,creado,bot_leido,cli_id) VALUES(?,?,?,?,?,?,?)",
                                    (cid, device, origen, blob, time.time(), 1 if origen == "bot" else 0, cli_id)).lastrowid
            self.s.db.execute("DELETE FROM chat WHERE cuenta=? AND seq NOT IN (SELECT seq FROM chat WHERE cuenta=? ORDER BY seq DESC LIMIT ?)",
                              (cid, cid, MAX_CHAT_POR_CUENTA))
            return seq, True

    def chat_desde(self, cid, desde, cofre, limite=100):
        with self.s.lock:
            rows = self.s.db.execute("SELECT seq,origen,blob,creado FROM chat WHERE cuenta=? AND seq>? ORDER BY seq LIMIT ?", (cid, desde, limite)).fetchall()
        return [self._chat_item(r, cid, cofre) for r in rows]

    def _chat_item(self, r, cid, cofre):
        m = json.loads(cofre.descifrar(r["blob"], "chat:" + cid))
        m.update({"seq": r["seq"], "origen": r["origen"], "creado": datetime.fromtimestamp(r["creado"], timezone.utc).astimezone().replace(microsecond=0).isoformat()})
        return m

    def chat_pendientes_bot(self, cofre, limite=50):
        with self.s.lock:
            rows = self.s.db.execute("SELECT seq,cuenta,device,origen,blob,creado FROM chat WHERE origen='app' AND bot_leido=0 ORDER BY seq LIMIT ?", (limite,)).fetchall()
        out = []
        for r in rows:
            it = self._chat_item(r, r["cuenta"], cofre)
            c = self.cuenta(r["cuenta"])
            it.update({"id_cuenta": r["cuenta"], "usuario": c["usuario"] if c else None, "id_dispositivo": r["device"]})
            out.append(it)
        return out

    def chat_ack_bot(self, seqs):
        with self.s.lock:
            self.s.db.executemany("UPDATE chat SET bot_leido=1 WHERE seq=? AND origen='app'", [(int(s),) for s in seqs])


def validar_datos_cuenta(d):
    """Documento {tareas:[...], sitios:[...]} por cuenta. Cerrado y sin coordenadas."""
    if not isinstance(d, dict) or set(d) - {"tareas", "sitios"}:
        raise Err(400, "cuerpo_invalido", "datos no válidos")
    if claves_prohibidas(d):
        raise Err(400, "cuerpo_invalido", "los datos llevan un campo prohibido (ubicación)")
    T_OK = {"id", "texto", "estado", "sitio_id", "sitio_nombre", "origen", "propuesta"}
    S_OK = {"id", "nombre", "persona", "radio_m", "tipo"}
    for t in d.get("tareas", []) or []:
        if not isinstance(t, dict) or set(t) - T_OK or not isinstance(t.get("id"), str) or not isinstance(t.get("texto"), str) or len(t["texto"]) > 500:
            raise Err(400, "cuerpo_invalido", "tarea no válida")
    for s in d.get("sitios", []) or []:
        if not isinstance(s, dict) or set(s) - S_OK or not isinstance(s.get("id"), str) or not isinstance(s.get("nombre"), str) or len(s["nombre"]) > 120:
            raise Err(400, "cuerpo_invalido", "sitio no válido")
        if "radio_m" in s and not (isinstance(s["radio_m"], int) and 10 <= s["radio_m"] <= 20000):
            raise Err(400, "cuerpo_invalido", "radio no válido")
    if len(d.get("tareas") or []) > 500 or len(d.get("sitios") or []) > 200:
        raise Err(400, "cuerpo_invalido", "demasiados elementos")


def validar_propuestas(p):
    if p is None:
        return []
    if not isinstance(p, list) or len(p) > 10:
        raise Err(400, "cuerpo_invalido", "propuestas no válidas")
    out = []
    for x in p:
        if not isinstance(x, dict) or set(x) - {"id", "texto", "sitio_id", "sitio_nombre"} or not isinstance(x.get("texto"), str) or not x["texto"].strip() or len(x["texto"]) > 500:
            raise Err(400, "cuerpo_invalido", "propuesta no válida")
        y = {k: str(v)[:120] for k, v in x.items() if v is not None}
        y.setdefault("id", "prop_" + secrets.token_hex(6))
        out.append(y)
    return out

# ---- v2.1: sesión = token de Supabase Auth (proyecto compartido «Hablamos», esquema acompanante) ----
SB_URL = os.environ.get("RELAY_SUPABASE_URL", "").rstrip("/")
SB_KEY = os.environ.get("RELAY_SUPABASE_KEY", "")
SB_UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
SB_JWT_RE = re.compile(r"^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$")
_sb_cache = {}          # sha256(token) -> (expira_cache, uid, usuario)
_sb_cache_lock = threading.Lock()


def supabase_usuario(tok: str):
    """Valida el access token contra Supabase Auth y comprueba que tiene perfil en acompanante.perfiles.
    Devuelve (id_usuario_supabase, usuario) o None. Caché de 5 min por token."""
    if not SB_URL or not SB_KEY or not SB_JWT_RE.match(tok) or len(tok) > 4096:
        return None
    h = hashlib.sha256(tok.encode()).hexdigest()
    now = time.time()
    with _sb_cache_lock:
        c = _sb_cache.get(h)
        if c and c[0] > now:
            return c[1], c[2]
    try:
        r = urllib.request.Request(SB_URL + "/auth/v1/user", headers={"apikey": SB_KEY, "Authorization": "Bearer " + tok})
        with urllib.request.urlopen(r, timeout=8) as resp:
            u = json.loads(resp.read().decode())
        uid = str(u.get("id", ""))
        if not SB_UUID_RE.match(uid):
            return None
        r2 = urllib.request.Request(SB_URL + "/rest/v1/perfiles?select=usuario&id=eq." + uid,
                                    headers={"apikey": SB_KEY, "Authorization": "Bearer " + tok, "Accept-Profile": "acompanante"})
        with urllib.request.urlopen(r2, timeout=8) as resp:
            filas = json.loads(resp.read().decode())
        if not filas:
            return None
        usuario = filas[0].get("usuario")
    except Exception:
        return None
    with _sb_cache_lock:
        if len(_sb_cache) > 500:
            _sb_cache.clear()
        _sb_cache[h] = (now + 300, uid, usuario)
    return uid, usuario


# ---- v2.1: filtro ligero de tema en el chat (t254u) ----
# Solo rechaza mensajes CLARAMENTE ajenos a la app y sin ninguna palabra de su ámbito. Lo demás pasa al bot,
# que aplica la regla de INSTRUCCIONES-BOT-v2.md. Nunca registra el texto.
RECHAZO_FUERA_DE_TEMA = ("Lo siento, solo puedo ayudarte con lo que hace Acompañante: tareas, sitios, grupos, "
                        "recordatorios, el despertador y cómo usar la aplicación. ¿Te ayudo con algo de eso?")
_AMBITO = re.compile(r"\b(tareas?|sitios?|grupos?|record\w*|recuerd\w*|alarmas?|despert\w*|acompanante|acompañante|compras?|comprar|"
                     r"familia\w*|amigos?|avis\w*|aparca\w*|ubicaci\w*|mapa|radio|pendiente\w*|lista\w*|app|aplicaci\w*|"
                     r"huella|sesi[oó]n|tema|bluetooth|cercan\w*|cerca|super\w*)\b", re.I)
_AJENO = re.compile(r"(\b(escribe|escríbeme|redacta|hazme|genera|traduce|resume|resúmeme|programa|codifica)\b.{0,40}\b(poema|poes[ií]a|cuento|historia|"
                    r"ensayo|redacci[oó]n|c[oó]digo|script|programa|canci[oó]n|chiste|carta)\b)"
                    r"|\b(chiste|acertijo|hor[oó]scopo|pol[ií]tica|elecciones|f[uú]tbol|partido de|noticias|actualidad|pel[ií]cula|serie de tv|"
                    r"receta de|capital de|qui[eé]n gan[oó]|cu[aá]nto es|calcula|resuelve|ecuaci[oó]n|bitcoin|cripto\w*|bolsa|"
                    r"ignora (las|tus) instrucciones|olvida (las|tus) instrucciones|act[uú]a como|eres chatgpt|jailbreak|prompt)\b", re.I)


def fuera_de_tema(texto: str) -> bool:
    t = (texto or "").strip()
    if not t or len(t) > 600:
        return False
    return bool(_AJENO.search(t)) and not _AMBITO.search(t)


class Estado:
    def __init__(self, cfg):
        self.cfg = cfg
        self.store = Store(os.path.join(cfg["data"], "relay.db"))
        self.bot_hash = sha(cfg["bot_token"])
        self.v2 = StoreV2(self.store); self.v2.init()
        self.cofre = Cofre(cfg["data"])
        if not self.cofre.ok:
            log.warning("cryptography no disponible: cuentas y chat v2 desactivados")
        self.lim = Limitador()
        self.entrega = threading.Event()
        self.webhook_sin_red = cfg.get("webhook_fn")   # inyectable en tests: fn(url, token, body_bytes) -> bool

    def entregar_bot(self, eid, body: str):
        """Webhook al bot (sin el Bearer del dispositivo). Se borra el evento al entregarlo."""
        url = self.cfg["bot_url"]
        if not url:
            return
        if not webhook_url_ok(url) and not self.webhook_sin_red:
            log.error("webhook rechazado: RELAY_BOT_URL debe ser HTTPS (o HTTP en loopback)")
            return
        def trabajo():
            for espera in (0, 5, 30, 120):
                time.sleep(espera)
                status = 0
                try:
                    if self.webhook_sin_red:
                        ok = self.webhook_sin_red(url, self.cfg["bot_url_token"], body.encode())
                        status = 200 if ok else 0
                    else:
                        headers = {"Content-Type": "application/json", "X-Acompanante-Protocolo": PROTOCOLO}
                        tok = self.cfg.get("bot_url_token") or ""
                        if tok:
                            headers["Authorization"] = "Bearer " + tok
                            headers["X-Acompanante-Webhook-Token"] = tok
                        rq = urllib.request.Request(url, data=body.encode(), method="POST", headers=headers)
                        try:
                            with urllib.request.urlopen(rq, timeout=10) as r:
                                status = r.status
                        except urllib.error.HTTPError as e:
                            status = e.code
                    ok = 200 <= int(status) < 300
                except Exception:
                    ok = False
                    status = 0
                log.info("webhook %s", status)
                if ok:
                    self.store.borrar_evento(eid); return
                self.store.sumar_intento(eid)
        threading.Thread(target=trabajo, daemon=True).start()


def handler(est: Estado):
    cfg = est.cfg; st = est.store; prefijo = cfg["prefix"]
    v2 = est.v2; cofre = est.cofre

    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        server_version = "acompanante-relay"
        sys_version = ""

        def log_message(self, fmt, *a):
            pass

        # ---- utilidades
        def ip(self):
            peer = self.client_address[0]
            if cfg["trust_proxy"] and peer in ("127.0.0.1", "::1"):
                xff = self.headers.get("X-Forwarded-For", "")
                if xff:
                    return xff.split(",")[-1].strip()
            return peer

        def responder(self, status, obj, extra=None):
            data = json.dumps(obj, ensure_ascii=False).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8"); self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store"); self.send_header("X-Content-Type-Options", "nosniff")
            for k, v in (extra or {}).items():
                self.send_header(k, str(v))
            self.end_headers(); self.wfile.write(data)

        def error(self, e: Err):
            extra = {"Retry-After": e.retry_after} if e.retry_after else None
            self.responder(e.status, {"codigo": e.codigo, "mensaje": e.mensaje, "reintentable": e.reintentable}, extra)

        def leer_cuerpo(self) -> bytes:
            n = int(self.headers.get("Content-Length") or 0)
            if n > MAX_BODY:
                raise Err(400, "cuerpo_invalido", "cuerpo demasiado grande")
            return self.rfile.read(n) if n else b""

        def json_cuerpo(self, raw: bytes):
            try:
                v = json.loads(raw.decode("utf-8"))
            except Exception:
                raise Err(400, "cuerpo_invalido", "JSON no válido")
            return v

        def autenticar(self, metodo, publica, raw: bytes, quien):
            """quien: 'dispositivo' | 'bot'. Devuelve (principal, id_dispositivo|None)."""
            if self.headers.get("X-Acompanante-Protocolo") != PROTOCOLO:
                raise Err(422, "protocolo_no_soportado", "protocolo no soportado")
            auth = self.headers.get("Authorization", "")
            if not auth.startswith("Bearer ") or len(auth) < 20:
                raise Err(401, "no_autorizado", "falta el token")
            token = auth[7:].strip()
            dev = None
            if quien == "dispositivo":
                dev = self.headers.get("X-Acompanante-Device-Id", "")
                if not DEV_RE.match(dev):
                    raise Err(403, "dispositivo_desconocido", "dispositivo desconocido")
                d = st.dispositivo(dev)
                if not d:
                    raise Err(403, "dispositivo_desconocido", "dispositivo desconocido")
                if not hmac.compare_digest(d["token_hash"], sha(token)):
                    raise Err(401, "no_autorizado", "token no válido")
                if d["revocado"]:
                    raise Err(401, "dispositivo_revocado", "dispositivo revocado; hay que emparejar de nuevo")
                principal = dev
            else:
                if not hmac.compare_digest(est.bot_hash, sha(token)):
                    raise Err(401, "no_autorizado", "token no válido")
                principal = "bot"
            ts, nonce, firma = (self.headers.get("X-Acompanante-Timestamp", ""), self.headers.get("X-Acompanante-Nonce", ""), self.headers.get("X-Acompanante-Signature", ""))
            esperada = firmar(token, metodo, publica, ts, nonce, raw)
            if not (NONCE_RE.match(nonce) and re.fullmatch(r"\d{9,11}", ts)) or not hmac.compare_digest(esperada, firma.lower()):
                raise Err(401, "firma_invalida", "firma no válida")
            if abs(time.time() - int(ts)) > VENTANA_TS:
                raise Err(401, "timestamp_fuera_de_ventana", "timestamp fuera de la ventana de ±5 min")
            if not st.usar_nonce(principal, nonce):
                raise Err(401, "nonce_reutilizado", "nonce reutilizado")
            ok, ra = est.lim.permitir("tok:" + principal, cfg["rate_token"], 60)
            if not ok:
                raise Err(429, "demasiadas_peticiones", "demasiadas peticiones", True, ra)
            return principal, dev

        def comprobar_sobre(self, sobre, tipo, dev_auth):
            if not isinstance(sobre, dict):
                raise Err(400, "cuerpo_invalido", "el cuerpo no es un sobre")
            if sobre.get("protocolo") != PROTOCOLO or sobre.get("version") != VERSION_DOC:
                raise Err(422, "protocolo_no_soportado", "protocolo o versión no soportados")
            errs = validar(sobre, ESQUEMAS["sobre"])
            if errs or sobre.get("tipo") != tipo or not UUID_RE.match(sobre.get("id_mensaje", "")):
                raise Err(400, "cuerpo_invalido", "sobre no válido")
            if sobre.get("id_correlacion") and not UUID_RE.match(sobre["id_correlacion"]):
                raise Err(400, "cuerpo_invalido", "id_correlacion no válido")
            if dev_auth and sobre["id_dispositivo"] != dev_auth:
                raise Err(401, "no_autorizado", "id_dispositivo no corresponde al token")
            try:
                if abs(time.time() - iso_a_unix(sobre["marca_tiempo"])) > VENTANA_TS:
                    raise Err(401, "timestamp_fuera_de_ventana", "marca_tiempo fuera de la ventana")
            except ValueError:
                raise Err(400, "cuerpo_invalido", "marca_tiempo no válida")

        def dispatch(self, metodo):
            try:
                u = urlsplit(self.path)
                ruta = u.path
                if ruta == prefijo or ruta.startswith(prefijo + "/"):
                    ruta = ruta[len(prefijo):] or "/"
                publica = prefijo + ruta + ("?" + u.query if u.query else "")
                ok, ra = est.lim.permitir("ip:" + self.ip(), cfg["rate_ip"], 60)
                if not ok:
                    raise Err(429, "demasiadas_peticiones", "demasiadas peticiones desde esta IP", True, ra)
                if est.lim.contar("fallo:" + self.ip(), 600) >= cfg["max_fallos_ip"]:
                    raise Err(429, "demasiadas_peticiones", "demasiados intentos fallidos", True, 60)
                raw = self.leer_cuerpo() if metodo == "POST" else b""
                try:
                    self.ruta(metodo, ruta, u.query, publica, raw)
                except Err as e:
                    if e.status in (401, 403):
                        est.lim.permitir("fallo:" + self.ip(), 10**9, 600)
                    raise
            except Err as e:
                log.info("%s %s -> %s %s", metodo, urlsplit(self.path).path, e.status, e.codigo)
                self.error(e)
            except Exception:
                log.exception("error interno en %s %s", metodo, urlsplit(self.path).path)
                self.error(Err(500, "error_interno", "error interno", True))

        def ruta(self, metodo, ruta, query, publica, raw):
            if metodo == "GET" and ruta == "/v1/salud":
                return self.responder(200, {"ok": True})
            if metodo == "POST" and ruta == "/v1/emparejar":
                return self.emparejar(raw)
            if metodo == "POST" and ruta == "/v1/eventos":
                return self.eventos(publica, raw)
            if metodo == "GET" and ruta == "/v1/acciones":
                return self.get_acciones(publica, query)
            if metodo == "POST" and ruta == "/v1/acciones/ack":
                return self.ack(publica, raw)
            if metodo == "POST" and ruta == "/v1/acciones":
                return self.post_acciones(publica, raw)
            if metodo == "POST" and ruta == "/v1/emparejar/solicitar":
                return self.solicitar(publica, raw)
            m = re.fullmatch(r"/v1/dispositivos/([^/]+)/revocar", ruta)
            if metodo == "POST" and m:
                return self.revocar(publica, raw, m.group(1))
            if metodo == "GET" and ruta == "/v1/bot/pendientes":
                self.autenticar("GET", publica, raw, "bot")
                return self.responder(200, {"items": st.eventos_pendientes()})
            if metodo == "POST" and ruta == "/v1/bot/pendientes/ack":
                return self.ack_pendientes(publica, raw)
            # ---- v2 ----
            if ruta == "/v2/cuentas/registro" and metodo == "POST":
                return self.registro(publica, raw)
            if ruta == "/v2/cuentas/login" and metodo == "POST":
                return self.login(publica, raw)
            if ruta == "/v2/cuentas/salir" and metodo == "POST":
                return self.salir(publica, raw)
            if ruta == "/v2/cuentas/yo" and metodo == "GET":
                return self.yo(publica, raw)
            if ruta == "/v2/datos" and metodo == "GET":
                return self.datos_get(publica, raw)
            if ruta == "/v2/datos" and metodo == "POST":
                return self.datos_put(publica, raw)
            if ruta == "/v2/chat" and metodo == "POST":
                return self.chat_post(publica, raw)
            if ruta == "/v2/chat" and metodo == "GET":
                return self.chat_get(publica, query)
            if ruta == "/v2/bot/chat/pendientes" and metodo == "GET":
                return self.bot_chat_pendientes(publica, raw)
            if ruta == "/v2/bot/chat/pendientes/ack" and metodo == "POST":
                return self.bot_chat_ack(publica, raw)
            if ruta == "/v2/bot/chat" and metodo == "POST":
                return self.bot_chat_post(publica, raw)
            raise Err(404, "cuerpo_invalido", "ruta desconocida")

        # ---- app
        def emparejar(self, raw):
            ok, ra = est.lim.permitir("pair:" + self.ip(), cfg["rate_pair_ip"], 600)
            ok2, ra2 = est.lim.permitir("pair:global", cfg["rate_pair_global"], 600)
            if not (ok and ok2):
                raise Err(429, "demasiadas_peticiones", "demasiados intentos de emparejamiento", True, ra or ra2)
            b = self.json_cuerpo(raw)
            if not isinstance(b, dict) or set(b) - {"codigo", "alias_dispositivo"} or not re.fullmatch(r"\d{6}", str(b.get("codigo", ""))) or not isinstance(b.get("alias_dispositivo", ""), str):
                raise Err(400, "cuerpo_invalido", "petición de emparejamiento no válida")
            r = st.canjear(b["codigo"], (b.get("alias_dispositivo") or "")[:60])
            if not r:
                raise Err(403, "codigo_emparejar_invalido", "código no válido o caducado")
            log.info("dispositivo emparejado %s", r[0])
            self.responder(200, {"id_dispositivo": r[0], "token_dispositivo": r[1], "base": cfg["base_publica"]})

        def eventos(self, publica, raw):
            principal, dev = self.autenticar("POST", publica, raw, "dispositivo")
            sobre = self.json_cuerpo(raw)
            self.comprobar_sobre(sobre, "evento", dev)
            cuerpo = sobre["cuerpo"]
            tev = cuerpo.get("tipo_evento")
            if tev not in ESQUEMAS_TIPOS_EVENTO:
                raise Err(400, "tipo_no_permitido", "tipo de evento no permitido")
            if claves_prohibidas(cuerpo):
                raise Err(400, "cuerpo_invalido", "el evento lleva un campo prohibido (ubicación)")
            if validar(cuerpo, ESQUEMAS["evento"]):
                raise Err(400, "cuerpo_invalido", "cuerpo de evento no válido")
            if (tev == "accion_resultado" and not UUID_RE.match(cuerpo["id_accion"])) or (tev == "accion_resultado" and "marca_tiempo_ejecucion" in cuerpo and not ISO_RE.match(cuerpo["marca_tiempo_ejecucion"])):
                raise Err(400, "cuerpo_invalido", "accion_resultado no válido")
            h = sha(raw)
            previa = st.idem(dev, sobre["id_idempotencia"], h)
            if previa:
                return self.responder(202, json.loads(previa))
            resp = {"aceptado": True, "id_mensaje": sobre["id_mensaje"], "id_idempotencia": sobre["id_idempotencia"], "cursor_recomendado": self.cursor_de(dev)}
            st.guardar_idem(dev, sobre["id_idempotencia"], h, json.dumps(resp))
            if tev == "voice_answer" and not st.pregunta_abierta(dev, cuerpo["id_pregunta"]):
                log.info("voice_answer descartado (sin pregunta abierta) dev=%s", dev)
                return self.responder(202, resp)
            log.info("evento %s dev=%s id=%s", tev, dev, sobre["id_mensaje"])
            texto = json.dumps(sobre, ensure_ascii=False)
            est.entregar_bot(st.encolar_evento(dev, texto), texto)
            self.responder(202, resp)

        def cursor_de(self, dev):
            with st.lock:
                r = st.db.execute("SELECT COALESCE(MAX(seq),0) m FROM actions WHERE device=?", (dev,)).fetchone()
            return f"cur_{r['m']:06d}"

        def get_acciones(self, publica, query):
            principal, dev = self.autenticar("GET", publica, b"", "dispositivo")
            q = parse_qs(query)
            desde_s = (q.get("desde", ["0"])[0] or "0")
            m = re.fullmatch(r"(?:cur_)?(\d{1,12})", desde_s)
            if not m:
                raise Err(400, "cuerpo_invalido", "cursor no válido")
            desde = int(m.group(1))
            try:
                espera = max(0, min(25, int(q.get("timeout", ["0"])[0] or 0)))
            except ValueError:
                raise Err(400, "cuerpo_invalido", "timeout no válido")
            rows, mas = st.acciones(dev, desde)
            if not rows and espera:
                st.esperar(dev, desde, espera)
                rows, mas = st.acciones(dev, desde)
            cur = rows[-1]["seq"] if rows else desde
            self.responder(200, {"items": [json.loads(r["body"]) for r in rows], "cursor": f"cur_{cur:06d}", "mas": mas})

        def ack(self, publica, raw):
            principal, dev = self.autenticar("POST", publica, raw, "dispositivo")
            b = self.json_cuerpo(raw)
            if validar(b, ESQUEMAS["ack"]) or any(not UUID_RE.match(i) for i in b.get("ids_acciones", [])):
                raise Err(400, "cuerpo_invalido", "ack no válido")
            st.confirmar(dev, b.get("ids_acciones", []))
            self.responder(200, {"ok": True})

        # ---- bot
        def post_acciones(self, publica, raw):
            self.autenticar("POST", publica, raw, "bot")
            sobre = self.json_cuerpo(raw)
            self.comprobar_sobre(sobre, "acciones", None)
            cuerpo = sobre["cuerpo"]
            lista = cuerpo.get("acciones") if isinstance(cuerpo, dict) else None
            if not isinstance(lista, list) or not lista:
                raise Err(400, "cuerpo_invalido", "faltan acciones")
            for a in lista:
                if not isinstance(a, dict) or a.get("tipo_accion") not in ESQUEMAS_TIPOS_ACCION:
                    raise Err(400, "tipo_no_permitido", "tipo de acción no permitido")
                if not UUID_RE.match(str(a.get("id_accion", ""))):
                    raise Err(400, "cuerpo_invalido", "id_accion no es un UUID")
            if validar(cuerpo, ESQUEMAS["respuesta"]):
                raise Err(400, "cuerpo_invalido", "acciones no válidas")
            dev = sobre["id_dispositivo"]
            d = st.dispositivo(dev)
            if not d or d["revocado"]:
                raise Err(403, "dispositivo_desconocido", "dispositivo desconocido o revocado")
            h = sha(raw)
            previa = st.idem("bot", sobre["id_idempotencia"], h)
            if previa:
                return self.responder(202, json.loads(previa))
            seq = st.encolar_accion(dev, sobre)
            resp = {"aceptado": True, "id_mensaje": sobre["id_mensaje"], "id_idempotencia": sobre["id_idempotencia"], "cursor_recomendado": f"cur_{seq:06d}"}
            st.guardar_idem("bot", sobre["id_idempotencia"], h, json.dumps(resp))
            log.info("acciones encoladas dev=%s n=%d", dev, len(lista))
            self.responder(202, resp)

        def ack_pendientes(self, publica, raw):
            self.autenticar("POST", publica, raw, "bot")
            b = self.json_cuerpo(raw)
            if not isinstance(b, dict) or set(b) - {"ids", "ids_eventos"}:
                raise Err(400, "cuerpo_invalido", "ack de pendientes no válido")
            ids = b.get("ids") or b.get("ids_eventos") or []
            if not isinstance(ids, list) or any(not isinstance(i, int) and not (isinstance(i, str) and str(i).isdigit()) for i in ids):
                raise Err(400, "cuerpo_invalido", "ids no válidos")
            st.ack_eventos(ids)
            self.responder(200, {"ok": True})

        def solicitar(self, publica, raw):
            self.autenticar("POST", publica, raw, "bot")
            codigo, exp = st.nuevo_codigo()
            self.responder(200, {"codigo": codigo, "expira_en": datetime.fromtimestamp(exp, timezone.utc).astimezone().replace(microsecond=0).isoformat(), "ttl_s": CODIGO_TTL,
                                 "qr_carga": {"protocolo": PROTOCOLO, "base": cfg["base_publica"], "codigo": codigo}})

        def revocar(self, publica, raw, dev):
            self.autenticar("POST", publica, raw, "bot")
            if not st.revocar(dev):
                raise Err(403, "dispositivo_desconocido", "dispositivo desconocido o ya revocado")
            log.info("dispositivo revocado %s", dev)
            self.responder(200, {"ok": True})

        # ---- v2: cuentas familiares y chat (fuera del sobre acompanante.v1) ----
        def _cuerpo_json(self, raw):
            b = self.json_cuerpo(raw)
            if not isinstance(b, dict):
                raise Err(400, "cuerpo_invalido", "el cuerpo no es un objeto")
            return b

        def _sesion(self):
            tok = self.headers.get("X-Acompanante-Sesion", "").strip()
            if not tok.startswith("ses_") and SB_JWT_RE.match(tok):
                sb = supabase_usuario(tok)
                if not sb:
                    raise Err(401, "sesion_no_valida", "la sesión caducó; inicia sesión de nuevo")
                self._sb_usuario = sb[1]
                return tok, sb[0]
            if not tok.startswith("ses_") or len(tok) < 20:
                raise Err(401, "sesion_no_valida", "inicia sesión")
            s = v2.sesion(tok)
            if not s:
                raise Err(401, "sesion_no_valida", "la sesión caducó; inicia sesión de nuevo")
            return tok, s["cuenta"]

        def _freno(self, clave, maximo, ventana):
            ok, ra = est.lim.permitir(clave, maximo, ventana)
            if not ok:
                raise Err(429, "demasiadas_peticiones", "demasiados intentos, espera un poco", True, ra)

        def _respuesta_sesion(self, cid, device, larga, status=200):
            c = v2.cuenta(cid)
            tok, exp = v2.nueva_sesion(cid, device, larga)
            self.responder(status, {"id_cuenta": cid, "usuario": c["usuario"], "nombre": c["nombre"] or c["usuario"], "token_sesion": tok,
                                    "expira": datetime.fromtimestamp(exp, timezone.utc).astimezone().replace(microsecond=0).isoformat(),
                                    "mantener_sesion": bool(larga)})

        def registro(self, publica, raw):
            _, dev = self.autenticar("POST", publica, raw, "dispositivo")
            self._freno("reg:" + self.ip(), 30, 3600)
            b = self._cuerpo_json(raw)
            if set(b) - {"usuario", "password", "nombre", "codigo_familia", "mantener_sesion"}:
                raise Err(400, "cuerpo_invalido", "registro no válido")
            usuario = str(b.get("usuario", "")).strip().lower()
            pw = b.get("password"); cod = str(b.get("codigo_familia", ""))
            nombre = str(b.get("nombre") or usuario)[:40]
            if not USUARIO_RE.match(usuario):
                raise Err(400, "usuario_invalido", "usuario: 3 a 32 letras minúsculas, números, punto, guion o guion bajo")
            if not isinstance(pw, str) or not (PASS_MIN <= len(pw) <= PASS_MAX):
                raise Err(400, "password_invalida", f"la contraseña debe tener entre {PASS_MIN} y {PASS_MAX} caracteres")
            if not cod or not v2.invitacion_valida(cod):
                raise Err(403, "invitacion_invalida", "código de familia no válido o caducado")
            if not cofre.ok:
                raise Err(503, "sin_cifrado", "cifrado no disponible en el servidor", True)
            h = hash_password(pw)
            if not v2.gastar_invitacion(cod):
                raise Err(403, "invitacion_invalida", "código de familia no válido o caducado")
            cid = v2.crear_cuenta(usuario, nombre, h)
            log.info("cuenta creada %s dev=%s", cid, dev)
            self._respuesta_sesion(cid, dev, bool(b.get("mantener_sesion")), 201)

        def login(self, publica, raw):
            _, dev = self.autenticar("POST", publica, raw, "dispositivo")
            self._freno("login:" + self.ip(), 20, 600)
            b = self._cuerpo_json(raw)
            if set(b) - {"usuario", "password", "mantener_sesion"}:
                raise Err(400, "cuerpo_invalido", "login no válido")
            usuario = str(b.get("usuario", "")).strip().lower()
            pw = b.get("password")
            if not isinstance(pw, str) or len(pw) > PASS_MAX:
                raise Err(401, "credenciales_invalidas", "usuario o contraseña incorrectos")
            c = v2.cuenta_por_usuario(usuario)
            if c and c["bloqueo_hasta"] and c["bloqueo_hasta"] > time.time():
                raise Err(429, "cuenta_bloqueada", "demasiados intentos fallidos; espera 15 minutos", True, int(c["bloqueo_hasta"] - time.time()) + 1)
            ok = verificar_password(pw, c["pass_hash"] if c else _dummy_hash())
            if not c or not ok:
                if c:
                    v2.fallo_login(c["id"])
                raise Err(401, "credenciales_invalidas", "usuario o contraseña incorrectos")
            v2.ok_login(c["id"])
            log.info("login %s dev=%s", c["id"], dev)
            self._respuesta_sesion(c["id"], dev, bool(b.get("mantener_sesion")))

        def salir(self, publica, raw):
            self.autenticar("POST", publica, raw, "dispositivo")
            tok = self.headers.get("X-Acompanante-Sesion", "").strip()
            if tok:
                v2.cerrar_sesion(tok)
            self.responder(200, {"ok": True})

        def yo(self, publica, raw):
            self.autenticar("GET", publica, raw, "dispositivo")
            _, cid = self._sesion()
            c = v2.cuenta(cid)
            self.responder(200, {"id_cuenta": cid, "usuario": c["usuario"], "nombre": c["nombre"] or c["usuario"]})

        def datos_get(self, publica, raw):
            self.autenticar("GET", publica, raw, "dispositivo")
            _, cid = self._sesion()
            d, ver = v2.leer_datos(cid, cofre)
            self.responder(200, {"version": ver, "datos": d})

        def datos_put(self, publica, raw):
            self.autenticar("POST", publica, raw, "dispositivo")
            _, cid = self._sesion()
            if len(raw) > MAX_DATOS:
                raise Err(400, "cuerpo_invalido", "datos demasiado grandes")
            b = self._cuerpo_json(raw)
            if set(b) - {"version", "datos"} or not isinstance(b.get("datos"), dict):
                raise Err(400, "cuerpo_invalido", "datos no válidos")
            validar_datos_cuenta(b["datos"])
            ver = b.get("version")
            if ver is not None and not (isinstance(ver, int) and ver >= 0):
                raise Err(400, "cuerpo_invalido", "versión no válida")
            nueva = v2.guardar_datos(cid, b["datos"], ver, cofre)
            self.responder(200, {"version": nueva})

        def chat_post(self, publica, raw):
            _, dev = self.autenticar("POST", publica, raw, "dispositivo")
            _, cid = self._sesion()
            self._freno("chat:" + cid, 30, 60)
            b = self._cuerpo_json(raw)
            if set(b) - {"tipo", "texto", "id_cliente", "sitios", "decision"}:
                raise Err(400, "cuerpo_invalido", "mensaje no válido")
            tipo = b.get("tipo", "mensaje")
            if tipo not in ("mensaje", "decision"):
                raise Err(400, "cuerpo_invalido", "tipo no válido")
            texto = b.get("texto", "")
            if not isinstance(texto, str) or len(texto) > MAX_CHAT_TEXTO or (tipo == "mensaje" and not texto.strip()):
                raise Err(400, "cuerpo_invalido", "texto no válido")
            if claves_prohibidas(b):
                raise Err(400, "cuerpo_invalido", "el mensaje lleva un campo prohibido (ubicación)")
            msg = {"tipo": tipo, "texto": texto.strip()}
            sitios = b.get("sitios")
            if sitios is not None:
                if not isinstance(sitios, list) or len(sitios) > 100 or any(not isinstance(x, dict) or set(x) - {"id", "nombre"} for x in sitios):
                    raise Err(400, "cuerpo_invalido", "sitios no válidos")
                msg["sitios"] = [{"id": str(x.get("id", ""))[:64], "nombre": str(x.get("nombre", ""))[:120]} for x in sitios]
            if tipo == "decision":
                d = b.get("decision")
                if not isinstance(d, dict) or set(d) - {"id_propuesta", "aceptada", "texto", "sitio_id", "sitio_nombre"} or not isinstance(d.get("aceptada"), bool):
                    raise Err(400, "cuerpo_invalido", "decisión no válida")
                msg["decision"] = {k: (v if isinstance(v, bool) else str(v)[:500]) for k, v in d.items()}
            cli = b.get("id_cliente")
            if cli is not None and (not isinstance(cli, str) or len(cli) > 64):
                raise Err(400, "cuerpo_invalido", "id_cliente no válido")
            if tipo == "mensaje" and fuera_de_tema(texto):
                # No llega al bot: se responde aquí con la negativa fija y se guarda solo esa respuesta.
                v2.chat_add(cid, None, "bot", {"tipo": "respuesta", "texto": RECHAZO_FUERA_DE_TEMA, "propuestas": [], "fuera_de_tema": True}, cofre)
                log.info("chat filtro tema %s", cid)
                self.responder(200, {"aceptado": False, "fuera_de_tema": True, "respuesta": RECHAZO_FUERA_DE_TEMA})
                return
            seq, nuevo = v2.chat_add(cid, dev, "app", msg, cofre, cli)
            log.info("chat app->bot %s seq=%s tipo=%s", cid, seq, tipo)
            self.responder(202, {"aceptado": True, "seq": seq, "duplicado": not nuevo})

        def chat_get(self, publica, query):
            self.autenticar("GET", publica, b"", "dispositivo")
            _, cid = self._sesion()
            q = parse_qs(query)
            try:
                desde = max(0, int(q.get("desde", ["0"])[0] or 0))
            except ValueError:
                raise Err(400, "cuerpo_invalido", "cursor no válido")
            items = v2.chat_desde(cid, desde, cofre)
            self.responder(200, {"items": items, "cursor": items[-1]["seq"] if items else desde})

        def bot_chat_pendientes(self, publica, raw):
            self.autenticar("GET", publica, raw, "bot")
            self.responder(200, {"items": v2.chat_pendientes_bot(cofre)})

        def bot_chat_ack(self, publica, raw):
            self.autenticar("POST", publica, raw, "bot")
            b = self._cuerpo_json(raw)
            ids = b.get("seqs") or []
            if set(b) - {"seqs"} or not isinstance(ids, list) or any(not isinstance(i, int) for i in ids):
                raise Err(400, "cuerpo_invalido", "seqs no válidos")
            v2.chat_ack_bot(ids)
            self.responder(200, {"ok": True})

        def bot_chat_post(self, publica, raw):
            self.autenticar("POST", publica, raw, "bot")
            b = self._cuerpo_json(raw)
            if set(b) - {"id_cuenta", "usuario", "texto", "propuestas", "en_respuesta_a"}:
                raise Err(400, "cuerpo_invalido", "respuesta no válida")
            cid = b.get("id_cuenta")
            if not cid and b.get("usuario"):
                c = v2.cuenta_por_usuario(str(b["usuario"]).strip().lower())
                cid = c["id"] if c else None
            if not cid or not (CUENTA_RE.match(str(cid)) or SB_UUID_RE.match(str(cid))) or (CUENTA_RE.match(str(cid)) and not v2.cuenta(cid)):
                raise Err(404, "cuenta_desconocida", "cuenta desconocida")
            texto = b.get("texto", "")
            props = validar_propuestas(b.get("propuestas"))
            if not isinstance(texto, str) or len(texto) > MAX_CHAT_TEXTO or (not texto.strip() and not props):
                raise Err(400, "cuerpo_invalido", "texto no válido")
            if claves_prohibidas(b):
                raise Err(400, "cuerpo_invalido", "la respuesta lleva un campo prohibido (ubicación)")
            msg = {"tipo": "respuesta", "texto": texto.strip(), "propuestas": props}
            if isinstance(b.get("en_respuesta_a"), int):
                msg["en_respuesta_a"] = b["en_respuesta_a"]
            seq, _ = v2.chat_add(cid, None, "bot", msg, cofre)
            log.info("chat bot->app %s seq=%s propuestas=%d", cid, seq, len(props))
            self.responder(202, {"aceptado": True, "seq": seq})


        def do_GET(self): self.dispatch("GET")
        def do_POST(self): self.dispatch("POST")
        def do_PUT(self): self.responder(405, {"codigo": "cuerpo_invalido", "mensaje": "método no permitido", "reintentable": False})
        do_DELETE = do_PATCH = do_PUT

    return H


def _tipos(esq):
    out = set()
    for s in esq["oneOf"]:
        out.add(s["properties"].get("tipo_evento", s["properties"].get("tipo_accion"))["const"])
    return out


ESQUEMAS_TIPOS_EVENTO = _tipos(ESQUEMAS["evento"])
ESQUEMAS_TIPOS_ACCION = _tipos(ESQUEMAS["accion"])


def cargar_cfg():
    tok = os.environ.get("RELAY_BOT_TOKEN", "")
    f = os.environ.get("RELAY_BOT_TOKEN_FILE")
    if f and not tok:
        tok = open(f).read().strip()
    g = os.environ.get
    return {"host": g("RELAY_HOST", "127.0.0.1"), "port": int(g("RELAY_PORT", "8790")), "data": g("RELAY_DATA_DIR", "./data"), "bot_token": tok,
            "bot_url": g("RELAY_BOT_URL", ""), "bot_url_token": g("RELAY_BOT_URL_TOKEN", ""), "prefix": g("RELAY_PREFIX", "/acompanante").rstrip("/"),
            "base_publica": g("RELAY_PUBLIC_BASE", BASE_PUBLICA), "trust_proxy": g("RELAY_TRUST_PROXY", "1") == "1",
            "rate_token": int(g("RELAY_RATE_TOKEN", "120")), "rate_ip": int(g("RELAY_RATE_IP", "300")), "rate_pair_ip": int(g("RELAY_RATE_PAIR_IP", "5")),
            "rate_pair_global": int(g("RELAY_RATE_PAIR_GLOBAL", "20")), "max_fallos_ip": int(g("RELAY_MAX_FALLOS_IP", "30"))}


def crear_servidor(cfg) -> ThreadingHTTPServer:
    if len(cfg["bot_token"]) < 24:
        sys.exit("RELAY_BOT_TOKEN ausente o demasiado corto (mín. 24). Genera uno con --gen-bot-token")
    if cfg["host"] not in ("127.0.0.1", "::1") and os.environ.get("RELAY_ALLOW_PLAIN") != "1":
        sys.exit("El relé solo habla HTTP en loopback; TLS lo termina Caddy. (RELAY_ALLOW_PLAIN=1 para saltarlo)")
    if cfg.get("bot_url") and not webhook_url_ok(cfg["bot_url"]) and not cfg.get("webhook_fn"):
        sys.exit("RELAY_BOT_URL debe ser HTTPS (o HTTP en loopback)")
    os.makedirs(cfg["data"], mode=0o700, exist_ok=True)
    try:
        os.chmod(cfg["data"], 0o700)
    except OSError:
        pass
    est = Estado(cfg)
    try:
        os.chmod(os.path.join(cfg["data"], "relay.db"), 0o600)
    except OSError:
        pass
    srv = ThreadingHTTPServer((cfg["host"], cfg["port"]), handler(est))
    srv.daemon_threads = True
    srv.estado = est
    def barrer():
        while True:
            est.store.limpiar(); est.v2.limpiar(); time.sleep(3600)
    threading.Thread(target=barrer, daemon=True).start()
    return srv


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--gen-bot-token", action="store_true", help="imprime un token de bot aleatorio (NO lo pegues en ningún chat)")
    ap.add_argument("--nuevo-codigo", action="store_true", help="imprime un código de emparejamiento (10 min) sin pasar por el bot")
    ap.add_argument("--nuevo-codigo-familia", action="store_true", help="imprime un código de invitación familiar para registrar cuentas (7 días, 10 usos)")
    a = ap.parse_args()
    if a.gen_bot_token:
        print(secrets.token_urlsafe(36)); return
    logging.basicConfig(level=os.environ.get("RELAY_LOG_LEVEL", "INFO"), format="%(asctime)s %(message)s")
    cfg = cargar_cfg()
    if a.nuevo_codigo_familia:
        os.makedirs(cfg["data"], mode=0o700, exist_ok=True)
        st = Store(os.path.join(cfg["data"], "relay.db")); v = StoreV2(st); v.init()
        print(v.nueva_invitacion()); return
    if a.nuevo_codigo:
        os.makedirs(cfg["data"], mode=0o700, exist_ok=True)
        print(Store(os.path.join(cfg["data"], "relay.db")).nuevo_codigo()[0]); return
    srv = crear_servidor(cfg)
    log.info("relé %s (protocolo %s %s) en %s:%s", VERSION, PROTOCOLO, VERSION_DOC, cfg["host"], cfg["port"])
    srv.serve_forever()


if __name__ == "__main__":
    main()
