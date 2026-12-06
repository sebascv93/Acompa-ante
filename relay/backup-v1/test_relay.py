#!/usr/bin/env python3
"""Pruebas locales del relé (stdlib + jsonschema opcional para validar contra los esquemas originales).
Todo en directorio temporal. Ejecutar:  /tmp/venv/bin/python -m unittest -v test_relay   (o python3 si no hay jsonschema: se omiten esas pruebas)."""
import glob, http.client, json, logging, os, tempfile, threading, time, unittest, uuid, io
from datetime import datetime, timezone
import relay

try:
    import validar_esquemas as VE
except Exception:  # sin jsonschema
    VE = None

APORTE = "/workspace/acompanante/aportes/acompanante"
APP_EVENTOS = "/workspace/acompanante/app/app/build/eventos_app"
BOT = "bot-token-de-prueba-0123456789abcdef"


def nonce(): return uuid.uuid4().hex


def iso(t=None): return datetime.fromtimestamp(t or time.time(), timezone.utc).astimezone().replace(microsecond=0).isoformat()


class Cli:
    def __init__(self, port, token=None, dev=None, bot=False):
        self.port, self.token, self.dev, self.bot = port, token, dev, bot

    def req(self, metodo, ruta, cuerpo=None, ts=None, nonce_=None, token=None, firmar_ruta=None, extra=None, sin_firma=False, proto=True):
        raw = b"" if cuerpo is None else (cuerpo if isinstance(cuerpo, bytes) else json.dumps(cuerpo).encode())
        token = token or self.token
        ts = str(int(time.time())) if ts is None else str(ts)
        n = nonce_ or nonce()
        pub = firmar_ruta or "/acompanante" + ruta
        h = {"Authorization": f"Bearer {token}", "X-Acompanante-Timestamp": ts, "X-Acompanante-Nonce": n, "Content-Type": "application/json",
             "X-Acompanante-Signature": relay.firmar(token, metodo, pub, ts, n, raw)}
        if proto: h["X-Acompanante-Protocolo"] = "acompanante.v1"
        if not self.bot and self.dev: h["X-Acompanante-Device-Id"] = self.dev
        if sin_firma: h.pop("X-Acompanante-Signature")
        h.update(extra or {})
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=40)
        c.request(metodo, "/acompanante" + ruta if not ruta.startswith("/acompanante") else ruta, body=raw if metodo == "POST" else None, headers=h)
        r = c.getresponse(); data = r.read(); c.close()
        try: j = json.loads(data)
        except Exception: j = None
        return r.status, j, r


def sobre_evento(dev, cuerpo, idem=None, t=None):
    return {"protocolo": "acompanante.v1", "version": "1.1.1", "tipo": "evento", "id_mensaje": str(uuid.uuid4()), "id_correlacion": None,
            "id_idempotencia": idem or "idem_" + uuid.uuid4().hex, "marca_tiempo": iso(t), "zona_horaria": "Europe/Madrid", "id_dispositivo": dev,
            "id_usuario": "sebas", "version_app": "0.1.0", "version_snapshot": 1, "cuerpo": cuerpo}


def sobre_acciones(dev, acciones, corr=None):
    return {"protocolo": "acompanante.v1", "version": "1.1.1", "tipo": "acciones", "id_mensaje": str(uuid.uuid4()), "id_correlacion": corr,
            "id_idempotencia": "idem_" + uuid.uuid4().hex, "marca_tiempo": iso(), "zona_horaria": "Europe/Madrid", "id_dispositivo": dev,
            "id_usuario": "sebas", "cuerpo": {"acciones": acciones, "version_snapshot": 2}}


def avisar(**kw): return {"tipo_accion": "avisar", "id_accion": str(uuid.uuid4()), "texto": "Lleva las gafas a papá", **kw}


