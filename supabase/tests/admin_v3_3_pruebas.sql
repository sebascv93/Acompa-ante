-- Pruebas de acompanante_v3_3_admin.sql. Requiere v2, v3_grupos, v3.1 y v3.2.
-- Sin meta-comandos de psql. BEGIN … ROLLBACK. Termina con select 'TODAS OK'.
-- auth.users de Supabase ya tiene encrypted_password y last_sign_in_at.
-- En el stub local se añaden aquí, fuera de la transacción, si faltan.
alter table auth.users add column if not exists encrypted_password text;
alter table auth.users add column if not exists last_sign_in_at timestamptz;

begin;

create function pg_temp.ok(c boolean, nombre text) returns void language plpgsql as $$
begin
  if c is distinct from true then raise exception 'FALLO %', nombre; end if;
  raise notice 'OK %', nombre;
end $$;
create function pg_temp.debe_fallar(p_sql text, p_patron text, nombre text) returns void language plpgsql as $$
begin
  begin
    execute p_sql;
  exception when others then
    if sqlerrm ~* p_patron then raise notice 'OK % (error: %)', nombre, sqlerrm; return; end if;
    raise exception 'FALLO % : error inesperado: %', nombre, sqlerrm;
  end;
  raise exception 'FALLO % : no falló', nombre;
end $$;
create function pg_temp.como(u text) returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claims', json_build_object('sub', u, 'role', 'authenticated')::text, true);
  perform set_config('role', 'authenticated', true);
end $$;

insert into auth.users(id, email, raw_user_meta_data, last_sign_in_at) values
  ('8a8a8a8a-0000-4000-8000-00000000008a', 'sebas@acompanante.invalid', '{"app":"hablamos"}', '2026-01-02 03:04:05+00'),
  ('8b8b8b8b-0000-4000-8000-00000000008b', 'dos@acompanante.invalid', '{"app":"hablamos"}', null),
  ('8c8c8c8c-0000-4000-8000-00000000008c', 'miembro@acompanante.invalid', '{"app":"hablamos"}', null),
  ('8d8d8d8d-0000-4000-8000-00000000008d', 'ajena@hablamos.invalid', '{}', '2026-06-01 00:00:00+00');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('8a8a8a8a-0000-4000-8000-00000000008a', 'sebascv93', 'Sebas'),
  ('8b8b8b8b-0000-4000-8000-00000000008b', 'sebas_dos', 'Dos'),
  ('8c8c8c8c-0000-4000-8000-00000000008c', 's_miembro', 'Membre');
insert into acompanante.superadmins(usuario_id)
select id from acompanante.perfiles where usuario = 'sebascv93';

select pg_temp.ok(
  (select activo from acompanante.perfiles where usuario = 'sebascv93')
  and not has_column_privilege('authenticated', 'acompanante.perfiles', 'activo', 'update'),
  '1 activo por defecto y la app no lo actualiza');

-- 2. quien no es superadmin, en cada admin_*
select pg_temp.como('8c8c8c8c-0000-4000-8000-00000000008c');
select pg_temp.ok(acompanante.es_superadmin() is false, '2.0 es_superadmin falso');
select pg_temp.debe_fallar('select acompanante.admin_rotar_codigo_familia()', 'solo el administrador general', '2.1 rotar');
select pg_temp.debe_fallar('select * from acompanante.admin_usuarios()', 'solo el administrador general', '2.2 usuarios');
select pg_temp.debe_fallar($s$select acompanante.admin_set_activo('8a8a8a8a-0000-4000-8000-00000000008a', false)$s$, 'solo el administrador general', '2.3 set_activo');
select pg_temp.debe_fallar($s$select acompanante.admin_reset_password('8a8a8a8a-0000-4000-8000-00000000008a')$s$, 'solo el administrador general', '2.4 reset');
select pg_temp.debe_fallar($s$select acompanante.admin_set_funcion('tareas', null, false)$s$, 'solo el administrador general', '2.5 set_funcion');
select pg_temp.debe_fallar($s$select acompanante.admin_funciones(null)$s$, 'solo el administrador general', '2.6 funciones');

