-- Catálogo de v3.3. Solo lee. Sin meta-comandos de psql.
do $$
declare
  f text;
  src text;
  user_rpcs text[] := array[
    'crear_grupo(text,text)', 'compartir_ubicacion(uuid,boolean)',
    'guardar_sitio(uuid,text,text,double precision,double precision,integer,text)',
    'mis_sitios()', 'mis_avisos(timestamptz)', 'dejar_de_compartir()',
    'completar_tarea(uuid)', 'mis_tareas()', 'salir_grupo(uuid)', 'quitar_miembro(uuid,uuid)',
    'transferir_admin(uuid,uuid)', 'borrar_grupo(uuid)', 'fijar_visibilidad(uuid,timestamptz,boolean)',
    'rotar_clave(uuid,integer,integer)', 'regenerar_clave(uuid)', 'unirse_grupo(text)',
    'anadir_miembro(uuid,text)', 'mis_invitaciones()', 'aceptar_invitacion(uuid)', 'rechazar_invitacion(uuid)',
    'mis_grupos()', 'actualizar_ubicacion(double precision,double precision)',
    'crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'cambiar_sitio_tarea(uuid,uuid)', 'reabrir_tarea(uuid)',
    'mis_funciones()'
  ];
  admin_rpcs text[] := array[
    'es_superadmin()', 'admin_rotar_codigo_familia()', 'admin_usuarios()',
    'admin_set_activo(uuid,boolean)', 'admin_reset_password(uuid)',
    'admin_set_funcion(text,uuid,boolean)', 'admin_funciones(uuid)', 'mis_funciones()'
  ];
  internas text[] := array[
    'exigir_activo()', 'exigir_superadmin(text)', 'auditar_admin(text,uuid,jsonb)', 'resolver_funciones(uuid)'
  ];
  cerrada text;
begin
  if not exists (
    select 1 from pg_attribute a
    join pg_attrdef d on d.adrelid = a.attrelid and d.adnum = a.attnum
    where a.attrelid = 'acompanante.perfiles'::regclass and a.attname = 'activo' and a.attnotnull
      and pg_get_expr(d.adbin, d.adrelid) = 'true'
  ) then
    raise exception 'FALLO estructura: perfiles.activo';
  end if;
  if has_column_privilege('authenticated', 'acompanante.perfiles', 'activo', 'update')
     or has_column_privilege('anon', 'acompanante.perfiles', 'activo', 'update')
     or has_table_privilege('authenticated', 'acompanante.perfiles', 'update') then
    raise exception 'FALLO estructura: la app puede modificar activo';
  end if;

  foreach cerrada in array array['superadmins', 'intentos_admin', 'auditoria_admin', 'funciones'] loop
    if to_regclass('acompanante.' || cerrada) is null
       or not (select relrowsecurity from pg_class where oid = ('acompanante.' || cerrada)::regclass)
       or exists (select 1 from pg_policy where polrelid = ('acompanante.' || cerrada)::regclass)
       or has_table_privilege('authenticated', 'acompanante.' || cerrada, 'select')
       or has_table_privilege('anon', 'acompanante.' || cerrada, 'select')
       or has_table_privilege('public', 'acompanante.' || cerrada, 'select') then
      raise exception 'FALLO estructura: % no está cerrada', cerrada;
    end if;
  end loop;

  if not exists (
    select 1 from pg_index
    where indexrelid = 'acompanante.funciones_global_uk'::regclass and indisunique
      and pg_get_expr(indpred, indrelid) ~* 'usuario_id IS NULL'
  ) or not exists (
    select 1 from pg_index
    where indexrelid = 'acompanante.funciones_usuario_uk'::regclass and indisunique
      and pg_get_expr(indpred, indrelid) ~* 'usuario_id IS NOT NULL'
  ) then
    raise exception 'FALLO estructura: índices parciales de funciones';
  end if;
  if not exists (
    select 1 from pg_constraint
    where conname = 'funciones_clave_chk' and pg_get_constraintdef(oid) ~ 'campo'
  ) then
    raise exception 'FALLO estructura: check de clave';
  end if;

  foreach f in array admin_rpcs loop
    if to_regprocedure('acompanante.' || f) is null
       or not exists (
         select 1 from pg_proc
          where oid = ('acompanante.' || f)::regprocedure and prosecdef
            and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
            and prosrc !~* 'pos_cifrada' and prosrc !~* 'secretos'
       )
       or has_function_privilege('anon', 'acompanante.' || f, 'execute')
       or has_function_privilege('public', 'acompanante.' || f, 'execute')
       or not has_function_privilege('authenticated', 'acompanante.' || f, 'execute') then
      raise exception 'FALLO estructura: RPC admin %', f;
    end if;
  end loop;

  foreach f in array internas loop
    if has_function_privilege('anon', 'acompanante.' || f, 'execute')
       or has_function_privilege('authenticated', 'acompanante.' || f, 'execute')
       or has_function_privilege('public', 'acompanante.' || f, 'execute') then
      raise exception 'FALLO estructura: interna expuesta %', f;
    end if;
  end loop;

  -- yo_activo lo llaman las políticas como authenticated. anon no.
  if has_function_privilege('anon', 'acompanante.yo_activo()', 'execute')
     or has_function_privilege('public', 'acompanante.yo_activo()', 'execute')
     or not has_function_privilege('authenticated', 'acompanante.yo_activo()', 'execute')
     or not (select prosecdef from pg_proc where oid = 'acompanante.yo_activo()'::regprocedure) then
    raise exception 'FALLO estructura: yo_activo';
  end if;

  foreach f in array user_rpcs loop
    select prosrc into src from pg_proc where oid = ('acompanante.' || f)::regprocedure;
    if src is null or src !~ 'exigir_activo' then
      raise exception 'FALLO estructura: % no exige cuenta activa', f;
    end if;
  end loop;

  if (select prosrc from pg_proc where oid = 'acompanante.al_crear_usuario_auth()'::regprocedure) ~ 'exigir_activo'
     or (select prosrc from pg_proc where oid = 'acompanante.es_miembro(uuid)'::regprocedure) ~ 'exigir_activo'
     or (select prosrc from pg_proc where oid = 'acompanante.tareas_proteger()'::regprocedure) ~ 'exigir_activo' then
    raise exception 'FALLO estructura: exigir_activo se coló en el alta, en RLS o en el trigger';
  end if;
  select prosrc into src from pg_proc where oid = 'acompanante.al_crear_usuario_auth()'::regprocedure;
  if src !~ '<> ''acompanante''' then
    raise exception 'FALLO estructura: cambió el criterio de la otra app';
  end if;
  if (select prosrc from pg_proc where oid = 'acompanante.admin_rotar_codigo_familia()'::regprocedure) !~ 'hash_clave'
     or (select prosrc from pg_proc where oid = 'acompanante.admin_rotar_codigo_familia()'::regprocedure) !~ 'gen_random_bytes' then
    raise exception 'FALLO estructura: rotar código no usa hash_clave';
  end if;
  if (select prosrc from pg_proc where oid = 'acompanante.admin_reset_password(uuid)'::regprocedure) !~ 'crypt' then
    raise exception 'FALLO estructura: reset sin crypt';
  end if;
end $$;

select 'TODAS OK';
