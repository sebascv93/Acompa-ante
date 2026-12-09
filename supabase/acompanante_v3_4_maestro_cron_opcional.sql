-- Acompañante v3.4 — programación OPCIONAL de la purga del panel maestro.
-- Solo se ejecuta con el OK explícito de Sebas. No forma parte de
-- supabase/acompanante_v3_4_maestro_consentimiento.sql: no se aplica al abrir
-- ni al fusionar el PR, igual que el cron del chat.
--
-- Requiere v3.4 ya aplicada y la extensión pg_cron.
-- Idempotente: si el trabajo acompanante_purgar_ubicaciones ya existe, no lo duplica.
-- Programa select acompanante.purgar_ubicaciones() a diario a las 04:23 UTC.
-- Esa función borra ubicaciones de más de 24 h y alertas de más de 7 días.
-- Sin este script, nadie la llama automáticamente.

do $$
begin
  if to_regnamespace('cron') is null or to_regprocedure('cron.schedule(text, text, text)') is null then
    raise exception 'pg_cron no está instalado; no se programa nada. Este script solo se ejecuta con el OK explícito de Sebas';
  end if;
  if to_regprocedure('acompanante.purgar_ubicaciones()') is null then
    raise exception 'falta acompanante.purgar_ubicaciones(); aplica antes supabase/acompanante_v3_4_maestro_consentimiento.sql';
  end if;
  if not exists (select 1 from cron.job where jobname = 'acompanante_purgar_ubicaciones') then
    perform cron.schedule('acompanante_purgar_ubicaciones', '23 4 * * *', 'select acompanante.purgar_ubicaciones()');
  end if;
end $$;