class Base(unittest.TestCase):
    cfg_extra = {}

    @classmethod
    def setUpClass(cls):
        logging.disable(logging.NOTSET)
        cls.tmp = tempfile.TemporaryDirectory()
        cls.hooks = []
        cls.logbuf = io.StringIO(); h = logging.StreamHandler(cls.logbuf); relay.log.addHandler(h); relay.log.setLevel(logging.INFO)
        cfg = {"host": "127.0.0.1", "port": 0, "data": cls.tmp.name, "bot_token": BOT, "bot_url": "http://webhook.invalid/x", "bot_url_token": "sec",
               "prefix": "/acompanante", "base_publica": relay.BASE_PUBLICA, "trust_proxy": False, "rate_token": 1000, "rate_ip": 5000,
               "rate_pair_ip": 500, "rate_pair_global": 5000, "max_fallos_ip": 1000, "webhook_fn": lambda u, t, b: cls.hooks.append((u, t, b)) or True}
        cfg.update(cls.cfg_extra)
        cls.srv = relay.crear_servidor(cfg)
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.bot = Cli(cls.port, BOT, bot=True)

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown(); cls.tmp.cleanup()

    def emparejar(self, alias="Móvil de Sebas"):
        s, j, _ = self.bot.req("POST", "/v1/emparejar/solicitar", {})
        self.assertEqual(s, 200, j)
        c = http.client.HTTPConnection("127.0.0.1", self.port); c.request("POST", "/acompanante/v1/emparejar", json.dumps({"codigo": j["codigo"], "alias_dispositivo": alias}), {"Content-Type": "application/json"})
        r = c.getresponse(); d = json.loads(r.read()); self.assertEqual(r.status, 200, d)
        return Cli(self.port, d["token_dispositivo"], d["id_dispositivo"]), d

    def estado(self): return self.srv.estado.store


class TestAlineacionConElProtocolo(Base):
    def test_vector_de_firma_igual_que_kotlin(self):
        self.assertEqual("113e469d8735e3cb43cff57594f017fb9c72a746405fa2b016572c6c2d630ccc",
                         relay.firmar("tok_test_0123456789", "POST", "/acompanante/v1/eventos", "1780000000", "00112233445566778899aabbccddeeff", b'{"a":1}'))

    def test_listas_blancas_igual_que_defs(self):
        d = json.load(open(APORTE + "/schemas/defs.schema.json"))["$defs"]
        self.assertEqual(set(d["tipo_evento"]["enum"]), relay.ESQUEMAS_TIPOS_EVENTO)
        self.assertEqual(set(d["tipo_accion"]["enum"]), relay.ESQUEMAS_TIPOS_ACCION)
        self.assertNotIn("nueva_tarea_por_voz", relay.ESQUEMAS_TIPOS_EVENTO)

    @unittest.skipIf(VE is None, "sin jsonschema")
    def test_mini_validador_coincide_con_jsonschema_en_todos_los_ejemplos(self):
        n = 0
        for f in sorted(glob.glob(APORTE + "/ejemplos/evento_*.json")):
            s = json.load(open(f)); self.assertEqual([], VE.sobre_completo(s), f)
            self.assertEqual([], relay.validar(s, relay.ESQUEMAS["sobre"]), f)
            self.assertEqual([], relay.validar(s["cuerpo"], relay.ESQUEMAS["evento"]), f); n += 1
        for f in sorted(glob.glob(APORTE + "/ejemplos/acciones_*.json")):
            s = json.load(open(f)); self.assertEqual([], VE.sobre_completo(s), f)
            self.assertEqual([], relay.validar(s["cuerpo"], relay.ESQUEMAS["respuesta"]), f); n += 1
        self.assertGreaterEqual(n, 17)

    @unittest.skipIf(VE is None, "sin jsonschema")
    def test_mismos_rechazos_que_jsonschema(self):
        base = json.load(open(APORTE + "/ejemplos/evento_geofence_entrada.json"))["cuerpo"]
        casos = [dict(base, lat=1.0), dict(base, ids_sitios=[]), dict(base, ids_sitios=["casa"]), dict(base, tipo_evento="nueva_tarea_por_voz"),
                 {k: v for k, v in base.items() if k != "en_coche"}, dict(base, confianza=2)]
        for c in casos:
            self.assertTrue(VE.errores("evento.schema.json", c)); self.assertTrue(relay.validar(c, relay.ESQUEMAS["evento"]), c)

    def test_respuestas_http_validan_contra_sus_esquemas(self):
        cli, d = self.emparejar()
        if VE: self.assertEqual([], VE.errores("http/post_emparejar.schema.json", d))
        s, j, _ = cli.req("POST", "/v1/eventos", sobre_evento(cli.dev, {"tipo_evento": "latido", "bateria_pct": 80}))
        self.assertEqual(s, 202)
        if VE: self.assertEqual([], VE.errores("http/post_eventos_202.schema.json", j))
        s, j, _ = cli.req("GET", "/v1/acciones?desde=0&timeout=0")
        self.assertEqual(s, 200)
        if VE: self.assertEqual([], VE.errores("http/get_acciones.schema.json", j))
        s, j, _ = self.bot.req("POST", "/v1/emparejar/solicitar", {})
        if VE: self.assertEqual([], VE.errores("http/post_emparejar_solicitar.schema.json", j))


