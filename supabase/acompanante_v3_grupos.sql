-- Acompañante v3 — grupos: tareas compartidas, salir/transferir/borrar grupo, visibilidad y cercanía ampliada.
-- Requiere acompanante_v2.sql. Idempotente. Solo toca el esquema «acompanante» (no public, talon ni menteiq).
-- Contrato y decisiones: aportes/acompanante/GRUPOS-LOGICA.md.
--
-- REDEFINE (create or replace / drop+create) objetos de v2, sin editar v2 (ver GRUPOS-LOGICA.md §8):
--   * función acompanante.actualizar_ubicacion(double precision, double precision)  (misma firma, misma forma de respuesta)
--   * función acompanante.mis_grupos()                                              (añade campos)
--   * políticas tareas_ver y tareas_editar                                          (añaden las tareas compartidas)
-- Si alguna vez se vuelve a ejecutar acompanante_v2.sql, hay que volver a ejecutar este fichero después.
--
-- Reglas: la posición aproximada NUNCA se devuelve a nadie; ninguna función lee acompanante.secretos ni sitios.pos_cifrada;
-- el asignado (y los miembros en tareas compartidas) solo pueden cambiar el estado.

-- ================================================================ columnas nuevas
alter table acompanante.tareas add column if not exists compartida boolean not null default false;
alter table acompanante.tareas add column if not exists completada_por uuid references acompanante.perfiles(id) on delete set null;
alter table acompanante.tareas add column if not exists completada_en timestamptz;

do $$ begin
  if not exists (select 1 from pg_constraint where conname = 'tareas_compartida_chk' and conrelid = 'acompanante.tareas'::regclass) then
    alter table acompanante.tareas add constraint tareas_compartida_chk check (not compartida or (grupo_id is not null and asignado_a is null));
  end if;
end $$;

alter table acompanante.miembros add column if not exists invisible_hasta timestamptz;            -- null = visible
alter table acompanante.miembros add column if not exists solo_con_tareas boolean not null default true;

create index if not exists tareas_grupo_idx on acompanante.tareas(grupo_id) where grupo_id is not null;
create index if not exists tareas_asignado_idx on acompanante.tareas(asignado_a) where asignado_a is not null;
create index if not exists tareas_duenyo_idx on acompanante.tareas(duenyo);
create index if not exists miembros_usuario_idx on acompanante.miembros(usuario_id);

-- ================================================================ funciones auxiliares (internas)
-- ¿Tiene u alguna tarea pendiente «con el grupo» g? (asignada entre u y otro miembro de g, o compartida en g)
create or replace function acompanante.tiene_tarea_en_grupo(p_usuario uuid, p_grupo uuid) returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (
    select 1 from acompanante.tareas t
     where t.estado = 'pendiente'
       and ((t.compartida and t.grupo_id = p_grupo)
            or (t.duenyo = p_usuario and t.asignado_a in (select usuario_id from acompanante.miembros where grupo_id = p_grupo))
            or (t.asignado_a = p_usuario and t.duenyo in (select usuario_id from acompanante.miembros where grupo_id = p_grupo))));
$$;

-- ¿Participa u en la cercanía del grupo g ahora? comparte + no invisible + (si solo_con_tareas, tiene tarea en g)
create or replace function acompanante.miembro_elegible(p_usuario uuid, p_grupo uuid) returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (
    select 1 from acompanante.miembros m
     where m.usuario_id = p_usuario and m.grupo_id = p_grupo and m.comparte_ubicacion
       and (m.invisible_hasta is null or m.invisible_hasta <= now())
       and (not m.solo_con_tareas or acompanante.tiene_tarea_en_grupo(p_usuario, p_grupo)));
$$;

-- Si u no es elegible en ningún grupo, se borra su posición aproximada.
create or replace function acompanante.purgar_ubicacion_si_no_elegible(p_usuario uuid) returns void
language sql security definer set search_path = acompanante, pg_temp as $$
  delete from acompanante.ubicaciones_aprox u
   where u.usuario_id = p_usuario
     and not exists (select 1 from acompanante.miembros m where m.usuario_id = p_usuario and acompanante.miembro_elegible(p_usuario, m.grupo_id));
