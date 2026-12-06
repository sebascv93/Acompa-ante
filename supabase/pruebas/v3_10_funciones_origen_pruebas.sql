-- Pruebas de acompanante_v3_10_funciones_origen.sql. Requiere la cadena hasta v3.9 y v3.10.
-- BEGIN … ROLLBACK. NO ejecutar contra producción sin el OK de Sebas.
-- Termina con select 'TODAS OK'.

begin;

create function pg_temp.ok(c boolean, nombre text) returns void language plpgsql as $$
begin
  if c is distinct from true then raise exception 'FALLO %', nombre; end if;
  raise notice 'OK %', nombre;
end $$;
create function pg_temp.debe_fallar(p_sql text, p_patron text, nombre text) returns void language plpgsql as $$
begin
  begin
    execute p_sql;
  exception when others then
    if sqlerrm ~* p_patron then raise notice 'OK % (error: %)', nombre, sqlerrm; return; end if;
    raise exception 'FALLO % : error inesperado: %', nombre, sqlerrm;
  end;
  raise exception 'FALLO % : no falló', nombre;
end $$;
create function pg_temp.como(u text) returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claims', json_build_object('sub', u, 'role', 'authenticated')::text, true);
  perform set_config('role', 'authenticated', true);
end $$;

-- a10 = admin, a11 = admin 2 (se desactiva), a12 = Ana, a13 = Beto, a14 = miembro (no admin), a15 = otra app
set local session_replication_role = replica;
insert into auth.users(id, email, raw_user_meta_data) values
  ('a1000000-0000-4000-8000-000000000010', 'adm10@acompanante.invalid', '{"app":"acompanante"}'),
  ('a1000000-0000-4000-8000-000000000011', 'adm11@acompanante.invalid', '{"app":"acompanante"}'),
  ('a1000000-0000-4000-8000-000000000012', 'ana10@acompanante.invalid', '{"app":"acompanante"}'),
  ('a1000000-0000-4000-8000-000000000013', 'beto10@acompanante.invalid', '{"app":"acompanante"}'),
  ('a1000000-0000-4000-8000-000000000014', 'miem10@acompanante.invalid', '{"app":"acompanante"}'),
  ('a1000000-0000-4000-8000-000000000015', 'otra10@hablamos.invalid', '{"app":"hablamos"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a1000000-0000-4000-8000-000000000010', 'admin_10', 'Admin'),
  ('a1000000-0000-4000-8000-000000000011', 'admin_11', 'Admin dos'),
  ('a1000000-0000-4000-8000-000000000012', 'ana_10', 'Ana'),
  ('a1000000-0000-4000-8000-000000000013', 'beto_10', 'Beto'),
  ('a1000000-0000-4000-8000-000000000014', 'miembro_10', 'Miembro');
set local session_replication_role = origin;
insert into acompanante.superadmins(usuario_id) values
  ('a1000000-0000-4000-8000-000000000010'),
  ('a1000000-0000-4000-8000-000000000011');
-- Estado limpio de funciones (en una base real puede haber filas; todo se deshace al final).
delete from acompanante.funciones;

-- 1. quien no es admin
select pg_temp.como('a1000000-0000-4000-8000-000000000014');
select pg_temp.debe_fallar($q$select acompanante.admin_funciones_detalle(null)$q$, 'solo el administrador general', '1.1 detalle sin ser admin');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012')$q$,
  'solo el administrador general', '1.2 quitar sin ser admin');
reset role;

-- 2. permisos y definición
select pg_temp.ok(
  has_function_privilege('authenticated', 'acompanante.admin_funciones_detalle(uuid)', 'execute')
  and has_function_privilege('authenticated', 'acompanante.admin_quitar_funcion(text, uuid)', 'execute')
  and not has_function_privilege('anon', 'acompanante.admin_funciones_detalle(uuid)', 'execute')
  and not has_function_privilege('anon', 'acompanante.admin_quitar_funcion(text, uuid)', 'execute')
  and not has_function_privilege('authenticated', 'acompanante.resolver_funciones_detalle(uuid)', 'execute')
  and not has_function_privilege('anon', 'acompanante.resolver_funciones_detalle(uuid)', 'execute'),
  '2.1 EXECUTE solo authenticated; la interna cerrada');