class TestEventos(Base):
    def setUp(self): self.cli, _ = self.emparejar(); self.hooks.clear()

    def test_ejemplos_oficiales_de_eventos_son_aceptados(self):
        for f in sorted(glob.glob(APORTE + "/ejemplos/evento_*.json")):
            s = json.load(open(f)); s["id_dispositivo"] = self.cli.dev; s["marca_tiempo"] = iso(); s["id_mensaje"] = str(uuid.uuid4())
            s["id_idempotencia"] = "idem_" + uuid.uuid4().hex
            if s["cuerpo"]["tipo_evento"] == "voice_answer":   # necesita una pregunta abierta
                self.estado().db.execute("INSERT OR REPLACE INTO preguntas VALUES(?,?,?)", (self.cli.dev, s["cuerpo"]["id_pregunta"], time.time() + 60))
            st, j, _ = self.cli.req("POST", "/v1/eventos", s)
            self.assertEqual(st, 202, (f, j))

    @unittest.skipIf(VE is None or not os.path.isdir(APP_EVENTOS), "sin jsonschema o sin volcado de la app (gradle testDebugUnitTest)")
    def test_eventos_generados_por_la_app_validan_y_son_aceptados(self):
        fs = sorted(glob.glob(APP_EVENTOS + "/*.json")); self.assertGreaterEqual(len(fs), 12)
        for f in fs:
            s = json.load(open(f)); s["marca_tiempo"] = iso(); s["id_mensaje"] = str(uuid.uuid4()); s["id_idempotencia"] = "idem_" + uuid.uuid4().hex
            # el volcado de gradle tiene una marca antigua; el cuerpo se valida igual
            self.assertEqual([], VE.sobre_completo({**s, "marca_tiempo": s["marca_tiempo"]}), f)
            s["id_dispositivo"] = self.cli.dev
            if s["cuerpo"]["tipo_evento"] == "voice_answer":
                self.estado().db.execute("INSERT OR REPLACE INTO preguntas VALUES(?,?,?)", (self.cli.dev, s["cuerpo"]["id_pregunta"], time.time() + 60))
            st, j, _ = self.cli.req("POST", "/v1/eventos", s)
            self.assertEqual(st, 202, (f, j))

    def test_evento_se_entrega_al_bot_por_webhook_y_se_borra(self):
        st, j, _ = self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, {"tipo_evento": "coche_inicio", "actividad": "IN_VEHICLE"}))
        self.assertEqual(st, 202)
        for _ in range(50):
            if self.hooks and self.estado().contar()["events"] == 0: break
            time.sleep(0.1)
        self.assertEqual(len(self.hooks), 1); self.assertEqual(self.hooks[0][1], "sec")
        self.assertEqual(json.loads(self.hooks[0][2])["cuerpo"]["tipo_evento"], "coche_inicio")
        self.assertEqual(self.estado().contar()["events"], 0)   # borrado al entregarlo
        self.assertNotIn(self.cli.token.encode(), self.hooks[0][2])  # sin el Bearer del dispositivo

    def test_rechaza_coordenadas_tareas_y_tipos_fuera_de_la_lista(self):
        d = self.cli.dev
        casos = [({"tipo_evento": "geofence_entrada", "ids_sitios": ["sit_a"], "en_coche": False, "lat": 40.1}, "cuerpo_invalido"),
                 ({"tipo_evento": "movimiento_iniciado", "actividad": "WALKING", "duracion_movimiento_s": 60, "en_coche": False, "ubicacion": {"x": 1}}, "cuerpo_invalido"),
                 ({"tipo_evento": "nueva_tarea_por_voz", "texto": "ve a por pan"}, "tipo_no_permitido"),
                 ({"tipo_evento": "location", "lat": 1, "lon": 2}, "tipo_no_permitido"),
                 ({"tipo_evento": "respuesta_voz", "texto_transcrito": "a casa"}, "tipo_no_permitido"),
                 ({"tipo_evento": "propuesta_aceptada", "sitio_id": "sit_a", "dia_semana": "MA", "texto": "tarea libre"}, "cuerpo_invalido"),
                 ({"tipo_evento": "propuesta_aceptada", "sitio_id": "sit_a", "dia_semana": "martes"}, "cuerpo_invalido"),
                 ({"tipo_evento": "latido", "bateria_pct": 80, "extra": 1}, "cuerpo_invalido")]
        for c, cod in casos:
            st, j, _ = self.cli.req("POST", "/v1/eventos", sobre_evento(d, c))
            self.assertEqual((st, j["codigo"]), (400, cod), c)
        self.assertEqual(self.estado().contar()["events"], 0)

    def test_voice_answer_sin_pregunta_abierta_se_descarta(self):
        va = {"tipo_evento": "voice_answer", "type": "voice_answer", "id_pregunta": "no-hay", "chosen_id": "sit_a", "how": "alias"}
        st, _, _ = self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, va)); self.assertEqual(st, 202)
        time.sleep(0.3); self.assertEqual(self.hooks, [])

    def test_voice_answer_con_pregunta_del_bot_pasa_una_vez(self):
        pid = str(uuid.uuid4())
        a = {"tipo_accion": "preguntar_por_voz", "id_accion": str(uuid.uuid4()), "id_pregunta": pid, "texto_voz": "¿A cuál vas?",
             "opciones": [{"id": "sit_a", "etiquetas": ["a"]}, {"id": "ninguno", "etiquetas": ["ninguno"]}]}
        st, j, _ = self.bot.req("POST", "/v1/acciones", sobre_acciones(self.cli.dev, [a])); self.assertEqual(st, 202, j)
        va = {"tipo_evento": "voice_answer", "type": "voice_answer", "id_pregunta": pid, "chosen_id": "sit_a", "how": "alias"}
        for esperado in (1, 1):   # la segunda respuesta ya no tiene pregunta abierta
            self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, va)); time.sleep(0.3)
            self.assertEqual(len(self.hooks), esperado)

    def test_idempotencia(self):
        s = sobre_evento(self.cli.dev, {"tipo_evento": "latido", "bateria_pct": 50}, idem="idem_fijo_123456")
        a = self.cli.req("POST", "/v1/eventos", s); b = self.cli.req("POST", "/v1/eventos", s)
        self.assertEqual((a[0], b[0]), (202, 202)); self.assertEqual(a[1], b[1])
        time.sleep(0.3); self.assertEqual(len(self.hooks), 1)
        s2 = dict(s, cuerpo={"tipo_evento": "latido", "bateria_pct": 51}, id_mensaje=str(uuid.uuid4()))
        st, j, _ = self.cli.req("POST", "/v1/eventos", s2); self.assertEqual((st, j["codigo"]), (409, "idempotencia_conflicto"))

    def test_marca_tiempo_y_version(self):
        st, j, _ = self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, {"tipo_evento": "latido", "bateria_pct": 1}, t=time.time() - 3600))
        self.assertEqual((st, j["codigo"]), (401, "timestamp_fuera_de_ventana"))
        s = sobre_evento(self.cli.dev, {"tipo_evento": "latido", "bateria_pct": 1}); s["version"] = "1.0.0"
        st, j, _ = self.cli.req("POST", "/v1/eventos", s); self.assertEqual((st, j["codigo"]), (422, "protocolo_no_soportado"))

    def test_sobre_de_otro_dispositivo(self):
        st, j, _ = self.cli.req("POST", "/v1/eventos", sobre_evento("dev_otro", {"tipo_evento": "latido", "bateria_pct": 1}))
        self.assertEqual(st, 401)


