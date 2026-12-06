-- Pruebas de acompanante_v3_9_set_funcion.sql.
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
  ('a9100000-0000-4000-8000-000000000001', 'admin91@acompanante.invalid', '{"app":"acompanante"}'),
  ('a9100000-0000-4000-8000-000000000002', 'ana91@acompanante.invalid', '{"app":"acompanante"}'),
  ('a9100000-0000-4000-8000-000000000003', 'otra91@hablamos.invalid', '{"app":"hablamos"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a9100000-0000-4000-8000-000000000001', 'admin_91', 'Admin'),
  ('a9100000-0000-4000-8000-000000000002', 'ana_91', 'Ana');
set local session_replication_role = origin;
insert into acompanante.superadmins(usuario_id) values ('a9100000-0000-4000-8000-000000000001');

select pg_temp.como('a9100000-0000-4000-8000-000000000001');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion(null, null, true)$q$,
  '^falta la función$', '13.1 clave nula');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion(null, null, null)$q$,
  '^falta la función$', '13.2 clave y activa nulas');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion('   ', null, true)$q$,
  '^falta la función$', '13.3 clave en blanco');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion('tareas', null, null)$q$,
  '^indica si la función queda activa$', '13.4 activa nula');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion('no-existe', null, false)$q$,
  '^función no válida$', '13.5 clave desconocida');
select pg_temp.debe_fallar(
  $q$select acompanante.admin_set_funcion('tareas', 'a9100000-0000-4000-8000-000000000003', false)$q$,
  '^usuario no válido$', '13.6 un usuario de la otra app no es objetivo');

select acompanante.admin_set_funcion('tareas', null, false);
select acompanante.admin_set_funcion('campo.nota', 'a9100000-0000-4000-8000-000000000002', true);
reset role;

select pg_temp.ok(
  (select activa is false from acompanante.funciones where clave = 'tareas' and usuario_id is null)
  and (select activa is true from acompanante.funciones where clave = 'campo.nota' and usuario_id = 'a9100000-0000-4000-8000-000000000002')
  and not exists (select 1 from acompanante.funciones where clave is null),
  '13.7 una clave válida se guarda y no queda una fila nula');

select 'TODAS OK';
rollback;