-- 3. rotar código: el alta acepta el nuevo y rechaza el viejo
reset role;
insert into acompanante.config(clave, valor) values ('codigo_familia_hash', acompanante.hash_clave('VIEJA-CLAVE'))
on conflict (clave) do update set valor = excluded.valor;
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.ok(acompanante.es_superadmin(), '3.0 es superadmin');
select set_config('p.codigo', acompanante.admin_rotar_codigo_familia(), true);
select pg_temp.ok(
  current_setting('p.codigo') ~ '^[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}',
  '3.1 formato del código');
reset role;
select pg_temp.ok(
  (select valor = acompanante.hash_clave(current_setting('p.codigo')) and valor <> current_setting('p.codigo')
     from acompanante.config where clave = 'codigo_familia_hash'),
  '3.1b solo se guarda el hash');
reset role;
select pg_temp.debe_fallar(
  $s$insert into auth.users(id, email, raw_user_meta_data) values
    ('8e8e8e8e-0000-4000-8000-0000000000e1', 'vieja@acompanante.invalid',
     jsonb_build_object('app','acompanante','codigo_familia','VIEJA-CLAVE','acepta_terminos','1','usuario','alta_vieja','nombre','Vieja'))$s$,
  'codigo de familia no valido', '3.2 el código viejo no vale');
insert into auth.users(id, email, raw_user_meta_data) values
  ('8e8e8e8e-0000-4000-8000-00000000008e', 'nueva@acompanante.invalid',
   jsonb_build_object('app','acompanante','codigo_familia', lower(current_setting('p.codigo')), 'acepta_terminos','1','usuario','alta_nueva','nombre','Nueva'));
select pg_temp.ok(
  exists (select 1 from acompanante.perfiles where usuario = 'alta_nueva')
  and not exists (select 1 from acompanante.miembros m join acompanante.perfiles p on p.id = m.usuario_id where p.usuario = 'alta_nueva'),
  '3.3 el código nuevo crea el perfil y no mete en un grupo');

-- 4. usuarios: solo perfiles de Acompañante, con acceso y grupos
select pg_temp.como('8c8c8c8c-0000-4000-8000-00000000008c');
select set_config('p.gid', (acompanante.crear_grupo('Casa Admin', 'familia')->>'id'), true);
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.ok(
  exists (
    select 1 from acompanante.admin_usuarios() u
     where u.usuario = 'sebascv93' and u.activo and u.ultimo_acceso = '2026-01-02 03:04:05+00'
  )
  and exists (
    select 1 from acompanante.admin_usuarios() u
     where u.usuario = 's_miembro' and 'Casa Admin' = any(u.grupos)
  )
  and not exists (select 1 from acompanante.admin_usuarios() u where u.id = '8d8d8d8d-0000-4000-8000-00000000008d'),
  '4 admin_usuarios no ve cuentas sin perfil');

-- 5. precedencia de funciones
select acompanante.admin_set_funcion('tareas', null, false);
select acompanante.admin_set_funcion('tareas', '8c8c8c8c-0000-4000-8000-00000000008c', true);
select acompanante.admin_set_funcion('mapa', '8c8c8c8c-0000-4000-8000-00000000008c', false);
select acompanante.admin_set_funcion('campo.nota', null, true);
select acompanante.admin_set_funcion('campo.nota', '8c8c8c8c-0000-4000-8000-00000000008c', false);
select pg_temp.ok(
  (acompanante.admin_funciones('8c8c8c8c-0000-4000-8000-00000000008c')->>'tareas')::boolean
  and not (acompanante.admin_funciones('8c8c8c8c-0000-4000-8000-00000000008c')->>'mapa')::boolean
  and (acompanante.admin_funciones('8c8c8c8c-0000-4000-8000-00000000008c')->>'grupos')::boolean
  and not (acompanante.admin_funciones('8c8c8c8c-0000-4000-8000-00000000008c')->>'campo.nota')::boolean
  and not (acompanante.admin_funciones('8a8a8a8a-0000-4000-8000-00000000008a')->>'tareas')::boolean
  and (acompanante.admin_funciones('8a8a8a8a-0000-4000-8000-00000000008a')->>'mapa')::boolean
  and (acompanante.admin_funciones(null)->>'tareas')::boolean is false,
  '5.1 la fila del usuario manda, y lo que no está está activo');
