-- Vuelta atrás de v3.6.
-- No recrea las sesiones ya borradas.
-- exigir_activo vuelve a mirar solo el perfil. Si v3.8 sigue aplicada, un admin
-- desactivado sigue sin poderes (eso lo pone v3.8, no esta vuelta atrás).
--
-- Orden: DESPUÉS del rollback de v3.7 (sus políticas llaman a puede_leer) y
-- ANTES del rollback de v3.5 (este fichero necesita usuario_acompanante, que
-- v3.5 borra al deshacerse).

create or replace function acompanante.exigir_activo() returns void
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  if exists (
    select 1 from acompanante.perfiles p
     where p.id = auth.uid() and not p.activo
  ) then
    raise exception 'cuenta desactivada';
  end if;
end $$;

revoke all on function acompanante.exigir_activo() from public, anon, authenticated;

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
   where u.id = p_usuario;
  perform acompanante.auditar_admin('reset_password', p_usuario, '{}'::jsonb);
  return temp;
end $$;

drop function if exists acompanante.puede_leer();
drop function if exists acompanante.sesion_vigente();
drop function if exists acompanante.revocar_sesiones(uuid);
drop function if exists acompanante.exigir_sesion_propia();
