-- Acompañante v2 — esquema propio «acompanante» en el proyecto Supabase compartido «Hablamos» (jmsibppfxgotrokgeorm).
-- No toca public, talon ni menteiq. Cuentas = Supabase Auth (usuario -> correo interno <usuario>@acompanante.invalid).
-- Sitios: las coordenadas se guardan CIFRADAS (pgp_sym, clave en acompanante.secretos, sin acceso para anon/authenticated).
-- Proximidad de grupo: solo posición APROXIMADA (rejilla ~0,003° ≈ 300 m), caduca a los 15 min, nunca se devuelve a otros miembros.

create schema if not exists acompanante;
revoke all on schema acompanante from public;
grant usage on schema acompanante to authenticated, service_role;

create extension if not exists pgcrypto with schema extensions;

create table if not exists acompanante.secretos (
  nombre text primary key,
  valor text not null
);
alter table acompanante.secretos enable row level security;
revoke all on acompanante.secretos from anon, authenticated;
insert into acompanante.secretos(nombre, valor) values ('clave_sitios', encode(extensions.gen_random_bytes(32), 'hex')) on conflict do nothing;

create table if not exists acompanante.config (
  clave text primary key,
  valor text not null
);
alter table acompanante.config enable row level security;
revoke all on acompanante.config from anon, authenticated;
-- Código de familia para registrarse (solo su hash). Se fija aparte.
insert into acompanante.config(clave, valor) values ('radio_cerca_m', '300'), ('avisos_cada_h', '3'), ('ubic_ttl_min', '15') on conflict do nothing;

-- ---------- perfiles ----------
create table if not exists acompanante.perfiles (
  id uuid primary key references auth.users(id) on delete cascade,
  usuario text unique not null check (usuario ~ '^[a-z0-9][a-z0-9._-]{2,31}$'),
  nombre text not null,
  creado timestamptz not null default now()
);

-- ---------- grupos ----------
create table if not exists acompanante.grupos (
  id uuid primary key default gen_random_uuid(),
  nombre text not null check (length(nombre) between 1 and 60),
  tipo text not null check (tipo in ('familia', 'amigos')),
  clave_hash text not null,
  clave_pista text not null default '',
  creado_por uuid not null references acompanante.perfiles(id),
  radio_cerca_m int not null default 300 check (radio_cerca_m between 50 and 5000),
  creado timestamptz not null default now()
);

create table if not exists acompanante.miembros (
  grupo_id uuid not null references acompanante.grupos(id) on delete cascade,
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  rol text not null default 'miembro' check (rol in ('admin', 'miembro')),
  comparte_ubicacion boolean not null default false,   -- opt-in por grupo
  unido timestamptz not null default now(),
  primary key (grupo_id, usuario_id)
);

-- ---------- sitios y tareas ----------
create table if not exists acompanante.sitios (
  id uuid primary key default gen_random_uuid(),
  duenyo uuid not null references acompanante.perfiles(id) on delete cascade,
  nombre text not null check (length(nombre) between 1 and 120),
  persona text not null default '',
  pos_cifrada bytea,                -- pgp_sym_encrypt('{"lat":..,"lon":..}')
  radio_m int not null default 1000 check (radio_m between 10 and 20000),
  tipo text not null default 'otro',
  creado timestamptz not null default now(),
  actualizado timestamptz not null default now()
);

create table if not exists acompanante.tareas (
  id uuid primary key default gen_random_uuid(),
  duenyo uuid not null references acompanante.perfiles(id) on delete cascade,
  texto text not null check (length(texto) between 1 and 500),
  estado text not null default 'pendiente' check (estado in ('pendiente', 'hecha', 'cancelada')),
  sitio_id uuid references acompanante.sitios(id) on delete set null,
  asignado_a uuid references acompanante.perfiles(id) on delete set null,  -- miembro de un grupo
  grupo_id uuid references acompanante.grupos(id) on delete set null,
  origen text not null default 'app' check (origen in ('app', 'chat', 'bot')),
  creado timestamptz not null default now(),
  actualizado timestamptz not null default now()
);

-- ---------- proximidad ----------
create table if not exists acompanante.ubicaciones_aprox (
  usuario_id uuid primary key references acompanante.perfiles(id) on delete cascade,
  lat_aprox double precision not null,
  lon_aprox double precision not null,
  actualizado timestamptz not null default now()
);

create table if not exists acompanante.avisos_cercania (
  id uuid primary key default gen_random_uuid(),
  para uuid not null references acompanante.perfiles(id) on delete cascade,
  otro uuid not null references acompanante.perfiles(id) on delete cascade,
  grupo_id uuid references acompanante.grupos(id) on delete cascade,
  tarea_id uuid,
  texto text not null,
  creado timestamptz not null default now(),
  leido boolean not null default false
);
create index if not exists avisos_para_idx on acompanante.avisos_cercania(para, leido, creado);

