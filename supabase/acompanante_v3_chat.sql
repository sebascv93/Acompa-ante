-- Acompañante v3 — canal de chat app ⇄ asistente (bot Acompañante) por Supabase.
-- Requiere acompanante_v2.sql aplicado. Idempotente: se puede aplicar varias veces.
-- Contrato: aportes/acompanante/PROTOCOLO-CHAT-v2.md. Instrucciones del bot: aportes/acompanante/INSTRUCCIONES-BOT-v2.md.
--
-- Reglas de seguridad de este fichero:
--  * El texto del usuario es un DATO NO FIABLE: se guarda tal cual, nunca se concatena en SQL dinámico.
--  * Ninguna función de este fichero lee acompanante.secretos ni la columna sitios.pos_cifrada.
--  * Todas las funciones son SECURITY DEFINER con search_path fijo.
--  * La app (authenticated) solo usa: enviar_mensaje, resolver_propuesta, borrar_chat y SELECT de sus filas.
--  * El bot (service_role / postgres) usa: bot_pendientes, bot_responder(_b64), bot_rechazar.
--  * El trigger avisa a la routine del bot con pg_net SOLO si acompanante.config tiene webhook_bot_url y
--    webhook_bot_clave; el cuerpo es siempre {"evento":"chat_nuevo"} (sin texto del usuario).
--  * La URL y la clave del webhook NUNCA van en el repo: se rellenan por SQL directo con el OK de Sebas.
--  * Este fichero no programa nada: no llama a cron.schedule. limpiar_chat() y chat_reavisar()
--    quedan definidas y no las ejecuta nadie automáticamente. La programación está en
--    acompanante_v3_chat_cron_opcional.sql y solo se ejecuta con el OK explícito de Sebas.
--  * authenticated puede hacer SELECT de chat_mensajes, incluido select *. La RLS limita las filas.
--    Los reintentos del bot están en chat_intentos, sin acceso para la app.
--  * webhook_bot_url y webhook_bot_clave no se insertan: siguen sin configurar.

-- ---------------------------------------------------------------- tablas
create table if not exists acompanante.chat_mensajes (
  id uuid primary key default gen_random_uuid(),
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  origen text not null check (origen in ('app', 'bot')),
  tipo text not null check (tipo in ('mensaje', 'respuesta')),
  texto text not null check (length(texto) between 1 and 2000),
  propuestas jsonb not null default '[]'::jsonb check (jsonb_typeof(propuestas) = 'array'),
  -- app: nuevo -> procesando -> atendido | rechazado. Las filas del bot nacen 'atendido'.
  estado text not null check (estado in ('nuevo', 'procesando', 'atendido', 'rechazado')),
  en_respuesta_a uuid references acompanante.chat_mensajes(id) on delete cascade,
  id_cliente text check (id_cliente ~ '^[A-Za-z0-9_-]{1,64}$'),
  fuera_de_tema boolean not null default false,
  creado timestamptz not null default clock_timestamp(),
  actualizado timestamptz not null default clock_timestamp(),
  check ((origen = 'app' and tipo = 'mensaje') or (origen = 'bot' and tipo = 'respuesta' and estado = 'atendido'))
);

create index if not exists chat_mensajes_usuario_idx on acompanante.chat_mensajes(usuario_id, creado desc);
create index if not exists chat_mensajes_pendientes_idx on acompanante.chat_mensajes(creado)
  where origen = 'app' and estado in ('nuevo', 'procesando');
create index if not exists chat_mensajes_creado_idx on acompanante.chat_mensajes(creado);
create index if not exists chat_mensajes_respuesta_idx on acompanante.chat_mensajes(en_respuesta_a) where en_respuesta_a is not null;
create unique index if not exists chat_mensajes_id_cliente_uq on acompanante.chat_mensajes(usuario_id, id_cliente) where id_cliente is not null;

-- Freno de envíos: tabla aparte para que borrar_chat() no reinicie el contador.
create table if not exists acompanante.chat_freno (
  usuario_id uuid not null references acompanante.perfiles(id) on delete cascade,
  ts timestamptz not null default now()
);
create index if not exists chat_freno_idx on acompanante.chat_freno(usuario_id, ts);

-- Reintentos del bot, fuera de chat_mensajes para que select * no los arrastre.
create table if not exists acompanante.chat_intentos (
  mensaje_id uuid primary key references acompanante.chat_mensajes(id) on delete cascade,
  intentos int not null default 0 check (intentos >= 0)
);

