-- Acompañante v3.8 — un administrador desactivado deja de serlo.
-- Va después de v3.3. Si v3.6 ya está, exigir_activo también cierra la sesión revocada.
-- Idempotente. No programa nada ni habilita extensiones. No toca auth.users.
-- Vuelta atrás: acompanante_v3_8_admin_desactivado_rollback.sql

do $$
begin
  if to_regprocedure('acompanante.exigir_superadmin(text)') is null
     or to_regprocedure('acompanante.es_superadmin()') is null
     or to_regprocedure('acompanante.exigir_activo()') is null then
    raise exception 'aplica antes v3.3';
  end if;
end $$;

-- La app pregunta es_superadmin() para enseñar el panel. Desactivado → falso.
create or replace function acompanante.es_superadmin() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (
    select 1
      from acompanante.superadmins s
      join acompanante.perfiles p on p.id = s.usuario_id
     where s.usuario_id = auth.uid()
       and p.activo
  );
$$;

-- Antes de mirar si es admin: cuenta desactivada, y sesión cerrada si v3.6 está.
create or replace function acompanante.exigir_superadmin(p_accion text) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  perform acompanante.exigir_activo();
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
