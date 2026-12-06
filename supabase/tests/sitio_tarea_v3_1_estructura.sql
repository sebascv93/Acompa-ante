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

  if (select count(*) from pg_proc p join pg_namespace n on n.oid = p.pronamespace
        where n.nspname = 'acompanante' and p.proname = 'crear_tarea') <> 1
     or to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)') is null
     or to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)') is not null then
    raise exception 'FALLO estructura: tiene que haber una sola crear_tarea, de 6 parámetros';
  end if;
  if not exists (
    select 1 from pg_proc
     where oid = 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)'::regprocedure
       and prosecdef
       and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
       and prosrc !~* 'pos_cifrada' and prosrc !~* 'secretos'
       and pg_get_function_identity_arguments(oid) like '%p_origen text%'
  ) then
    raise exception 'FALLO estructura: crear_tarea de 6 parámetros incompleta';
  end if;
  if has_function_privilege('anon', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute')
     or has_function_privilege('public', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute')
     or not has_function_privilege('authenticated', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute') then
    raise exception 'FALLO estructura: permisos de crear_tarea';
  end if;

  if to_regprocedure('acompanante.reabrir_tarea(uuid)') is null then
    raise exception 'FALLO estructura: falta reabrir_tarea(uuid)';
  end if;
  if not exists (
    select 1 from pg_proc
     where oid = 'acompanante.reabrir_tarea(uuid)'::regprocedure
       and prosecdef
       and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
       and prosrc !~* 'pos_cifrada' and prosrc !~* 'secretos'
  ) then
    raise exception 'FALLO estructura: reabrir_tarea sin SECURITY DEFINER, sin search_path, o lee secretos';
  end if;
  if has_function_privilege('anon', 'acompanante.reabrir_tarea(uuid)', 'execute')
     or has_function_privilege('public', 'acompanante.reabrir_tarea(uuid)', 'execute')
     or not has_function_privilege('authenticated', 'acompanante.reabrir_tarea(uuid)', 'execute') then
    raise exception 'FALLO estructura: permisos de reabrir_tarea';
  end if;
  if exists (
    select 1 from pg_proc where oid = 'acompanante.tareas_proteger()'::regprocedure and prosecdef
  ) then
    raise exception 'FALLO estructura: tareas_proteger no puede ser SECURITY DEFINER';
  end if;
end $$;

select 'TODAS OK';
