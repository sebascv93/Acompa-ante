-- Acompañante v3.9 — admin_set_funcion valida y responde en español.
-- Va después de v3.3. Idempotente. No toca datos ni auth.users.
--
-- p_clave nula se saltaba el IF (NULL no es verdadero) y Postgres respondía
-- en inglés «null value in column clave». p_activa nula decía «función no válida».
-- Vuelta atrás: acompanante_v3_9_set_funcion_rollback.sql

do $$
begin
  if to_regprocedure('acompanante.admin_set_funcion(text,uuid,boolean)') is null then
    raise exception 'aplica antes v3.3';
  end if;
end $$;

create or replace function acompanante.admin_set_funcion(p_clave text, p_usuario uuid, p_activa boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('set_funcion');
  if p_clave is null or btrim(p_clave) = '' then
    raise exception 'falta la función';
  end if;
  if p_activa is null then
    raise exception 'indica si la función queda activa';
  end if;
  if not (
       p_clave in ('tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente', 'ubicacion_compartida', 'avisos_cercania')
       or p_clave ~ '^campo\.[a-z_]{1,40}$'
     ) then
    raise exception 'función no válida';
  end if;
  if p_usuario is not null and not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  if p_usuario is null then
    insert into acompanante.funciones(clave, usuario_id, activa)
    values (p_clave, null, p_activa)
    on conflict (clave) where usuario_id is null
    do update set activa = excluded.activa, actualizado = now();
  else
    insert into acompanante.funciones(clave, usuario_id, activa)
    values (p_clave, p_usuario, p_activa)
    on conflict (clave, usuario_id) where usuario_id is not null
    do update set activa = excluded.activa, actualizado = now();
  end if;
  perform acompanante.auditar_admin(
    'set_funcion', p_usuario, jsonb_build_object('clave', p_clave, 'activa', p_activa)
  );
end $$;
