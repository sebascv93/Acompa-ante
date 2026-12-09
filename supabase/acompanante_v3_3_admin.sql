-- Acompañante v3.3 — administrador general, cuentas activas y funciones remotas.
-- Va después de v3.2. No modifica v3_grupos, v3.1 ni v3.2: si hay que cambiar
-- una RPC suya, se vuelve a crear aquí y el rollback deja el cuerpo anterior.
-- Idempotente. Solo el esquema «acompanante». No programa nada ni habilita extensiones.
-- No lee acompanante.secretos ni sitios.pos_cifrada.
--
-- Semilla: si existe un perfil con usuario «sebascv93», queda como superadmin.
-- No hay un uuid fijo. Si ese perfil todavía no existe, no falla; cuando exista,
-- vuelve a ejecutarse este fichero (el insert es idempotente).
--
-- admin_reset_password escribe auth.users.encrypted_password con bcrypt
-- (extensions.crypt + gen_salt('bf', 10)) y marca
-- raw_user_meta_data.debe_cambiar_password. No guarda la temporal.
-- El coste 10 es el de GoTrue; gen_salt('bf') a secas saldría con coste 6,
-- que también verifica, pero es más débil. No toca banned_until ni las sesiones.

-- ---------- cuenta activa ----------
alter table acompanante.perfiles
  add column if not exists activo boolean not null default true;

-- La app no tiene UPDATE de tabla sobre perfiles. Se revoca igual, para que
-- un grant posterior de tabla no se confunda con permiso sobre activo:
-- activo no se concede por columna. Solo admin_set_activo lo cambia.
revoke update on table acompanante.perfiles from public, anon, authenticated;

-- ---------- superadmins (cerrada) ----------
create table if not exists acompanante.superadmins (
  usuario_id uuid primary key references acompanante.perfiles(id) on delete cascade
);
alter table acompanante.superadmins enable row level security;
revoke all on acompanante.superadmins from public, anon, authenticated;

insert into acompanante.superadmins(usuario_id)
select p.id from acompanante.perfiles p where p.usuario = 'sebascv93'
on conflict do nothing;

-- ---------- freno y auditoría del admin (cerradas; nunca el código ni la clave) ----------
create table if not exists acompanante.intentos_admin (
  admin_id uuid not null,
  accion text not null,
  ts timestamptz not null default now()
);
create index if not exists intentos_admin_idx on acompanante.intentos_admin(admin_id, ts);
alter table acompanante.intentos_admin enable row level security;
revoke all on acompanante.intentos_admin from public, anon, authenticated;

create table if not exists acompanante.auditoria_admin (
  id bigint generated always as identity primary key,
  admin_id uuid not null,
  accion text not null,
  objetivo uuid,
  detalle jsonb not null default '{}'::jsonb,
  creado timestamptz not null default now()
);
alter table acompanante.auditoria_admin enable row level security;
revoke all on acompanante.auditoria_admin from public, anon, authenticated;

-- ---------- interruptores remotos (cerrada) ----------
-- Global: usuario_id null. Por usuario: usuario_id not null.
-- La unicidad va en dos índices parciales (un único índice no distingue el null).
create table if not exists acompanante.funciones (
  clave text not null,
  usuario_id uuid references acompanante.perfiles(id) on delete cascade,
  activa boolean not null,
  actualizado timestamptz not null default now(),
  constraint funciones_clave_chk check (
    clave in ('tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente', 'ubicacion_compartida', 'avisos_cercania')
    or clave ~ '^campo\.[a-z_]{1,40}$'
  )
);
create unique index if not exists funciones_global_uk
  on acompanante.funciones (clave) where usuario_id is null;
create unique index if not exists funciones_usuario_uk
  on acompanante.funciones (clave, usuario_id) where usuario_id is not null;
alter table acompanante.funciones enable row level security;
revoke all on acompanante.funciones from public, anon, authenticated;

-- ---------- internas ----------
-- Solo lanza si hay perfil de Acompañante y está inactivo. Sin perfil (la otra
-- app) no dice nada: esa sesión no es una cuenta desactivada de Acompañante.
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

-- Las políticas lo llaman como authenticated, así que ese rol necesita EXECUTE.
-- SECURITY DEFINER para leer perfiles sin recursión de RLS. Solo un booleano.
create or replace function acompanante.yo_activo() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (
    select 1 from acompanante.perfiles p where p.id = auth.uid() and p.activo
  );
$$;

create or replace function acompanante.es_superadmin() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (select 1 from acompanante.superadmins s where s.usuario_id = auth.uid());
$$;