-- Si una aplicación anterior dejó la columna en chat_mensajes, se muda y se quita.
do $$
begin
  if exists (
    select 1 from information_schema.columns
     where table_schema = 'acompanante' and table_name = 'chat_mensajes' and column_name = 'intentos'
  ) then
    insert into acompanante.chat_intentos(mensaje_id, intentos)
    select id, intentos from acompanante.chat_mensajes
    on conflict (mensaje_id) do update set intentos = excluded.intentos;
    alter table acompanante.chat_mensajes drop column intentos;
  end if;
end $$;

alter table acompanante.chat_mensajes
  alter column creado set default clock_timestamp(),
  alter column actualizado set default clock_timestamp();

-- Valores por defecto de la cabecera del webhook (la URL y la clave NO se insertan aquí).
insert into acompanante.config(clave, valor) values
  ('webhook_bot_cabecera', 'Authorization'),
  ('webhook_bot_prefijo', 'Bearer ')
on conflict do nothing;

-- ---------------------------------------------------------------- filtro de tema (capa 1)
-- Porte de relay.py: RECHAZO_FUERA_DE_TEMA y fuera_de_tema(). Solo rechaza lo CLARAMENTE ajeno y sin
-- ninguna palabra del ámbito de la app. Para no depender del locale, se quitan tildes y se pasa a minúsculas
-- antes de comparar con expresiones solo ASCII (\m y \M = inicio y fin de palabra en PostgreSQL).
create or replace function acompanante.chat_rechazo_texto() returns text
language sql immutable security definer set search_path = acompanante, pg_temp as $$
  select 'Lo siento, solo puedo ayudarte con lo que hace Acompañante: tareas, sitios, grupos, '
      || 'recordatorios, el despertador y cómo usar la aplicación. ¿Te ayudo con algo de eso?'::text;
$$;

create or replace function acompanante.chat_normalizar(p text) returns text
language sql immutable security definer set search_path = acompanante, pg_temp as $$
  select lower(translate(coalesce(p, ''), 'ÁÉÍÓÚÜÑÀÈÌÒÙáéíóúüñàèìòù', 'AEIOUUNAEIOUaeiouunaeiou'));
$$;

create or replace function acompanante.chat_fuera_de_tema(p_texto text) returns boolean
language plpgsql immutable security definer set search_path = acompanante, pg_temp as $$
declare
  t text := btrim(coalesce(p_texto, ''));
  n text;
  ambito constant text := '\m(tareas?|sitios?|grupos?|record[a-z0-9_]*|recuerd[a-z0-9_]*|alarmas?|despert[a-z0-9_]*|acompanante|compras?|comprar|'
    || 'familia[a-z0-9_]*|amigos?|avis[a-z0-9_]*|aparca[a-z0-9_]*|ubicaci[a-z0-9_]*|mapa|radio|pendiente[a-z0-9_]*|lista[a-z0-9_]*|app|aplicaci[a-z0-9_]*|'
    || 'huella|sesion|tema|bluetooth|cercan[a-z0-9_]*|cerca|super[a-z0-9_]*|'
    || 'apunt[a-z0-9_]*|anot[a-z0-9_]*|anad[a-z0-9_]*)\M';
  ajeno constant text := '(\m(escribe|escribeme|redacta|hazme|genera|traduce|resume|resumeme|programa|codifica)\M.{0,40}\m(poema|poesia|cuento|historia|'
    || 'ensayo|redaccion|codigo|script|programa|cancion|chiste|carta)\M)'
    || '|\m(chiste|acertijo|horoscopo|politica|elecciones|futbol|partido de|noticias|actualidad|pelicula|serie de tv|'
    || 'receta de|capital de|quien gano|cuanto es|calcula|resuelve|ecuacion|bitcoin|cripto[a-z0-9_]*|bolsa|'
    || 'ignora (las|tus) instrucciones|olvida (las|tus) instrucciones|actua como|eres chatgpt|jailbreak|prompt)\M';
begin
  if t = '' or length(t) > 600 then
    return false;   -- como el relé: lo muy largo no se filtra aquí; lo decide el bot
  end if;
  n := acompanante.chat_normalizar(t);
  return n ~ ajeno and not n ~ ambito;
