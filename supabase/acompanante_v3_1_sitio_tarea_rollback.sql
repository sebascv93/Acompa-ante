-- Deshace acompanante_v3_1_sitio_tarea.sql.
-- Restaura crear_tarea exactamente como en acompanante_v3_grupos.sql (5 parámetros, origen 'app')
-- y el trigger tareas_proteger de v3_grupos. Quita cambiar_sitio_tarea y reabrir_tarea.
-- Idempotente. No toca el resto de v3_grupos.
-- NO ejecutar en el proyecto real sin el OK de Sebas.

drop function if exists acompanante.crear_tarea(text, uuid, uuid, uuid, boolean, text);

create or replace function acompanante.crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean)
returns uuid language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t text := btrim(coalesce(p_texto, '')); asig uuid := p_asignado; nueva uuid; pendientes int;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  if length(t) < 1 or length(t) > 500 then raise exception 'texto no válido'; end if;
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
    values (yo, t, p_sitio, asig, p_grupo, coalesce(p_compartida, false), 'app')
  returning id into nueva;
  return nueva;
end $$;

revoke all on function acompanante.crear_tarea(text, uuid, uuid, uuid, boolean) from public, anon;
grant execute on function acompanante.crear_tarea(text, uuid, uuid, uuid, boolean) to authenticated;

drop function if exists acompanante.cambiar_sitio_tarea(uuid, uuid);
drop function if exists acompanante.reabrir_tarea(uuid);

-- Trigger de v3_grupos, tal cual: al cambiar el estado pone actualizado = now().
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
    -- nadie, ni el dueño, cambia el dueño por la vía de la app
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
  -- quién y cuándo la completó: lo pone el servidor, no el cliente. Una compartida, una sola vez para todo el grupo.
  if new.estado is distinct from old.estado then
    if new.estado = 'hecha' then
      new.completada_por := auth.uid(); new.completada_en := now();
    else
      new.completada_por := null; new.completada_en := null;
    end if;
    new.actualizado := now();
  else
    new.completada_por := old.completada_por; new.completada_en := old.completada_en;
  end if;
  return new;
end $$;

select 'v3_1 sitio_tarea revertido';