class TestAutenticacion(Base):
    def setUp(self): self.cli, _ = self.emparejar()

    def ev(self): return sobre_evento(self.cli.dev, {"tipo_evento": "latido", "bateria_pct": 9})

    def test_firma_sobre_ruta_publica_con_prefijo(self):
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), firmar_ruta="/v1/eventos")   # firmar sin el prefijo
        self.assertEqual((st, j["codigo"]), (401, "firma_invalida"))
        self.assertEqual(self.cli.req("POST", "/v1/eventos", self.ev())[0], 202)

    def test_query_forma_parte_de_la_firma(self):
        st, j, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0", firmar_ruta="/acompanante/v1/acciones?desde=0")
        self.assertEqual(st, 401)

    def test_cuerpo_alterado(self):
        raw = json.dumps(self.ev()).encode(); n = nonce(); ts = str(int(time.time()))
        h = {"Authorization": f"Bearer {self.cli.token}", "X-Acompanante-Device-Id": self.cli.dev, "X-Acompanante-Protocolo": "acompanante.v1", "X-Acompanante-Timestamp": ts,
             "X-Acompanante-Nonce": n, "X-Acompanante-Signature": relay.firmar(self.cli.token, "POST", "/acompanante/v1/eventos", ts, n, raw)}
        c = http.client.HTTPConnection("127.0.0.1", self.port); c.request("POST", "/acompanante/v1/eventos", raw + b" ", h)
        self.assertEqual(c.getresponse().status, 401)

    def test_timestamp_nonce_token_y_dispositivo(self):
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), ts=int(time.time()) - 400); self.assertEqual((st, j["codigo"]), (401, "timestamp_fuera_de_ventana"))
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), ts=int(time.time()) + 400); self.assertEqual((st, j["codigo"]), (401, "timestamp_fuera_de_ventana"))
        n = nonce(); self.assertEqual(self.cli.req("POST", "/v1/eventos", self.ev(), nonce_=n)[0], 202)
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), nonce_=n); self.assertEqual((st, j["codigo"]), (401, "nonce_reutilizado"))
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), token="x" * 43); self.assertEqual((st, j["codigo"]), (401, "no_autorizado"))
        otro = Cli(self.port, self.cli.token, "dev_inexistente"); st, j, _ = otro.req("POST", "/v1/eventos", self.ev()); self.assertEqual((st, j["codigo"]), (403, "dispositivo_desconocido"))
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), proto=False); self.assertEqual(st, 422)
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev(), sin_firma=True); self.assertEqual(st, 401)

    def test_el_token_de_dispositivo_no_sirve_de_bot_y_al_reves(self):
        a = sobre_acciones(self.cli.dev, [avisar()])
        st, _, _ = Cli(self.port, self.cli.token, bot=True).req("POST", "/v1/acciones", a); self.assertEqual(st, 401)
        st, _, _ = Cli(self.port, BOT, self.cli.dev).req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(st, 401)
        st, _, _ = Cli(self.port, self.cli.token, bot=True).req("POST", "/v1/emparejar/solicitar", {}); self.assertEqual(st, 401)

    def test_revocacion_solo_del_bot(self):
        st, _, _ = self.cli.req("POST", f"/v1/dispositivos/{self.cli.dev}/revocar", {}); self.assertEqual(st, 401)
        st, j, _ = self.bot.req("POST", f"/v1/dispositivos/{self.cli.dev}/revocar", {}); self.assertEqual(st, 200, j)
        st, j, _ = self.cli.req("POST", "/v1/eventos", self.ev()); self.assertEqual((st, j["codigo"]), (401, "dispositivo_revocado"))
        st, j, _ = self.bot.req("POST", f"/v1/dispositivos/{self.cli.dev}/revocar", {}); self.assertEqual(st, 403)

    def test_los_logs_no_llevan_tokens_ni_cuerpos(self):
        self.cli.req("POST", "/v1/eventos", self.ev())
        log = self.logbuf.getvalue()
        self.assertNotIn(self.cli.token, log); self.assertNotIn(BOT, log); self.assertNotIn("bateria_pct", log)


