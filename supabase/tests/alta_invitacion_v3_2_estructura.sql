-- Catálogo de v3.2. Solo lee. Sin meta-comandos de psql.
do $$
declare src text;
begin
  if to_regclass('acompanante.intentos_alta') is null then
    raise exception 'FALLO estructura: falta intentos_alta';
  end if;
  if not (select relrowsecurity from pg_class where oid = 'acompanante.intentos_alta'::regclass)
     or exists (select 1 from pg_policy where polrelid = 'acompanante.intentos_alta'::regclass)
     or has_table_privilege('authenticated', 'acompanante.intentos_alta', 'select')
     or has_table_privilege('anon', 'acompanante.intentos_alta', 'select') then
    raise exception 'FALLO estructura: intentos_alta no está cerrado';
  end if;

  select prosrc into src from pg_proc where oid = 'acompanante.al_crear_usuario_auth()'::regprocedure;
  if src is null or src !~ 'acompanante' or src !~ 'hash_clave' or src !~ 'codigo de familia no valido' then
    raise exception 'FALLO estructura: el alta no valida la clave como unirse_grupo';
  end if;
  if not exists (
    select 1 from pg_proc
     where oid = 'acompanante.al_crear_usuario_auth()'::regprocedure
       and prosecdef
       and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
       and prosrc !~* 'pos_cifrada' and prosrc !~* 'secretos'
  ) then
    raise exception 'FALLO estructura: al_crear_usuario_auth inseguro';
  end if;
  -- El criterio de la otra app no cambia.
  if src !~ 'raw_user_meta_data->>''app''' or src !~ '<> ''acompanante''' then
    raise exception 'FALLO estructura: cambió el criterio de app=acompanante';
  end if;
  if has_function_privilege('anon', 'acompanante.al_crear_usuario_auth()', 'execute')
     or has_function_privilege('authenticated', 'acompanante.al_crear_usuario_auth()', 'execute')
     or has_function_privilege('public', 'acompanante.al_crear_usuario_auth()', 'execute') then
    raise exception 'FALLO estructura: el alta no debería ejecutarse desde la app';
  end if;
  if not exists (
    select 1 from pg_trigger
     where tgname = 'acompanante_alta_perfil' and tgrelid = 'auth.users'::regclass and not tgisinternal
  ) then
    raise exception 'FALLO estructura: falta el trigger acompanante_alta_perfil';
  end if;
end $$;

select 'TODAS OK';
