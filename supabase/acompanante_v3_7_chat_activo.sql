-- Acompañante v3.7 — el chat exige cuenta activa.
-- Va después de v3.3 y de acompanante_v3_chat.sql. Idempotente.
-- No programa nada ni habilita extensiones. No toca auth.users.
--
-- enviar_mensaje, resolver_propuesta y borrar_chat no llamaban a exigir_activo,
-- así que una cuenta desactivada seguía usándolas (son SECURITY DEFINER y la RLS
-- no las frena). El SELECT de chat_mensajes tampoco miraba yo_activo().
--
-- El cliente detecta la cuenta desactivada con yo_activo() (v3.3, prueba 6.7):
-- boolean, SECURITY DEFINER, EXECUTE solo para authenticated. true si el perfil
-- está activo; false si está desactivado o si no hay perfil (la otra app no es
-- una cuenta desactivada: simplemente no hay fila). No se le añade la sesión:
-- un reset de contraseña no debe parecer una desactivación. Se vuelve a crear
-- igual. La política llama a puede_leer() (yo_activo y sesión vigente), no a
-- yo_activo() solo: así el REST directo tampoco sirve con un session_id muerto.
-- Vuelta atrás: acompanante_v3_7_chat_activo_rollback.sql
-- Ese rollback va ANTES del de v3.6: aquí las políticas llaman a puede_leer.
--
-- Reescribe políticas. lock_timeout para no quedarse esperando el candado.
set local lock_timeout = '3s';

do $$
begin
  if to_regprocedure('acompanante.enviar_mensaje(text,text)') is null
     or to_regprocedure('acompanante.resolver_propuesta(uuid,text,boolean)') is null
     or to_regprocedure('acompanante.borrar_chat()') is null
     or to_regprocedure('acompanante.exigir_activo()') is null
     or to_regprocedure('acompanante.puede_leer()') is null
     or to_regclass('acompanante.chat_mensajes') is null then
    raise exception 'aplica antes el SQL del chat, v3.3 y acompanante_v3_6_revocar_sesiones.sql';
  end if;
end $$;

create or replace function acompanante.enviar_mensaje(p_texto text, p_id_cliente text default null) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  yo uuid := auth.uid();
  t text := btrim(coalesce(p_texto, ''));
  previo acompanante.chat_mensajes;
  resp text;
  nuevo_id uuid;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  -- Cuenta desactivada o sesión revocada: el mismo freno que el resto de la app.
  perform acompanante.exigir_activo();
  if not exists (select 1 from acompanante.perfiles where id = yo) then raise exception 'sin perfil'; end if;
  if p_id_cliente is not null and p_id_cliente !~ '^[A-Za-z0-9_-]{1,64}$' then raise exception 'id_cliente no válido'; end if;

  -- Idempotencia: el mismo id_cliente devuelve el mensaje ya guardado (no cuenta para el freno).
  if p_id_cliente is not null then
    select * into previo from acompanante.chat_mensajes where usuario_id = yo and id_cliente = p_id_cliente;
    if found then
      select r.texto into resp from acompanante.chat_mensajes r where r.en_respuesta_a = previo.id order by r.creado desc limit 1;
      return jsonb_build_object('id', previo.id, 'estado', previo.estado, 'duplicado', true, 'respuesta', resp);
    end if;
  end if;

  if length(t) < 1 or length(t) > 2000 then raise exception 'texto no válido'; end if;

  -- Freno: 10 mensajes / 10 min y 60 / día por usuario. Se serializa por usuario.
  perform pg_advisory_xact_lock(hashtext('acompanante.chat:' || yo::text));
  if (select count(*) from acompanante.chat_freno where usuario_id = yo and ts > now() - interval '10 minutes') >= 10
     or (select count(*) from acompanante.chat_freno where usuario_id = yo and ts > now() - interval '1 day') >= 60 then
    raise exception 'demasiados mensajes';
  end if;
  insert into acompanante.chat_freno(usuario_id) values (yo);

  -- Limpieza ligera del propio usuario: >30 días y como mucho 500 filas.
  -- limpiar_chat() no se ejecuta sola; la programación diaria es un script aparte.
  delete from acompanante.chat_mensajes where usuario_id = yo and creado < clock_timestamp() - interval '30 days';
  delete from acompanante.chat_mensajes where id in (
    select id from acompanante.chat_mensajes where usuario_id = yo order by creado desc offset 499);

  begin
    if acompanante.chat_fuera_de_tema(t) then
      insert into acompanante.chat_mensajes(usuario_id, origen, tipo, texto, estado, id_cliente, fuera_de_tema)
        values (yo, 'app', 'mensaje', t, 'rechazado', p_id_cliente, true) returning id into nuevo_id;
      resp := acompanante.chat_rechazo_texto();
      insert into acompanante.chat_mensajes(usuario_id, origen, tipo, texto, estado, en_respuesta_a, fuera_de_tema)
        values (yo, 'bot', 'respuesta', resp, 'atendido', nuevo_id, true);
      return jsonb_build_object('id', nuevo_id, 'estado', 'rechazado', 'duplicado', false, 'respuesta', resp);
    end if;
    -- Pasa el filtro: queda 'nuevo' y el trigger despierta al bot.
    insert into acompanante.chat_mensajes(usuario_id, origen, tipo, texto, estado, id_cliente)
      values (yo, 'app', 'mensaje', t, 'nuevo', p_id_cliente) returning id into nuevo_id;
    return jsonb_build_object('id', nuevo_id, 'estado', 'nuevo', 'duplicado', false, 'respuesta', null);
  exception when unique_violation then
    -- carrera con el mismo id_cliente
    select * into previo from acompanante.chat_mensajes where usuario_id = yo and id_cliente = p_id_cliente;
    return jsonb_build_object('id', previo.id, 'estado', previo.estado, 'duplicado', true, 'respuesta', null);
  end;
