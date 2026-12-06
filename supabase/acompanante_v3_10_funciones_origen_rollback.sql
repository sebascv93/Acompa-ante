-- Vuelta atrás de v3.10. Quita admin_quitar_funcion, admin_funciones_detalle y su interna.
-- admin_funciones, admin_set_funcion y mis_funciones no se tocaron, así que siguen como estaban.
-- Las excepciones por usuario (tabla funciones) y las filas ya escritas en auditoria_admin
-- (acciones 'quitar_funcion') se conservan: son datos, no estructura. Idempotente.

drop function if exists acompanante.admin_quitar_funcion(text, uuid);
drop function if exists acompanante.admin_funciones_detalle(uuid);
drop function if exists acompanante.resolver_funciones_detalle(uuid);