$$;

-- ================================================================ triggers de tareas
-- 1) Coherencia de grupo, asignado y sitio (en INSERT y cuando cambian esas columnas). Vale para cualquier vía.
create or replace function acompanante.tareas_validar() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  if new.compartida and (new.grupo_id is null or new.asignado_a is not null) then
    raise exception 'una tarea compartida necesita grupo y no lleva asignado';
  end if;
  if new.grupo_id is not null
     and not exists (select 1 from acompanante.miembros where grupo_id = new.grupo_id and usuario_id = new.duenyo) then
    raise exception 'no eres miembro de ese grupo';
  end if;
  if new.asignado_a is not null and new.asignado_a <> new.duenyo then
    if new.grupo_id is not null then
      if not exists (select 1 from acompanante.miembros where grupo_id = new.grupo_id and usuario_id = new.asignado_a) then
        raise exception 'el asignado no es de ese grupo';
      end if;
    elsif not exists (select 1 from acompanante.miembros a join acompanante.miembros b on a.grupo_id = b.grupo_id
                       where a.usuario_id = new.duenyo and b.usuario_id = new.asignado_a) then
      raise exception 'el asignado no comparte grupo contigo';
    end if;
  end if;
  if new.sitio_id is not null
     and not exists (select 1 from acompanante.sitios where id = new.sitio_id and duenyo = new.duenyo) then
    raise exception 'sitio no válido';
  end if;
  return new;
end $$;

drop trigger if exists tareas_validar on acompanante.tareas;
create trigger tareas_validar before insert or update of duenyo, sitio_id, asignado_a, grupo_id, compartida on acompanante.tareas
  for each row execute function acompanante.tareas_validar();

-- 2) Quien no es el dueño solo puede cambiar el estado (pendiente <-> hecha). Se aplica a las escrituras directas de
--    la app (current_user = authenticated). Las funciones SECURITY DEFINER hacen sus propias comprobaciones.
--    NO es security definer a propósito: necesita ver el current_user real.
create or replace function acompanante.tareas_proteger() returns trigger
language plpgsql set search_path = acompanante, pg_temp as $$
begin
  if current_user in ('authenticated', 'anon') and auth.uid() is distinct from old.duenyo then
    if (new.duenyo, new.texto, new.sitio_id, new.asignado_a, new.grupo_id, new.compartida, new.origen, new.creado)
       is distinct from (old.duenyo, old.texto, old.sitio_id, old.asignado_a, old.grupo_id, old.compartida, old.origen, old.creado) then
      raise exception 'solo puedes cambiar el estado de esta tarea';
    end if;
    if new.estado = 'cancelada' and old.estado <> 'cancelada' then
      raise exception 'solo el dueño puede cancelar la tarea';
    end if;
  end if;
  -- quién y cuándo la completó: lo pone el servidor, no el cliente
  if new.estado is distinct from old.estado then
    if new.estado = 'hecha' then
      new.completada_por := auth.uid(); new.completada_en := now();
    else
      new.completada_por := null; new.completada_en := null;
    end if;
    new.actualizado := now();
  else
    new.completada_por := old.completada_por; new.completada_en := old.completada_en;
  end if;
  return new;
end $$;

drop trigger if exists tareas_proteger on acompanante.tareas;
create trigger tareas_proteger before update on acompanante.tareas
  for each row execute function acompanante.tareas_proteger();

create or replace function acompanante.tareas_alta() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  if new.estado = 'hecha' then new.completada_por := new.duenyo; new.completada_en := now();
  else new.completada_por := null; new.completada_en := null; end if;
  return new;
end $$;
drop trigger if exists tareas_alta on acompanante.tareas;
create trigger tareas_alta before insert on acompanante.tareas
  for each row execute function acompanante.tareas_alta();