class TestAcciones(Base):
    def setUp(self): self.cli, _ = self.emparejar(); self.cli2, _ = self.emparejar()

    def test_flujo_bot_app_ack_y_borrado(self):
        a = avisar(); st, j, _ = self.bot.req("POST", "/v1/acciones", sobre_acciones(self.cli.dev, [a], corr=str(uuid.uuid4())))
        self.assertEqual(st, 202, j)
        if VE: self.assertEqual([], VE.errores("http/post_eventos_202.schema.json", j))
        st, g, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(st, 200)
        self.assertEqual(len(g["items"]), 1); self.assertEqual(g["items"][0]["cuerpo"]["acciones"][0]["id_accion"], a["id_accion"])
        st, g2, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(len(g2["items"]), 1)   # sin ack se reentrega
        st, _, _ = self.cli.req("POST", "/v1/acciones/ack", {"cursor": g["cursor"], "ids_acciones": [a["id_accion"]]}); self.assertEqual(st, 200)
        st, g3, _ = self.cli.req("GET", f"/v1/acciones?desde={g['cursor']}&timeout=0"); self.assertEqual(g3["items"], [])
        self.assertEqual(self.estado().db.execute("SELECT COUNT(*) FROM actions WHERE device=?", (self.cli.dev,)).fetchone()[0], 0)

    def test_cada_dispositivo_ve_solo_lo_suyo(self):
        self.bot.req("POST", "/v1/acciones", sobre_acciones(self.cli.dev, [avisar()]))
        st, g, _ = self.cli2.req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(g["items"], [])

    def test_ack_parcial_de_un_sobre_con_varias_acciones(self):
        a1, a2 = avisar(), avisar(texto="otra"); self.bot.req("POST", "/v1/acciones", sobre_acciones(self.cli.dev, [a1, a2]))
        self.cli.req("POST", "/v1/acciones/ack", {"cursor": "cur_000001", "ids_acciones": [a1["id_accion"]]})
        _, g, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(len(g["items"]), 1)
        self.cli.req("POST", "/v1/acciones/ack", {"cursor": "cur_000001", "ids_acciones": [a2["id_accion"]]})
        _, g, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(g["items"], [])

    def test_long_poll_se_despierta_con_la_accion(self):
        _, g0, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0"); cur = g0["cursor"]
        threading.Timer(0.6, lambda: self.bot.req("POST", "/v1/acciones", sobre_acciones(self.cli.dev, [avisar()]))).start()
        t = time.time(); st, g, _ = self.cli.req("GET", f"/v1/acciones?desde={cur}&timeout=10")
        self.assertEqual(len(g["items"]), 1); self.assertLess(time.time() - t, 6)

    def test_ejemplos_oficiales_de_acciones_son_aceptados(self):
        for f in sorted(glob.glob(APORTE + "/ejemplos/acciones_*.json")):
            s = json.load(open(f)); s["id_dispositivo"] = self.cli.dev; s["marca_tiempo"] = iso(); s["id_mensaje"] = str(uuid.uuid4()); s["id_idempotencia"] = "idem_" + uuid.uuid4().hex
            st, j, _ = self.bot.req("POST", "/v1/acciones", s); self.assertEqual(st, 202, (f, j))

    def test_validacion_de_acciones_del_bot(self):
        d = self.cli.dev
        wa = {"tipo_accion": "preparar_whatsapp", "id_accion": str(uuid.uuid4()), "texto": "hola"}                      # sin teléfono
        wa2 = dict(wa, telefono="600000000")                                                                         # no E.164
        otra = {"tipo_accion": "ejecutar", "id_accion": str(uuid.uuid4())}
        ok = dict(wa, telefono="+34600000000")
        for a, cod in [(wa, "cuerpo_invalido"), (wa2, "cuerpo_invalido"), (otra, "tipo_no_permitido")]:
            st, j, _ = self.bot.req("POST", "/v1/acciones", sobre_acciones(d, [a])); self.assertEqual((st, j["codigo"]), (400, cod), a)
        self.assertEqual(self.bot.req("POST", "/v1/acciones", sobre_acciones(d, [ok]))[0], 202)
        st, j, _ = self.bot.req("POST", "/v1/acciones", sobre_acciones("dev_desconocido", [avisar()])); self.assertEqual(st, 403)
        sa = sobre_acciones(d, [avisar()]); sa["cuerpo"]["acciones"][0]["id_accion"] = "no-uuid"
        self.assertEqual(self.bot.req("POST", "/v1/acciones", sa)[0], 400)

    def test_cola_de_7_dias(self):
        self.bot.req("POST", "/v1/acciones", sobre_acciones(self.cli.dev, [avisar()]))
        self.estado().db.execute("UPDATE actions SET creado=?", (time.time() - 8 * 86400,)); self.estado().limpiar()
        _, g, _ = self.cli.req("GET", "/v1/acciones?desde=0&timeout=0"); self.assertEqual(g["items"], [])

    def test_sin_ubicaciones_en_el_almacen_de_eventos(self):
        self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, {"tipo_evento": "geofence_entrada", "ids_sitios": ["sit_a"], "en_coche": False}))
        for r in self.estado().db.execute("SELECT body FROM events").fetchall():
            self.assertNotIn('"lat"', r["body"]); self.assertNotIn('"lon"', r["body"])


