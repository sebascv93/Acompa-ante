-- Acompañante v3.6 — reset de contraseña y desactivación cierran las sesiones.
-- Va después de v3.5 (usa usuario_acompanante). Idempotente.
-- No programa nada ni habilita extensiones.
--
-- Borra auth.sessions y auth.refresh_tokens SOLO si hay perfil en acompanante.
-- Sin perfil no es una cuenta de esta app: no se borra nada, aunque alguien
-- llame a la función con ese uuid. No se hace DELETE ni UPDATE de auth.users
-- aquí (el reset de la contraseña ya existía y sigue limitado a un perfil).
--
-- El access token sigue firmado hasta que caduca. Las RPC que llaman a
-- exigir_activo rechazan un session_id que ya no está en auth.sessions
-- («sesión cerrada»). Sin session_id en el JWT no se rechaza: así el editor
-- SQL y los tokens antiguos no se quedan fuera.
-- Vuelta atrás: acompanante_v3_6_revocar_sesiones_rollback.sql
-- Las sesiones ya borradas no vuelven.
-- Ese rollback va ANTES del de v3.5 (este fichero usa usuario_acompanante)
-- y DESPUÉS del de v3.7 (las políticas de v3.7 llaman a puede_leer).
--
-- Los DELETE de sesiones bloquean filas de auth. El límite vale en esta
-- transacción y, al ejecutarse, dentro de revocar_sesiones.
set local lock_timeout = '3s';

do $$
begin
  if to_regprocedure('acompanante.usuario_acompanante(uuid)') is null
     or to_regprocedure('acompanante.admin_reset_password(uuid)') is null
     or to_regprocedure('acompanante.admin_set_activo(uuid,boolean)') is null
     or to_regprocedure('acompanante.exigir_activo()') is null then
    raise exception 'aplica antes v3.3 y acompanante_v3_5_codigo_familia.sql';
  end if;
end $$;

