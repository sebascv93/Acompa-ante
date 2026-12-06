-- Acompañante v3.1 — sitio de una tarea, y origen al crearla.
-- Va después de acompanante_v3_grupos.sql. No modifica ese fichero.
-- Idempotente. Solo el esquema «acompanante». No programa nada ni habilita extensiones.
-- No lee acompanante.secretos ni sitios.pos_cifrada.
-- La app cambia el sitio con cambiar_sitio_tarea (no con un PATCH de sitio_id)
-- y marca hecha con completar_tarea (no con un PATCH de estado).
--
-- crear_tarea gana p_origen text default 'app'. Se quita la de 5 parámetros para que
-- no haya dos sobrecargas. Las llamadas de 5 argumentos siguen valiendo por el default.
-- Si se vuelve a ejecutar v3_grupos, hay que volver a ejecutar este fichero: v3_grupos
-- recrea la de 5 parámetros y las dos juntas serían ambiguas.
-- La columna tareas.origen admite 'app', 'chat' y 'bot'. Esta RPC solo acepta 'app' y 'chat'.

-- ---------- crear_tarea: una sola firma, de 6 parámetros
drop function if exists acompanante.crear_tarea(text, uuid, uuid, uuid, boolean);

create or replace function acompanante.crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean, p_origen text default 'app')
returns uuid language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  yo uuid := auth.uid();
  t text := btrim(coalesce(p_texto, ''));
  asig uuid := p_asignado;
  nueva uuid;
  pendientes int;
  orig text := btrim(coalesce(p_origen, ''));
begin
  if yo is null then raise exception 'sin sesión'; end if;
  if length(t) < 1 or length(t) > 500 then raise exception 'texto no válido'; end if;
  if orig not in ('app', 'chat') then raise exception 'origen no válido'; end if;
  if asig = yo then asig := null; end if;
  if coalesce(p_compartida, false) then
    if p_grupo is null then raise exception 'una tarea compartida necesita grupo'; end if;
    if asig is not null then raise exception 'una tarea compartida no lleva asignado'; end if;
  end if;
  if p_grupo is not null and not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo) then
    raise exception 'no eres miembro de ese grupo';
  end if;
  -- Frenos (no se reinician al borrar tareas). authenticated no puede insertar al margen de esta función.
  perform pg_advisory_xact_lock(hashtext('acompanante.tareas:' || yo::text));
  delete from acompanante.tareas_freno where usuario_id = yo and ts < now() - interval '2 days';
  if (select count(*) from acompanante.tareas_freno where usuario_id = yo and ts > now() - interval '1 hour') >= 60 then
    raise exception 'demasiadas tareas';
  end if;
  if asig is not null and (select count(*) from acompanante.tareas_freno
        where usuario_id = yo and asignado_a = asig and ts > now() - interval '1 day') >= 20 then
    raise exception 'demasiadas tareas para esa persona';
  end if;
  select count(*) into pendientes from acompanante.tareas where duenyo = yo and estado = 'pendiente';
  if pendientes >= 500 then raise exception 'demasiadas tareas pendientes'; end if;
  insert into acompanante.tareas_freno(usuario_id, asignado_a) values (yo, asig);
  -- el resto (asignado del grupo, sitio propio) lo comprueba el trigger tareas_validar
  insert into acompanante.tareas(duenyo, texto, sitio_id, asignado_a, grupo_id, compartida, origen)
    values (yo, t, p_sitio, asig, p_grupo, coalesce(p_compartida, false), orig)
  returning id into nueva;
  return nueva;
end $$;

revoke all on function acompanante.crear_tarea(text, uuid, uuid, uuid, boolean, text) from public, anon;
grant execute on function acompanante.crear_tarea(text, uuid, uuid, uuid, boolean, text) to authenticated;

-- ---------- cambiar el sitio

create or replace function acompanante.cambiar_sitio_tarea(p_tarea uuid, p_sitio uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  select * into t from acompanante.tareas where id = p_tarea for update;
  if not found or t.duenyo is distinct from yo then
    raise exception 'no autorizado';
  end if;
  if t.estado = 'cancelada' then
    raise exception 'la tarea está cancelada';
  end if;
  if p_sitio is not null and not exists (
    select 1 from acompanante.sitios s where s.id = p_sitio and s.duenyo = yo
  ) then
    raise exception 'sitio no válido';
  end if;
  update acompanante.tareas
     set sitio_id = p_sitio, actualizado = clock_timestamp()
   where id = p_tarea;
end $$;

revoke all on function acompanante.cambiar_sitio_tarea(uuid, uuid) from public, anon;
grant execute on function acompanante.cambiar_sitio_tarea(uuid, uuid) to authenticated;