class TestEmparejamiento(Base):
    def canjear(self, codigo):
        c = http.client.HTTPConnection("127.0.0.1", self.port); c.request("POST", "/acompanante/v1/emparejar", json.dumps({"codigo": codigo}), {"Content-Type": "application/json"})
        r = c.getresponse(); return r.status, json.loads(r.read())

    def test_codigo_de_un_solo_uso_y_caducidad(self):
        _, j, _ = self.bot.req("POST", "/v1/emparejar/solicitar", {})
        if VE: self.assertEqual([], VE.errores("http/post_emparejar_solicitar.schema.json", j))
        self.assertEqual(self.canjear(j["codigo"])[0], 200)
        st, d = self.canjear(j["codigo"]); self.assertEqual((st, d["codigo"]), (403, "codigo_emparejar_invalido"))
        _, j2, _ = self.bot.req("POST", "/v1/emparejar/solicitar", {})
        self.estado().db.execute("UPDATE codes SET expira=?", (time.time() - 1,)); self.assertEqual(self.canjear(j2["codigo"])[0], 403)

    def test_no_se_guarda_el_token_en_claro(self):
        cli, d = self.emparejar()
        h = self.estado().db.execute("SELECT token_hash FROM devices WHERE id=?", (d["id_dispositivo"],)).fetchone()[0]
        self.assertNotEqual(h, d["token_dispositivo"]); self.assertEqual(h, relay.sha(d["token_dispositivo"])); self.assertGreaterEqual(len(d["token_dispositivo"]), 32)

    def test_cuerpo_de_emparejar_estricto(self):
        c = http.client.HTTPConnection("127.0.0.1", self.port); c.request("POST", "/acompanante/v1/emparejar", json.dumps({"codigo": "123456", "token": "x"}), {})
        self.assertEqual(c.getresponse().status, 400)


