-- Vuelta atrás de v3.5. No es una vuelta literal a v3.4.
--
-- Orden: este fichero va EL ÚLTIMO. Antes, el rollback de v3.7 (si se aplicó),
-- luego el de v3.8, el de v3.9 da igual respecto a estos dos, y el de v3.6
-- ANTES que este: v3.6 llama a usuario_acompanante, que aquí se borra.
--
-- Qué no vuelve a quedar como v3.4:
--   * comprobar_codigo_familia sigue aceptando el bcrypt Y el SHA-256 legado.
--     Si solo comparara el SHA-256, el código actual dejaría de valer.
--   * El texto de codigo_familia ya borrado de raw_user_meta_data no vuelve.
--   * admin_rotar_codigo_familia sí vuelve a guardar solo el SHA-256: la
--     siguiente rotación debilita el verificador. El trigger de alta vuelve a
--     dejar el código en la metadata. No lo apliques si el alta nueva funciona.
--
-- El drop del trigger bloquea auth.users. Mismo límite que la ida.
set local lock_timeout = '3s';

drop trigger if exists acompanante_ocultar_codigo_familia on auth.users;
drop function if exists acompanante.ocultar_codigo_familia();

create or replace function acompanante.al_crear_usuario_auth() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  u text;
  codigo text;
  g acompanante.grupos;
  familia boolean;
  vigente boolean;
  hmail text;
  terminos text;
  acepta text;
begin
  if coalesce(new.raw_user_meta_data->>'app', '') <> 'acompanante' then
    return new;
  end if;

  hmail := encode(extensions.digest(lower(btrim(coalesce(new.email, ''))), 'sha256'), 'hex');
  if (select count(*) from acompanante.intentos_alta where sujeto = hmail and ts > now() - interval '10 minutes') >= 10 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_alta(sujeto) values (hmail);
  delete from acompanante.intentos_alta where sujeto = hmail and ts < now() - interval '2 days';

  select valor into terminos from acompanante.config where clave = 'terminos_version_vigente';
  acepta := btrim(coalesce(new.raw_user_meta_data->>'acepta_terminos', ''));
  if terminos is null or acepta <> terminos then
    raise exception 'hay que aceptar los terminos';
  end if;

  codigo := coalesce(new.raw_user_meta_data->>'codigo_familia', '');
  familia := acompanante.comprobar_codigo_familia(codigo);
  select * into g from acompanante.grupos where clave_hash = acompanante.hash_clave(codigo) for update;
  vigente := false;
  if found then
    vigente := (g.clave_caduca is null or g.clave_caduca > now())
           and (g.clave_usos_restantes is null or g.clave_usos_restantes >= 1);
  end if;

  u := lower(coalesce(nullif(new.raw_user_meta_data->>'usuario', ''), split_part(new.email, '@', 1)));

  if familia then
    insert into acompanante.perfiles(id, usuario, nombre, consentimiento_version, consentimiento_fecha)
      values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u), terminos, now());
    return new;
  end if;

  if vigente then
    if g.clave_usos_restantes is not null then
      update acompanante.grupos set clave_usos_restantes = clave_usos_restantes - 1 where id = g.id;
    end if;
    insert into acompanante.perfiles(id, usuario, nombre, consentimiento_version, consentimiento_fecha)
      values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u), terminos, now());
    insert into acompanante.miembros(grupo_id, usuario_id, rol) values (g.id, new.id, 'miembro');
    return new;
  end if;

  raise exception 'codigo de familia no valido';
end $$;

revoke all on function acompanante.al_crear_usuario_auth() from public, anon, authenticated;

-- Sigue aceptando el bcrypt ya guardado y el SHA-256 legado.
create or replace function acompanante.comprobar_codigo_familia(p_codigo text) returns boolean
language sql stable security definer set search_path = acompanante, extensions, pg_temp as $$
  select exists (
    select 1 from acompanante.config c
     where c.clave = 'codigo_familia_hash'
       and (
         (left(c.valor, 4) in ('$2a$', '$2b$', '$2y$')
            and c.valor = extensions.crypt(acompanante.hash_clave(p_codigo), c.valor))
         or (c.valor ~ '^[0-9a-fA-F]{64}$' and lower(c.valor) = acompanante.hash_clave(p_codigo))
       )
  );
$$;

revoke all on function acompanante.comprobar_codigo_familia(text) from public, anon, authenticated;
grant execute on function acompanante.comprobar_codigo_familia(text) to service_role;

create or replace function acompanante.admin_rotar_codigo_familia() returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  alf text := 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  bytes bytea;
  codigo text := '';
  i int;
begin
  perform acompanante.exigir_superadmin('rotar_codigo_familia');
  bytes := extensions.gen_random_bytes(8);
  for i in 0..7 loop
    codigo := codigo || substr(alf, 1 + (get_byte(bytes, i) % length(alf)), 1);
    if i = 3 then
      codigo := codigo || '-';
    end if;
  end loop;
  insert into acompanante.config(clave, valor)
  values ('codigo_familia_hash', acompanante.hash_clave(codigo))
  on conflict (clave) do update set valor = excluded.valor;
  perform acompanante.auditar_admin('rotar_codigo_familia', null, '{}'::jsonb);
  return codigo;
end $$;

drop function if exists acompanante.reforzar_codigo_familia_guardado();
drop function if exists acompanante.codigo_familia_coincide(text, text);
drop function if exists acompanante.usuario_acompanante(uuid);
