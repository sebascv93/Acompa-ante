-- Acompañante v3.5 — el código de familia no se guarda en claro, y su verificador lleva sal.
-- Va después de v3.4. Idempotente. No programa nada ni habilita extensiones.
-- No modifica hash_clave: las claves de grupo siguen en SHA-256 (no hay texto en claro
-- para rehacerlas). Solo cambia el código de familia.
--
-- A quién toca en auth.users:
--   * app = 'acompanante' (el alta de esta app), o
--   * una fila de acompanante.perfiles (la cuenta ya es de esta app).
-- Quien no tiene perfil y su app no es 'acompanante' no se lee para escribir:
-- su raw_user_meta_data queda igual. La otra app no pasa del primer if del trigger.
--
-- El verificador nuevo es bcrypt (coste 10, el de GoTrue) del SHA-256 que ya había.
-- Los códigos actuales siguen valiendo sin conocer el texto. Un SHA-256 legado
-- también sigue valiendo, por si esta migración se reanuda a medias.
-- Vuelta atrás: acompanante_v3_5_codigo_familia_rollback.sql
-- Ese rollback NO deja el esquema como v3.4: comprobar_codigo_familia sigue
-- aceptando bcrypt y el SHA-256, y el código ya quitado de la metadata no vuelve.
-- Hay que deshacer antes v3.6 (usa usuario_acompanante).
--
-- La prueba 3.1b de admin v3.3 («valor = hash_clave(codigo)») queda obsoleta:
-- el valor nuevo es crypt(hash_clave(codigo), valor). La versión actualizada
-- está en supabase/pruebas/v3_5_codigo_familia_pruebas.sql.
--
-- Comprobación previa, fuera de este repo: aquí solo Acompañante escribe la clave
-- codigo_familia (alta en Supabase.kt y el relé). Las cuentas de GitHub visibles
-- (Acompa-ante, sebas-ia-poli0, actualidad--pwa) no muestran que Hablamos, Talón
-- o MenteIQ usen esa clave. Antes de aplicar, confirmarlo en el código de la otra
-- app: la limpieza no toca a quien no tiene perfil y cuya app no es acompanante,
-- pero sí quita la clave si esa persona también tiene perfil aquí.
--
-- El editor SQL ejecuta el fichero en una transacción. Este límite cubre el
-- trigger de auth.users y el UPDATE de limpieza, que bloquean la tabla compartida.
set local lock_timeout = '3s';

do $$
begin
  if to_regprocedure('acompanante.comprobar_codigo_familia(text)') is null
     or to_regprocedure('acompanante.hash_clave(text)') is null
     or to_regprocedure('acompanante.al_crear_usuario_auth()') is null
     or to_regprocedure('acompanante.admin_rotar_codigo_familia()') is null then
    raise exception 'aplica antes v2, v3.2, v3.3 y v3.4';
  end if;
  if not exists (
    select 1 from information_schema.columns
     where table_schema = 'acompanante' and table_name = 'perfiles' and column_name = 'consentimiento_version'
  ) then
    raise exception 'aplica antes v3.4 (consentimiento_version)';
  end if;
end $$;

-- Cuenta de esta app = tiene perfil. No usa raw_user_meta_data.app: ese JSON lo
-- puede editar el propio usuario y no sirve para saltarse un cierre de sesión.
create or replace function acompanante.usuario_acompanante(p_usuario uuid) returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (select 1 from acompanante.perfiles p where p.id = p_usuario);
$$;

-- true si p_guardado es el bcrypt del sha256 o el sha256 legado (64 hex).
create or replace function acompanante.codigo_familia_coincide(p_codigo text, p_guardado text) returns boolean
language sql stable security definer set search_path = acompanante, extensions, pg_temp as $$
  select case
    when p_guardado is null or btrim(p_guardado) = '' then false
    when left(p_guardado, 4) in ('$2a$', '$2b$', '$2y$') then
      p_guardado = extensions.crypt(acompanante.hash_clave(p_codigo), p_guardado)
    when p_guardado ~ '^[0-9a-fA-F]{64}$' then
      lower(p_guardado) = acompanante.hash_clave(p_codigo)
    else false
  end;
$$;