-- 30 llamadas de admin por minuto. Además, 5 rotaciones del código por hora.
-- El intento se inserta aquí; si la RPC falla después, la transacción lo deshace
-- (igual que unirse_grupo). La prueba siembra el contador.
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

create or replace function acompanante.auditar_admin(p_accion text, p_objetivo uuid, p_detalle jsonb) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  insert into acompanante.auditoria_admin(admin_id, accion, objetivo, detalle)
  values (auth.uid(), p_accion, p_objetivo, coalesce(p_detalle, '{}'::jsonb));
end $$;

create or replace function acompanante.resolver_funciones(p_usuario uuid) returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select coalesce(jsonb_object_agg(c.clave, coalesce(
    (select f.activa from acompanante.funciones f
      where f.clave = c.clave and p_usuario is not null and f.usuario_id = p_usuario),
    (select f.activa from acompanante.funciones f
      where f.clave = c.clave and f.usuario_id is null),
    true
  ) order by c.clave), '{}'::jsonb)
  from (
    select unnest(array[
      'tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente',
      'ubicacion_compartida', 'avisos_cercania'
    ]) as clave
    union
    select f.clave from acompanante.funciones f
     where f.usuario_id is null or f.usuario_id = p_usuario
  ) c;
$$;

-- ---------- admin ----------
-- Alfabeto de 32 símbolos, sin I, O, 0 ni 1. 256 es múltiplo de 32: sin sesgo.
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

create or replace function acompanante.admin_usuarios()
returns table(id uuid, usuario text, nombre text, activo boolean, creado timestamptz, ultimo_acceso timestamptz, grupos text[])
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('ver_usuarios');
  perform acompanante.auditar_admin('ver_usuarios', null, '{}'::jsonb);
  return query
  select p.id, p.usuario, p.nombre, p.activo, p.creado, u.last_sign_in_at,
         array(
           select g.nombre
             from acompanante.miembros m
             join acompanante.grupos g on g.id = m.grupo_id
            where m.usuario_id = p.id
            order by g.nombre
         )
    from acompanante.perfiles p
    join auth.users u on u.id = p.id
   order by p.usuario;
end $$;

