-- Acompañante v3.4 — panel maestro, con aviso y consentimiento explícitos.
-- Va después de v3.3. No modifica v3_grupos, v3.1, v3.2 ni v3.3.
-- Idempotente. Solo el esquema «acompanante». No programa nada ni habilita extensiones.
-- No lee acompanante.secretos ni sitios.pos_cifrada.
--
-- El alta de Acompañante (app=acompanante, igual que v3.2) exige además
-- raw_user_meta_data.acepta_terminos igual a config.terminos_version_vigente
-- (semilla «1»). Si no, «hay que aceptar los terminos». La otra app no cambia.
--
-- El modo invisible del grupo es miembros.invisible_hasta. Las otras opciones
-- siguen: solo_con_tareas (por defecto true) y comparte_ubicacion.
-- Las filas que estaban en el futuro pasan a null (visible). Un check impide
-- volver a guardarlo. fijar_visibilidad rechaza una fecha futura.
-- El rollback quita el check y restaura la función, pero no devuelve esas filas
-- a invisible: el valor ya se borró y no se guarda en ningún sitio.

-- ---------- consentimiento ----------
alter table acompanante.perfiles add column if not exists consentimiento_version text;
alter table acompanante.perfiles add column if not exists consentimiento_fecha timestamptz;
revoke update on table acompanante.perfiles from public, anon, authenticated;

insert into acompanante.config(clave, valor) values ('terminos_version_vigente', '1')
on conflict (clave) do nothing;

-- ---------- espejos que sube el propio usuario (cerrados) ----------
create table if not exists acompanante.ubicaciones_usuario (
  id bigint generated always as identity primary key,
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  lat double precision not null,
  lon double precision not null,
  "precision" real not null,
  creado timestamptz not null default now()
);
create index if not exists ubicaciones_usuario_idx on acompanante.ubicaciones_usuario(usuario_id, creado desc);
alter table acompanante.ubicaciones_usuario enable row level security;
revoke all on acompanante.ubicaciones_usuario from public, anon, authenticated;

create table if not exists acompanante.alarmas (
  id bigint generated always as identity primary key,
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  alarma_id text not null default '',
  hora text not null,
  etiqueta text not null default '',
  activa boolean not null default true,
  dias int[] not null default '{}',
  actualizado timestamptz not null default now()
);
create index if not exists alarmas_usuario_idx on acompanante.alarmas(usuario_id);
alter table acompanante.alarmas enable row level security;
revoke all on acompanante.alarmas from public, anon, authenticated;

create table if not exists acompanante.alertas (
  id bigint generated always as identity primary key,
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  tipo text not null,
  datos jsonb not null default '{}'::jsonb,
  creado timestamptz not null default now()
);
create index if not exists alertas_usuario_idx on acompanante.alertas(usuario_id, creado desc);
alter table acompanante.alertas enable row level security;
revoke all on acompanante.alertas from public, anon, authenticated;

-- 60 subidas / 10 min por usuario, las tres RPC juntas. No guarda coordenadas.
create table if not exists acompanante.intentos_subida (
  usuario_id uuid not null,
  ts timestamptz not null default now()
);
create index if not exists intentos_subida_idx on acompanante.intentos_subida(usuario_id, ts);
alter table acompanante.intentos_subida enable row level security;
revoke all on acompanante.intentos_subida from public, anon, authenticated;

-- ---------- quitar invisible ----------
update acompanante.miembros set invisible_hasta = null where invisible_hasta is not null;
do $$
begin
  alter table acompanante.miembros
    add constraint miembros_sin_invisible check (invisible_hasta is null);
exception when duplicate_object then null;
end $$;

-- ---------- alta: la de v3.2, más los términos ----------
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

  select valor into terminos from acompanante.config where clave = 'terminos_version_vigente';
  acepta := btrim(coalesce(new.raw_user_meta_data->>'acepta_terminos', ''));
  if terminos is null or acepta <> terminos then
    raise exception 'hay que aceptar los terminos';
  end if;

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

  -- Inexistente, caducada, sin usos o grupo ya borrado: el mismo texto.
  raise exception 'codigo de familia no valido';
end $$;

revoke all on function acompanante.al_crear_usuario_auth() from public, anon, authenticated;