select pg_temp.ok(
  (select count(*) = 3 and bool_and(p.prosecdef)
          and bool_and(coalesce(p.proconfig, '{}') @> array['search_path=acompanante, pg_temp'])
     from pg_proc p
    where p.pronamespace = 'acompanante'::regnamespace
      and p.proname in ('admin_funciones_detalle', 'admin_quitar_funcion', 'resolver_funciones_detalle')),
  '2.2 SECURITY DEFINER con search_path fijo');
select pg_temp.ok(
  pg_get_function_result('acompanante.admin_quitar_funcion(text, uuid)'::regprocedure) = 'void'
  and pg_get_function_result('acompanante.admin_funciones_detalle(uuid)'::regprocedure) = 'jsonb'
  and pg_get_function_result('acompanante.admin_funciones(uuid)'::regprocedure) = 'jsonb',
  '2.3 firmas y tipos de retorno');

-- 3. detalle sin nada configurado
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select set_config('p.d', acompanante.admin_funciones_detalle('a1000000-0000-4000-8000-000000000012')::text, true);
reset role;
select pg_temp.ok(
  (current_setting('p.d')::jsonb -> 'tareas') = '{"valor": true, "origen": "global", "global": true}'::jsonb
  and (select count(*) from jsonb_object_keys(current_setting('p.d')::jsonb)) = 8,
  '3.1 sin nada: valor true, origen global, global true, las 8 funciones');

-- 4. global, excepción propia y heredado
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select acompanante.admin_set_funcion('tareas', null, false);                                                   -- global apagada
select acompanante.admin_set_funcion('tareas', 'a1000000-0000-4000-8000-000000000012', true);                  -- Ana: excepción encendida
select acompanante.admin_set_funcion('mapa', 'a1000000-0000-4000-8000-000000000012', false);                   -- Ana: excepción apagada, sin global
select acompanante.admin_set_funcion('sitios', null, false);                                                   -- global apagada, Ana hereda
select acompanante.admin_set_funcion('campo.nota', 'a1000000-0000-4000-8000-000000000012', true);             -- campo extra solo de Ana
select acompanante.admin_set_funcion('grupos', 'a1000000-0000-4000-8000-000000000013', false);                 -- excepción de Beto, no de Ana
select set_config('p.ana', acompanante.admin_funciones_detalle('a1000000-0000-4000-8000-000000000012')::text, true);
select set_config('p.beto', acompanante.admin_funciones_detalle('a1000000-0000-4000-8000-000000000013')::text, true);
select set_config('p.glob', acompanante.admin_funciones_detalle(null)::text, true);
select set_config('p.antigua', acompanante.admin_funciones('a1000000-0000-4000-8000-000000000012')::text, true);
reset role;
select pg_temp.ok((current_setting('p.ana')::jsonb -> 'tareas') = '{"valor": true, "origen": "usuario", "global": false}'::jsonb,
  '4.1 excepción de Ana encendida sobre global apagada');
select pg_temp.ok((current_setting('p.ana')::jsonb -> 'mapa') = '{"valor": false, "origen": "usuario", "global": true}'::jsonb,
  '4.2 excepción apagada sin valor global (global por defecto true)');
select pg_temp.ok((current_setting('p.ana')::jsonb -> 'sitios') = '{"valor": false, "origen": "global", "global": false}'::jsonb,
  '4.3 heredado de un global apagado');
select pg_temp.ok((current_setting('p.ana')::jsonb -> 'despertador') = '{"valor": true, "origen": "global", "global": true}'::jsonb,
  '4.4 heredado por defecto');
select pg_temp.ok((current_setting('p.ana')::jsonb -> 'campo.nota') = '{"valor": true, "origen": "usuario", "global": true}'::jsonb,
  '4.5 un campo extra con excepción aparece en la lista');
select pg_temp.ok((current_setting('p.ana')::jsonb -> 'grupos') = '{"valor": true, "origen": "global", "global": true}'::jsonb,
  '4.6 la excepción de Beto no se filtra a Ana');
select pg_temp.ok((current_setting('p.beto')::jsonb -> 'grupos') = '{"valor": false, "origen": "usuario", "global": true}'::jsonb
  and not (current_setting('p.beto')::jsonb ? 'campo.nota'),
  '4.7 Beto ve lo suyo y no el campo de Ana');
