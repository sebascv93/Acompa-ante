-- Acompañante v3.1 — cambiar el sitio de una tarea.
-- Va después de acompanante_v3_grupos.sql. No modifica ese fichero.
-- Idempotente. Solo el esquema «acompanante». No programa nada ni habilita extensiones.
-- No lee acompanante.secretos ni sitios.pos_cifrada.
-- La app usa esta RPC en lugar de un PATCH de sitio_id.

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