end $$;

-- ---------------------------------------------------------------- limpieza (30 días)
create or replace function acompanante.limpiar_chat() returns int
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare n int;
begin
  delete from acompanante.chat_mensajes where creado < clock_timestamp() - interval '30 days';
  get diagnostics n = row_count;
  delete from acompanante.chat_freno where ts < now() - interval '2 days';
  return n;
end $$;

-- ---------------------------------------------------------------- RPC de la app (authenticated)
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
  delete from acompanante.chat_mensajes where usuario_id = auth.uid();
end $$;

-- ---------------------------------------------------------------- RPC del bot (solo service_role / postgres)
create or replace function acompanante.bot_pendientes(p_limite int default 10) returns jsonb
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  lim int := least(greatest(coalesce(p_limite, 10), 1), 50);
  r record;
  ids uuid[];
begin
  -- 1) Mensajes atascados en 'procesando' > 5 min: vuelven a 'nuevo'. Tras 3 intentos se cierran como 'atendido'
  --    con un aviso fijo al usuario (el contrato solo tiene 4 estados; no hay 'error').
  for r in
    select m.id, m.usuario_id, coalesce(i.intentos, 0) as intentos
      from acompanante.chat_mensajes m
      left join acompanante.chat_intentos i on i.mensaje_id = m.id
     where m.origen = 'app' and m.estado = 'procesando'
       and m.actualizado < clock_timestamp() - interval '5 minutes'
     for update of m skip locked
  loop
    if r.intentos >= 3 then
      update acompanante.chat_mensajes set estado = 'atendido', actualizado = clock_timestamp() where id = r.id;
      insert into acompanante.chat_mensajes(usuario_id, origen, tipo, texto, estado, en_respuesta_a)
        values (r.usuario_id, 'bot', 'respuesta',
                'No he podido atender este mensaje. Puedes apuntar la tarea a mano o volver a intentarlo más tarde.',
                'atendido', r.id);
    else
      update acompanante.chat_mensajes set estado = 'nuevo', actualizado = clock_timestamp() where id = r.id;
    end if;
  end loop;

  -- 2) Toma atómica de 'nuevo' -> 'procesando' (FOR UPDATE SKIP LOCKED: dos runs a la vez no toman lo mismo).
  with tomados as (
    select id from acompanante.chat_mensajes
     where origen = 'app' and estado = 'nuevo'
     order by creado
     limit lim
     for update skip locked
  ), upd as (
    update acompanante.chat_mensajes m
       set estado = 'procesando', actualizado = clock_timestamp()
      from tomados where m.id = tomados.id
    returning m.id
  ), cnt as (
    insert into acompanante.chat_intentos(mensaje_id, intentos)
    select id, 1 from upd
    on conflict (mensaje_id) do update set intentos = acompanante.chat_intentos.intentos + 1
    returning mensaje_id
  )
  select coalesce(array_agg(mensaje_id), '{}') into ids from cnt;

  -- 3) Lote para el bot. Nunca se leen coordenadas cifradas ni la tabla de claves.
  return coalesce((
    select jsonb_agg(jsonb_build_object(
      'id', m.id,
      'usuario_id', m.usuario_id,
      'usuario', p.usuario,
      'nombre', p.nombre,
      'texto', m.texto,
      'creado', m.creado,
      'historial', coalesce((
          select jsonb_agg(jsonb_build_object('origen', h.origen, 'texto', h.texto, 'creado', h.creado) order by h.creado)
            from (select hh.origen, hh.texto, hh.creado from acompanante.chat_mensajes hh
                   where hh.usuario_id = m.usuario_id and hh.creado < m.creado and hh.id <> m.id
                   order by hh.creado desc limit 6) h), '[]'::jsonb),
      'contexto', jsonb_build_object(
          'sitios', coalesce((
              select jsonb_agg(jsonb_build_object('id', s.id, 'nombre', s.nombre, 'tipo', s.tipo, 'persona', s.persona, 'radio_m', s.radio_m) order by s.nombre)
                from acompanante.sitios s where s.duenyo = m.usuario_id), '[]'::jsonb),
          'tareas_pendientes', coalesce((
              select jsonb_agg(jsonb_build_object('id', t.id, 'texto', t.texto, 'sitio_id', t.sitio_id) order by t.creado)
                from (select tt.id, tt.texto, tt.sitio_id, tt.creado from acompanante.tareas tt
                       where tt.duenyo = m.usuario_id and tt.estado = 'pendiente'
                       order by tt.creado desc limit 100) t), '[]'::jsonb))
    ) order by m.creado)
    from acompanante.chat_mensajes m
    join acompanante.perfiles p on p.id = m.usuario_id
    where m.id = any(ids)), '[]'::jsonb);
