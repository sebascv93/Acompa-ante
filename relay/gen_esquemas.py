#!/usr/bin/env python3
"""Genera esquemas_v1.json: los esquemas de aportes/acompanante con todos los $ref resueltos (para el relé, solo stdlib).
Uso: gen_esquemas.py [dir_schemas] [salida]"""
import json, os, sys
base = sys.argv[1] if len(sys.argv) > 1 else "/workspace/acompanante/aportes/acompanante/schemas"
out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(__file__), "esquemas_v1.json")
cache = {}
def carga(path):
    path = os.path.normpath(path)
    if path not in cache:
        cache[path] = json.load(open(path))
    return cache[path]
def resolver(nodo, archivo):
    if isinstance(nodo, dict):
        if "$ref" in nodo:
            ref = nodo["$ref"]; f, _, ptr = ref.partition("#")
            destino = os.path.join(os.path.dirname(archivo), f) if f else archivo
            d = carga(destino)
            for p in [x for x in ptr.split("/") if x]:
                d = d[p]
            r = resolver(d, destino)
            extra = {k: v for k, v in nodo.items() if k != "$ref"}
            return {**r, **resolver(extra, archivo)} if extra else r
        return {k: resolver(v, archivo) for k, v in nodo.items() if k not in ("$schema", "$id", "title", "description", "$defs", "default", "format")
                or k == "format" and False}
    if isinstance(nodo, list):
        return [resolver(x, archivo) for x in nodo]
    return nodo
res = {}
for nombre, f in [("evento", "evento.schema.json"), ("accion", "accion.schema.json"), ("sobre", "sobre.schema.json"), ("respuesta", "respuesta.schema.json"),
                  ("ack", "http/post_acciones_ack.schema.json")]:
    p = os.path.join(base, f); res[nombre] = resolver(carga(p), p)
json.dump(res, open(out, "w"), ensure_ascii=False, separators=(",", ":"))
print("escrito", out, os.path.getsize(out), "bytes")
