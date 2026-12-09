-- Deshace acompanante_v3_grupos.sql y deja el esquema como lo dejó acompanante_v2.sql.
-- Idempotente. No toca public, talon, menteiq ni el chat. No programa nada ni habilita extensiones.
-- Borra columnas de v3 (tareas compartidas, visibilidad, caducidad de la clave) y la tabla de invitaciones.
-- NO ejecutar en el proyecto real hasta que Lumi revise y Sebas dé el OK.
-- Orden de los ficheros: supabase/LEEME-ORDEN.md.

-- ---------- triggers de v3
drop trigger if exists tareas_validar on acompanante.tareas;
drop trigger if exists tareas_proteger on acompanante.tareas;
drop trigger if exists tareas_alta on acompanante.tareas;
drop trigger if exists miembros_al_salir on acompanante.miembros;

-- ---------- funciones de v2 que v3 sustituyó (cuerpo original de v2, misma firma)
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
      if exists (select 1 from acompanante.avisos_throttle th where th.tarea = r.tarea_id
                 and ((th.a = yo and th.b = r.otro_id) or (th.a = r.otro_id and th.b = yo)) and th.ultimo > now() - horas) then
        continue;
      end if;
      insert into acompanante.avisos_throttle(a, b, tarea, ultimo) values (yo, r.otro_id, r.tarea_id, now())
        on conflict (a, b, tarea) do update set ultimo = now();
      insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values (yo, r.otro_id, r.grupo_id, r.tarea_id,
        case when r.duenyo = yo then 'Estás cerca de ' || r.otro_nombre || ': puedes resolver tu tarea pendiente «' || r.texto || '»'
             else 'Estás cerca de ' || r.otro_nombre || ', que tiene algo pendiente contigo: «' || r.texto || '»' end);
      insert into acompanante.avisos_cercania(para, otro, grupo_id, tarea_id, texto) values (r.otro_id, yo, r.grupo_id, r.tarea_id,
        case when r.duenyo = r.otro_id then 'Estás cerca de ' || mi_nombre || ': puedes resolver tu tarea pendiente «' || r.texto || '»'
             else mi_nombre || ' está cerca y tiene algo pendiente contigo: «' || r.texto || '»' end);
      avisos := avisos || jsonb_build_object('otro', r.otro_nombre, 'tarea', r.texto);
    end if;
  end loop;
  return jsonb_build_object('avisos', avisos);
end $$;

-- ---------- funciones que solo existen en v3
drop function if exists acompanante.crear_tarea(text, uuid, uuid, uuid, boolean);
drop function if exists acompanante.completar_tarea(uuid);
drop function if exists acompanante.mis_tareas();
drop function if exists acompanante.salir_grupo(uuid);
drop function if exists acompanante.transferir_admin(uuid, uuid);
drop function if exists acompanante.borrar_grupo(uuid);
drop function if exists acompanante.fijar_visibilidad(uuid, timestamptz, boolean);
drop function if exists acompanante.rotar_clave(uuid, integer, integer);
drop function if exists acompanante.mis_invitaciones();
drop function if exists acompanante.aceptar_invitacion(uuid);
drop function if exists acompanante.rechazar_invitacion(uuid);
drop function if exists acompanante.tiene_tarea_en_grupo(uuid, uuid);
drop function if exists acompanante.miembro_elegible(uuid, uuid);
drop function if exists acompanante.purgar_ubicacion_si_no_elegible(uuid);
drop function if exists acompanante.comprobar_salida_admin(uuid, uuid);
drop function if exists acompanante.tareas_validar();
drop function if exists acompanante.tareas_proteger();
drop function if exists acompanante.tareas_alta();
drop function if exists acompanante.miembros_al_salir();

-- ---------- vista y permisos de tareas, como en v2
drop view if exists acompanante.tareas_visibles;
grant select, insert, update, delete on table acompanante.tareas to authenticated;

-- ---------- políticas de tareas, como en v2
drop policy if exists tareas_ver on acompanante.tareas;
create policy tareas_ver on acompanante.tareas for select to authenticated using (duenyo = auth.uid() or asignado_a = auth.uid());
drop policy if exists tareas_editar on acompanante.tareas;
create policy tareas_editar on acompanante.tareas for update to authenticated using (duenyo = auth.uid() or asignado_a = auth.uid())
  with check (duenyo = auth.uid() or asignado_a = auth.uid());
drop policy if exists tareas_crear on acompanante.tareas;
create policy tareas_crear on acompanante.tareas for insert to authenticated
  with check (duenyo = auth.uid() and (asignado_a is null or asignado_a = auth.uid() or acompanante.comparten_grupo(asignado_a)));

-- ---------- tablas y columnas de v3
drop table if exists acompanante.invitaciones;
drop table if exists acompanante.tareas_freno;
drop index if exists acompanante.tareas_grupo_idx;
drop index if exists acompanante.tareas_asignado_idx;
drop index if exists acompanante.tareas_duenyo_idx;
drop index if exists acompanante.miembros_usuario_idx;
alter table acompanante.tareas drop constraint if exists tareas_compartida_chk;
alter table acompanante.tareas drop column if exists compartida;
alter table acompanante.tareas drop column if exists completada_por;
alter table acompanante.tareas drop column if exists completada_en;
alter table acompanante.miembros drop column if exists invisible_hasta;
alter table acompanante.miembros drop column if exists solo_con_tareas;
alter table acompanante.grupos drop constraint if exists grupos_clave_usos_chk;
alter table acompanante.grupos drop column if exists clave_caduca;
alter table acompanante.grupos drop column if exists clave_usos_restantes;

-- Permisos de las funciones restauradas (create or replace conserva los que ya había; esto cubre un alta nueva).
do $$ declare f text; begin
  foreach f in array array[
    'unirse_grupo(text)', 'regenerar_clave(uuid)', 'anadir_miembro(uuid, text)', 'quitar_miembro(uuid, uuid)',
    'mis_grupos()', 'actualizar_ubicacion(double precision, double precision)']
  loop
    execute format('revoke all on function acompanante.%s from public, anon', f);
    execute format('grant execute on function acompanante.%s to authenticated', f);
  end loop;
end $$;

select 'v3_grupos revertido al estado de v2';