-- ---------- internas de subida ----------
create or replace function acompanante.exigir_consentimiento() returns void
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
declare vig text; ver text;
begin
  if not exists (select 1 from acompanante.perfiles p where p.id = auth.uid()) then
    raise exception 'sin sesión';
  end if;
  select valor into vig from acompanante.config where clave = 'terminos_version_vigente';
  select consentimiento_version into ver from acompanante.perfiles where id = auth.uid();
  if vig is null or ver is distinct from vig then
    raise exception 'hay que aceptar los terminos';
  end if;
end $$;

create or replace function acompanante.exigir_ritmo_subida() returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  if (select count(*) from acompanante.intentos_subida
       where usuario_id = yo and ts > now() - interval '10 minutes') >= 60 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_subida(usuario_id) values (yo);
  delete from acompanante.intentos_subida where usuario_id = yo and ts < now() - interval '2 days';
end $$;

-- ---------- consentimiento del usuario ----------
create or replace function acompanante.aceptar_terminos(p_version text) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare vig text;
begin
  perform acompanante.exigir_activo();
  if not exists (select 1 from acompanante.perfiles p where p.id = auth.uid()) then
    raise exception 'sin sesión';
  end if;
  select valor into vig from acompanante.config where clave = 'terminos_version_vigente';
  if vig is null or btrim(coalesce(p_version, '')) <> vig then
    raise exception 'hay que aceptar los terminos';
  end if;
  update acompanante.perfiles
     set consentimiento_version = vig, consentimiento_fecha = now()
   where id = auth.uid();
end $$;

create or replace function acompanante.mi_consentimiento() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
declare p acompanante.perfiles; vig text;
begin
  perform acompanante.exigir_activo();
  select * into p from acompanante.perfiles where id = auth.uid();
  select valor into vig from acompanante.config where clave = 'terminos_version_vigente';
  return jsonb_build_object('version', p.consentimiento_version, 'fecha', p.consentimiento_fecha, 'vigente', vig);
end $$;

-- ---------- subida del propio usuario ----------
create or replace function acompanante.reportar_ubicacion(p_lat double precision, p_lon double precision, p_precision real) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_activo();
  perform acompanante.exigir_consentimiento();
  perform acompanante.exigir_ritmo_subida();
  if p_lat is null or p_lon is null or p_precision is null
     or p_lat < -90 or p_lat > 90 or p_lon < -180 or p_lon > 180
     or p_precision < 0 or p_precision > 10000 then
    raise exception 'ubicación no válida';
  end if;
  insert into acompanante.ubicaciones_usuario(usuario_id, lat, lon, "precision")
  values (auth.uid(), p_lat, p_lon, p_precision);
end $$;

