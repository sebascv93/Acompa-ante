-- Acompañante v3.3 — marcha atrás.
-- Restaura las RPC de usuario como estaban tras v3.1 (sin exigir_activo),
-- la vista y las políticas de v3_grupos/v2, y quita tablas, funciones y perfiles.activo.
-- Idempotente. No toca los ficheros de v3_grupos, v3.1 ni v3.2.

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

create or replace function acompanante.regenerar_clave(p_grupo uuid) returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare clave text;
begin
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

create or replace function acompanante.anadir_miembro(p_grupo uuid, p_usuario text) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); u acompanante.perfiles; inv uuid; creada timestamptz;
begin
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

create or replace function acompanante.quitar_miembro(p_grupo uuid, p_usuario_id uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  perform 1 from acompanante.grupos where id = p_grupo for update;
  if not (acompanante.es_admin(p_grupo) or p_usuario_id = auth.uid()) then raise exception 'solo el administrador'; end if;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = p_usuario_id) then
    return;
  end if;
  perform acompanante.comprobar_salida_admin(p_grupo, p_usuario_id);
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
    'invisible_hasta', case when yo.invisible_hasta > now() then yo.invisible_hasta end,
    'solo_con_tareas', yo.solo_con_tareas,
    'clave_caduca', case when yo.rol = 'admin' then g.clave_caduca end,
    'clave_usos_restantes', case when yo.rol = 'admin' then g.clave_usos_restantes end,
    'miembros', (select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'usuario', p.usuario, 'nombre', p.nombre, 'rol', m.rol) order by p.nombre), '[]'::jsonb)
                 from acompanante.miembros m join acompanante.perfiles p on p.id = m.usuario_id where m.grupo_id = g.id)
  ) order by g.nombre), '[]'::jsonb)
  from acompanante.miembros yo join acompanante.grupos g on g.id = yo.grupo_id
  where yo.usuario_id = auth.uid();
$$;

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

create or replace function acompanante.mis_avisos(p_desde timestamptz default null) returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select coalesce(jsonb_agg(jsonb_build_object('id', a.id, 'texto', a.texto, 'creado', a.creado, 'tarea_id', a.tarea_id) order by a.creado), '[]'::jsonb)
  from acompanante.avisos_cercania a where a.para = auth.uid() and (p_desde is null or a.creado > p_desde) and a.creado > now() - interval '1 day';
$$;

create or replace function acompanante.dejar_de_compartir() returns void
language sql security definer set search_path = acompanante, pg_temp as $$
  delete from acompanante.ubicaciones_aprox where usuario_id = auth.uid();
$$;

