-- Catálogo y permisos de acompanante.cambiar_sitio_tarea. Solo lee.
-- Se puede pegar en el editor SQL. Si algo no cuadra, aborta.
do $$
begin
  if to_regprocedure('acompanante.cambiar_sitio_tarea(uuid,uuid)') is null then
    raise exception 'FALLO estructura: falta cambiar_sitio_tarea(uuid,uuid)';
  end if;
  if not exists (
    select 1 from pg_proc
     where oid = 'acompanante.cambiar_sitio_tarea(uuid,uuid)'::regprocedure
       and prosecdef
       and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
       and prosrc !~* 'pos_cifrada' and prosrc !~* 'secretos'
  ) then
    raise exception 'FALLO estructura: cambiar_sitio_tarea sin SECURITY DEFINER, sin search_path, o lee secretos';
  end if;
  if has_function_privilege('anon', 'acompanante.cambiar_sitio_tarea(uuid,uuid)', 'execute')
     or has_function_privilege('public', 'acompanante.cambiar_sitio_tarea(uuid,uuid)', 'execute')
     or not has_function_privilege('authenticated', 'acompanante.cambiar_sitio_tarea(uuid,uuid)', 'execute') then
    raise exception 'FALLO estructura: permisos de cambiar_sitio_tarea';
  end if;
end $$;

select 'TODAS OK';
