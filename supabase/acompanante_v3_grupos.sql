-- Acompañante v3 — grupos: tareas compartidas, salir/transferir/borrar grupo, visibilidad y cercanía ampliada.
-- Requiere acompanante_v2.sql. Idempotente. Solo toca el esquema «acompanante» (no public, talon ni menteiq).
-- Contrato y decisiones: aportes/acompanante/GRUPOS-LOGICA.md.
--
-- REDEFINE (create or replace / drop+create) objetos de v2, sin editar v2 (ver GRUPOS-LOGICA.md §8):
--   * función acompanante.actualizar_ubicacion(double precision, double precision)  (misma firma, misma forma de respuesta)
--   * función acompanante.mis_grupos()                                              (añade campos)
--   * función acompanante.quitar_miembro(uuid, uuid)                                (misma firma; no deja un grupo sin admin)
--   * función acompanante.unirse_grupo(text)                                        (misma firma; caducidad, usos y el freno de v2)
--   * función acompanante.anadir_miembro(uuid, text)                                (misma firma; crea una invitación, no mete al miembro)
--   * función acompanante.regenerar_clave(uuid)                                     (misma firma; clave fija: borra caducidad y usos)
--   * políticas tareas_ver y tareas_editar                                          (añaden las compartidas)
--   * se quita el INSERT de authenticated y la política tareas_crear: solo crea crear_tarea
-- Si alguna vez se vuelve a ejecutar acompanante_v2.sql, hay que volver a ejecutar este fichero después.
-- Para volver al estado de v2: supabase/acompanante_v3_grupos_rollback.sql. Orden: supabase/LEEME-ORDEN.md.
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

-- Clave de grupo: null y null = clave fija de v2 (crear_grupo / regenerar_clave), sin caducidad ni tope de usos.
alter table acompanante.grupos add column if not exists clave_caduca timestamptz;
alter table acompanante.grupos add column if not exists clave_usos_restantes int;
do $$ begin
  if not exists (select 1 from pg_constraint where conname = 'grupos_clave_usos_chk' and conrelid = 'acompanante.grupos'::regclass) then
    alter table acompanante.grupos add constraint grupos_clave_usos_chk check (clave_usos_restantes is null or clave_usos_restantes >= 0);
  end if;
end $$;

-- Freno de crear_tarea. Tabla aparte: borrar tareas no reinicia el conteo. Sin políticas para authenticated.
create table if not exists acompanante.tareas_freno (
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  asignado_a uuid,
  ts timestamptz not null default now()
);
create index if not exists tareas_freno_idx on acompanante.tareas_freno(usuario_id, ts);
create index if not exists tareas_freno_asignado_idx on acompanante.tareas_freno(usuario_id, asignado_a, ts) where asignado_a is not null;

-- Invitación de anadir_miembro: la persona entra solo si acepta.
create table if not exists acompanante.invitaciones (
  id uuid primary key default gen_random_uuid(),
  grupo_id uuid not null references acompanante.grupos(id) on delete cascade,
  de uuid not null references acompanante.perfiles(id) on delete cascade,
  para uuid not null references acompanante.perfiles(id) on delete cascade,
  estado text not null default 'pendiente' check (estado in ('pendiente', 'aceptada', 'rechazada')),
  creado timestamptz not null default now(),
  resuelto timestamptz
);
create unique index if not exists invitaciones_pendiente_uq on acompanante.invitaciones(grupo_id, para) where estado = 'pendiente';
create index if not exists invitaciones_para_idx on acompanante.invitaciones(para) where estado = 'pendiente';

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