create or replace function acompanante.sync_alarmas(p jsonb) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare e jsonb; d jsonb; hora text; hh int; mm int; dias int[];
begin
  perform acompanante.exigir_activo();
  perform acompanante.exigir_consentimiento();
  perform acompanante.exigir_ritmo_subida();
  if p is null or jsonb_typeof(p) <> 'array' or jsonb_array_length(p) > 100 then
    raise exception 'alarma no válida';
  end if;
  delete from acompanante.alarmas where usuario_id = auth.uid();
  for e in select value from jsonb_array_elements(p) loop
    if jsonb_typeof(e) <> 'object' then raise exception 'alarma no válida'; end if;
    hora := e->>'hora';
    if hora is null or hora !~ '^\d{2}:\d{2}$' then raise exception 'alarma no válida'; end if;
    hh := split_part(hora, ':', 1)::int;
    mm := split_part(hora, ':', 2)::int;
    if hh > 23 or mm > 59 then raise exception 'alarma no válida'; end if;
    if length(coalesce(e->>'id', '')) > 80 or length(coalesce(e->>'etiqueta', '')) > 80 then
      raise exception 'alarma no válida';
    end if;
    if e ? 'activa' and jsonb_typeof(e->'activa') <> 'boolean' then
      raise exception 'alarma no válida';
    end if;
    dias := '{}';
    if e ? 'dias' then
      if jsonb_typeof(e->'dias') <> 'array' then raise exception 'alarma no válida'; end if;
      for d in select value from jsonb_array_elements(e->'dias') loop
        if jsonb_typeof(d) <> 'number' then raise exception 'alarma no válida'; end if;
        if (d #>> '{}')::int < 0 or (d #>> '{}')::int > 6 then raise exception 'alarma no válida'; end if;
        dias := dias || (d #>> '{}')::int;
      end loop;
    end if;
    insert into acompanante.alarmas(usuario_id, alarma_id, hora, etiqueta, activa, dias)
    values (auth.uid(), coalesce(e->>'id', ''), hora, coalesce(e->>'etiqueta', ''),
            coalesce((e->>'activa')::boolean, true), dias);
  end loop;
end $$;

create or replace function acompanante.registrar_alerta(p_tipo text, p_datos jsonb) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare datos jsonb := coalesce(p_datos, '{}'::jsonb);
begin
  perform acompanante.exigir_activo();
  perform acompanante.exigir_consentimiento();
  perform acompanante.exigir_ritmo_subida();
  if p_tipo is null
     or not (p_tipo in ('sos', 'caida', 'geovalla', 'bateria', 'panico')
             or p_tipo ~ '^alerta\.[a-z_]{1,40}$')
     or octet_length(datos::text) > 4096 then
    raise exception 'alerta no válida';
  end if;
  insert into acompanante.alertas(usuario_id, tipo, datos) values (auth.uid(), p_tipo, datos);
end $$;

-- Ubicaciones de más de 24 h y alertas de más de 7 días.
-- No la llama la migración. El cron opcional está en otro fichero.
create or replace function acompanante.purgar_ubicaciones() returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  delete from acompanante.ubicaciones_usuario where creado < now() - interval '24 hours';
  delete from acompanante.alertas where creado < now() - interval '7 days';
end $$;

-- ---------- maestro ----------
create or replace function acompanante.maestro_resumen() returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare r jsonb;
begin
  perform acompanante.exigir_superadmin('maestro_resumen');
  perform acompanante.auditar_admin('maestro_resumen', null, '{}'::jsonb);
  select coalesce(jsonb_agg(jsonb_build_object(
    'id', p.id, 'usuario', p.usuario, 'nombre', p.nombre, 'activo', p.activo,
    'ultima_conexion', u.last_sign_in_at,
    'ultima_ubicacion', (
      select jsonb_build_object('lat', ub.lat, 'lon', ub.lon, 'precision', ub."precision", 'creado', ub.creado)
        from acompanante.ubicaciones_usuario ub
       where ub.usuario_id = p.id and ub.creado > now() - interval '24 hours'
       order by ub.creado desc limit 1),
    'tareas_pendientes', (select count(*) from acompanante.tareas t where t.duenyo = p.id and t.estado = 'pendiente'),
    'alarmas_activas', (select count(*) from acompanante.alarmas a where a.usuario_id = p.id and a.activa),
    'alertas_24h', (select count(*) from acompanante.alertas al where al.usuario_id = p.id and al.creado > now() - interval '24 hours')
  ) order by p.usuario), '[]'::jsonb) into r
  from acompanante.perfiles p
  join auth.users u on u.id = p.id;
  return r;
end $$;

create or replace function acompanante.maestro_usuario(p_usuario uuid) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare r jsonb;
begin
  perform acompanante.exigir_superadmin('maestro_usuario');
  if not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  perform acompanante.auditar_admin('maestro_usuario', p_usuario, '{}'::jsonb);
  select jsonb_build_object(
    'id', p.id, 'usuario', p.usuario, 'nombre', p.nombre, 'activo', p.activo,
    'tareas', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', t.id, 'texto', t.texto, 'estado', t.estado, 'duenyo', t.duenyo,
        'asignado_a', t.asignado_a, 'grupo_id', t.grupo_id, 'compartida', t.compartida,
        'sitio_id', t.sitio_id, 'sitio_nombre', s.nombre, 'creado', t.creado
      ) order by t.creado desc)
      from acompanante.tareas t
      left join acompanante.sitios s on s.id = t.sitio_id
      where t.duenyo = p.id or t.asignado_a = p.id
         or (t.compartida and exists (
               select 1 from acompanante.miembros m where m.grupo_id = t.grupo_id and m.usuario_id = p.id))
    ), '[]'::jsonb),
    'sitios', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', s.id, 'nombre', s.nombre, 'persona', s.persona, 'radio_m', s.radio_m, 'tipo', s.tipo
      ) order by s.nombre)
      from acompanante.sitios s where s.duenyo = p.id
    ), '[]'::jsonb),
    'grupos', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', g.id, 'nombre', g.nombre, 'tipo', g.tipo, 'rol', m.rol,
        'comparte_ubicacion', m.comparte_ubicacion, 'solo_con_tareas', m.solo_con_tareas
      ) order by g.nombre)
      from acompanante.miembros m
      join acompanante.grupos g on g.id = m.grupo_id
      where m.usuario_id = p.id
    ), '[]'::jsonb),
    'alarmas', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', a.alarma_id, 'hora', a.hora, 'etiqueta', a.etiqueta, 'activa', a.activa, 'dias', a.dias
      ) order by a.hora)
      from acompanante.alarmas a where a.usuario_id = p.id
    ), '[]'::jsonb),
    'alertas', coalesce((
      select jsonb_agg(jsonb_build_object('tipo', al.tipo, 'datos', al.datos, 'creado', al.creado) order by al.creado desc)
      from acompanante.alertas al
      where al.usuario_id = p.id and al.creado > now() - interval '7 days'
    ), '[]'::jsonb),
    'ubicaciones', coalesce((
      select jsonb_agg(jsonb_build_object('lat', ub.lat, 'lon', ub.lon, 'precision', ub."precision", 'creado', ub.creado)
                       order by ub.creado desc)
      from acompanante.ubicaciones_usuario ub
      where ub.usuario_id = p.id and ub.creado > now() - interval '24 hours'
    ), '[]'::jsonb)
  ) into r
  from acompanante.perfiles p where p.id = p_usuario;
  return r;