create or replace function acompanante.completar_tarea(p_tarea uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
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

create or replace function acompanante.mis_tareas() returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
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
  left join acompanante.grupos g on g.id = t.grupo_id;
$$;

create or replace function acompanante.salir_grupo(p_grupo uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  if yo is null then raise exception 'sin sesión'; end if;
  perform 1 from acompanante.grupos where id = p_grupo for update;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo) then
    raise exception 'no eres miembro de ese grupo';
  end if;
  -- último admin con más gente → transferir_admin; último miembro → borrar_grupo. No se borra solo.
  perform acompanante.comprobar_salida_admin(p_grupo, yo);
  delete from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo;   -- miembros_al_salir limpia las tareas
end $$;

create or replace function acompanante.transferir_admin(p_grupo uuid, p_usuario uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  if yo is null then raise exception 'sin sesión'; end if;
  if not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo and rol = 'admin') then
    raise exception 'solo el administrador';
  end if;
  if p_usuario is null or p_usuario = yo then raise exception 'elige a otro miembro'; end if;
  update acompanante.miembros set rol = 'admin' where grupo_id = p_grupo and usuario_id = p_usuario;
  if not found then raise exception 'no es miembro de ese grupo'; end if;
  update acompanante.miembros set rol = 'miembro' where grupo_id = p_grupo and usuario_id = yo;
end $$;

create or replace function acompanante.borrar_grupo(p_grupo uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); afectados uuid[];
begin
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

create or replace function acompanante.fijar_visibilidad(p_grupo uuid, p_hasta timestamptz, p_solo_con_tareas boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  if yo is null then raise exception 'sin sesión'; end if;
  if p_hasta is not null and p_hasta > now() + interval '1 year' then raise exception 'fecha no válida'; end if;
  update acompanante.miembros
     set invisible_hasta = case when p_hasta is null or p_hasta <= now() then null else p_hasta end,
         solo_con_tareas = coalesce(p_solo_con_tareas, solo_con_tareas)
   where grupo_id = p_grupo and usuario_id = yo;
  if not found then raise exception 'no eres miembro de ese grupo'; end if;
  perform acompanante.purgar_ubicacion_si_no_elegible(yo);
end $$;

create or replace function acompanante.rotar_clave(p_grupo uuid, p_horas int default 48, p_usos int default 10) returns text
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare clave text; horas int := p_horas; usos int := p_usos;
begin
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

create or replace function acompanante.mis_invitaciones() returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
begin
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

create or replace function acompanante.aceptar_invitacion(p_invitacion uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); inv acompanante.invitaciones;
begin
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

create or replace function acompanante.rechazar_invitacion(p_invitacion uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); inv acompanante.invitaciones;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  select * into inv from acompanante.invitaciones where id = p_invitacion and para = yo for update;
  if not found then raise exception 'invitación no encontrada'; end if;
  if inv.estado <> 'pendiente' then raise exception 'invitación ya resuelta'; end if;
  update acompanante.invitaciones set estado = 'rechazada', resuelto = now() where id = inv.id;
end $$;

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

create or replace function acompanante.cambiar_sitio_tarea(p_tarea uuid, p_sitio uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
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

create or replace function acompanante.reabrir_tarea(p_tarea uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t acompanante.tareas;
begin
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

-- Vista y políticas como quedaron en v3_grupos / v2 (sin yo_activo).
create or replace view acompanante.tareas_visibles
with (security_barrier = true) as
select t.id, t.duenyo, t.texto, t.estado, t.origen,
       case when t.duenyo = auth.uid() or t.asignado_a = auth.uid() then t.sitio_id end as sitio_id,
       t.asignado_a, t.grupo_id, t.compartida, t.completada_por, t.completada_en, t.creado, t.actualizado
  from acompanante.tareas t
 where t.duenyo = auth.uid()
    or t.asignado_a = auth.uid()
    or (t.compartida and acompanante.es_miembro(t.grupo_id));
revoke all on acompanante.tareas_visibles from public, anon;
grant select on acompanante.tareas_visibles to authenticated;

drop policy if exists perfiles_ver on acompanante.perfiles;
create policy perfiles_ver on acompanante.perfiles for select to authenticated
  using (id = auth.uid() or acompanante.comparten_grupo(id));
drop policy if exists perfiles_editar on acompanante.perfiles;
create policy perfiles_editar on acompanante.perfiles for update to authenticated
  using (id = auth.uid()) with check (id = auth.uid());

drop policy if exists grupos_ver on acompanante.grupos;
create policy grupos_ver on acompanante.grupos for select to authenticated
  using (acompanante.es_miembro(id));

drop policy if exists miembros_ver on acompanante.miembros;
create policy miembros_ver on acompanante.miembros for select to authenticated
  using (acompanante.es_miembro(grupo_id));

drop policy if exists sitios_duenyo on acompanante.sitios;
create policy sitios_duenyo on acompanante.sitios for all to authenticated
  using (duenyo = auth.uid()) with check (duenyo = auth.uid());

drop policy if exists tareas_ver on acompanante.tareas;
create policy tareas_ver on acompanante.tareas for select to authenticated
  using (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id)));
drop policy if exists tareas_editar on acompanante.tareas;
create policy tareas_editar on acompanante.tareas for update to authenticated
  using (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id)))
  with check (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id)));
drop policy if exists tareas_borrar on acompanante.tareas;
create policy tareas_borrar on acompanante.tareas for delete to authenticated
  using (duenyo = auth.uid());

drop policy if exists avisos_ver on acompanante.avisos_cercania;
create policy avisos_ver on acompanante.avisos_cercania for select to authenticated
  using (para = auth.uid());

drop function if exists acompanante.es_superadmin();
drop function if exists acompanante.admin_rotar_codigo_familia();
drop function if exists acompanante.admin_usuarios();
drop function if exists acompanante.admin_set_activo(uuid, boolean);
drop function if exists acompanante.admin_reset_password(uuid);
drop function if exists acompanante.admin_set_funcion(text, uuid, boolean);
drop function if exists acompanante.admin_funciones(uuid);
drop function if exists acompanante.mis_funciones();
drop function if exists acompanante.exigir_activo();
drop function if exists acompanante.yo_activo();
drop function if exists acompanante.exigir_superadmin(text);
drop function if exists acompanante.auditar_admin(text, uuid, jsonb);
drop function if exists acompanante.resolver_funciones(uuid);

drop table if exists acompanante.intentos_admin;
drop table if exists acompanante.auditoria_admin;
drop table if exists acompanante.funciones;
drop table if exists acompanante.superadmins;

alter table acompanante.perfiles drop column if exists activo;

select 'v3_3 admin revertido';
