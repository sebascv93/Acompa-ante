-- Acompañante v3.1 — sitio de una tarea, y origen al crearla.
-- Va después de acompanante_v3_grupos.sql. No modifica ese fichero.
-- Idempotente. Solo el esquema «acompanante». No programa nada ni habilita extensiones.
-- No lee acompanante.secretos ni sitios.pos_cifrada.
-- La app cambia el sitio con cambiar_sitio_tarea (no con un PATCH de sitio_id),
-- marca hecha con completar_tarea y reabre con reabrir_tarea (no con un PATCH de estado).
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

-- ---------- reabrir una hecha (la misma fila, para todo el grupo si es compartida)
-- tareas_proteger, al cambiar el estado, ponía actualizado = now() y pisaba clock_timestamp().
-- Aquí, si la sentencia ya fijó actualizado, no se toca. El rollback devuelve el trigger de v3_grupos.
create or replace function acompanante.tareas_proteger() returns trigger
language plpgsql set search_path = acompanante, pg_temp as $$
begin
  if current_user in ('authenticated', 'anon') then
    if tg_op = 'INSERT' then
      if new.duenyo is distinct from auth.uid() then
        raise exception 'no puedes crear una tarea a nombre de otro';
      end if;
      return new;
    end if;
    if new.duenyo is distinct from old.duenyo then
      raise exception 'no puedes cambiar el dueño de la tarea';
    end if;
    if auth.uid() is distinct from old.duenyo then
      if (new.texto, new.sitio_id, new.asignado_a, new.grupo_id, new.compartida, new.origen, new.creado)
         is distinct from (old.texto, old.sitio_id, old.asignado_a, old.grupo_id, old.compartida, old.origen, old.creado) then
        raise exception 'solo puedes cambiar el estado de esta tarea';
      end if;
      if new.estado is distinct from old.estado
         and not ((old.estado = 'pendiente' and new.estado = 'hecha') or (old.estado = 'hecha' and new.estado = 'pendiente')) then
        if new.estado = 'cancelada' then
          raise exception 'solo el dueño puede cancelar la tarea';
        elsif old.estado = 'cancelada' then
          raise exception 'no puedes reabrir una tarea cancelada';
        else
          raise exception 'solo puedes pasar la tarea de pendiente a hecha o al revés';
        end if;
      end if;
    end if;
  end if;
  if tg_op = 'INSERT' then return new; end if;
  if new.estado is distinct from old.estado then
    if new.estado = 'hecha' then
      new.completada_por := auth.uid(); new.completada_en := now();
    else
      new.completada_por := null; new.completada_en := null;
    end if;
    if new.actualizado is not distinct from old.actualizado then
      new.actualizado := clock_timestamp();
    end if;
  else
    new.completada_por := old.completada_por; new.completada_en := old.completada_en;
  end if;
  return new;
end $$;

-- Misma regla de quién puede que completar_tarea. Solo de hecha a pendiente, una vez para todo el grupo.
create or replace function acompanante.reabrir_tarea(p_tarea uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  select * into t from acompanante.tareas where id = p_tarea for update;
  -- La misma regla que completar_tarea. «is distinct from» porque asignado_a null
  -- haría que «asignado_a = yo» fuera unknown y un ajeno colaría.
  if not found
     or (t.duenyo is distinct from yo
         and t.asignado_a is distinct from yo
         and not (t.compartida and exists (select 1 from acompanante.miembros where grupo_id = t.grupo_id and usuario_id = yo))) then
    raise exception 'no autorizado';
  end if;
  if t.estado is distinct from 'hecha' then raise exception 'la tarea no está hecha'; end if;
  update acompanante.tareas
     set estado = 'pendiente', completada_por = null, completada_en = null, actualizado = clock_timestamp()
   where id = p_tarea;
end $$;

revoke all on function acompanante.reabrir_tarea(uuid) from public, anon;
grant execute on function acompanante.reabrir_tarea(uuid) to authenticated;