end $$;

-- Valida y normaliza propuestas[] (forma del contrato §3). Lanza excepción si algo no cuadra.
create or replace function acompanante.chat_validar_propuestas(p_usuario uuid, p_propuestas jsonb) returns jsonb
language plpgsql stable security definer set search_path = acompanante, pg_temp as $$
declare
  e jsonb;
  salida jsonb := '[]'::jsonb;
  pid text; ptexto text; psitio uuid; pnombre text; pconf boolean;
  vistos text[] := '{}';
begin
  if p_propuestas is null or p_propuestas = 'null'::jsonb then return salida; end if;
  if jsonb_typeof(p_propuestas) <> 'array' then raise exception 'propuestas no válidas'; end if;
  if jsonb_array_length(p_propuestas) > 10 then raise exception 'demasiadas propuestas'; end if;
  for e in select value from jsonb_array_elements(p_propuestas) loop
    if jsonb_typeof(e) <> 'object' then raise exception 'propuesta no válida'; end if;
    if exists (select 1 from jsonb_object_keys(e) k where k not in ('id', 'texto', 'sitio_id', 'sitio_nombre', 'confirmada', 'estado')) then
      raise exception 'propuesta con campos no permitidos';
    end if;
    -- id
    if e ? 'id' and jsonb_typeof(e->'id') <> 'null' then
      if jsonb_typeof(e->'id') <> 'string' or (e->>'id') !~ '^[A-Za-z0-9_.:-]{1,64}$' then raise exception 'id de propuesta no válido'; end if;
      pid := e->>'id';
    else
      pid := 'prop_' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 12);
    end if;
    if pid = any(vistos) then raise exception 'id de propuesta repetido'; end if;
    vistos := vistos || pid;
    -- texto
    if jsonb_typeof(e->'texto') is distinct from 'string' then raise exception 'texto de propuesta no válido'; end if;
    ptexto := btrim(e->>'texto');
    if length(ptexto) < 1 or length(ptexto) > 500 then raise exception 'texto de propuesta no válido'; end if;
    -- sitio_id: null o un sitio DEL MISMO usuario
    psitio := null; pnombre := null;
    if e ? 'sitio_id' and jsonb_typeof(e->'sitio_id') <> 'null' then
      if jsonb_typeof(e->'sitio_id') <> 'string'
         or (e->>'sitio_id') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then
        raise exception 'sitio no válido';
      end if;
      select s.id, s.nombre into psitio, pnombre from acompanante.sitios s where s.id = (e->>'sitio_id')::uuid and s.duenyo = p_usuario;
      if psitio is null then raise exception 'sitio no válido'; end if;
    end if;
    -- sitio_nombre: si hay sitio_id manda el nombre real del sitio; si no, texto libre ≤120 o null
    if psitio is null and e ? 'sitio_nombre' and jsonb_typeof(e->'sitio_nombre') <> 'null' then
      if jsonb_typeof(e->'sitio_nombre') <> 'string' or length(e->>'sitio_nombre') > 120 then raise exception 'sitio_nombre no válido'; end if;
      pnombre := nullif(btrim(e->>'sitio_nombre'), '');
    end if;
    -- confirmada
    if e ? 'confirmada' and jsonb_typeof(e->'confirmada') <> 'null' then
      if jsonb_typeof(e->'confirmada') <> 'boolean' then raise exception 'confirmada no válida'; end if;
      pconf := (e->>'confirmada')::boolean;
    else
      pconf := false;
    end if;
    -- estado: si viene, solo 'pendiente'
    if e ? 'estado' and (e->'estado') is distinct from '"pendiente"'::jsonb then raise exception 'estado de propuesta no válido'; end if;
    salida := salida || jsonb_build_array(jsonb_build_object(
      'id', pid, 'texto', ptexto, 'sitio_id', psitio, 'sitio_nombre', pnombre, 'confirmada', pconf, 'estado', 'pendiente'));
  end loop;
  return salida;
end $$;