-- Solo perfiles de Acompañante. user_id de refresh_tokens es texto en GoTrue
-- y uuid en algún esquema viejo: se mira el tipo y no se asume.
create or replace function acompanante.revocar_sesiones(p_usuario uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  tipo text;
  espera text;
begin
  if p_usuario is null or not acompanante.usuario_acompanante(p_usuario) then
    return;
  end if;

  -- auth.sessions y auth.refresh_tokens son del proyecto compartido.
  espera := current_setting('lock_timeout');
  perform set_config('lock_timeout', '3s', true);

  if to_regclass('auth.refresh_tokens') is not null
     and to_regclass('auth.sessions') is not null
     and exists (
       select 1 from information_schema.columns
        where table_schema = 'auth' and table_name = 'refresh_tokens' and column_name = 'session_id'
     ) then
    execute
      'delete from auth.refresh_tokens where session_id in (select id from auth.sessions where user_id = $1)'
      using p_usuario;
  end if;

  if to_regclass('auth.refresh_tokens') is not null then
    select data_type into tipo
      from information_schema.columns
     where table_schema = 'auth' and table_name = 'refresh_tokens' and column_name = 'user_id';
    if tipo = 'uuid' then
      execute 'delete from auth.refresh_tokens where user_id = $1' using p_usuario;
    elsif tipo is not null then
      execute 'delete from auth.refresh_tokens where user_id = $1' using p_usuario::text;
    end if;
  end if;

  if to_regclass('auth.sessions') is not null then
    delete from auth.sessions where user_id = p_usuario;
  end if;

  perform set_config('lock_timeout', espera, true);
exception when others then
  perform set_config('lock_timeout', espera, true);
  raise;
end $$;

-- El mismo criterio para RPC (lanzan) y para RLS (filtran, sin convertir el
-- SELECT en error). Sin perfil, o sin session_id, o con un session_id que no
-- es un uuid: no se rechaza. Con session_id uuid y sin fila: no está vigente.
-- STABLE para que la política lo evalúe una vez por sentencia, no por fila.
create or replace function acompanante.sesion_vigente() returns boolean
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
declare
  yo uuid := auth.uid();
  sid text;
  claims text;
begin
  if yo is null or not acompanante.usuario_acompanante(yo) then
    return true;
  end if;
  if to_regclass('auth.sessions') is null then
    return true;
  end if;
  begin
    claims := current_setting('request.jwt.claims', true);
    if claims is not null and left(btrim(claims), 1) = '{' then
      sid := nullif(btrim(claims::jsonb ->> 'session_id'), '');
    end if;
  exception when others then
    sid := null;
  end;
  if sid is null then
    sid := nullif(btrim(coalesce(current_setting('request.jwt.claim.session_id', true), '')), '');
  end if;
  if sid is null or sid !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then
    return true;
  end if;
  return exists (select 1 from auth.sessions s where s.id = sid::uuid and s.user_id = yo);
end $$;

-- No se mete la sesión dentro de yo_activo(): el cliente lo usa para «desactivada».
-- Un reset con la cuenta activa no debe verse como desactivación.
create or replace function acompanante.puede_leer() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select acompanante.yo_activo() and acompanante.sesion_vigente();
$$;

create or replace function acompanante.exigir_sesion_propia() returns void
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  if not acompanante.sesion_vigente() then
    raise exception 'sesión cerrada';
  end if;
end $$;

create or replace function acompanante.exigir_activo() returns void
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  if exists (
    select 1 from acompanante.perfiles p
     where p.id = auth.uid() and not p.activo
  ) then
    raise exception 'cuenta desactivada';
  end if;
  perform acompanante.exigir_sesion_propia();
end $$;

create or replace function acompanante.admin_set_activo(p_usuario uuid, p_activo boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('set_activo');
  if p_activo is null or not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  if not p_activo then
    if exists (select 1 from acompanante.superadmins where usuario_id = p_usuario)
       and not exists (
         select 1 from acompanante.superadmins s
           join acompanante.perfiles p on p.id = s.usuario_id
          where p.activo and s.usuario_id <> p_usuario
       ) then
      raise exception 'no puedes desactivar al último administrador';
    end if;
    if p_usuario = auth.uid() then
      raise exception 'no puedes desactivarte';
    end if;
  end if;
  update acompanante.perfiles set activo = p_activo where id = p_usuario;
  if not p_activo then
    perform acompanante.revocar_sesiones(p_usuario);
  end if;
  perform acompanante.auditar_admin('set_activo', p_usuario, jsonb_build_object('activo', p_activo));
end $$;

create or replace function acompanante.admin_reset_password(p_usuario uuid) returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare temp text;
begin
  perform acompanante.exigir_superadmin('reset_password');
  if not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  temp := encode(extensions.gen_random_bytes(18), 'hex');
  update auth.users u
     set encrypted_password = extensions.crypt(temp, extensions.gen_salt('bf', 10)),
         raw_user_meta_data = coalesce(u.raw_user_meta_data, '{}'::jsonb)
                              || jsonb_build_object('debe_cambiar_password', true)
   where u.id = p_usuario
     and acompanante.usuario_acompanante(u.id);
  if not found then
    raise exception 'usuario no válido';
  end if;
  perform acompanante.revocar_sesiones(p_usuario);
  perform acompanante.auditar_admin('reset_password', p_usuario, '{}'::jsonb);
  return temp;
end $$;

revoke all on function acompanante.revocar_sesiones(uuid) from public, anon, authenticated;
revoke all on function acompanante.exigir_sesion_propia() from public, anon, authenticated;
revoke all on function acompanante.exigir_activo() from public, anon, authenticated;
revoke all on function acompanante.sesion_vigente() from public, anon;
revoke all on function acompanante.puede_leer() from public, anon;
grant execute on function acompanante.sesion_vigente() to authenticated;
grant execute on function acompanante.puede_leer() to authenticated;