create or replace function acompanante.admin_set_activo(p_usuario uuid, p_activo boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('set_activo');
  if p_activo is null or not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  if not p_activo then
    -- Primero el último superadmin activo (también si eres tú): no puede quedar cero.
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

-- Solo cuentas con perfil de Acompañante. La temporal se devuelve y no se guarda.
-- Las sesiones ya abiertas siguen hasta que caduque el JWT: la app mira
-- debe_cambiar_password. GoTrue acepta este bcrypt ($2a$, coste 10).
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

create or replace function acompanante.admin_set_funcion(p_clave text, p_usuario uuid, p_activa boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('set_funcion');
  if p_activa is null
     or not (
       p_clave in ('tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente', 'ubicacion_compartida', 'avisos_cercania')
       or p_clave ~ '^campo\.[a-z_]{1,40}$'
     ) then
    raise exception 'función no válida';
  end if;
  if p_usuario is not null and not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  if p_usuario is null then
    insert into acompanante.funciones(clave, usuario_id, activa)
    values (p_clave, null, p_activa)
    on conflict (clave) where usuario_id is null
    do update set activa = excluded.activa, actualizado = now();
  else
    insert into acompanante.funciones(clave, usuario_id, activa)
    values (p_clave, p_usuario, p_activa)
    on conflict (clave, usuario_id) where usuario_id is not null
    do update set activa = excluded.activa, actualizado = now();
  end if;
  perform acompanante.auditar_admin(
    'set_funcion', p_usuario, jsonb_build_object('clave', p_clave, 'activa', p_activa)
  );
end $$;

-- p_usuario null: solo lo global (lo que no está puesto se toma como activo).
-- Si no, la misma resolución que mis_funciones para esa persona.
create or replace function acompanante.admin_funciones(p_usuario uuid) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('ver_funciones');
  if p_usuario is not null and not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  perform acompanante.auditar_admin('ver_funciones', p_usuario, '{}'::jsonb);
  return acompanante.resolver_funciones(p_usuario);
end $$;

create or replace function acompanante.mis_funciones() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  return acompanante.resolver_funciones(auth.uid());
end $$;

-- ---------- RPC de usuario: exigen cuenta activa ----------

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.crear_grupo(p_nombre text, p_tipo text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare g uuid; clave text;
begin
  perform acompanante.exigir_activo();
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  if p_tipo not in ('familia', 'amigos') then raise exception 'tipo no válido'; end if;
  clave := acompanante.nueva_clave();
  insert into acompanante.grupos(nombre, tipo, clave_hash, clave_pista, creado_por)
    values (trim(p_nombre), p_tipo, acompanante.hash_clave(clave), right(replace(clave, '-', ''), 2), auth.uid()) returning id into g;
  insert into acompanante.miembros(grupo_id, usuario_id, rol) values (g, auth.uid(), 'admin');
  return jsonb_build_object('id', g, 'clave', clave);
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.unirse_grupo(p_clave text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare g acompanante.grupos;
begin
  perform acompanante.exigir_activo();
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  if (select count(*) from acompanante.intentos_clave where usuario_id = auth.uid() and ts > now() - interval '10 minutes') >= 10 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_clave(usuario_id) values (auth.uid());
  select * into g from acompanante.grupos where clave_hash = acompanante.hash_clave(p_clave) for update;
  if not found then raise exception 'clave no válida'; end if;
  -- Quien ya es miembro no consume un uso, aunque la invitación esté agotada o caducada.
  if exists (select 1 from acompanante.miembros where grupo_id = g.id and usuario_id = auth.uid()) then
    return jsonb_build_object('id', g.id, 'nombre', g.nombre, 'tipo', g.tipo);
  end if;
  if g.clave_caduca is not null and g.clave_caduca <= now() then raise exception 'clave caducada'; end if;
  if g.clave_usos_restantes is not null and g.clave_usos_restantes < 1 then raise exception 'clave sin usos'; end if;
  insert into acompanante.miembros(grupo_id, usuario_id) values (g.id, auth.uid());
  if g.clave_usos_restantes is not null then
    update acompanante.grupos set clave_usos_restantes = clave_usos_restantes - 1 where id = g.id;
  end if;
  return jsonb_build_object('id', g.id, 'nombre', g.nombre, 'tipo', g.tipo);
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.regenerar_clave(p_grupo uuid) returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare clave text;
begin
  perform acompanante.exigir_activo();
  if not acompanante.es_admin(p_grupo) then raise exception 'solo el administrador'; end if;
  clave := acompanante.nueva_clave();
  update acompanante.grupos
     set clave_hash = acompanante.hash_clave(clave),
         clave_pista = right(replace(clave, '-', ''), 2),
         clave_caduca = null,
         clave_usos_restantes = null
   where id = p_grupo;
  return clave;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.anadir_miembro(p_grupo uuid, p_usuario text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); u acompanante.perfiles; inv uuid; creada timestamptz;
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if not acompanante.es_admin(p_grupo) then raise exception 'solo el administrador'; end if;
  select * into u from acompanante.perfiles where usuario = lower(trim(p_usuario));
  if not found then raise exception 'no existe ese usuario'; end if;
  if exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = u.id) then
    return jsonb_build_object('id', u.id, 'usuario', u.usuario, 'nombre', u.nombre, 'invitacion', null, 'estado', 'ya es miembro');
  end if;
  select id, creado into inv, creada from acompanante.invitaciones where grupo_id = p_grupo and para = u.id and estado = 'pendiente';
  if found then
    -- Una invitación caducada (7 días) se renueva si el admin vuelve a invitar.
    if creada <= now() - interval '7 days' then
      update acompanante.invitaciones set creado = now() where id = inv;
    end if;
    return jsonb_build_object('id', u.id, 'usuario', u.usuario, 'nombre', u.nombre, 'invitacion', inv, 'estado', 'pendiente');
  end if;
  begin
    insert into acompanante.invitaciones(grupo_id, de, para) values (p_grupo, yo, u.id) returning id into inv;
  exception when unique_violation then
    select id into inv from acompanante.invitaciones where grupo_id = p_grupo and para = u.id and estado = 'pendiente';
  end;
  return jsonb_build_object('id', u.id, 'usuario', u.usuario, 'nombre', u.nombre, 'invitacion', inv, 'estado', 'pendiente');
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.quitar_miembro(p_grupo uuid, p_usuario_id uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  perform 1 from acompanante.grupos where id = p_grupo for update;
  if not (acompanante.es_admin(p_grupo) or p_usuario_id = auth.uid()) then raise exception 'solo el administrador'; end if;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = p_usuario_id) then
    return;
  end if;
  perform acompanante.comprobar_salida_admin(p_grupo, p_usuario_id);
  delete from acompanante.miembros where grupo_id = p_grupo and usuario_id = p_usuario_id;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.compartir_ubicacion(p_grupo uuid, p_activo boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  update acompanante.miembros set comparte_ubicacion = p_activo where grupo_id = p_grupo and usuario_id = auth.uid();
end
$$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.mis_grupos() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  return (
select coalesce(jsonb_agg(jsonb_build_object(
    'id', g.id, 'nombre', g.nombre, 'tipo', g.tipo, 'radio_cerca_m', g.radio_cerca_m,
    'mi_rol', yo.rol, 'comparto_ubicacion', yo.comparte_ubicacion,
    'invisible_hasta', case when yo.invisible_hasta > now() then yo.invisible_hasta end,
    'solo_con_tareas', yo.solo_con_tareas,
    'clave_caduca', case when yo.rol = 'admin' then g.clave_caduca end,
    'clave_usos_restantes', case when yo.rol = 'admin' then g.clave_usos_restantes end,
    'miembros', (select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'usuario', p.usuario, 'nombre', p.nombre, 'rol', m.rol) order by p.nombre), '[]'::jsonb)
                 from acompanante.miembros m join acompanante.perfiles p on p.id = m.usuario_id where m.grupo_id = g.id)
  ) order by g.nombre), '[]'::jsonb)
  from acompanante.miembros yo join acompanante.grupos g on g.id = yo.grupo_id
  where yo.usuario_id = auth.uid()
  );
end
$$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.guardar_sitio(p_id uuid, p_nombre text, p_persona text, p_lat double precision, p_lon double precision, p_radio_m int, p_tipo text)
returns uuid language plpgsql security definer set search_path = acompanante, extensions, pg_temp as $$
declare k text; sid uuid := coalesce(p_id, gen_random_uuid()); blob bytea;
begin
  perform acompanante.exigir_activo();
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

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.mis_sitios() returns jsonb
language plpgsql stable security definer set search_path = acompanante, extensions, pg_temp as $$
declare k text; r jsonb;
begin
  perform acompanante.exigir_activo();
  select valor into k from acompanante.secretos where nombre = 'clave_sitios';
  select coalesce(jsonb_agg(jsonb_build_object('id', s.id, 'nombre', s.nombre, 'persona', s.persona, 'radio_m', s.radio_m, 'tipo', s.tipo,
     'pos', case when s.pos_cifrada is null then null else extensions.pgp_sym_decrypt(s.pos_cifrada, k)::jsonb end) order by s.nombre), '[]'::jsonb)
    into r from acompanante.sitios s where s.duenyo = auth.uid();
  return r;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.actualizar_ubicacion(p_lat double precision, p_lon double precision) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  yo uuid := auth.uid();
  rejilla double precision := 0.003;
  la double precision;
  lo double precision;
  ttl interval := (coalesce((select valor from acompanante.config where clave = 'ubic_ttl_min'), '15') || ' minutes')::interval;
  horas interval := (coalesce((select valor from acompanante.config where clave = 'avisos_cada_h'), '3') || ' hours')::interval;
  avisos jsonb := '[]'::jsonb;
  r record;
  d double precision;
  mi_nombre text;
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if p_lat is null or p_lon is null or p_lat < -90 or p_lat > 90 or p_lon < -180 or p_lon > 180 then raise exception 'posición no válida'; end if;
  la := round((p_lat / rejilla)::numeric) * rejilla;
  lo := round((p_lon / rejilla)::numeric) * rejilla;
  if not exists (select 1 from acompanante.miembros where usuario_id = yo and acompanante.miembro_elegible(yo, grupo_id)) then
    delete from acompanante.ubicaciones_aprox where usuario_id = yo;
    return jsonb_build_object('avisos', '[]'::jsonb, 'motivo',
      case when not exists (select 1 from acompanante.miembros where usuario_id = yo and comparte_ubicacion)
           then 'no compartes ubicación en ningún grupo'
           else 'invisible o sin tareas con tus grupos' end);
  end if;
  insert into acompanante.ubicaciones_aprox(usuario_id, lat_aprox, lon_aprox, actualizado) values (yo, la, lo, now())
    on conflict (usuario_id) do update set lat_aprox = excluded.lat_aprox, lon_aprox = excluded.lon_aprox, actualizado = now();
  delete from acompanante.ubicaciones_aprox where actualizado < now() - ttl;
  select nombre into mi_nombre from acompanante.perfiles where id = yo;

  for r in
    select distinct on (t.id, mo.usuario_id)
      t.id as tarea_id, t.texto, t.duenyo, t.asignado_a, t.compartida, g.id as grupo_id, g.radio_cerca_m,
      mo.usuario_id as otro_id, po.nombre as otro_nombre, u.lat_aprox, u.lon_aprox
    from acompanante.miembros my
    join acompanante.grupos g on g.id = my.grupo_id
    join acompanante.miembros mo on mo.grupo_id = g.id and mo.usuario_id <> yo
    join acompanante.ubicaciones_aprox u on u.usuario_id = mo.usuario_id and u.actualizado >= now() - ttl
    join acompanante.perfiles po on po.id = mo.usuario_id
    join acompanante.tareas t on t.estado = 'pendiente'
      and ((t.duenyo = yo and t.asignado_a = mo.usuario_id)
           or (t.duenyo = mo.usuario_id and t.asignado_a = yo)
           -- Fuera de alcance por ahora: una compartida cuyo dueño no es ninguno de los dos no avisa.
           or (t.compartida and t.grupo_id = g.id and t.duenyo in (yo, mo.usuario_id)))
    where my.usuario_id = yo
      and acompanante.miembro_elegible(yo, g.id)
      and acompanante.miembro_elegible(mo.usuario_id, g.id)
    order by t.id, mo.usuario_id, g.radio_cerca_m desc
  loop
    d := 6371000 * 2 * asin(sqrt(power(sin(radians(r.lat_aprox - la) / 2), 2) + cos(radians(la)) * cos(radians(r.lat_aprox)) * power(sin(radians(r.lon_aprox - lo) / 2), 2)));
    if d <= r.radio_cerca_m then
      -- freno: un aviso por pareja y tarea cada N horas (sea quien sea el que se mueve)
      if exists (select 1 from acompanante.avisos_throttle th where th.tarea = r.tarea_id
                 and ((th.a = yo and th.b = r.otro_id) or (th.a = r.otro_id and th.b = yo)) and th.ultimo > now() - horas) then
        continue;
      end if;
      insert into acompanante.avisos_throttle(a, b, tarea, ultimo) values (yo, r.otro_id, r.tarea_id, now())
        on conflict (a, b, tarea) do update set ultimo = now();
      if r.compartida then
        insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values
          (yo, r.otro_id, r.grupo_id, r.tarea_id, 'Estás cerca de ' || r.otro_nombre || ': hay una tarea del grupo pendiente «' || r.texto || '»'),
          (r.otro_id, yo, r.grupo_id, r.tarea_id, 'Estás cerca de ' || mi_nombre || ': hay una tarea del grupo pendiente «' || r.texto || '»');
      else
        insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values (yo, r.otro_id, r.grupo_id, r.tarea_id,
          case when r.duenyo = yo then 'Estás cerca de ' || r.otro_nombre || ': puedes resolver tu tarea pendiente «' || r.texto || '»'
               else 'Estás cerca de ' || r.otro_nombre || ', que tiene algo pendiente contigo: «' || r.texto || '»' end);
        insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values (r.otro_id, yo, r.grupo_id, r.tarea_id,
          case when r.duenyo = r.otro_id then 'Estás cerca de ' || mi_nombre || ': puedes resolver tu tarea pendiente «' || r.texto || '»'
               else mi_nombre || ' está cerca y tiene algo pendiente contigo: «' || r.texto || '»' end);
      end if;
      avisos := avisos || jsonb_build_object('otro', r.otro_nombre, 'tarea', r.texto);
    end if;
  end loop;
  return jsonb_build_object('avisos', avisos);
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.mis_avisos(p_desde timestamptz default null) returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  return (
select coalesce(jsonb_agg(jsonb_build_object('id', a.id, 'texto', a.texto, 'creado', a.creado, 'tarea_id', a.tarea_id) order by a.creado), '[]'::jsonb)
  from acompanante.avisos_cercania a where a.para = auth.uid() and (p_desde is null or a.creado > p_desde) and a.creado > now() - interval '1 day'
  );
end
$$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.dejar_de_compartir() returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  delete from acompanante.ubicaciones_aprox where usuario_id = auth.uid();
end
$$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.completar_tarea(p_tarea uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  select * into t from acompanante.tareas where id = p_tarea for update;
  if not found or not (t.duenyo = yo or t.asignado_a = yo
                       or (t.compartida and exists (select 1 from acompanante.miembros where grupo_id = t.grupo_id and usuario_id = yo))) then
    raise exception 'tarea no encontrada';
  end if;
  if t.estado = 'cancelada' then raise exception 'la tarea está cancelada'; end if;
  if t.estado = 'hecha' then return; end if;   -- idempotente
  update acompanante.tareas set estado = 'hecha' where id = p_tarea;   -- tareas_proteger pone completada_por/en y actualizado
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.mis_tareas() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  return (
select coalesce(jsonb_agg(jsonb_build_object(
      'id', t.id, 'texto', t.texto, 'estado', t.estado, 'origen', t.origen,
      'relacion', case when t.duenyo = auth.uid() then 'mia' when t.asignado_a = auth.uid() then 'para_mi' else 'grupo' end,
      'duenyo', t.duenyo, 'duenyo_nombre', pd.nombre,
      -- relacion grupo: ni el id ni el nombre del sitio privado del dueño
      'sitio_id', case when t.duenyo = auth.uid() or t.asignado_a = auth.uid() then t.sitio_id end,
      'sitio_nombre', case when t.duenyo = auth.uid() or t.asignado_a = auth.uid() then s.nombre end,
      'asignado_a', t.asignado_a, 'asignado_nombre', pa.nombre,
      'grupo_id', t.grupo_id, 'grupo_nombre', g.nombre, 'compartida', t.compartida,
      'completada_por', t.completada_por, 'completada_por_nombre', pc.nombre, 'completada_en', t.completada_en,
      'creado', t.creado, 'actualizado', t.actualizado)
    order by (t.estado = 'pendiente') desc, t.creado desc), '[]'::jsonb)
  from (select * from acompanante.tareas tt
         where (tt.duenyo = auth.uid() or tt.asignado_a = auth.uid()
                or (tt.compartida and exists (select 1 from acompanante.miembros m where m.grupo_id = tt.grupo_id and m.usuario_id = auth.uid())))
           and (tt.estado = 'pendiente' or tt.actualizado > now() - interval '30 days')
         order by tt.creado desc limit 500) t
  join acompanante.perfiles pd on pd.id = t.duenyo
  left join acompanante.sitios s on s.id = t.sitio_id            -- solo el nombre del sitio, nunca sus coordenadas
  left join acompanante.perfiles pa on pa.id = t.asignado_a
  left join acompanante.perfiles pc on pc.id = t.completada_por
  left join acompanante.grupos g on g.id = t.grupo_id
  );
end
$$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.salir_grupo(p_grupo uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  perform 1 from acompanante.grupos where id = p_grupo for update;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo) then
    raise exception 'no eres miembro de ese grupo';
  end if;
  -- último admin con más gente → transferir_admin; último miembro → borrar_grupo. No se borra solo.
  perform acompanante.comprobar_salida_admin(p_grupo, yo);
  delete from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo;   -- miembros_al_salir limpia las tareas
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.transferir_admin(p_grupo uuid, p_usuario uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo and rol = 'admin') then
    raise exception 'solo el administrador';
  end if;
  if p_usuario is null or p_usuario = yo then raise exception 'elige a otro miembro'; end if;
  update acompanante.miembros set rol = 'admin' where grupo_id = p_grupo and usuario_id = p_usuario;
  if not found then raise exception 'no es miembro de ese grupo'; end if;
  update acompanante.miembros set rol = 'miembro' where grupo_id = p_grupo and usuario_id = yo;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.borrar_grupo(p_grupo uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); afectados uuid[];
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo and rol = 'admin') then
    raise exception 'solo el administrador';
  end if;
  select array_agg(usuario_id) into afectados from acompanante.miembros where grupo_id = p_grupo;
  update acompanante.tareas set compartida = false where grupo_id = p_grupo and compartida;
  delete from acompanante.miembros where grupo_id = p_grupo;      -- dispara miembros_al_salir por cada uno
  delete from acompanante.grupos where id = p_grupo;              -- avisos_cercania del grupo: on delete cascade
  perform acompanante.purgar_ubicacion_si_no_elegible(u) from unnest(coalesce(afectados, '{}')) u;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.fijar_visibilidad(p_grupo uuid, p_hasta timestamptz, p_solo_con_tareas boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if p_hasta is not null and p_hasta > now() + interval '1 year' then raise exception 'fecha no válida'; end if;
  update acompanante.miembros
     set invisible_hasta = case when p_hasta is null or p_hasta <= now() then null else p_hasta end,
         solo_con_tareas = coalesce(p_solo_con_tareas, solo_con_tareas)
   where grupo_id = p_grupo and usuario_id = yo;
  if not found then raise exception 'no eres miembro de ese grupo'; end if;
  perform acompanante.purgar_ubicacion_si_no_elegible(yo);
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.rotar_clave(p_grupo uuid, p_horas int default 48, p_usos int default 10) returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare clave text; horas int := p_horas; usos int := p_usos;
begin
  perform acompanante.exigir_activo();
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  if not acompanante.es_admin(p_grupo) then raise exception 'solo el administrador'; end if;
  if horas is null then horas := 48; end if;
  if usos is null then usos := 10; end if;
  if horas < 24 or horas > 72 then raise exception 'caducidad no válida'; end if;
  if usos < 1 or usos > 100 then raise exception 'usos no válidos'; end if;
  clave := acompanante.nueva_clave();
  update acompanante.grupos
     set clave_hash = acompanante.hash_clave(clave),
         clave_pista = right(replace(clave, '-', ''), 2),
         clave_caduca = now() + make_interval(hours => horas),
         clave_usos_restantes = usos
   where id = p_grupo;
  return clave;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.mis_invitaciones() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  return coalesce((
    select jsonb_agg(jsonb_build_object(
      'id', i.id, 'grupo_id', i.grupo_id, 'grupo_nombre', g.nombre, 'grupo_tipo', g.tipo,
      'de', i.de, 'de_nombre', p.nombre, 'creado', i.creado
    ) order by i.creado)
    from acompanante.invitaciones i
    join acompanante.grupos g on g.id = i.grupo_id
    join acompanante.perfiles p on p.id = i.de
    where i.para = auth.uid() and i.estado = 'pendiente' and i.creado > now() - interval '7 days'
  ), '[]'::jsonb);
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.aceptar_invitacion(p_invitacion uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); inv acompanante.invitaciones;
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  select * into inv from acompanante.invitaciones where id = p_invitacion and para = yo for update;
  if not found then raise exception 'invitación no encontrada'; end if;
  if inv.estado = 'pendiente' and inv.creado <= now() - interval '7 days' then
    raise exception 'invitación caducada';
  end if;
  if inv.estado <> 'pendiente' then raise exception 'invitación ya resuelta'; end if;
  insert into acompanante.miembros(grupo_id, usuario_id) values (inv.grupo_id, yo) on conflict do nothing;
  update acompanante.invitaciones set estado = 'aceptada', resuelto = now() where id = inv.id;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.rechazar_invitacion(p_invitacion uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); inv acompanante.invitaciones;
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  select * into inv from acompanante.invitaciones where id = p_invitacion and para = yo for update;
  if not found then raise exception 'invitación no encontrada'; end if;
  if inv.estado <> 'pendiente' then raise exception 'invitación ya resuelta'; end if;
  update acompanante.invitaciones set estado = 'rechazada', resuelto = now() where id = inv.id;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean, p_origen text default 'app')
returns uuid language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  yo uuid := auth.uid();
  t text := btrim(coalesce(p_texto, ''));
  asig uuid := p_asignado;
  nueva uuid;
  pendientes int;
  orig text := btrim(coalesce(p_origen, ''));
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if length(t) < 1 or length(t) > 500 then raise exception 'texto no válido'; end if;
  if orig not in ('app', 'chat') then raise exception 'origen no válido'; end if;
  if asig = yo then asig := null; end if;
  if coalesce(p_compartida, false) then
    if p_grupo is null then raise exception 'una tarea compartida necesita grupo'; end if;
    if asig is not null then raise exception 'una tarea compartida no lleva asignado'; end if;
  end if;
  if p_grupo is not null and not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo) then
    raise exception 'no eres miembro de ese grupo';
  end if;
  -- Frenos (no se reinician al borrar tareas). authenticated no puede insertar al margen de esta función.
  perform pg_advisory_xact_lock(hashtext('acompanante.tareas:' || yo::text));
  delete from acompanante.tareas_freno where usuario_id = yo and ts < now() - interval '2 days';
  if (select count(*) from acompanante.tareas_freno where usuario_id = yo and ts > now() - interval '1 hour') >= 60 then
    raise exception 'demasiadas tareas';
  end if;
  if asig is not null and (select count(*) from acompanante.tareas_freno
        where usuario_id = yo and asignado_a = asig and ts > now() - interval '1 day') >= 20 then
    raise exception 'demasiadas tareas para esa persona';
  end if;
  select count(*) into pendientes from acompanante.tareas where duenyo = yo and estado = 'pendiente';
  if pendientes >= 500 then raise exception 'demasiadas tareas pendientes'; end if;
  insert into acompanante.tareas_freno(usuario_id, asignado_a) values (yo, asig);
  -- el resto (asignado del grupo, sitio propio) lo comprueba el trigger tareas_validar
  insert into acompanante.tareas(duenyo, texto, sitio_id, asignado_a, grupo_id, compartida, origen)
    values (yo, t, p_sitio, asig, p_grupo, coalesce(p_compartida, false), orig)
  returning id into nueva;
  return nueva;
