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

VERSION = "0.4.0"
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


class Estado:
    def __init__(self, cfg):
        self.cfg = cfg
        self.store = Store(os.path.join(cfg["data"], "relay.db"))
        self.bot_hash = sha(cfg["bot_token"])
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
            est.store.limpiar(); time.sleep(3600)
    threading.Thread(target=barrer, daemon=True).start()
    return srv


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--gen-bot-token", action="store_true", help="imprime un token de bot aleatorio (NO lo pegues en ningún chat)")
    ap.add_argument("--nuevo-codigo", action="store_true", help="imprime un código de emparejamiento (10 min) sin pasar por el bot")
    a = ap.parse_args()
    if a.gen_bot_token:
        print(secrets.token_urlsafe(36)); return
    logging.basicConfig(level=os.environ.get("RELAY_LOG_LEVEL", "INFO"), format="%(asctime)s %(message)s")
    cfg = cargar_cfg()
    if a.nuevo_codigo:
        os.makedirs(cfg["data"], mode=0o700, exist_ok=True)
        print(Store(os.path.join(cfg["data"], "relay.db")).nuevo_codigo()[0]); return
    srv = crear_servidor(cfg)
    log.info("relé %s (protocolo %s %s) en %s:%s", VERSION, PROTOCOLO, VERSION_DOC, cfg["host"], cfg["port"])
    srv.serve_forever()


if __name__ == "__main__":
    main()
