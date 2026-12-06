-- Acompañante v3 — programación OPCIONAL de la limpieza y del reaviso del chat.
-- Solo se ejecuta con el OK explícito de Sebas. No forma parte de la migración
-- supabase/acompanante_v3_chat.sql: no se aplica al abrir ni al fusionar el PR.
--
-- Requiere acompanante_v3_chat.sql ya aplicado y la extensión pg_cron.
-- Idempotente: si un trabajo ya existe, no lo duplica.
-- Programa:
--   * acompanante.limpiar_chat() a diario a las 04:17 UTC;
--   * acompanante.chat_reavisar() cada 2 minutos.
-- Sin este script, nadie llama a esas funciones automáticamente. enviar_mensaje()
-- sigue limpiando los mensajes del propio usuario (más de 30 días y tope de 500 filas).
-- webhook_bot_url y webhook_bot_clave siguen sin configurar.

do $$
begin
  if to_regnamespace('cron') is null or to_regprocedure('cron.schedule(text, text, text)') is null then
    raise exception 'pg_cron no está instalado; no se programa nada. Este script solo se ejecuta con el OK explícito de Sebas';
  end if;
  if to_regprocedure('acompanante.limpiar_chat()') is null or to_regprocedure('acompanante.chat_reavisar()') is null then
    raise exception 'faltan acompanante.limpiar_chat() o acompanante.chat_reavisar(); aplica antes supabase/acompanante_v3_chat.sql';
  end if;
  if not exists (select 1 from cron.job where jobname = 'acompanante_limpiar_chat') then
    perform cron.schedule('acompanante_limpiar_chat', '17 4 * * *', 'select acompanante.limpiar_chat()');
  end if;
  if not exists (select 1 from cron.job where jobname = 'acompanante_chat_reavisar') then
    perform cron.schedule('acompanante_chat_reavisar', '*/2 * * * *', 'select acompanante.chat_reavisar()');
  end if;
end $$;