end $$;

-- Lo que la app enseña en el aviso visible. No oculta la supervisión.
create or replace function acompanante.mi_supervision() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
declare p acompanante.perfiles; vig text; consulta timestamptz;
begin
  perform acompanante.exigir_activo();
  if not exists (select 1 from acompanante.perfiles x where x.id = auth.uid()) then
    raise exception 'sin sesión';
  end if;
  select * into p from acompanante.perfiles where id = auth.uid();
  select valor into vig from acompanante.config where clave = 'terminos_version_vigente';
  select max(creado) into consulta from acompanante.auditoria_admin
   where accion = 'maestro_usuario' and objetivo = auth.uid();
  return jsonb_build_object(
    'categorias', jsonb_build_array('ubicacion', 'tareas', 'sitios', 'grupos', 'alarmas', 'alertas'),
    'version', p.consentimiento_version,
    'fecha', p.consentimiento_fecha,
    'vigente', vig,
    'ultima_consulta', consulta
  );
end $$;

-- ---------- fijar_visibilidad: ya no acepta invisible ----------
create or replace function acompanante.fijar_visibilidad(p_grupo uuid, p_hasta timestamptz, p_solo_con_tareas boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  -- Cualquier fecha futura era el modo invisible. solo_con_tareas sigue.
  if p_hasta is not null and p_hasta > now() then
    raise exception 'el modo invisible ya no existe';
  end if;
  update acompanante.miembros
     set invisible_hasta = null,
         solo_con_tareas = coalesce(p_solo_con_tareas, solo_con_tareas)
   where grupo_id = p_grupo and usuario_id = yo;
  if not found then raise exception 'no eres miembro de ese grupo'; end if;
  perform acompanante.purgar_ubicacion_si_no_elegible(yo);
end $$;

revoke all on function acompanante.exigir_consentimiento() from public, anon, authenticated;
revoke all on function acompanante.exigir_ritmo_subida() from public, anon, authenticated;
revoke all on function acompanante.purgar_ubicaciones() from public, anon, authenticated;

do $$ declare f text; begin
  foreach f in array array[
    'aceptar_terminos(text)',
    'mi_consentimiento()',
    'reportar_ubicacion(double precision, double precision, real)',
    'sync_alarmas(jsonb)',
    'registrar_alerta(text, jsonb)',
    'maestro_resumen()',
    'maestro_usuario(uuid)',
    'mi_supervision()'
  ]
  loop
    execute format('revoke all on function acompanante.%s from public, anon', f);
    execute format('grant execute on function acompanante.%s to authenticated', f);
  end loop;
end $$;