select pg_temp.ok((current_setting('p.glob')::jsonb -> 'tareas') = '{"valor": false, "origen": "global", "global": false}'::jsonb
  and (select bool_and(v ->> 'origen' = 'global') from jsonb_each(current_setting('p.glob')::jsonb) e(k, v))
  and not (current_setting('p.glob')::jsonb ? 'campo.nota'),
  '4.8 con p_usuario nulo todo es global y sin excepciones de nadie');
select pg_temp.ok(
  (select bool_and((current_setting('p.ana')::jsonb -> k -> 'valor') = to_jsonb(v::boolean) )
     from jsonb_each_text(current_setting('p.antigua')::jsonb) e(k, v))
  and (select count(*) from jsonb_object_keys(current_setting('p.antigua')::jsonb))
    = (select count(*) from jsonb_object_keys(current_setting('p.ana')::jsonb)),
  '4.9 admin_funciones sigue devolviendo {clave: bool} y coincide con detalle.valor');
select pg_temp.ok(
  (select bool_and(jsonb_typeof(v) = 'boolean') from jsonb_each(current_setting('p.antigua')::jsonb) e(k, v)),
  '4.10 admin_funciones no cambia de forma (todo booleanos)');

-- 5. errores de validación de admin_quitar_funcion
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion(null, 'a1000000-0000-4000-8000-000000000012')$q$, '^falta la función$', '5.1 función nula');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('   ', 'a1000000-0000-4000-8000-000000000012')$q$, '^falta la función$', '5.2 función en blanco');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('no-existe', 'a1000000-0000-4000-8000-000000000012')$q$, '^función no válida$', '5.3 función desconocida');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('campo.MAL', 'a1000000-0000-4000-8000-000000000012')$q$, '^función no válida$', '5.4 campo con mayúsculas');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', null)$q$, '^indica el usuario$', '5.5 usuario nulo (lo global no se quita)');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-0000000000ff')$q$, '^usuario no válido$', '5.6 usuario inexistente');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000015')$q$, '^usuario no válido$', '5.7 usuario de la otra app');
select pg_temp.debe_fallar($q$select acompanante.admin_funciones_detalle('a1000000-0000-4000-8000-0000000000ff')$q$, '^usuario no válido$', '5.8 detalle de usuario inexistente');
reset role;
select pg_temp.ok((select count(*) from acompanante.funciones) = 6, '5.9 los fallos no borraron nada');

-- 6. quitar la excepción y sus efectos
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012');
select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012');   -- repetir: sin error
select acompanante.admin_quitar_funcion('despertador', 'a1000000-0000-4000-8000-000000000012'); -- sin excepción: sin error
select set_config('p.ana2', acompanante.admin_funciones_detalle('a1000000-0000-4000-8000-000000000012')::text, true);
reset role;
select pg_temp.ok((current_setting('p.ana2')::jsonb -> 'tareas') = '{"valor": false, "origen": "global", "global": false}'::jsonb,
  '6.1 tras quitar, Ana hereda el global (apagado)');
select pg_temp.ok(
  exists (select 1 from acompanante.funciones where clave = 'tareas' and usuario_id is null and activa is false)
  and not exists (select 1 from acompanante.funciones where clave = 'tareas' and usuario_id = 'a1000000-0000-4000-8000-000000000012'),
  '6.2 la fila global sigue; la de Ana ya no está');
select pg_temp.ok(
  exists (select 1 from acompanante.funciones where clave = 'grupos' and usuario_id = 'a1000000-0000-4000-8000-000000000013')
  and exists (select 1 from acompanante.funciones where clave = 'mapa' and usuario_id = 'a1000000-0000-4000-8000-000000000012'),
  '6.3 las excepciones de otros usuarios y otras claves siguen');
select pg_temp.ok((current_setting('p.ana2')::jsonb -> 'mapa') ->> 'origen' = 'usuario', '6.4 mapa de Ana sigue como excepción');
select pg_temp.ok(
  (select count(*) from acompanante.auditoria_admin where accion = 'quitar_funcion' and objetivo = 'a1000000-0000-4000-8000-000000000012') = 3
  and (select count(*) from acompanante.auditoria_admin
        where accion = 'quitar_funcion' and detalle = '{"clave": "tareas", "quitada": true}'::jsonb) = 1
  and (select count(*) from acompanante.auditoria_admin
        where accion = 'quitar_funcion' and detalle = '{"clave": "tareas", "quitada": false}'::jsonb) = 1
  and (select count(*) from acompanante.auditoria_admin
        where accion = 'quitar_funcion' and detalle = '{"clave": "despertador", "quitada": false}'::jsonb) = 1
  and not exists (select 1 from acompanante.auditoria_admin where accion = 'quitar_funcion' and admin_id <> 'a1000000-0000-4000-8000-000000000010'),
  '6.5 auditoría: quién, a quién, qué clave y si había algo que quitar');