select pg_temp.como('8c8c8c8c-0000-4000-8000-00000000008c');
select pg_temp.ok(
  (acompanante.mis_funciones()->>'tareas')::boolean
  and not (acompanante.mis_funciones()->>'mapa')::boolean
  and (acompanante.mis_funciones()->>'despertador')::boolean
  and not (acompanante.mis_funciones()->>'campo.nota')::boolean,
  '5.2 mis_funciones ve lo mismo');
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.debe_fallar($s$select acompanante.admin_set_funcion('no-existe', null, false)$s$, 'función no válida', '5.3 clave fuera de la lista');
select pg_temp.debe_fallar($s$select acompanante.admin_set_funcion('campo.Nota', null, true)$s$, 'función no válida', '5.4 campo con mayúsculas');
select pg_temp.debe_fallar(
  $s$select acompanante.admin_set_funcion('campo.' || repeat('a', 41), null, true)$s$,
  'función no válida', '5.5 campo demasiado largo');
reset role;
select pg_temp.ok(
  not exists (select 1 from acompanante.funciones where clave in ('no-existe', 'campo.Nota')),
  '5.6 la clave no válida no se guarda');

-- 6. desactivar: RPC, mis_funciones y lecturas directas
select pg_temp.como('8c8c8c8c-0000-4000-8000-00000000008c');
select pg_temp.ok((select count(*) > 0 from acompanante.perfiles), '6.0 antes ve su perfil');
select acompanante.crear_tarea('traer pan', null, null, null, false);
reset role;
insert into acompanante.avisos_cercania(para, otro, texto)
values ('8c8c8c8c-0000-4000-8000-00000000008c', '8a8a8a8a-0000-4000-8000-00000000008a', 'aviso de prueba');
select pg_temp.como('8c8c8c8c-0000-4000-8000-00000000008c');
select pg_temp.ok(
  (select count(*) > 0 from acompanante.tareas_visibles)
  and (select count(*) > 0 from acompanante.avisos_cercania),
  '6.1 antes ve tareas y avisos');
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select acompanante.admin_set_activo('8c8c8c8c-0000-4000-8000-00000000008c', false);
select pg_temp.ok(
  exists (select 1 from acompanante.admin_usuarios() u where u.usuario = 's_miembro' and not u.activo),
  '6.2 el listado sigue viendo la cuenta, inactiva');
select pg_temp.como('8c8c8c8c-0000-4000-8000-00000000008c');
select pg_temp.debe_fallar($s$select acompanante.crear_grupo('Otro','familia')$s$, 'cuenta desactivada', '6.3 crear_grupo');
select pg_temp.debe_fallar('select acompanante.mis_funciones()', 'cuenta desactivada', '6.4 mis_funciones');
select pg_temp.debe_fallar('select acompanante.mis_grupos()', 'cuenta desactivada', '6.5 mis_grupos');
select pg_temp.debe_fallar('select acompanante.unirse_grupo(''XXXX-XXXX'')', 'cuenta desactivada', '6.6 unirse_grupo');
select pg_temp.ok(
  (select count(*) = 0 from acompanante.perfiles)
  and (select count(*) = 0 from acompanante.grupos)
  and (select count(*) = 0 from acompanante.tareas_visibles)
  and (select count(*) = 0 from acompanante.avisos_cercania),
  '6.7 la RLS no devuelve filas');
select pg_temp.debe_fallar(
  $s$update acompanante.perfiles set activo = true where id = '8c8c8c8c-0000-4000-8000-00000000008c'$s$,
  'permission denied|permiso', '6.8 no hay UPDATE de activo');

-- 7. ni uno mismo ni el último superadmin
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.debe_fallar(
  $s$select acompanante.admin_set_activo('8a8a8a8a-0000-4000-8000-00000000008a', false)$s$,
  'no puedes desactivar al último administrador', '7.1 el único superadmin');
reset role;
insert into acompanante.superadmins(usuario_id)
select id from acompanante.perfiles where usuario = 'sebas_dos';
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.debe_fallar(
  $s$select acompanante.admin_set_activo('8a8a8a8a-0000-4000-8000-00000000008a', false)$s$,
  'no puedes desactivarte', '7.2 con otro activo, no a sí mismo');