end $$;

create or replace function acompanante.resolver_propuesta(p_mensaje uuid, p_id_propuesta text, p_aceptada boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid(); actual text;
begin
  if yo is null then raise exception 'sin sesión'; end if;
  perform acompanante.exigir_activo();
  if p_mensaje is null or p_id_propuesta is null or p_aceptada is null then raise exception 'parámetros no válidos'; end if;
  -- pendiente → aceptada|descartada, y aceptada → descartada. Cualquier otro cambio se rechaza.
  select e->>'estado' into actual
    from acompanante.chat_mensajes m, jsonb_array_elements(m.propuestas) e
   where m.id = p_mensaje and m.usuario_id = yo and m.origen = 'bot' and e->>'id' = p_id_propuesta
   for update of m;
  if not found then raise exception 'propuesta no encontrada'; end if;
  if not (actual = 'pendiente' or (actual = 'aceptada' and not p_aceptada)) then
    raise exception 'propuesta ya resuelta';
  end if;
  update acompanante.chat_mensajes m
     set propuestas = (
           select jsonb_agg(case when e->>'id' = p_id_propuesta
                                 then jsonb_set(e, '{estado}', to_jsonb(case when p_aceptada then 'aceptada' else 'descartada' end))
                                 else e end order by o)
             from jsonb_array_elements(m.propuestas) with ordinality as x(e, o)),
         actualizado = clock_timestamp()
   where m.id = p_mensaje;
end $$;

create or replace function acompanante.borrar_chat() returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  if auth.uid() is null then raise exception 'sin sesión'; end if;
  perform acompanante.exigir_activo();
  delete from acompanante.chat_mensajes where usuario_id = auth.uid();
end $$;


-- El mismo cuerpo que v3.3. La prueba 6.7 depende de que, desactivado, sea false
-- y la RLS no devuelva filas. No mira auth.sessions: el cliente distingue
-- «desactivada» (false) de «sesión cerrada» (yo_activo sigue true, pero la
-- política y las RPC ya no dejan pasar).
create or replace function acompanante.yo_activo() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (
    select 1 from acompanante.perfiles p where p.id = auth.uid() and p.activo
  );
$$;

revoke all on function acompanante.yo_activo() from public, anon;
grant execute on function acompanante.yo_activo() to authenticated;

-- (select puede_leer()) es STABLE: el plan lo calcula una vez, no por fila.
-- Sin session_id no rechaza. Con session_id y sin fila, el SELECT queda vacío
-- (igual que una cuenta desactivada: no se convierte en error 500).
drop policy if exists perfiles_ver on acompanante.perfiles;
create policy perfiles_ver on acompanante.perfiles for select to authenticated
  using ((select acompanante.puede_leer()) and (id = (select auth.uid()) or acompanante.comparten_grupo(id)));
drop policy if exists perfiles_editar on acompanante.perfiles;
create policy perfiles_editar on acompanante.perfiles for update to authenticated
  using ((select acompanante.puede_leer()) and id = (select auth.uid()))
  with check ((select acompanante.puede_leer()) and id = (select auth.uid()));

drop policy if exists grupos_ver on acompanante.grupos;
create policy grupos_ver on acompanante.grupos for select to authenticated
  using ((select acompanante.puede_leer()) and acompanante.es_miembro(id));

drop policy if exists miembros_ver on acompanante.miembros;
create policy miembros_ver on acompanante.miembros for select to authenticated
  using ((select acompanante.puede_leer()) and acompanante.es_miembro(grupo_id));

drop policy if exists sitios_duenyo on acompanante.sitios;
create policy sitios_duenyo on acompanante.sitios for all to authenticated
  using ((select acompanante.puede_leer()) and duenyo = (select auth.uid()))
  with check ((select acompanante.puede_leer()) and duenyo = (select auth.uid()));

drop policy if exists tareas_ver on acompanante.tareas;
create policy tareas_ver on acompanante.tareas for select to authenticated
  using ((select acompanante.puede_leer()) and (duenyo = (select auth.uid()) or asignado_a = (select auth.uid()) or (compartida and acompanante.es_miembro(grupo_id))));
drop policy if exists tareas_editar on acompanante.tareas;
create policy tareas_editar on acompanante.tareas for update to authenticated
  using ((select acompanante.puede_leer()) and (duenyo = (select auth.uid()) or asignado_a = (select auth.uid()) or (compartida and acompanante.es_miembro(grupo_id))))
  with check ((select acompanante.puede_leer()) and (duenyo = (select auth.uid()) or asignado_a = (select auth.uid()) or (compartida and acompanante.es_miembro(grupo_id))));
drop policy if exists tareas_borrar on acompanante.tareas;
create policy tareas_borrar on acompanante.tareas for delete to authenticated
  using ((select acompanante.puede_leer()) and duenyo = (select auth.uid()));

drop policy if exists avisos_ver on acompanante.avisos_cercania;
create policy avisos_ver on acompanante.avisos_cercania for select to authenticated
  using ((select acompanante.puede_leer()) and para = (select auth.uid()));

create or replace view acompanante.tareas_visibles
with (security_barrier = true) as
select t.id, t.duenyo, t.texto, t.estado, t.origen,
       case when t.duenyo = (select auth.uid()) or t.asignado_a = (select auth.uid()) then t.sitio_id end as sitio_id,
       t.asignado_a, t.grupo_id, t.compartida, t.completada_por, t.completada_en, t.creado, t.actualizado
  from acompanante.tareas t
 where (select acompanante.puede_leer())
   and (t.duenyo = (select auth.uid())
        or t.asignado_a = (select auth.uid())
        or (t.compartida and acompanante.es_miembro(t.grupo_id)));
revoke all on acompanante.tareas_visibles from public, anon;
grant select on acompanante.tareas_visibles to authenticated;

drop policy if exists chat_ver on acompanante.chat_mensajes;
create policy chat_ver on acompanante.chat_mensajes for select to authenticated
  using ((select acompanante.puede_leer()) and usuario_id = (select auth.uid()));

revoke all on function acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat()
  from public, anon;
grant execute on function acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat()
  to authenticated;
