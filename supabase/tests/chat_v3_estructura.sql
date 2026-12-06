-- Catálogo y permisos de acompanante v3. Solo lee: no inserta, no actualiza y no borra datos.
-- SQL puro, sin metacomandos de psql, para el editor SQL de Supabase.
-- La migración tiene que estar aplicada. Si algo no cuadra, lanza «FALLO …».
-- Si todo cuadra, la última fila es «TODAS OK».
do $$
declare
  fn text;
  firma text;
  rol text;
begin
  if not exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                  where n.nspname = 'acompanante' and c.relname = 'chat_mensajes' and c.relrowsecurity) then
    raise exception 'FALLO RLS chat_mensajes';
  end if;
  if not exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                  where n.nspname = 'acompanante' and c.relname = 'chat_freno' and c.relrowsecurity) then
    raise exception 'FALLO RLS chat_freno';
  end if;
  if not exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                  where n.nspname = 'acompanante' and c.relname = 'chat_intentos' and c.relrowsecurity) then
    raise exception 'FALLO RLS chat_intentos';
  end if;
  if exists (select 1 from information_schema.columns
              where table_schema = 'acompanante' and table_name = 'chat_mensajes' and column_name = 'intentos') then
    raise exception 'FALLO intentos sigue en chat_mensajes';
  end if;

  foreach fn in array array[
    'enviar_mensaje','resolver_propuesta','borrar_chat','bot_pendientes','bot_responder','bot_responder_b64','bot_rechazar',
    'chat_fuera_de_tema','chat_normalizar','chat_rechazo_texto','limpiar_chat','chat_validar_propuestas','chat_avisar_bot',
    'chat_enviar_aviso','chat_reavisar']
  loop
    if exists (
      select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
       where n.nspname = 'acompanante' and p.proname = fn
         and (not p.prosecdef or not exists (select 1 from unnest(p.proconfig) c where c like 'search_path=%'))
    ) or not exists (
      select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
       where n.nspname = 'acompanante' and p.proname = fn
    ) then
      raise exception 'FALLO security definer o search_path en %', fn;
    end if;
    if exists (
      select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
       where n.nspname = 'acompanante' and p.proname = fn
         and (p.prosrc ~* 'pos_cifrada' or p.prosrc ~* 'secretos' or p.prosrc ~* 'pgp_sym')
    ) then
      raise exception 'FALLO % lee pos_cifrada, secretos o pgp_sym', fn;
    end if;
  end loop;

  if not has_table_privilege('authenticated', 'acompanante.chat_mensajes', 'select')
     or has_table_privilege('authenticated', 'acompanante.chat_mensajes', 'insert')
     or has_table_privilege('authenticated', 'acompanante.chat_mensajes', 'update')
     or has_table_privilege('authenticated', 'acompanante.chat_mensajes', 'delete')
     or has_table_privilege('anon', 'acompanante.chat_mensajes', 'select')
     or has_table_privilege('authenticated', 'acompanante.chat_intentos', 'select')
     or has_table_privilege('authenticated', 'acompanante.chat_freno', 'select')
     or has_table_privilege('authenticated', 'acompanante.config', 'select') then
    raise exception 'FALLO grants de tablas';
  end if;

  foreach firma in array array[
    'enviar_mensaje(text,text)','resolver_propuesta(uuid,text,boolean)','borrar_chat()']
  loop
    if has_function_privilege('anon', 'acompanante.' || firma, 'execute')
       or not has_function_privilege('authenticated', 'acompanante.' || firma, 'execute') then
      raise exception 'FALLO execute de la app en %', firma;
    end if;
  end loop;

  foreach firma in array array[
    'bot_pendientes(integer)','bot_responder(uuid,text,jsonb)','bot_responder_b64(text)','bot_rechazar(uuid)',
    'limpiar_chat()','chat_reavisar()','chat_enviar_aviso()','chat_avisar_bot()']
  loop
    foreach rol in array array['anon','authenticated']
    loop
      if has_function_privilege(rol, 'acompanante.' || firma, 'execute') then
        raise exception 'FALLO % puede ejecutar %', rol, firma;
      end if;
    end loop;
  end loop;

  foreach firma in array array[
    'bot_pendientes(integer)','bot_responder(uuid,text,jsonb)','bot_responder_b64(text)','bot_rechazar(uuid)',
    'limpiar_chat()','chat_reavisar()']
  loop
    if not has_function_privilege('service_role', 'acompanante.' || firma, 'execute') then
      raise exception 'FALLO service_role no puede ejecutar %', firma;
    end if;
  end loop;

  if has_function_privilege('service_role', 'acompanante.chat_enviar_aviso()', 'execute')
     or has_function_privilege('authenticated', 'acompanante.chat_reavisar()', 'execute') then
    raise exception 'FALLO el aviso interno o chat_reavisar está abierto de más';
  end if;

  if not exists (
    select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
     where n.nspname = 'acompanante' and p.proname = 'resolver_propuesta'
       and pg_get_function_identity_arguments(p.oid) = 'p_mensaje uuid, p_id_propuesta text, p_aceptada boolean'
       and pg_get_function_result(p.oid) = 'void'
  ) then
    raise exception 'FALLO la firma de resolver_propuesta no es void';
  end if;
  if not exists (
    select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
     where n.nspname = 'acompanante' and p.proname = 'chat_reavisar'
       and pg_get_function_result(p.oid) = 'integer'
  ) then
    raise exception 'FALLO la firma de chat_reavisar no es int';
  end if;
end $$;

select 'TODAS OK';