-- Misma regla para salir_grupo y quitar_miembro: un grupo con gente no se queda sin admin.
-- Si no queda nadie más, hay que usar borrar_grupo (no se borra el grupo solo).
create or replace function acompanante.comprobar_salida_admin(p_grupo uuid, p_usuario uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare rol_u text; otros int; otros_admin int;
begin
  select rol into rol_u from acompanante.miembros where grupo_id = p_grupo and usuario_id = p_usuario;
  if not found then return; end if;
  select count(*), count(*) filter (where rol = 'admin') into otros, otros_admin
    from acompanante.miembros where grupo_id = p_grupo and usuario_id <> p_usuario;
  if otros = 0 then
    raise exception 'no queda nadie más: usa borrar_grupo';
  end if;
  if rol_u = 'admin' and otros_admin = 0 then
    raise exception 'eres el único administrador: usa transferir_admin antes';
  end if;
end $$;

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

-- 2) Escrituras directas de la app (current_user = authenticated): nadie cambia duenyo (ni al crear a nombre de otro)
--    y quien no es el dueño solo pasa de pendiente a hecha o al revés. No reabre una cancelada ni cancela.
--    Las funciones SECURITY DEFINER hacen sus propias comprobaciones.
--    NO es security definer a propósito: necesita ver el current_user real.
create or replace function acompanante.tareas_proteger() returns trigger
language plpgsql set search_path = acompanante, pg_temp as $$
begin
  if current_user in ('authenticated', 'anon') then
    if tg_op = 'INSERT' then
      if new.duenyo is distinct from auth.uid() then
        raise exception 'no puedes crear una tarea a nombre de otro';
      end if;
      return new;
    end if;
    -- nadie, ni el dueño, cambia el dueño por la vía de la app
    if new.duenyo is distinct from old.duenyo then
      raise exception 'no puedes cambiar el dueño de la tarea';
    end if;
    if auth.uid() is distinct from old.duenyo then
      if (new.texto, new.sitio_id, new.asignado_a, new.grupo_id, new.compartida, new.origen, new.creado)
         is distinct from (old.texto, old.sitio_id, old.asignado_a, old.grupo_id, old.compartida, old.origen, old.creado) then
        raise exception 'solo puedes cambiar el estado de esta tarea';
      end if;
      if new.estado is distinct from old.estado
         and not ((old.estado = 'pendiente' and new.estado = 'hecha') or (old.estado = 'hecha' and new.estado = 'pendiente')) then
        if new.estado = 'cancelada' then
          raise exception 'solo el dueño puede cancelar la tarea';
        elsif old.estado = 'cancelada' then
          raise exception 'no puedes reabrir una tarea cancelada';
        else
          raise exception 'solo puedes pasar la tarea de pendiente a hecha o al revés';
        end if;
      end if;
    end if;
  end if;
  if tg_op = 'INSERT' then return new; end if;
  -- quién y cuándo la completó: lo pone el servidor, no el cliente. Una compartida, una sola vez para todo el grupo.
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
create trigger tareas_proteger before insert or update on acompanante.tareas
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
-- authenticated no inserta en tareas: solo crear_tarea (SECURITY DEFINER), así el freno no se salta.
-- v2 concedía INSERT y la política tareas_crear; aquí se retiran. El rollback los devuelve.
-- Nada de v2 ni de v3 inserta tareas como authenticated (el chat de la otra rama tampoco debe hacerlo:
-- la app acepta propuestas con crear_tarea).
revoke insert on table acompanante.tareas from authenticated;
drop policy if exists tareas_crear on acompanante.tareas;
-- Un GRANT SELECT de tabla no se recorta con REVOKE de una columna: hay que quitar el SELECT
-- de tabla y volver a darlo sin sitio_id. En «grupo», mis_tareas y tareas_visibles lo devuelven null.
revoke select on table acompanante.tareas from authenticated;
grant select (id, duenyo, texto, estado, asignado_a, grupo_id, origen, creado, actualizado,
              compartida, completada_por, completada_en)
  on table acompanante.tareas to authenticated;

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

-- ================================================================ RPC de tareas
create or replace function acompanante.crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean)
returns uuid language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); t text := btrim(coalesce(p_texto, '')); asig uuid := p_asignado; nueva uuid; pendientes int;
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

-- ================================================================ RPC de grupos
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

-- Misma firma que v2. Misma comprobación que salir_grupo, también si un admin se expulsa a sí mismo.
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

-- Invitación de 24 a 72 h y N usos (1–100). La clave en claro se devuelve una sola vez; se guarda el hash.
-- Sustituye la clave anterior. Las claves fijas (caduca y usos a null) no se tocan hasta que se rote.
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

-- Misma firma que v2. Deja otra vez una clave fija: sin caducidad y sin tope de usos.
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

-- Misma firma que v2. Mantiene el freno de 10 intentos cada 10 min.
-- clave_caduca / clave_usos_restantes a null (claves ya existentes, crear_grupo y regenerar_clave) = sin caducidad ni tope.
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

-- Misma firma que v2. Ya no inserta en miembros: crea una invitación pendiente que la otra persona acepta.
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

-- ================================================================ v2 redefinidas
-- mis_grupos(): igual que v2 + visibilidad. El admin ve además la caducidad y los usos de la clave (nunca la clave).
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

-- ================================================================ permisos
alter table acompanante.tareas_freno enable row level security;
alter table acompanante.invitaciones enable row level security;
revoke all on acompanante.tareas_freno, acompanante.invitaciones from public, anon, authenticated;
grant all on acompanante.tareas_freno, acompanante.invitaciones to service_role;

revoke all on function acompanante.tiene_tarea_en_grupo(uuid, uuid), acompanante.miembro_elegible(uuid, uuid),
  acompanante.purgar_ubicacion_si_no_elegible(uuid), acompanante.comprobar_salida_admin(uuid, uuid),
  acompanante.tareas_validar(), acompanante.tareas_proteger(),
  acompanante.tareas_alta(), acompanante.miembros_al_salir()
  from public, anon, authenticated;

do $$ declare f text; begin
  foreach f in array array[
    'crear_tarea(text, uuid, uuid, uuid, boolean)', 'completar_tarea(uuid)', 'mis_tareas()', 'salir_grupo(uuid)',
    'transferir_admin(uuid, uuid)', 'borrar_grupo(uuid)', 'fijar_visibilidad(uuid, timestamptz, boolean)',
    'mis_grupos()', 'actualizar_ubicacion(double precision, double precision)',
    'quitar_miembro(uuid, uuid)', 'unirse_grupo(text)', 'anadir_miembro(uuid, text)', 'regenerar_clave(uuid)',
    'rotar_clave(uuid, integer, integer)', 'mis_invitaciones()', 'aceptar_invitacion(uuid)', 'rechazar_invitacion(uuid)']
  loop
    execute format('revoke all on function acompanante.%s from public, anon', f);
    execute format('grant execute on function acompanante.%s to authenticated', f);
  end loop;
end $$;
