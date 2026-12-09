-- Catálogo de v3.4. Solo lee. Sin meta-comandos de psql.
do $$
declare
  f text;
  src text;
  rpcs text[] := array[
    'aceptar_terminos(text)', 'mi_consentimiento()',
    'reportar_ubicacion(double precision,double precision,real)',
    'sync_alarmas(jsonb)', 'registrar_alerta(text,jsonb)',
    'maestro_resumen()', 'maestro_usuario(uuid)', 'mi_supervision()'
  ];
  internas text[] := array[
    'exigir_consentimiento()', 'exigir_ritmo_subida()', 'purgar_ubicaciones()'
  ];
  cerrada text;
begin
  if not exists (
    select 1 from information_schema.columns
     where table_schema = 'acompanante' and table_name = 'perfiles'
       and column_name in ('consentimiento_version', 'consentimiento_fecha')
    having count(*) = 2
  ) then
    raise exception 'FALLO estructura: columnas de consentimiento';
  end if;
  if has_column_privilege('authenticated', 'acompanante.perfiles', 'consentimiento_version', 'update')
     or has_column_privilege('authenticated', 'acompanante.perfiles', 'consentimiento_fecha', 'update')
     or has_column_privilege('anon', 'acompanante.perfiles', 'consentimiento_version', 'update') then
    raise exception 'FALLO estructura: la app puede escribir el consentimiento';
  end if;
  if not exists (select 1 from pg_constraint where conname = 'miembros_sin_invisible' and pg_get_constraintdef(oid) ~ 'invisible_hasta') then
    raise exception 'FALLO estructura: falta el check que impide invisible';
  end if;

  foreach cerrada in array array['ubicaciones_usuario', 'alarmas', 'alertas', 'intentos_subida'] loop
    if to_regclass('acompanante.' || cerrada) is null
       or not (select relrowsecurity from pg_class where oid = ('acompanante.' || cerrada)::regclass)
       or exists (select 1 from pg_policy where polrelid = ('acompanante.' || cerrada)::regclass)
       or has_table_privilege('authenticated', 'acompanante.' || cerrada, 'select')
       or has_table_privilege('anon', 'acompanante.' || cerrada, 'select') then
      raise exception 'FALLO estructura: % no está cerrada', cerrada;
    end if;
  end loop;

  select prosrc into src from pg_proc where oid = 'acompanante.al_crear_usuario_auth()'::regprocedure;
  if src is null or src !~ '<> ''acompanante''' or src !~ 'acepta_terminos'
     or src !~ 'hay que aceptar los terminos' or src !~ 'hash_clave'
     or src !~ 'codigo de familia no valido' then
    raise exception 'FALLO estructura: el alta no conserva v3.2 o no exige términos';
  end if;
  if (select prosrc from pg_proc where oid = 'acompanante.fijar_visibilidad(uuid,timestamptz,boolean)'::regprocedure) !~ 'el modo invisible ya no existe'
     or (select prosrc from pg_proc where oid = 'acompanante.fijar_visibilidad(uuid,timestamptz,boolean)'::regprocedure) !~ 'exigir_activo' then
    raise exception 'FALLO estructura: fijar_visibilidad sigue aceptando invisible';
  end if;

  foreach f in array rpcs loop
    if to_regprocedure('acompanante.' || f) is null
       or not exists (
         select 1 from pg_proc where oid = ('acompanante.' || f)::regprocedure and prosecdef
           and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
           and prosrc !~* 'pos_cifrada' and prosrc !~* 'secretos'
       )
       or has_function_privilege('anon', 'acompanante.' || f, 'execute')
       or has_function_privilege('public', 'acompanante.' || f, 'execute')
       or not has_function_privilege('authenticated', 'acompanante.' || f, 'execute') then
      raise exception 'FALLO estructura: RPC %', f;
    end if;
  end loop;
  foreach f in array internas loop
    if has_function_privilege('anon', 'acompanante.' || f, 'execute')
       or has_function_privilege('authenticated', 'acompanante.' || f, 'execute')
       or has_function_privilege('public', 'acompanante.' || f, 'execute') then
      raise exception 'FALLO estructura: interna expuesta %', f;
    end if;
  end loop;
  if (select prosrc from pg_proc where oid = 'acompanante.maestro_usuario(uuid)'::regprocedure) ~* 'pos_cifrada'
     or (select prosrc from pg_proc where oid = 'acompanante.maestro_resumen()'::regprocedure) ~* 'secretos' then
    raise exception 'FALLO estructura: el maestro lee coordenadas cifradas';
  end if;
end $$;

select 'TODAS OK';