-- Pasa el SHA-256 guardado a bcrypt(sha256). Si ya es bcrypt, no hace nada.
create or replace function acompanante.reforzar_codigo_familia_guardado() returns void
language plpgsql security definer set search_path = acompanante, extensions, pg_temp as $$
declare actual text;
begin
  select valor into actual from acompanante.config where clave = 'codigo_familia_hash' for update;
  if actual is null or actual !~ '^[0-9a-fA-F]{64}$' then
    return;
  end if;
  update acompanante.config
     set valor = extensions.crypt(lower(actual), extensions.gen_salt('bf', 10))
   where clave = 'codigo_familia_hash';
end $$;

create or replace function acompanante.comprobar_codigo_familia(p_codigo text) returns boolean
language sql stable security definer set search_path = acompanante, extensions, pg_temp as $$
  select exists (
    select 1 from acompanante.config c
     where c.clave = 'codigo_familia_hash'
       and acompanante.codigo_familia_coincide(p_codigo, c.valor)
  );
$$;

-- Quita codigo_familia antes de que la fila se vea.
-- INSERT: solo si app es acompanante (la otra app ni se mira).
-- UPDATE: también si ya hay perfil, aunque el usuario haya cambiado el campo app.
create or replace function acompanante.ocultar_codigo_familia() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  nuestra boolean;
begin
  nuestra := coalesce(new.raw_user_meta_data->>'app', '') = 'acompanante'
    or (
      tg_op = 'UPDATE'
      and exists (select 1 from acompanante.perfiles p where p.id = new.id)
    );
  if not nuestra then
    return new;
  end if;
  if tg_op = 'INSERT' then
    -- La alta lo lee en el trigger AFTER. Es local a la transacción y se borra al terminar.
    perform set_config(
      'acompanante.codigo_alta',
      coalesce(new.raw_user_meta_data->>'codigo_familia', ''),
      true
    );
  end if;
  if new.raw_user_meta_data ? 'codigo_familia' then
    new.raw_user_meta_data := new.raw_user_meta_data - 'codigo_familia';
  end if;
  return new;
end $$;

revoke all on function acompanante.ocultar_codigo_familia() from public, anon, authenticated;

drop trigger if exists acompanante_ocultar_codigo_familia on auth.users;
create trigger acompanante_ocultar_codigo_familia
  before insert or update of raw_user_meta_data on auth.users
  for each row execute function acompanante.ocultar_codigo_familia();

-- La de v3.4, leyendo el código de la transacción (ya no está en la fila).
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

  codigo := coalesce(
    nullif(current_setting('acompanante.codigo_alta', true), ''),
    nullif(new.raw_user_meta_data->>'codigo_familia', ''),
    ''
  );
  perform set_config('acompanante.codigo_alta', '', true);
  -- Por si el BEFORE no estaba: solo esta fila y solo si app es acompanante.
  if new.raw_user_meta_data ? 'codigo_familia' then
    update auth.users
       set raw_user_meta_data = raw_user_meta_data - 'codigo_familia'
     where id = new.id
       and coalesce(raw_user_meta_data->>'app', '') = 'acompanante';
  end if;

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

-- La rotación guarda bcrypt(sha256), no el sha256 pelado. Sigue sin anotar el código.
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
  values ('codigo_familia_hash', extensions.crypt(acompanante.hash_clave(codigo), extensions.gen_salt('bf', 10)))
  on conflict (clave) do update set valor = excluded.valor;
  perform acompanante.auditar_admin('rotar_codigo_familia', null, '{}'::jsonb);
  return codigo;
end $$;

select acompanante.reforzar_codigo_familia_guardado();

-- Limpia lo ya guardado. No hay perfil y la app no es acompanante → no se toca.
update auth.users u
   set raw_user_meta_data = u.raw_user_meta_data - 'codigo_familia'
 where u.raw_user_meta_data ? 'codigo_familia'
   and (
     u.raw_user_meta_data->>'app' = 'acompanante'
     or exists (select 1 from acompanante.perfiles p where p.id = u.id)
   );

revoke all on function acompanante.usuario_acompanante(uuid) from public, anon, authenticated;
revoke all on function acompanante.codigo_familia_coincide(text, text) from public, anon, authenticated;
revoke all on function acompanante.reforzar_codigo_familia_guardado() from public, anon, authenticated;
revoke all on function acompanante.comprobar_codigo_familia(text) from public, anon, authenticated;
grant execute on function acompanante.comprobar_codigo_familia(text) to service_role;