end $$;

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.cambiar_sitio_tarea(p_tarea uuid, p_sitio uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
  perform acompanante.exigir_activo();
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

-- v3.3: exige cuenta activa. El resto del cuerpo es el de producción.
create or replace function acompanante.reabrir_tarea(p_tarea uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  select * into t from acompanante.tareas where id = p_tarea for update;
  -- La misma regla que completar_tarea. «is distinct from» porque asignado_a null
  -- haría que «asignado_a = yo» fuera unknown y un ajeno colaría.
  if not found
     or (t.duenyo is distinct from yo
         and t.asignado_a is distinct from yo
         and not (t.compartida and exists (select 1 from acompanante.miembros where grupo_id = t.grupo_id and usuario_id = yo))) then
    raise exception 'no autorizado';
  end if;
  if t.estado is distinct from 'hecha' then raise exception 'la tarea no está hecha'; end if;
  update acompanante.tareas
     set estado = 'pendiente', completada_por = null, completada_en = null, actualizado = clock_timestamp()
   where id = p_tarea;
end $$;

-- ---------- RLS: una cuenta inactiva no lee ni escribe por la vía directa ----------
-- yo_activo() filtra (el SELECT queda vacío). Las RPC, en cambio, lanzan
-- «cuenta desactivada». Así un SELECT no se convierte en error 500.

drop policy if exists perfiles_ver on acompanante.perfiles;
create policy perfiles_ver on acompanante.perfiles for select to authenticated
  using (acompanante.yo_activo() and (id = auth.uid() or acompanante.comparten_grupo(id)));
drop policy if exists perfiles_editar on acompanante.perfiles;
create policy perfiles_editar on acompanante.perfiles for update to authenticated
  using (acompanante.yo_activo() and id = auth.uid())
  with check (acompanante.yo_activo() and id = auth.uid());

drop policy if exists grupos_ver on acompanante.grupos;
create policy grupos_ver on acompanante.grupos for select to authenticated
  using (acompanante.yo_activo() and acompanante.es_miembro(id));

drop policy if exists miembros_ver on acompanante.miembros;
create policy miembros_ver on acompanante.miembros for select to authenticated
  using (acompanante.yo_activo() and acompanante.es_miembro(grupo_id));

drop policy if exists sitios_duenyo on acompanante.sitios;
create policy sitios_duenyo on acompanante.sitios for all to authenticated
  using (acompanante.yo_activo() and duenyo = auth.uid())
  with check (acompanante.yo_activo() and duenyo = auth.uid());

drop policy if exists tareas_ver on acompanante.tareas;
create policy tareas_ver on acompanante.tareas for select to authenticated
  using (acompanante.yo_activo() and (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id))));