select acompanante.admin_set_activo('8b8b8b8b-0000-4000-8000-00000000008b', false);
select pg_temp.ok(
  exists (select 1 from acompanante.admin_usuarios() u where u.usuario = 'sebas_dos' and not u.activo),
  '7.3 sí puede desactivar al otro');
select pg_temp.debe_fallar(
  $s$select acompanante.admin_set_activo('8a8a8a8a-0000-4000-8000-00000000008a', false)$s$,
  'no puedes desactivar al último administrador', '7.4 el otro ya no cuenta');
select acompanante.admin_set_activo('8b8b8b8b-0000-4000-8000-00000000008b', true);
select pg_temp.debe_fallar(
  $s$select acompanante.admin_set_activo('8d8d8d8d-0000-4000-8000-00000000008d', false)$s$,
  'usuario no válido', '7.5 sin perfil de Acompañante');

-- 8. contraseña temporal: bcrypt, flag, y no se guarda
reset role;
update auth.users set encrypted_password = 'hash-fijo' where id = '8d8d8d8d-0000-4000-8000-00000000008d';
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.debe_fallar(
  $s$select acompanante.admin_reset_password('8d8d8d8d-0000-4000-8000-00000000008d')$s$,
  'usuario no válido', '8.1 no resetea una cuenta ajena');
select set_config('p.pass', acompanante.admin_reset_password('8c8c8c8c-0000-4000-8000-00000000008c'), true);
reset role;
select pg_temp.ok(
  (select encrypted_password = 'hash-fijo' from auth.users where id = '8d8d8d8d-0000-4000-8000-00000000008d'),
  '8.2 la cuenta ajena sigue igual');
select pg_temp.ok(
  length(current_setting('p.pass')) = 36
  and (select u.encrypted_password = extensions.crypt(current_setting('p.pass'), u.encrypted_password)
         and (u.raw_user_meta_data->>'debe_cambiar_password')::boolean
         from auth.users u where u.id = '8c8c8c8c-0000-4000-8000-00000000008c'),
  '8.3 la temporal verifica y obliga a cambiarla');

-- 9. auditoría sin secretos (tablas cerradas: se leen como el dueño)
reset role;
select pg_temp.ok(
  exists (select 1 from acompanante.auditoria_admin where accion = 'rotar_codigo_familia' and detalle = '{}'::jsonb)
  and exists (select 1 from acompanante.auditoria_admin where accion = 'reset_password' and detalle = '{}'::jsonb)
  and not exists (
    select 1 from acompanante.auditoria_admin
     where detalle::text like '%' || current_setting('p.codigo') || '%'
        or accion like '%' || current_setting('p.codigo') || '%'
        or detalle::text like '%' || current_setting('p.pass') || '%'
        or accion like '%' || current_setting('p.pass') || '%'
  )
  and not exists (
    select 1 from acompanante.intentos_admin
     where accion like '%' || current_setting('p.codigo') || '%'
        or accion like '%' || current_setting('p.pass') || '%'
  ),
  '9 ni el código ni la contraseña quedan en auditoría ni en el freno');

-- 10. límites: 5 rotaciones por hora y 30 llamadas por minuto
reset role;
delete from acompanante.intentos_admin where admin_id = '8a8a8a8a-0000-4000-8000-00000000008a';
insert into acompanante.intentos_admin(admin_id, accion, ts)
select '8a8a8a8a-0000-4000-8000-00000000008a', 'rotar_codigo_familia', now() from generate_series(1, 5);
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.debe_fallar('select acompanante.admin_rotar_codigo_familia()', 'demasiados intentos', '10.1 cinco rotaciones por hora');
reset role;
insert into acompanante.intentos_admin(admin_id, accion, ts)
select '8a8a8a8a-0000-4000-8000-00000000008a', 'ver_usuarios', now() from generate_series(1, 25);
select pg_temp.como('8a8a8a8a-0000-4000-8000-00000000008a');
select pg_temp.debe_fallar('select * from acompanante.admin_usuarios()', 'demasiados intentos', '10.2 treinta por minuto');

select 'TODAS OK';
rollback;
