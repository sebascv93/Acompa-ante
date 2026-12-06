-- Acompañante v3.2 — alta con código de familia o con clave de grupo vigente.
-- Va después de v3_grupos (y de v3.1, si está). No modifica esos ficheros.
-- Idempotente. Solo el esquema «acompanante». No programa nada ni habilita extensiones.
-- No guarda la clave en claro ni la escribe en un log.
--
-- El criterio de «esta alta es de Acompañante» no cambia: solo si
-- raw_user_meta_data->>'app' es exactamente 'acompanante'. El resto
-- (Hablamos, Talón, MenteIQ, sin metadata) sigue igual: el trigger no hace nada.
--
-- codigo_familia vale si es el código global o una clave de grupo vigente.
-- Vigente = la misma regla que unirse_grupo: hash_clave (mayúsculas, sin espacios;
-- el guion forma parte de lo hasheado), no caducada, con usos (null = sin tope)
-- y el grupo existe (si se borró, la fila ya no está).

create table if not exists acompanante.intentos_alta (
  sujeto text not null,             -- sha256 del email, nunca la clave
  ts timestamptz not null default now()
);
create index if not exists intentos_alta_idx on acompanante.intentos_alta(sujeto, ts);
alter table acompanante.intentos_alta enable row level security;
revoke all on acompanante.intentos_alta from public, anon, authenticated;

create or replace function acompanante.al_crear_usuario_auth() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  u text;
  codigo text;
  g acompanante.grupos;
  familia boolean;
  vigente boolean;
  hmail text;
begin
  -- Mismo criterio que v2: cualquier otra app no pasa por aquí.
  if coalesce(new.raw_user_meta_data->>'app', '') <> 'acompanante' then
    return new;
  end if;

  -- Mismo freno que unirse_grupo: 10 intentos / 10 min. Va por hash del email,
  -- no por la clave, para no guardarla. El fallo no dice si la clave existía.
  hmail := encode(extensions.digest(lower(btrim(coalesce(new.email, ''))), 'sha256'), 'hex');
  if (select count(*) from acompanante.intentos_alta where sujeto = hmail and ts > now() - interval '10 minutes') >= 10 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_alta(sujeto) values (hmail);
  delete from acompanante.intentos_alta where sujeto = hmail and ts < now() - interval '2 days';

  codigo := coalesce(new.raw_user_meta_data->>'codigo_familia', '');
  familia := acompanante.comprobar_codigo_familia(codigo);
  -- Misma búsqueda que unirse_grupo: hash_clave y la fila bloqueada.
  select * into g from acompanante.grupos where clave_hash = acompanante.hash_clave(codigo) for update;
  vigente := false;
  if found then
    vigente := (g.clave_caduca is null or g.clave_caduca > now())
           and (g.clave_usos_restantes is null or g.clave_usos_restantes >= 1);
  end if;

  u := lower(coalesce(nullif(new.raw_user_meta_data->>'usuario', ''), split_part(new.email, '@', 1)));

  if familia then
    insert into acompanante.perfiles(id, usuario, nombre)
      values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u));
    return new;
  end if;

  if vigente then
    if g.clave_usos_restantes is not null then
      update acompanante.grupos set clave_usos_restantes = clave_usos_restantes - 1 where id = g.id;
    end if;
    insert into acompanante.perfiles(id, usuario, nombre)
      values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u));
    insert into acompanante.miembros(grupo_id, usuario_id, rol) values (g.id, new.id, 'miembro');
    return new;
  end if;

  -- Inexistente, caducada, sin usos o grupo ya borrado: el mismo texto.
  raise exception 'codigo de familia no valido';
end $$;

revoke all on function acompanante.al_crear_usuario_auth() from public, anon, authenticated;

drop trigger if exists acompanante_alta_perfil on auth.users;
create trigger acompanante_alta_perfil after insert on auth.users
  for each row execute function acompanante.al_crear_usuario_auth();
