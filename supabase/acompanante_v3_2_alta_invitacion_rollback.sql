-- Deshace acompanante_v3_2_alta_invitacion.sql.
-- Restaura el alta de v2 (solo código de familia; el resto de apps no se toca)
-- y borra el freno de altas. Idempotente.
-- NO ejecutar en el proyecto real sin el OK de Sebas.

create or replace function acompanante.al_crear_usuario_auth() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare u text;
begin
  if coalesce(new.raw_user_meta_data->>'app', '') <> 'acompanante' then
    return new;
  end if;
  if not acompanante.comprobar_codigo_familia(coalesce(new.raw_user_meta_data->>'codigo_familia', '')) then
    raise exception 'codigo de familia no valido';
  end if;
  u := lower(coalesce(nullif(new.raw_user_meta_data->>'usuario', ''), split_part(new.email, '@', 1)));
  insert into acompanante.perfiles(id, usuario, nombre)
    values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u));
  return new;
end $$;
revoke all on function acompanante.al_crear_usuario_auth() from public, anon, authenticated;

drop trigger if exists acompanante_alta_perfil on auth.users;
create trigger acompanante_alta_perfil after insert on auth.users
  for each row execute function acompanante.al_crear_usuario_auth();

drop table if exists acompanante.intentos_alta;

select 'v3_2 alta_invitacion revertido';