class TestRateLimitPair(Base):
    cfg_extra = {"rate_pair_ip": 3}

    def test_freno_de_emparejamiento_por_ip(self):
        res = []
        for _ in range(5):
            c = http.client.HTTPConnection("127.0.0.1", self.port); c.request("POST", "/acompanante/v1/emparejar", json.dumps({"codigo": "000000"}), {}); r = c.getresponse(); r.read(); res.append((r.status, r.getheader("Retry-After")))
        self.assertEqual([s for s, _ in res][:3], [403, 403, 403]); self.assertEqual([s for s, _ in res][3:], [429, 429]); self.assertTrue(res[-1][1])

class TestRateLimit(Base):
    cfg_extra = {"rate_token": 8, "rate_ip": 400}

    def test_freno_por_token_con_retry_after(self):
        cli, _ = self.emparejar()
        estados = [cli.req("GET", "/v1/acciones?desde=0&timeout=0") for _ in range(12)]
        self.assertTrue(any(s == 429 for s, _, _ in estados)); r = next(r for s, _, r in estados if s == 429)
        self.assertGreaterEqual(int(r.getheader("Retry-After")), 1)
        self.assertEqual(next(j for s, j, _ in estados if s == 429)["codigo"], "demasiadas_peticiones")

class TestRateLimitFallos(Base):
    cfg_extra = {"max_fallos_ip": 6}

    def test_freno_por_ip_tras_fallos_de_autenticacion(self):
        mal = Cli(self.port, "t" * 43, "dev_x")
        res = [mal.req("GET", "/v1/acciones?desde=0")[0] for _ in range(10)]
        self.assertIn(429, res)



