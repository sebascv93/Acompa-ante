-- Lectura del catálogo y de los permisos de acompanante_v3_grupos.sql.
-- No escribe datos. Se puede pegar en el editor SQL (no usa meta-comandos de psql).
-- Si algo no cuadra, aborta. Si todo cuadra, devuelve 'TODAS OK'.
do $$
declare mal text;
begin
  select string_agg(x, ', ') into mal from (
    select 'falta columna ' || c.col as x
      from (values
        ('tareas','compartida'), ('tareas','completada_por'), ('tareas','completada_en'),
        ('miembros','invisible_hasta'), ('miembros','solo_con_tareas'),
        ('grupos','clave_caduca'), ('grupos','clave_usos_restantes')) c(tabla, col)
     where not exists (select 1 from information_schema.columns
       where table_schema = 'acompanante' and table_name = c.tabla and column_name = c.col)
    union all
    select 'falta tabla ' || t from (values ('tareas_freno'), ('invitaciones')) t(t)
     where to_regclass('acompanante.' || t) is null
  ) q;
  if mal is not null then raise exception 'FALLO estructura: %', mal; end if;

  if exists (
    select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
     where n.nspname = 'acompanante'
       and p.proname in ('crear_tarea','completar_tarea','mis_tareas','salir_grupo','transferir_admin','borrar_grupo',
         'fijar_visibilidad','mis_grupos','actualizar_ubicacion','rotar_clave','regenerar_clave','unirse_grupo',
         'anadir_miembro','quitar_miembro','mis_invitaciones','aceptar_invitacion','rechazar_invitacion',
         'comprobar_salida_admin','tiene_tarea_en_grupo','miembro_elegible','purgar_ubicacion_si_no_elegible',
         'tareas_validar','tareas_alta','miembros_al_salir')
       and (not p.prosecdef or not exists (select 1 from unnest(p.proconfig) c where c like 'search_path=%'))
  ) then raise exception 'FALLO estructura: alguna función sin SECURITY DEFINER o sin search_path'; end if;

  if not exists (select 1 from pg_proc where oid = 'acompanante.tareas_proteger()'::regprocedure and not prosecdef) then
    raise exception 'FALLO estructura: tareas_proteger tiene que ser invoker';
  end if;

  if exists (
    select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
     where n.nspname = 'acompanante'
       and p.proname in ('crear_tarea','completar_tarea','mis_tareas','salir_grupo','quitar_miembro','rotar_clave',
         'unirse_grupo','anadir_miembro','mis_invitaciones','actualizar_ubicacion','tareas_proteger','tareas_validar')
       and (p.prosrc ~* 'pos_cifrada' or p.prosrc ~* 'secretos')
  ) then raise exception 'FALLO estructura: alguna función menciona pos_cifrada o secretos'; end if;

  if exists (
    select 1 from (values
      ('completar_tarea(uuid)'), ('mis_tareas()'), ('salir_grupo(uuid)'),
      ('transferir_admin(uuid,uuid)'), ('borrar_grupo(uuid)'), ('fijar_visibilidad(uuid,timestamptz,boolean)'),
      ('mis_grupos()'), ('actualizar_ubicacion(double precision,double precision)'),
      ('quitar_miembro(uuid,uuid)'), ('unirse_grupo(text)'), ('anadir_miembro(uuid,text)'), ('regenerar_clave(uuid)'),
      ('rotar_clave(uuid,integer,integer)'), ('mis_invitaciones()'), ('aceptar_invitacion(uuid)'), ('rechazar_invitacion(uuid)')) f(s)
    where has_function_privilege('anon', 'acompanante.' || f.s, 'execute')
       or not has_function_privilege('authenticated', 'acompanante.' || f.s, 'execute')
  ) then raise exception 'FALLO estructura: permisos de las RPC'; end if;

  -- v3_grupos deja 5 parámetros; v3.1 la sustituye por una sola de 6 (p_origen default 'app').
  if (select count(*) from pg_proc p join pg_namespace n on n.oid = p.pronamespace
        where n.nspname = 'acompanante' and p.proname = 'crear_tarea') <> 1
     or not (
       case
         when to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)') is not null then
           has_function_privilege('authenticated', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute')
           and not has_function_privilege('anon', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute')
         when to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)') is not null then
           has_function_privilege('authenticated', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)', 'execute')
           and not has_function_privilege('anon', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)', 'execute')
         else false
       end
     ) then
    raise exception 'FALLO estructura: crear_tarea no es una sola firma ejecutable por authenticated';
  end if;

  if exists (
    select 1 from (values ('comprobar_salida_admin(uuid,uuid)'), ('tiene_tarea_en_grupo(uuid,uuid)'),
      ('miembro_elegible(uuid,uuid)'), ('purgar_ubicacion_si_no_elegible(uuid)'), ('tareas_proteger()')) f(s)
    where has_function_privilege('authenticated', 'acompanante.' || f.s, 'execute')
       or has_function_privilege('anon', 'acompanante.' || f.s, 'execute')
  ) then raise exception 'FALLO estructura: función interna abierta a la app'; end if;

  if has_table_privilege('authenticated', 'acompanante.tareas_freno', 'select')
     or has_table_privilege('authenticated', 'acompanante.invitaciones', 'select')
     or has_table_privilege('authenticated', 'acompanante.ubicaciones_aprox', 'select')
     or has_table_privilege('anon', 'acompanante.tareas_freno', 'select')
     or has_table_privilege('anon', 'acompanante.invitaciones', 'select') then
    raise exception 'FALLO estructura: authenticated o anon leen freno, invitaciones o posiciones';
  end if;

  if not (select relrowsecurity from pg_class where oid = 'acompanante.tareas_freno'::regclass)
     or exists (select 1 from pg_policy where polrelid = 'acompanante.tareas_freno'::regclass)
     or not (select relrowsecurity from pg_class where oid = 'acompanante.invitaciones'::regclass)
     or exists (select 1 from pg_policy where polrelid = 'acompanante.invitaciones'::regclass) then
    raise exception 'FALLO estructura: freno o invitaciones sin RLS cerrada';
  end if;

  if exists (select 1 from pg_policy where polrelid = 'acompanante.tareas'::regclass and polname = 'tareas_crear')
     or has_table_privilege('authenticated', 'acompanante.tareas', 'insert')
     or has_column_privilege('authenticated', 'acompanante.tareas', 'sitio_id', 'select')
     or to_regclass('acompanante.tareas_visibles') is null then
    raise exception 'FALLO estructura: INSERT o sitio_id siguen abiertos, o falta tareas_visibles';
  end if;

  if not exists (
    select 1 from pg_trigger where tgname = 'tareas_proteger' and tgrelid = 'acompanante.tareas'::regclass
      and not tgisinternal and pg_get_triggerdef(oid) ilike '%insert%' and pg_get_triggerdef(oid) ilike '%update%'
  ) then raise exception 'FALLO estructura: tareas_proteger no cubre insert y update'; end if;
end $$;

select 'TODAS OK';