-- 3) Al salir (o ser expulsado) de un grupo: sus tareas dejan de estar ligadas a ese grupo y deja de ser asignado
--    en las tareas del grupo. Vale para salir_grupo, quitar_miembro (v2) y borrar_grupo.
create or replace function acompanante.miembros_al_salir() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  -- tareas de otros, de ese grupo, asignadas a quien sale -> sin asignado (las conserva su dueño)
  update acompanante.tareas set asignado_a = null, actualizado = now()
   where grupo_id = old.grupo_id and asignado_a = old.usuario_id and duenyo <> old.usuario_id;
  -- tareas propias ligadas a ese grupo -> se desligan; el asignado se mantiene solo si sigue compartiendo otro grupo
  update acompanante.tareas t
     set grupo_id = null, compartida = false, actualizado = now(),
         asignado_a = case when t.asignado_a is not null and exists (
                               select 1 from acompanante.miembros a join acompanante.miembros b on a.grupo_id = b.grupo_id
                                where a.usuario_id = old.usuario_id and b.usuario_id = t.asignado_a)
                           then t.asignado_a else null end
   where t.grupo_id = old.grupo_id and t.duenyo = old.usuario_id;
  -- tareas propias SIN grupo asignadas a alguien con quien ya no comparte ningún grupo -> sin asignado
  update acompanante.tareas t set asignado_a = null, actualizado = now()
   where t.duenyo = old.usuario_id and t.grupo_id is null and t.asignado_a is not null and t.asignado_a <> old.usuario_id
     and not exists (select 1 from acompanante.miembros a join acompanante.miembros b on a.grupo_id = b.grupo_id
                      where a.usuario_id = old.usuario_id and b.usuario_id = t.asignado_a);
  update acompanante.tareas t set asignado_a = null, actualizado = now()
   where t.asignado_a = old.usuario_id and t.grupo_id is null and t.duenyo <> old.usuario_id
     and not exists (select 1 from acompanante.miembros a join acompanante.miembros b on a.grupo_id = b.grupo_id
                      where a.usuario_id = t.duenyo and b.usuario_id = old.usuario_id);
  perform acompanante.purgar_ubicacion_si_no_elegible(old.usuario_id);
  return null;
end $$;

drop trigger if exists miembros_al_salir on acompanante.miembros;
create trigger miembros_al_salir after delete on acompanante.miembros
  for each row execute function acompanante.miembros_al_salir();

-- ================================================================ RLS de tareas (redefinidas; ver §8 de GRUPOS-LOGICA.md)
drop policy if exists tareas_ver on acompanante.tareas;
create policy tareas_ver on acompanante.tareas for select to authenticated
  using (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id)));
drop policy if exists tareas_editar on acompanante.tareas;
create policy tareas_editar on acompanante.tareas for update to authenticated
  using (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id)))
  with check (duenyo = auth.uid() or asignado_a = auth.uid() or (compartida and acompanante.es_miembro(grupo_id)));
-- tareas_crear y tareas_borrar (solo el dueño) se quedan como en v2; el trigger tareas_validar endurece el alta.

-- ================================================================ RPC de tareas
create or replace function acompanante.crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean)
returns uuid language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t text := btrim(coalesce(p_texto, '')); asig uuid := p_asignado; nueva uuid;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  if length(t) < 1 or length(t) > 500 then raise exception 'texto no válido'; end if;
  if asig = yo then asig := null; end if;
  if coalesce(p_compartida, false) then
    if p_grupo is null then raise exception 'una tarea compartida necesita grupo'; end if;
    if asig is not null then raise exception 'una tarea compartida no lleva asignado'; end if;
  end if;
  if p_grupo is not null and not exists (select 1 from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo) then
    raise exception 'no eres miembro de ese grupo';
  end if;
  -- el resto (asignado del grupo, sitio propio) lo comprueba el trigger tareas_validar
  insert into acompanante.tareas(duenyo, texto, sitio_id, asignado_a, grupo_id, compartida, origen)
    values (yo, t, p_sitio, asig, p_grupo, coalesce(p_compartida, false), 'app')
  returning id into nueva;
  return nueva;