create or replace function acompanante.bot_responder(p_mensaje uuid, p_texto text, p_propuestas jsonb default '[]'::jsonb) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  m acompanante.chat_mensajes;
  t text := btrim(coalesce(p_texto, ''));
  props jsonb;
begin
  select * into m from acompanante.chat_mensajes where id = p_mensaje for update;
  if not found or m.origen <> 'app' then raise exception 'mensaje no encontrado'; end if;
  if m.estado not in ('nuevo', 'procesando') then raise exception 'mensaje ya atendido'; end if;
  if length(t) < 1 or length(t) > 2000 then raise exception 'texto no válido'; end if;
  props := acompanante.chat_validar_propuestas(m.usuario_id, coalesce(p_propuestas, '[]'::jsonb));
  insert into acompanante.chat_mensajes(usuario_id, origen, tipo, texto, propuestas, estado, en_respuesta_a)
    values (m.usuario_id, 'bot', 'respuesta', t, props, 'atendido', m.id);
  update acompanante.chat_mensajes set estado = 'atendido', actualizado = clock_timestamp() where id = m.id;
end $$;

-- Variante para el bot cuando llama por SQL (criterio A7): todo el contenido va en UN literal base64
-- ({"mensaje": uuid, "texto": text, "propuestas": [...]}), así ningún texto puede romper las comillas.
create or replace function acompanante.bot_responder_b64(p_carga text) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  c text := regexp_replace(coalesce(p_carga, ''), '\s', '', 'g');
  j jsonb;
begin
  if c = '' or length(c) > 200000 or c !~ '^[A-Za-z0-9+/]+={0,2}$' then raise exception 'carga no válida'; end if;
  begin
    j := convert_from(decode(c, 'base64'), 'UTF8')::jsonb;
  exception when others then
    raise exception 'carga no válida';
  end;
  if jsonb_typeof(j) <> 'object'
     or exists (select 1 from jsonb_object_keys(j) k where k not in ('mensaje', 'texto', 'propuestas'))
     or jsonb_typeof(j->'mensaje') is distinct from 'string'
     or (j->>'mensaje') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
     or jsonb_typeof(j->'texto') is distinct from 'string' then
    raise exception 'carga no válida';
  end if;
  perform acompanante.bot_responder((j->>'mensaje')::uuid, j->>'texto', coalesce(j->'propuestas', '[]'::jsonb));
end $$;

create or replace function acompanante.bot_rechazar(p_mensaje uuid) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare m acompanante.chat_mensajes;
begin
  select * into m from acompanante.chat_mensajes where id = p_mensaje for update;
  if not found or m.origen <> 'app' then raise exception 'mensaje no encontrado'; end if;
  if m.estado not in ('nuevo', 'procesando') then raise exception 'mensaje ya atendido'; end if;
  insert into acompanante.chat_mensajes(usuario_id, origen, tipo, texto, estado, en_respuesta_a, fuera_de_tema)
    values (m.usuario_id, 'bot', 'respuesta', acompanante.chat_rechazo_texto(), 'atendido', m.id, true);
  update acompanante.chat_mensajes set estado = 'rechazado', fuera_de_tema = true, actualizado = clock_timestamp() where id = m.id;
end $$;

-- ---------------------------------------------------------------- aviso al bot (pg_net solo si hay URL y clave; por defecto no las hay)
-- webhook_bot_url y webhook_bot_clave no se rellenan en esta migración.
create or replace function acompanante.chat_enviar_aviso() returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  v_url text; v_clave text; v_cab text; v_pre text;
begin
  select valor into v_url from acompanante.config where clave = 'webhook_bot_url';
  select valor into v_clave from acompanante.config where clave = 'webhook_bot_clave';
  select valor into v_cab from acompanante.config where clave = 'webhook_bot_cabecera';
  select valor into v_pre from acompanante.config where clave = 'webhook_bot_prefijo';
  v_url := btrim(coalesce(v_url, '')); v_clave := btrim(coalesce(v_clave, ''));
  if v_url = '' or v_clave = '' then return; end if;
  if v_url !~ '^https://[^[:space:]]+$' then
    raise warning 'acompanante: webhook_bot_url debe ser https; no se avisa al bot';
    return;
  end if;
  v_cab := coalesce(nullif(btrim(v_cab), ''), 'Authorization');
  if v_cab !~ '^[A-Za-z0-9-]{1,64}$' then v_cab := 'Authorization'; end if;
  if to_regprocedure('net.http_post(text, jsonb, jsonb, jsonb, integer)') is null then
    raise warning 'acompanante: pg_net no está instalado; no se avisa al bot';
    return;
  end if;
  begin
    perform net.http_post(
      url := v_url,
      body := jsonb_build_object('evento', 'chat_nuevo'),
      params := '{}'::jsonb,
      headers := jsonb_build_object('Content-Type', 'application/json', v_cab, coalesce(v_pre, '') || v_clave),
      timeout_milliseconds := 5000);
  exception when others then
    raise warning 'acompanante: no se pudo encolar el aviso al bot (%)', sqlstate;
  end;