class TestPendientesSinBorrar(Base):
    """M4: GET /v1/bot/pendientes no borra; se confirma con POST /v1/bot/pendientes/ack."""
    cfg_extra = {"bot_url": ""}   # sin webhook: los eventos se quedan en cola

    def setUp(self):
        self.cli, _ = self.emparejar()
        st, j, _ = self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, {"tipo_evento": "latido", "bateria_pct": 40}))
        self.assertEqual(st, 202, j)
        self.assertGreater(self.estado().contar()["events"], 0)

    def test_get_no_borra_y_ack_si(self):
        st, j, _ = self.bot.req("GET", "/v1/bot/pendientes")
        self.assertEqual(st, 200, j)
        self.assertGreaterEqual(len(j["items"]), 1)
        item = j["items"][0]
        self.assertIn("id", item); self.assertIn("sobre", item)
        self.assertEqual(item["sobre"]["cuerpo"]["tipo_evento"], "latido")
        n = self.estado().contar()["events"]
        st, j2, _ = self.bot.req("GET", "/v1/bot/pendientes")
        self.assertEqual(st, 200); self.assertEqual(len(j2["items"]), len(j["items"]))
        self.assertEqual(self.estado().contar()["events"], n)   # no se han borrado
        ids = [it["id"] for it in j["items"]]
        st, a, _ = self.bot.req("POST", "/v1/bot/pendientes/ack", {"ids": ids})
        self.assertEqual(st, 200, a)
        st, j3, _ = self.bot.req("GET", "/v1/bot/pendientes")
        self.assertEqual(j3["items"], [])
        self.assertEqual(self.estado().contar()["events"], 0)

    def test_token_de_dispositivo_no_lee_ni_borra(self):
        st, _, _ = self.cli.req("GET", "/v1/bot/pendientes")
        self.assertEqual(st, 401)
        st, _, _ = self.cli.req("POST", "/v1/bot/pendientes/ack", {"ids": [1]})
        self.assertEqual(st, 401)
        self.assertGreater(self.estado().contar()["events"], 0)

    def test_sin_auth_y_nonce_reutilizado(self):
        st, _, _ = Cli(self.port).req("GET", "/v1/bot/pendientes", token="x"*40, extra={"X-Acompanante-Protocolo": "acompanante.v1"})
        # token inventado, firma incorrecta o 401
        self.assertIn(st, (401, 403))
        n = nonce()
        self.assertEqual(self.bot.req("GET", "/v1/bot/pendientes", nonce_=n)[0], 200)
        st, j, _ = self.bot.req("GET", "/v1/bot/pendientes", nonce_=n)
        self.assertEqual((st, j["codigo"]), (401, "nonce_reutilizado"))

    def test_ack_parcial(self):
        self.cli.req("POST", "/v1/eventos", sobre_evento(self.cli.dev, {"tipo_evento": "latido", "bateria_pct": 11}))
        _, j, _ = self.bot.req("GET", "/v1/bot/pendientes")
        uno = j["items"][0]["id"]
        self.assertEqual(self.bot.req("POST", "/v1/bot/pendientes/ack", {"ids": [uno]})[0], 200)
        _, j2, _ = self.bot.req("GET", "/v1/bot/pendientes")
        self.assertEqual(len(j2["items"]), len(j["items"]) - 1)
        self.assertNotIn(uno, [it["id"] for it in j2["items"]])


class TestArranque(unittest.TestCase):
    def _cfg(self, t, **kw):
        c = {"host": "127.0.0.1", "port": 0, "data": t, "bot_token": "x" * 40, "bot_url": "", "bot_url_token": "", "prefix": "/acompanante", "base_publica": "", "trust_proxy": False}
        c.update(kw); return c

    def test_exige_token_de_bot_y_loopback(self):
        with tempfile.TemporaryDirectory() as t:
            with self.assertRaises(SystemExit): relay.crear_servidor(self._cfg(t, bot_token="corto"))
            with self.assertRaises(SystemExit): relay.crear_servidor(self._cfg(t, host="0.0.0.0"))

    def test_webhook_exige_https(self):
        self.assertFalse(relay.webhook_url_ok("http://ejemplo.test/hook"))
        self.assertTrue(relay.webhook_url_ok("https://ejemplo.test/hook"))
        self.assertTrue(relay.webhook_url_ok("http://127.0.0.1:9/hook"))
        self.assertTrue(relay.webhook_url_ok(""))
        with tempfile.TemporaryDirectory() as t:
            with self.assertRaises(SystemExit): relay.crear_servidor(self._cfg(t, bot_url="http://ejemplo.test/hook"))
            srv = relay.crear_servidor(self._cfg(t, bot_url="https://ejemplo.test/hook"))
            srv.server_close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