create table if not exists acompanante.avisos_throttle (
  a uuid not null, b uuid not null, tarea uuid not null,
  ultimo timestamptz not null default now(),
  primary key (a, b, tarea)
);

-- ---------- intentos de clave de grupo (freno) ----------
create table if not exists acompanante.intentos_clave (
  usuario_id uuid not null,
  ts timestamptz not null default now()
);

-- ================= funciones auxiliares =================
create or replace function acompanante.es_miembro(g uuid) returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (select 1 from acompanante.miembros m where m.grupo_id = g and m.usuario_id = auth.uid());
$$;

create or replace function acompanante.es_admin(g uuid) returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (select 1 from acompanante.miembros m where m.grupo_id = g and m.usuario_id = auth.uid() and m.rol = 'admin');
$$;

create or replace function acompanante.comparten_grupo(otro uuid) returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (select 1 from acompanante.miembros a join acompanante.miembros b on a.grupo_id = b.grupo_id
                 where a.usuario_id = auth.uid() and b.usuario_id = otro);
$$;

create or replace function acompanante.nueva_clave() returns text
language plpgsql volatile set search_path = acompanante, extensions, pg_temp as $$
declare alf text := 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; r text := ''; i int;
begin
  for i in 1..8 loop r := r || substr(alf, 1 + floor(random() * length(alf))::int, 1); end loop;
  return substr(r, 1, 4) || '-' || substr(r, 5, 4);
end $$;

create or replace function acompanante.hash_clave(c text) returns text
language sql immutable set search_path = acompanante, extensions, pg_temp as $$
  select encode(extensions.digest(upper(replace(trim(c), ' ', '')), 'sha256'), 'hex');
$$;

-- Registro: comprueba el código de familia y crea el perfil (lo llama el relé con service_role tras crear el usuario en Auth)
create or replace function acompanante.crear_perfil(p_id uuid, p_usuario text, p_nombre text) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  insert into acompanante.perfiles(id, usuario, nombre) values (p_id, lower(p_usuario), coalesce(nullif(p_nombre, ''), p_usuario));
end $$;

create or replace function acompanante.comprobar_codigo_familia(p_codigo text) returns boolean
language sql stable security definer set search_path = acompanante, extensions, pg_temp as $$
  select exists (select 1 from acompanante.config where clave = 'codigo_familia_hash' and valor = acompanante.hash_clave(p_codigo));
$$;

