-- Acompañante v3.10 — el panel admin distingue la excepción de un usuario del valor heredado.
-- Va después de v3.9 (que a su vez va después de v3.8, v3.3 y v3.6). Idempotente.
-- Solo el esquema «acompanante». No toca auth.users, no programa nada, no habilita extensiones.
-- No lee acompanante.secretos ni sitios.pos_cifrada. No cambia ninguna RPC existente.
--
-- Añade, sin tocar admin_funciones ni mis_funciones (el cliente actual espera {clave: bool}):
--   admin_funciones_detalle(p_usuario uuid) returns jsonb
--       {clave: {"valor": bool, "origen": "usuario"|"global", "global": bool}}
--   admin_quitar_funcion(p_funcion text, p_usuario uuid) returns void
--       borra la excepción de ese usuario; la función vuelve a heredar el valor global.
-- Mismas protecciones que admin_set_funcion: exigir_superadmin (cuenta activa, sesión vigente,
-- administrador general, ritmo de la v3.3), validación de clave y de usuario, y auditoría.
-- Vuelta atrás: acompanante_v3_10_funciones_origen_rollback.sql

do $$
begin
  if to_regprocedure('acompanante.admin_set_funcion(text,uuid,boolean)') is null
     or to_regprocedure('acompanante.resolver_funciones(uuid)') is null
     or to_regprocedure('acompanante.exigir_superadmin(text)') is null
     or to_regprocedure('acompanante.auditar_admin(text,uuid,jsonb)') is null then
    raise exception 'aplica antes v3.3';
  end if;
  -- v3.8: exigir_superadmin pide cuenta activa. v3.9: admin_set_funcion valida la clave en español.
  if position('exigir_activo' in pg_get_functiondef('acompanante.exigir_superadmin(text)'::regprocedure)) = 0
     or position('falta la función' in pg_get_functiondef('acompanante.admin_set_funcion(text,uuid,boolean)'::regprocedure)) = 0 then
    raise exception 'aplica antes v3.8 y v3.9';
  end if;
end $$;

-- Interna. Misma resolución que resolver_funciones, con el origen de cada valor.
-- origen = 'usuario' solo si ese usuario tiene fila propia; si no, 'global'
-- (valor global, o activo si tampoco hay valor global).
-- p_usuario nulo: todo es global y valor = global.
create or replace function acompanante.resolver_funciones_detalle(p_usuario uuid) returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select coalesce(jsonb_object_agg(c.clave, jsonb_build_object(
    'valor',  coalesce(u.activa, g.activa, true),
    'origen', case when u.activa is not null then 'usuario' else 'global' end,
    'global', coalesce(g.activa, true)
  ) order by c.clave), '{}'::jsonb)
  from (
    select unnest(array[
      'tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente',
      'ubicacion_compartida', 'avisos_cercania'
    ]) as clave
    union
    select f.clave from acompanante.funciones f
     where f.usuario_id is null or f.usuario_id = p_usuario
  ) c
  left join acompanante.funciones g on g.clave = c.clave and g.usuario_id is null
  left join acompanante.funciones u on u.clave = c.clave and p_usuario is not null and u.usuario_id = p_usuario;
$$;

create or replace function acompanante.admin_funciones_detalle(p_usuario uuid) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('ver_funciones');
  if p_usuario is not null and not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  perform acompanante.auditar_admin('ver_funciones', p_usuario, jsonb_build_object('detalle', true));
  return acompanante.resolver_funciones_detalle(p_usuario);
end $$;

create or replace function acompanante.admin_quitar_funcion(p_funcion text, p_usuario uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare quitadas int;
begin
  perform acompanante.exigir_superadmin('quitar_funcion');
  if p_funcion is null or btrim(p_funcion) = '' then
    raise exception 'falta la función';
  end if;
  if not (
       p_funcion in ('tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente', 'ubicacion_compartida', 'avisos_cercania')
       or p_funcion ~ '^campo\.[a-z_]{1,40}$'
     ) then
    raise exception 'función no válida';
  end if;
  if p_usuario is null then
    raise exception 'indica el usuario';
  end if;
  if not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  -- Solo la excepción de ese usuario. El valor global no se toca.
  delete from acompanante.funciones where clave = p_funcion and usuario_id = p_usuario;
  get diagnostics quitadas = row_count;
  perform acompanante.auditar_admin(
    'quitar_funcion', p_usuario, jsonb_build_object('clave', p_funcion, 'quitada', quitadas > 0)
  );
end $$;

-- ---------- permisos ----------
revoke all on function acompanante.resolver_funciones_detalle(uuid) from public, anon, authenticated;
revoke all on function acompanante.admin_funciones_detalle(uuid) from public, anon;
revoke all on function acompanante.admin_quitar_funcion(text, uuid) from public, anon;
grant execute on function acompanante.admin_funciones_detalle(uuid) to authenticated;
grant execute on function acompanante.admin_quitar_funcion(text, uuid) to authenticated;
