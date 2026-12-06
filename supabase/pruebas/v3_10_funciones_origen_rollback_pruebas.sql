-- Comprueba la vuelta atrás de v3.10 (se ejecuta después de acompanante_v3_10_funciones_origen_rollback.sql).
-- Solo lectura sobre el catálogo. Termina con select 'TODAS OK'.
do $$
begin
  if to_regprocedure('acompanante.admin_funciones_detalle(uuid)') is not null
     or to_regprocedure('acompanante.admin_quitar_funcion(text,uuid)') is not null
     or to_regprocedure('acompanante.resolver_funciones_detalle(uuid)') is not null then
    raise exception 'FALLO R1 quedan funciones de v3.10';
  end if;
  if to_regprocedure('acompanante.admin_funciones(uuid)') is null
     or to_regprocedure('acompanante.admin_set_funcion(text,uuid,boolean)') is null
     or to_regprocedure('acompanante.mis_funciones()') is null
     or to_regprocedure('acompanante.resolver_funciones(uuid)') is null then
    raise exception 'FALLO R2 falta una función de v3.3';
  end if;
  if not has_function_privilege('authenticated', 'acompanante.admin_funciones(uuid)', 'execute')
     or not has_function_privilege('authenticated', 'acompanante.admin_set_funcion(text,uuid,boolean)', 'execute') then
    raise exception 'FALLO R3 permisos de v3.3 alterados';
  end if;
  if position('falta la función' in pg_get_functiondef('acompanante.admin_set_funcion(text,uuid,boolean)'::regprocedure)) = 0 then
    raise exception 'FALLO R4 admin_set_funcion ya no es la de v3.9';
  end if;
  raise notice 'OK rollback v3.10';
end $$;
select 'TODAS OK';