drop policy if exists tareas_editar on acompanante.tareas;
create policy tareas_editar on acompanante.tareas for update to authenticated
  using (acompanante.yo_activo() and (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id))))
  with check (acompanante.yo_activo() and (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id))));
drop policy if exists tareas_borrar on acompanante.tareas;
create policy tareas_borrar on acompanante.tareas for delete to authenticated
  using (acompanante.yo_activo() and duenyo = auth.uid());

drop policy if exists avisos_ver on acompanante.avisos_cercania;
create policy avisos_ver on acompanante.avisos_cercania for select to authenticated
  using (acompanante.yo_activo() and para = auth.uid());

create or replace view acompanante.tareas_visibles
with (security_barrier = true) as
select t.id, t.duenyo, t.texto, t.estado, t.origen,
       case when t.duenyo = auth.uid() or t.asignado_a = auth.uid() then t.sitio_id end as sitio_id,
       t.asignado_a, t.grupo_id, t.compartida, t.completada_por, t.completada_en, t.creado, t.actualizado
  from acompanante.tareas t
 where acompanante.yo_activo()
   and (t.duenyo = auth.uid()
        or t.asignado_a = auth.uid()
        or (t.compartida and acompanante.es_miembro(t.grupo_id)));
revoke all on acompanante.tareas_visibles from public, anon;
grant select on acompanante.tareas_visibles to authenticated;

-- ---------- permisos ----------
revoke all on function acompanante.exigir_activo() from public, anon, authenticated;
revoke all on function acompanante.exigir_superadmin(text) from public, anon, authenticated;
revoke all on function acompanante.auditar_admin(text, uuid, jsonb) from public, anon, authenticated;
revoke all on function acompanante.resolver_funciones(uuid) from public, anon, authenticated;

revoke all on function acompanante.yo_activo() from public, anon;
grant execute on function acompanante.yo_activo() to authenticated;

do $$ declare f text; begin
  foreach f in array array[
    'es_superadmin()',
    'admin_rotar_codigo_familia()',
    'admin_usuarios()',
    'admin_set_activo(uuid, boolean)',
    'admin_reset_password(uuid)',
    'admin_set_funcion(text, uuid, boolean)',
    'admin_funciones(uuid)',
    'mis_funciones()'
  ]
  loop
    execute format('revoke all on function acompanante.%s from public, anon', f);
    execute format('grant execute on function acompanante.%s to authenticated', f);
  end loop;
end $$;