-- ================= grupos =================
create or replace function acompanante.crear_grupo(p_nombre text, p_tipo text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare g uuid; clave text;
begin
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  if p_tipo not in ('familia', 'amigos') then raise exception 'tipo no válido'; end if;
  clave := acompanante.nueva_clave();
  insert into acompanante.grupos(nombre, tipo, clave_hash, clave_pista, creado_por)
    values (trim(p_nombre), p_tipo, acompanante.hash_clave(clave), right(replace(clave, '-', ''), 2), auth.uid()) returning id into g;
  insert into acompanante.miembros(grupo_id, usuario_id, rol) values (g, auth.uid(), 'admin');
  return jsonb_build_object('id', g, 'clave', clave);
end $$;

create or replace function acompanante.unirse_grupo(p_clave text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare g acompanante.grupos;
begin
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  if (select count(*) from acompanante.intentos_clave where usuario_id = auth.uid() and ts > now() - interval '10 minutes') >= 10 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_clave(usuario_id) values (auth.uid());
  select * into g from acompanante.grupos where clave_hash = acompanante.hash_clave(p_clave);
  if not found then raise exception 'clave no válida'; end if;
  insert into acompanante.miembros(grupo_id, usuario_id) values (g.id, auth.uid()) on conflict do nothing;
  return jsonb_build_object('id', g.id, 'nombre', g.nombre, 'tipo', g.tipo);
end $$;

create or replace function acompanante.regenerar_clave(p_grupo uuid) returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare clave text;
begin
  if not acompanante.es_admin(p_grupo) then raise exception 'solo el administrador'; end if;
  clave := acompanante.nueva_clave();
  update acompanante.grupos set clave_hash = acompanante.hash_clave(clave), clave_pista = right(replace(clave, '-', ''), 2) where id = p_grupo;
  return clave;
end $$;

create or replace function acompanante.anadir_miembro(p_grupo uuid, p_usuario text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare u acompanante.perfiles;
begin
  if not acompanante.es_admin(p_grupo) then raise exception 'solo el administrador'; end if;
  select * into u from acompanante.perfiles where usuario = lower(trim(p_usuario));
  if not found then raise exception 'no existe ese usuario'; end if;
  insert into acompanante.miembros(grupo_id, usuario_id) values (p_grupo, u.id) on conflict do nothing;
  return jsonb_build_object('id', u.id, 'usuario', u.usuario, 'nombre', u.nombre);
end $$;

create or replace function acompanante.quitar_miembro(p_grupo uuid, p_usuario_id uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  if not (acompanante.es_admin(p_grupo) or p_usuario_id = auth.uid()) then raise exception 'solo el administrador'; end if;
  delete from acompanante.miembros where grupo_id = p_grupo and usuario_id = p_usuario_id;
end $$;

create or replace function acompanante.compartir_ubicacion(p_grupo uuid, p_activo boolean) returns void
language sql security definer set search_path = acompanante, pg_temp as $$
  update acompanante.miembros set comparte_ubicacion = p_activo where grupo_id = p_grupo and usuario_id = auth.uid();
$$;

create or replace function acompanante.mis_grupos() returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select coalesce(jsonb_agg(jsonb_build_object(
    'id', g.id, 'nombre', g.nombre, 'tipo', g.tipo, 'radio_cerca_m', g.radio_cerca_m,
    'mi_rol', yo.rol, 'comparto_ubicacion', yo.comparte_ubicacion,
    'miembros', (select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'usuario', p.usuario, 'nombre', p.nombre, 'rol', m.rol) order by p.nombre), '[]'::jsonb)
                 from acompanante.miembros m join acompanante.perfiles p on p.id = m.usuario_id where m.grupo_id = g.id)
  ) order by g.nombre), '[]'::jsonb)
  from acompanante.miembros yo join acompanante.grupos g on g.id = yo.grupo_id
  where yo.usuario_id = auth.uid();
$$;

-- ================= sitios (coordenadas cifradas) =================
create or replace function acompanante.guardar_sitio(p_id uuid, p_nombre text, p_persona text, p_lat double precision, p_lon double precision, p_radio_m int, p_tipo text)
returns uuid language plpgsql security definer set search_path = acompanante, extensions, pg_temp as $$
declare k text; sid uuid := coalesce(p_id, gen_random_uuid()); blob bytea;
begin
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  select valor into k from acompanante.secretos where nombre = 'clave_sitios';
  blob := case when p_lat is null or p_lon is null then null
               else extensions.pgp_sym_encrypt(jsonb_build_object('lat', p_lat, 'lon', p_lon)::text, k) end;
  insert into acompanante.sitios(id, duenyo, nombre, persona, pos_cifrada, radio_m, tipo)
    values (sid, auth.uid(), trim(p_nombre), coalesce(p_persona, ''), blob, coalesce(p_radio_m, 1000), coalesce(p_tipo, 'otro'))
  on conflict (id) do update set nombre = excluded.nombre, persona = excluded.persona, pos_cifrada = excluded.pos_cifrada,
    radio_m = excluded.radio_m, tipo = excluded.tipo, actualizado = now()
  where acompanante.sitios.duenyo = auth.uid();
  return sid;
end $$;

create or replace function acompanante.mis_sitios() returns jsonb
language plpgsql stable security definer set search_path = acompanante, extensions, pg_temp as $$
declare k text; r jsonb;
begin
  select valor into k from acompanante.secretos where nombre = 'clave_sitios';
  select coalesce(jsonb_agg(jsonb_build_object('id', s.id, 'nombre', s.nombre, 'persona', s.persona, 'radio_m', s.radio_m, 'tipo', s.tipo,
     'pos', case when s.pos_cifrada is null then null else extensions.pgp_sym_decrypt(s.pos_cifrada, k)::jsonb end) order by s.nombre), '[]'::jsonb)
    into r from acompanante.sitios s where s.duenyo = auth.uid();
  return r;
end $$;

-- ================= proximidad =================
-- El móvil manda su posición SOLO si comparte ubicación en algún grupo y no está en pausa/modo trabajo (lo decide la app).
-- Se guarda aproximada (rejilla de 0,003°) y se compara con los miembros que también comparten en grupos comunes.
create or replace function acompanante.actualizar_ubicacion(p_lat double precision, p_lon double precision) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  yo uuid := auth.uid();
  rejilla double precision := 0.003;
  la double precision := round((p_lat / rejilla)::numeric) * rejilla;
  lo double precision := round((p_lon / rejilla)::numeric) * rejilla;
  ttl interval := ((select valor from acompanante.config where clave = 'ubic_ttl_min') || ' minutes')::interval;
  horas interval := ((select valor from acompanante.config where clave = 'avisos_cada_h') || ' hours')::interval;
  avisos jsonb := '[]'::jsonb;
  r record;
  d double precision;
  mi_nombre text;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  if p_lat is null or p_lon is null or p_lat < -90 or p_lat > 90 or p_lon < -180 or p_lon > 180 then raise exception 'posición no válida'; end if;
  if not exists (select 1 from acompanante.miembros where usuario_id = yo and comparte_ubicacion) then
    delete from acompanante.ubicaciones_aprox where usuario_id = yo;
    return jsonb_build_object('avisos', '[]'::jsonb, 'motivo', 'no compartes ubicación en ningún grupo');
  end if;
  insert into acompanante.ubicaciones_aprox(usuario_id, lat_aprox, lon_aprox, actualizado) values (yo, la, lo, now())
    on conflict (usuario_id) do update set lat_aprox = excluded.lat_aprox, lon_aprox = excluded.lon_aprox, actualizado = now();
  delete from acompanante.ubicaciones_aprox where actualizado < now() - ttl;
  select nombre into mi_nombre from acompanante.perfiles where id = yo;

  for r in
    select distinct on (t.id, o.id)
      t.id as tarea_id, t.texto, t.duenyo, t.asignado_a, g.id as grupo_id, g.radio_cerca_m,
      o.id as otro_id, po.nombre as otro_nombre, u.lat_aprox, u.lon_aprox
    from acompanante.miembros my
    join acompanante.grupos g on g.id = my.grupo_id
    join acompanante.miembros mo on mo.grupo_id = g.id and mo.usuario_id <> yo and mo.comparte_ubicacion
    join acompanante.ubicaciones_aprox u on u.usuario_id = mo.usuario_id and u.actualizado >= now() - ttl
    join acompanante.perfiles po on po.id = mo.usuario_id
    join acompanante.tareas t on t.estado = 'pendiente'
      and ((t.duenyo = yo and t.asignado_a = mo.usuario_id) or (t.duenyo = mo.usuario_id and t.asignado_a = yo))
    cross join lateral (select mo.usuario_id as oid) x
    join acompanante.perfiles o on o.id = x.oid
    where my.usuario_id = yo and my.comparte_ubicacion
  loop
    d := 6371000 * 2 * asin(sqrt(power(sin(radians(r.lat_aprox - la) / 2), 2) + cos(radians(la)) * cos(radians(r.lat_aprox)) * power(sin(radians(r.lon_aprox - lo) / 2), 2)));
    if d <= r.radio_cerca_m then
      -- freno: una vez por pareja y tarea cada N horas
      if exists (select 1 from acompanante.avisos_throttle th where th.tarea = r.tarea_id
                 and ((th.a = yo and th.b = r.otro_id) or (th.a = r.otro_id and th.b = yo)) and th.ultimo > now() - horas) then
        continue;
      end if;
      insert into acompanante.avisos_throttle(a, b, tarea, ultimo) values (yo, r.otro_id, r.tarea_id, now())
        on conflict (a, b, tarea) do update set ultimo = now();
      -- para mí
      insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values (yo, r.otro_id, r.grupo_id, r.tarea_id,
        case when r.duenyo = yo then 'Estás cerca de ' || r.otro_nombre || ': puedes resolver tu tarea pendiente «' || r.texto || '»'
             else 'Estás cerca de ' || r.otro_nombre || ', que tiene algo pendiente contigo: «' || r.texto || '»' end);
      -- para el otro
      insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values (r.otro_id, yo, r.grupo_id, r.tarea_id,
        case when r.duenyo = r.otro_id then 'Estás cerca de ' || mi_nombre || ': puedes resolver tu tarea pendiente «' || r.texto || '»'
             else mi_nombre || ' está cerca y tiene algo pendiente contigo: «' || r.texto || '»' end);
      avisos := avisos || jsonb_build_object('otro', r.otro_nombre, 'tarea', r.texto);
    end if;
  end loop;
  return jsonb_build_object('avisos', avisos);
end $$;

create or replace function acompanante.mis_avisos(p_desde timestamptz default null) returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select coalesce(jsonb_agg(jsonb_build_object('id', a.id, 'texto', a.texto, 'creado', a.creado, 'tarea_id', a.tarea_id) order by a.creado), '[]'::jsonb)
  from acompanante.avisos_cercania a where a.para = auth.uid() and (p_desde is null or a.creado > p_desde) and a.creado > now() - interval '1 day';
$$;

create or replace function acompanante.dejar_de_compartir() returns void
language sql security definer set search_path = acompanante, pg_temp as $$
  delete from acompanante.ubicaciones_aprox where usuario_id = auth.uid();
$$;

-- ================= RLS =================
alter table acompanante.perfiles enable row level security;
alter table acompanante.grupos enable row level security;
alter table acompanante.miembros enable row level security;
alter table acompanante.sitios enable row level security;
alter table acompanante.tareas enable row level security;
alter table acompanante.ubicaciones_aprox enable row level security;
alter table acompanante.avisos_cercania enable row level security;
alter table acompanante.avisos_throttle enable row level security;
alter table acompanante.intentos_clave enable row level security;

drop policy if exists perfiles_ver on acompanante.perfiles;
create policy perfiles_ver on acompanante.perfiles for select to authenticated
  using (id = auth.uid() or acompanante.comparten_grupo(id));
drop policy if exists perfiles_editar on acompanante.perfiles;
create policy perfiles_editar on acompanante.perfiles for update to authenticated using (id = auth.uid()) with check (id = auth.uid());

drop policy if exists grupos_ver on acompanante.grupos;
create policy grupos_ver on acompanante.grupos for select to authenticated using (acompanante.es_miembro(id));

drop policy if exists miembros_ver on acompanante.miembros;
create policy miembros_ver on acompanante.miembros for select to authenticated using (acompanante.es_miembro(grupo_id));

-- sitios: el dueño ve sus filas, pero pos_cifrada no se puede descifrar sin la clave; además se oculta la columna
drop policy if exists sitios_duenyo on acompanante.sitios;
create policy sitios_duenyo on acompanante.sitios for all to authenticated using (duenyo = auth.uid()) with check (duenyo = auth.uid());
revoke select on acompanante.sitios from authenticated, anon;
grant select (id, duenyo, nombre, persona, radio_m, tipo, creado, actualizado) on acompanante.sitios to authenticated;
grant insert (duenyo, nombre, persona, radio_m, tipo), update (nombre, persona, radio_m, tipo), delete on acompanante.sitios to authenticated;

drop policy if exists tareas_ver on acompanante.tareas;
create policy tareas_ver on acompanante.tareas for select to authenticated using (duenyo = auth.uid() or asignado_a = auth.uid());
drop policy if exists tareas_crear on acompanante.tareas;
create policy tareas_crear on acompanante.tareas for insert to authenticated
  with check (duenyo = auth.uid() and (asignado_a is null or asignado_a = auth.uid() or acompanante.comparten_grupo(asignado_a)));
drop policy if exists tareas_editar on acompanante.tareas;
create policy tareas_editar on acompanante.tareas for update to authenticated using (duenyo = auth.uid() or asignado_a = auth.uid())
  with check (duenyo = auth.uid() or asignado_a = auth.uid());
drop policy if exists tareas_borrar on acompanante.tareas;
create policy tareas_borrar on acompanante.tareas for delete to authenticated using (duenyo = auth.uid());

drop policy if exists avisos_ver on acompanante.avisos_cercania;
create policy avisos_ver on acompanante.avisos_cercania for select to authenticated using (para = auth.uid());

-- ubicaciones_aprox, throttle, intentos, secretos, config: sin políticas => nadie salvo service_role / funciones security definer
revoke all on acompanante.ubicaciones_aprox, acompanante.avisos_throttle, acompanante.intentos_clave from anon, authenticated;

grant select on acompanante.perfiles, acompanante.grupos, acompanante.miembros, acompanante.tareas, acompanante.avisos_cercania to authenticated;
grant insert, update, delete on acompanante.tareas to authenticated;

revoke all on function acompanante.crear_perfil(uuid, text, text) from public, anon, authenticated;
revoke all on function acompanante.comprobar_codigo_familia(text) from public, anon, authenticated;
grant execute on function acompanante.crear_perfil(uuid, text, text), acompanante.comprobar_codigo_familia(text) to service_role;

do $$ declare f text; begin
  foreach f in array array[
    'crear_grupo(text, text)', 'unirse_grupo(text)', 'regenerar_clave(uuid)', 'anadir_miembro(uuid, text)', 'quitar_miembro(uuid, uuid)',
    'compartir_ubicacion(uuid, boolean)', 'mis_grupos()', 'guardar_sitio(uuid, text, text, double precision, double precision, int, text)',
    'mis_sitios()', 'actualizar_ubicacion(double precision, double precision)', 'mis_avisos(timestamptz)', 'dejar_de_compartir()']
  loop
    execute format('revoke all on function acompanante.%s from public, anon', f);
    execute format('grant execute on function acompanante.%s to authenticated', f);
  end loop;
end $$;
