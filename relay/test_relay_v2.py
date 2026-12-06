#!/usr/bin/env python3
"""Pruebas de las rutas v2 del relé: cuentas familiares, datos por cuenta y chat con el bot."""
import json, os, sqlite3, time, unittest
import relay
from test_relay import Base


class TestV2(Base):
    def setUp(self):
        self.cli, _ = self.emparejar()
        self.inv = self.srv.estado.v2.nueva_invitacion()

    def ses(self, tok): return {"X-Acompanante-Sesion": tok}

    def registrar(self, usuario, pw="contraseña-larga", inv=None, **kw):
        return self.cli.req("POST", "/v2/cuentas/registro", {"usuario": usuario, "password": pw, "codigo_familia": inv or self.inv, **kw})

    def test_registro_login_y_sesion(self):
        st, j, _ = self.registrar("mama", nombre="Mamá", mantener_sesion=True)
        self.assertEqual(st, 201, j)
        self.assertTrue(j["id_cuenta"].startswith("cta_")); self.assertTrue(j["token_sesion"].startswith("ses_"))
        st, j2, _ = self.cli.req("POST", "/v2/cuentas/login", {"usuario": "MAMA", "password": "contraseña-larga"})
        self.assertEqual(st, 200, j2); self.assertEqual(j2["id_cuenta"], j["id_cuenta"])
        st, j3, _ = self.cli.req("GET", "/v2/cuentas/yo", extra=self.ses(j2["token_sesion"]))
        self.assertEqual(st, 200); self.assertEqual(j3["usuario"], "mama")
        st, _, _ = self.cli.req("POST", "/v2/cuentas/salir", {}, extra=self.ses(j2["token_sesion"]))
        self.assertEqual(st, 200)
        st, _, _ = self.cli.req("GET", "/v2/cuentas/yo", extra=self.ses(j2["token_sesion"]))
        self.assertEqual(st, 401)

    def test_registro_exige_invitacion_y_dispositivo(self):
        st, j, _ = self.registrar("tio", inv="XXXX-YYYY")
        self.assertEqual(st, 403); self.assertEqual(j["codigo"], "invitacion_invalida")
        st, j, _ = self.cli.req("POST", "/v2/cuentas/registro", {"usuario": "tio", "password": "contraseña-larga", "codigo_familia": self.inv}, sin_firma=True)
        self.assertEqual(st, 401)
        st, j, _ = self.registrar("tio", pw="corta")
        self.assertEqual(st, 400)

    def test_usuario_duplicado_y_password_mal(self):
        self.assertEqual(self.registrar("papa")[0], 201)
        st, j, _ = self.registrar("papa")
        self.assertEqual(st, 409)
        st, j, _ = self.cli.req("POST", "/v2/cuentas/login", {"usuario": "papa", "password": "otra-contraseña"})
        self.assertEqual(st, 401)
        st, j, _ = self.cli.req("POST", "/v2/cuentas/login", {"usuario": "nadie", "password": "otra-contraseña"})
        self.assertEqual(st, 401)

    def test_password_y_chat_cifrados_en_disco(self):
        st, j, _ = self.registrar("hermana")
        tok = j["token_sesion"]; cid = j["id_cuenta"]
        self.cli.req("POST", "/v2/chat", {"texto": "secreto de la hermana"}, extra=self.ses(tok))
        db = os.path.join(self.tmp.name, "relay.db")
        raw = b"".join(open(os.path.join(self.tmp.name, f), "rb").read() for f in os.listdir(self.tmp.name) if f.startswith("relay.db"))
        self.assertNotIn("secreto de la hermana".encode(), raw)
        self.assertNotIn(b"contrase\xc3\xb1a-larga", raw)
        h = sqlite3.connect(db).execute("SELECT pass_hash FROM cuentas WHERE id=?", (cid,)).fetchone()[0]
        self.assertTrue(h.startswith("scrypt$"))
        self.assertEqual(oct(os.stat(os.path.join(self.tmp.name, "datos-clave")).st_mode & 0o777), "0o600")

    def test_chat_ida_y_vuelta(self):
        _, a, _ = self.registrar("ana")
        _, b, _ = self.registrar("beto")
        st, j, _ = self.cli.req("POST", "/v2/chat", {"texto": "Cuando vaya a casa de papá recuérdame las gafas", "id_cliente": "c1",
                                                     "sitios": [{"id": "sit_papa", "nombre": "Casa de papá"}]}, extra=self.ses(a["token_sesion"]))
        self.assertEqual(st, 202, j); seq = j["seq"]
        st, j, _ = self.cli.req("POST", "/v2/chat", {"texto": "otra vez", "id_cliente": "c1"}, extra=self.ses(a["token_sesion"]))
        self.assertTrue(j["duplicado"])
        st, p, _ = self.bot.req("GET", "/v2/bot/chat/pendientes")
        self.assertEqual(st, 200)
        mios = [x for x in p["items"] if x["id_cuenta"] == a["id_cuenta"]]
        self.assertEqual(len(mios), 1); self.assertEqual(mios[0]["usuario"], "ana"); self.assertIn("sitios", mios[0])
        st, _, _ = self.bot.req("POST", "/v2/bot/chat/pendientes/ack", {"seqs": [seq]})
        self.assertEqual(st, 200)
        st, p, _ = self.bot.req("GET", "/v2/bot/chat/pendientes")
        self.assertFalse([x for x in p["items"] if x["seq"] == seq])
        st, r, _ = self.bot.req("POST", "/v2/bot/chat", {"id_cuenta": a["id_cuenta"], "texto": "Te propongo esta tarea:", "en_respuesta_a": seq,
                                                        "propuestas": [{"texto": "Llevar las gafas a papá", "sitio_id": "sit_papa", "sitio_nombre": "Casa de papá"}]})
        self.assertEqual(st, 202, r)
        st, g, _ = self.cli.req("GET", "/v2/chat?desde=0", extra=self.ses(a["token_sesion"]))
        self.assertEqual(st, 200)
        self.assertEqual([x["origen"] for x in g["items"]], ["app", "bot"])
        self.assertEqual(g["items"][1]["propuestas"][0]["texto"], "Llevar las gafas a papá")
        # beto no ve el chat de ana
        st, g2, _ = self.cli.req("GET", "/v2/chat?desde=0", extra=self.ses(b["token_sesion"]))
        self.assertEqual(g2["items"], [])
        # decisión sobre la propuesta
        pid = g["items"][1]["propuestas"][0]["id"]
        st, _, _ = self.cli.req("POST", "/v2/chat", {"tipo": "decision", "decision": {"id_propuesta": pid, "aceptada": True}}, extra=self.ses(a["token_sesion"]))
        self.assertEqual(st, 202)

    def test_chat_sin_sesion_y_replay_y_coordenadas(self):
        _, a, _ = self.registrar("carla")
        st, _, _ = self.cli.req("POST", "/v2/chat", {"texto": "hola"})
        self.assertEqual(st, 401)
        st, j, _ = self.cli.req("POST", "/v2/chat", {"texto": "hola", "lat": 1}, extra=self.ses(a["token_sesion"]))
        self.assertEqual(st, 400)
        # el token de dispositivo no sirve para leer pendientes del bot
        st, _, _ = self.cli.req("GET", "/v2/bot/chat/pendientes")
        self.assertEqual(st, 401)
        # nonce repetido
        n = "a" * 32
        self.cli.req("GET", "/v2/chat?desde=0", extra=self.ses(a["token_sesion"]), nonce_=n)
        st, j, _ = self.cli.req("GET", "/v2/chat?desde=0", extra=self.ses(a["token_sesion"]), nonce_=n)
        self.assertEqual(st, 401)

    def test_datos_por_cuenta(self):
        _, a, _ = self.registrar("dani")
        _, b, _ = self.registrar("elena")
        st, j, _ = self.cli.req("GET", "/v2/datos", extra=self.ses(a["token_sesion"]))
        self.assertEqual((st, j["version"]), (200, 0))
        datos = {"tareas": [{"id": "t1", "texto": "Comprar pan", "sitio_id": "sit_super", "estado": "pendiente"}],
                 "sitios": [{"id": "sit_super", "nombre": "Súper", "radio_m": 300}]}
        st, j, _ = self.cli.req("POST", "/v2/datos", {"version": 0, "datos": datos}, extra=self.ses(a["token_sesion"]))
        self.assertEqual((st, j["version"]), (200, 1))
        st, j, _ = self.cli.req("POST", "/v2/datos", {"version": 0, "datos": datos}, extra=self.ses(a["token_sesion"]))
        self.assertEqual(st, 409)
        st, j, _ = self.cli.req("GET", "/v2/datos", extra=self.ses(a["token_sesion"]))
        self.assertEqual(j["datos"], datos)
        st, j, _ = self.cli.req("GET", "/v2/datos", extra=self.ses(b["token_sesion"]))
        self.assertEqual(j["datos"], {"tareas": [], "sitios": []})
        st, j, _ = self.cli.req("POST", "/v2/datos", {"datos": {"sitios": [{"id": "s", "nombre": "x", "lat": 40.0}]}}, extra=self.ses(a["token_sesion"]))
        self.assertEqual(st, 400)


if __name__ == "__main__":
    unittest.main()
