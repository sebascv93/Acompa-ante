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
-- igual, porque la política del chat la llama.
-- Vuelta atrás: acompanante_v3_7_chat_activo_rollback.sql

do $$
begin
  if to_regprocedure('acompanante.enviar_mensaje(text,text)') is null
     or to_regprocedure('acompanante.resolver_propuesta(uuid,text,boolean)') is null
     or to_regprocedure('acompanante.borrar_chat()') is null
     or to_regprocedure('acompanante.exigir_activo()') is null
     or to_regclass('acompanante.chat_mensajes') is null then
    raise exception 'aplica antes el SQL del chat y v3.3';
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
-- y la RLS no devuelva filas. No mirar auth.sessions aquí.
create or replace function acompanante.yo_activo() returns boolean
language sql stable security definer set search_path = acompanante, pg_temp as $$
  select exists (
    select 1 from acompanante.perfiles p where p.id = auth.uid() and p.activo
  );
$$;

revoke all on function acompanante.yo_activo() from public, anon;
grant execute on function acompanante.yo_activo() to authenticated;

drop policy if exists chat_ver on acompanante.chat_mensajes;
create policy chat_ver on acompanante.chat_mensajes for select to authenticated
  using (usuario_id = auth.uid() and acompanante.yo_activo());

revoke all on function acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat()
  from public, anon;
grant execute on function acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat()
  to authenticated;