select pg_temp.ok(
  (select count(*) from acompanante.auditoria_admin
    where accion = 'ver_funciones' and detalle = '{"detalle": true}'::jsonb) >= 4,
  '6.6 el detalle también queda auditado');
select pg_temp.ok(
  (select count(*) from acompanante.intentos_admin where admin_id = 'a1000000-0000-4000-8000-000000000010' and accion = 'quitar_funcion') = 3,
  '6.7 cada intento cuenta para el límite de ritmo');
-- mis_funciones de Ana (la app de Ana) refleja lo quitado
select pg_temp.como('a1000000-0000-4000-8000-000000000012');
select pg_temp.ok((acompanante.mis_funciones() -> 'tareas') = 'false'::jsonb and (acompanante.mis_funciones() -> 'mapa') = 'false'::jsonb,
  '6.8 mis_funciones de Ana ya hereda tareas=false y mantiene mapa=false');
reset role;

-- 7. la excepción se puede volver a poner
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select acompanante.admin_set_funcion('tareas', 'a1000000-0000-4000-8000-000000000012', true);
select pg_temp.ok((acompanante.admin_funciones_detalle('a1000000-0000-4000-8000-000000000012') -> 'tareas') ->> 'origen' = 'usuario',
  '7.1 poner de nuevo la excepción vuelve a salir como usuario');
reset role;

-- 8. límite de ritmo de la v3.3: 30 por minuto
insert into acompanante.intentos_admin(admin_id, accion)
select 'a1000000-0000-4000-8000-000000000010', 'ver_usuarios' from generate_series(1, 30);
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012')$q$, '^demasiados intentos$', '8.1 quitar respeta el límite');
select pg_temp.debe_fallar($q$select acompanante.admin_funciones_detalle(null)$q$, '^demasiados intentos$', '8.2 detalle respeta el límite');
reset role;
delete from acompanante.intentos_admin;

-- 9. admin desactivado (v3.8) y sesión cerrada (v3.6)
select pg_temp.como('a1000000-0000-4000-8000-000000000010');
select acompanante.admin_set_activo('a1000000-0000-4000-8000-000000000011', false);
reset role;
select pg_temp.como('a1000000-0000-4000-8000-000000000011');
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012')$q$, 'cuenta desactivada', '9.1 admin desactivado no quita');
select pg_temp.debe_fallar($q$select acompanante.admin_funciones_detalle(null)$q$, 'cuenta desactivada', '9.2 admin desactivado no ve el detalle');
reset role;
select pg_temp.ok(exists (select 1 from acompanante.funciones where clave = 'tareas' and usuario_id = 'a1000000-0000-4000-8000-000000000012'),
  '9.3 el desactivado no borró nada');
-- sesión cerrada: el JWT trae un session_id que ya no existe en auth.sessions
select set_config('request.jwt.claims', json_build_object('sub', 'a1000000-0000-4000-8000-000000000010', 'role', 'authenticated',
  'session_id', 'a10b0000-0000-4000-8000-00000000000b')::text, true);
select set_config('role', 'authenticated', true);
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012')$q$, 'sesión cerrada', '9.4 sesión cerrada no quita');
select pg_temp.debe_fallar($q$select acompanante.admin_funciones_detalle(null)$q$, 'sesión cerrada', '9.5 sesión cerrada no ve el detalle');
reset role;

-- 10. sin sesión
select set_config('request.jwt.claims', '', true);
select set_config('role', 'authenticated', true);
select pg_temp.debe_fallar($q$select acompanante.admin_quitar_funcion('tareas', 'a1000000-0000-4000-8000-000000000012')$q$, 'solo el administrador general', '10.1 sin sesión no quita');
reset role;

select 'TODAS OK';
rollback;