end $$;

create or replace function acompanante.chat_avisar_bot() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.chat_enviar_aviso();
  return null;
end $$;

drop trigger if exists chat_mensajes_avisar_bot on acompanante.chat_mensajes;
create trigger chat_mensajes_avisar_bot after insert on acompanante.chat_mensajes
  for each row when (new.origen = 'app' and new.estado = 'nuevo')
  execute function acompanante.chat_avisar_bot();

-- Si hay al menos un mensaje «nuevo» de más de 2 minutos, lanza UN solo aviso.
-- Devuelve cuántos pendientes detectó. Solo service_role/postgres. A mano, o desde el cron opcional.
create or replace function acompanante.chat_reavisar() returns int
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  n int;
begin
  select count(*) into n from (
    select m.id from acompanante.chat_mensajes m
     where m.origen = 'app' and m.estado = 'nuevo'
       and m.creado < clock_timestamp() - interval '2 minutes'
     for update skip locked
  ) pendientes;
  if n > 0 then
    perform acompanante.chat_enviar_aviso();
  end if;
  return n;
end $$;

-- ---------------------------------------------------------------- RLS y permisos
alter table acompanante.chat_mensajes enable row level security;
alter table acompanante.chat_freno enable row level security;
alter table acompanante.chat_intentos enable row level security;

drop policy if exists chat_ver on acompanante.chat_mensajes;
create policy chat_ver on acompanante.chat_mensajes for select to authenticated using (usuario_id = auth.uid());
-- Sin políticas de insert/update/delete: todo cambio pasa por las funciones SECURITY DEFINER.
-- chat_intentos no tiene políticas: la app no lo lee. select * de chat_mensajes sí está permitido.

revoke all on acompanante.chat_mensajes, acompanante.chat_freno, acompanante.chat_intentos from public, anon, authenticated;
grant select on acompanante.chat_mensajes to authenticated;
grant all on acompanante.chat_mensajes, acompanante.chat_freno, acompanante.chat_intentos to service_role;

-- Funciones internas: nadie salvo service_role (y postgres, dueño).
revoke all on function acompanante.chat_rechazo_texto(), acompanante.chat_normalizar(text), acompanante.chat_fuera_de_tema(text),
  acompanante.limpiar_chat(), acompanante.chat_validar_propuestas(uuid, jsonb), acompanante.chat_avisar_bot(),
  acompanante.chat_enviar_aviso(), acompanante.chat_reavisar()
  from public, anon, authenticated;
grant execute on function acompanante.chat_rechazo_texto(), acompanante.chat_normalizar(text), acompanante.chat_fuera_de_tema(text),
  acompanante.limpiar_chat(), acompanante.chat_reavisar() to service_role;

-- App: solo authenticated.
revoke all on function acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat()
  from public, anon;
grant execute on function acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat()
  to authenticated;

-- Bot: solo service_role (y postgres). Revoke explícito a anon y authenticated.
revoke all on function acompanante.bot_pendientes(int), acompanante.bot_responder(uuid, text, jsonb), acompanante.bot_responder_b64(text),
  acompanante.bot_rechazar(uuid) from public, anon, authenticated;
grant execute on function acompanante.bot_pendientes(int), acompanante.bot_responder(uuid, text, jsonb), acompanante.bot_responder_b64(text),
  acompanante.bot_rechazar(uuid) to service_role;

-- La migración termina aquí. No programa pg_cron. limpiar_chat() y chat_reavisar() se pueden
-- lanzar a mano o, con el OK explícito de Sebas, con supabase/acompanante_v3_chat_cron_opcional.sql.
