#!/usr/bin/env python3
"""Utilidad de desarrollo (necesita `pip install jsonschema`): valida mensajes contra los esquemas ORIGINALES de aportes/acompanante.
Uso: validar_esquemas.py <evento|acciones|ack|http:<nombre>> archivo.json ..."""
import json, os, sys
from jsonschema import Draft202012Validator
from referencing import Registry, Resource
from referencing.jsonschema import DRAFT202012

BASE = os.environ.get("ACOMP_SCHEMAS", "/workspace/acompanante/aportes/acompanante/schemas")

def registro():
    reg = Registry()
    for raiz, _, fs in os.walk(BASE):
        for f in fs:
            if f.endswith(".json"):
                d = json.load(open(os.path.join(raiz, f)))
                reg = reg.with_resource(d["$id"], Resource.from_contents(d, default_specification=DRAFT202012))
    return reg

_reg = None
def validador(nombre):
    global _reg
    _reg = _reg or registro()
    return Draft202012Validator(json.load(open(os.path.join(BASE, nombre))), registry=_reg)

def errores(nombre_esquema, instancia):
    return [f"{'/'.join(map(str, e.path))}: {e.message}" for e in validador(nombre_esquema).iter_errors(instancia)]

def sobre_completo(sobre):
    """Sobre + cuerpo según su tipo."""
    e = errores("sobre.schema.json", sobre)
    c = sobre.get("cuerpo", {})
    if sobre.get("tipo") == "evento":
        e += errores("evento.schema.json", c)
    elif sobre.get("tipo") == "acciones":
        e += errores("respuesta.schema.json", c)
    return e

if __name__ == "__main__":
    malo = 0
    for f in sys.argv[1:]:
        errs = sobre_completo(json.load(open(f)))
        print(("OK   " if not errs else "MAL  ") + f, *errs[:3]); malo += bool(errs)
    sys.exit(1 if malo else 0)
