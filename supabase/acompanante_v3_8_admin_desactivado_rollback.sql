-- Vuelta atrás de v3.8. Un admin desactivado vuelve a pasar es_superadmin()
-- y exigir_superadmin(), como en v3.3. No toca perfiles ni sesiones.

create or replace function acompanante.es_superadmin() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (select 1 from acompanante.superadmins s where s.usuario_id = auth.uid());
$$;

create or replace function acompanante.exigir_superadmin(p_accion text) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  if not exists (select 1 from acompanante.superadmins s where s.usuario_id = yo) then
    raise exception 'solo el administrador general';
  end if;
  if (select count(*) from acompanante.intentos_admin
       where admin_id = yo and ts > now() - interval '1 minute') >= 30 then
    raise exception 'demasiados intentos';
  end if;
  if p_accion = 'rotar_codigo_familia' and (
       select count(*) from acompanante.intentos_admin
        where admin_id = yo and accion = 'rotar_codigo_familia' and ts > now() - interval '1 hour'
     ) >= 5 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_admin(admin_id, accion) values (yo, p_accion);
  delete from acompanante.intentos_admin where admin_id = yo and ts < now() - interval '2 days';
end $$;
