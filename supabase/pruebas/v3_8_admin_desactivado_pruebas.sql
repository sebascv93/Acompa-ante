-- Pruebas de acompanante_v3_8_admin_desactivado.sql.
-- BEGIN … ROLLBACK. NO ejecutar contra producción sin el OK de Sebas.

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

set local session_replication_role = replica;
insert into auth.users(id, email, raw_user_meta_data) values
  ('a8100000-0000-4000-8000-000000000001', 's1_81@acompanante.invalid', '{"app":"acompanante"}'),
  ('a8100000-0000-4000-8000-000000000002', 's2_81@acompanante.invalid', '{"app":"acompanante"}'),
  ('a8100000-0000-4000-8000-000000000003', 'miembro81@acompanante.invalid', '{"app":"acompanante"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a8100000-0000-4000-8000-000000000001', 'super_81a', 'Uno'),
  ('a8100000-0000-4000-8000-000000000002', 'super_81b', 'Dos'),
  ('a8100000-0000-4000-8000-000000000003', 'miembro_81', 'Membre');
set local session_replication_role = origin;
insert into acompanante.superadmins(usuario_id) values
  ('a8100000-0000-4000-8000-000000000001'),
  ('a8100000-0000-4000-8000-000000000002');

select pg_temp.como('a8100000-0000-4000-8000-000000000001');
select pg_temp.ok(acompanante.es_superadmin(), '12.1 el admin activo lo es');
select pg_temp.debe_fallar(
  'select acompanante.admin_set_activo(''a8100000-0000-4000-8000-000000000001'', false)',
  'no puedes desactivarte', '12.2 no se desactiva a sí mismo');
reset role;

select pg_temp.como('a8100000-0000-4000-8000-000000000001');
select acompanante.admin_set_activo('a8100000-0000-4000-8000-000000000002', false);
reset role;

select pg_temp.como('a8100000-0000-4000-8000-000000000002');
select pg_temp.ok(acompanante.es_superadmin() is false, '12.3 desactivado, es_superadmin es falso');
select pg_temp.debe_fallar('select acompanante.admin_usuarios()', 'cuenta desactivada', '12.4 admin_usuarios');
select pg_temp.debe_fallar('select acompanante.admin_rotar_codigo_familia()', 'cuenta desactivada', '12.5 rotar');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion('tareas', null, false)$q$,
  'cuenta desactivada', '12.6 set_funcion');
select pg_temp.debe_fallar(
  'select acompanante.admin_reset_password(''a8100000-0000-4000-8000-000000000003'')',
  'cuenta desactivada', '12.7 reset_password');
reset role;

select pg_temp.como('a8100000-0000-4000-8000-000000000001');
select pg_temp.ok(acompanante.es_superadmin() and (select count(*) from acompanante.admin_usuarios()) >= 1, '12.8 el otro admin sigue');
select acompanante.admin_set_activo('a8100000-0000-4000-8000-000000000002', true);
reset role;

select pg_temp.como('a8100000-0000-4000-8000-000000000002');
select pg_temp.ok(acompanante.es_superadmin(), '12.9 al reactivar recupera el panel');
reset role;

select pg_temp.como('a8100000-0000-4000-8000-000000000003');
select pg_temp.ok(acompanante.es_superadmin() is false, '12.10 un miembro no es admin');
select pg_temp.debe_fallar('select acompanante.admin_usuarios()', 'solo el administrador general', '12.11 el miembro sigue sin poderes');
reset role;

select 'TODAS OK';
rollback;