end $$;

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
      'sitio_id', t.sitio_id, 'sitio_nombre', s.nombre,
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

-- ================================================================ RPC de grupos
create or replace function acompanante.salir_grupo(p_grupo uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); mi_rol text; otros int; otros_admin int;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  perform 1 from acompanante.grupos where id = p_grupo for update;
  select rol into mi_rol from acompanante.miembros where grupo_id = p_grupo and usuario_id = yo;
  if not found then raise exception 'no eres miembro de ese grupo'; end if;
  select count(*), count(*) filter (where rol = 'admin') into otros, otros_admin
    from acompanante.miembros where grupo_id = p_grupo and usuario_id <> yo;
  if otros = 0 then
    -- último miembro: el grupo desaparece
    update acompanante.tareas set compartida = false where grupo_id = p_grupo and compartida;
    delete from acompanante.grupos where id = p_grupo;
    perform acompanante.purgar_ubicacion_si_no_elegible(yo);
    return;
  end if;
  if mi_rol = 'admin' and otros_admin = 0 then
    raise exception 'eres el único administrador: transfiere la administración antes de salir';
  end if;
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

-- ================================================================ v2 redefinidas
-- mis_grupos(): igual que v2 + mis ajustes de visibilidad (invisible_hasta, solo_con_tareas).
create or replace function acompanante.mis_grupos() returns jsonb
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select coalesce(jsonb_agg(jsonb_build_object(
    'id', g.id, 'nombre', g.nombre, 'tipo', g.tipo, 'radio_cerca_m', g.radio_cerca_m,
    'mi_rol', yo.rol, 'comparto_ubicacion', yo.comparte_ubicacion,
    'invisible_hasta', case when yo.invisible_hasta > now() then yo.invisible_hasta end,
    'solo_con_tareas', yo.solo_con_tareas,
    'miembros', (select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'usuario', p.usuario, 'nombre', p.nombre, 'rol', m.rol) order by p.nombre), '[]'::jsonb)
                 from acompanante.miembros m join acompanante.perfiles p on p.id = m.usuario_id where m.grupo_id = g.id)
  ) order by g.nombre), '[]'::jsonb)
  from acompanante.miembros yo join acompanante.grupos g on g.id = yo.grupo_id
  where yo.usuario_id = auth.uid();
$$;

-- actualizar_ubicacion(): misma firma y misma forma de respuesta que v2 ({"avisos":[{"otro","tarea"}], "motivo"?}).
-- Cambios: respeta invisible_hasta y solo_con_tareas (propios y ajenos), cuenta también las tareas compartidas del grupo
-- y mantiene el freno por pareja+tarea. Nunca devuelve posiciones.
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

-- ================================================================ permisos
revoke all on function acompanante.tiene_tarea_en_grupo(uuid, uuid), acompanante.miembro_elegible(uuid, uuid),
  acompanante.purgar_ubicacion_si_no_elegible(uuid), acompanante.tareas_validar(), acompanante.tareas_proteger(),
  acompanante.tareas_alta(), acompanante.miembros_al_salir()
  from public, anon, authenticated;

do $$ declare f text; begin
  foreach f in array array[
    'crear_tarea(text, uuid, uuid, uuid, boolean)', 'completar_tarea(uuid)', 'mis_tareas()', 'salir_grupo(uuid)',
    'transferir_admin(uuid, uuid)', 'borrar_grupo(uuid)', 'fijar_visibilidad(uuid, timestamptz, boolean)',
    'mis_grupos()', 'actualizar_ubicacion(double precision, double precision)']
  loop
    execute format('revoke all on function acompanante.%s from public, anon', f);
    execute format('grant execute on function acompanante.%s to authenticated', f);
  end loop;
end $$;
