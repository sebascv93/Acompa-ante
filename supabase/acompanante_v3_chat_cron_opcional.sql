-- Acompañante v3 — programación OPCIONAL de la limpieza del chat.
-- Solo se ejecuta con el OK explícito de Sebas. No forma parte de la migración
-- supabase/acompanante_v3_chat.sql: no se aplica al abrir ni al fusionar el PR.
--
-- Requiere acompanante_v3_chat.sql ya aplicado y la extensión pg_cron.
-- Idempotente: si el trabajo acompanante_limpiar_chat ya existe, no lo duplica.
-- Programa select acompanante.limpiar_chat() a diario a las 04:17 UTC.
-- Sin este script, nadie llama a limpiar_chat() automáticamente. enviar_mensaje()
-- sigue limpiando los mensajes del propio usuario (más de 30 días y tope de 500 filas).

do $$
begin
  if to_regnamespace('cron') is null or to_regprocedure('cron.schedule(text, text, text)') is null then
    raise exception 'pg_cron no está instalado; no se programa nada. Este script solo se ejecuta con el OK explícito de Sebas';
  end if;
  if to_regprocedure('acompanante.limpiar_chat()') is null then
    raise exception 'falta acompanante.limpiar_chat(); aplica antes supabase/acompanante_v3_chat.sql';
  end if;
  if not exists (select 1 from cron.job where jobname = 'acompanante_limpiar_chat') then
    perform cron.schedule('acompanante_limpiar_chat', '17 4 * * *', 'select acompanante.limpiar_chat()');
  end if;
end $$;
