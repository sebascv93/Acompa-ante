-- Pruebas de acompanante_v3_6_revocar_sesiones.sql.
-- auth.sessions (user_id uuid) y auth.refresh_tokens (user_id texto, como GoTrue).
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
create function pg_temp.con_sesion(u text, s text) returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claims',
    json_build_object('sub', u, 'role', 'authenticated', 'session_id', s)::text, true);
  perform set_config('role', 'authenticated', true);
end $$;

-- replica: estas filas no son un alta. Con app=acompanante el trigger de v3.4
-- exigiría código y términos. La de hablamos no tiene perfil.
set local session_replication_role = replica;
insert into auth.users(id, email, raw_user_meta_data, encrypted_password) values
  ('a6100000-0000-4000-8000-000000000001', 'admin61@acompanante.invalid', '{"app":"acompanante"}', 'hash-admin'),
  ('a6100000-0000-4000-8000-000000000002', 'ana61@acompanante.invalid', '{"app":"acompanante","codigo_familia":"NO-DEBE"}', 'hash-ana'),
  ('a6100000-0000-4000-8000-000000000003', 'beto61@acompanante.invalid', '{"app":"acompanante"}', 'hash-beto'),
  ('a6100000-0000-4000-8000-000000000004', 'otra61@hablamos.invalid', '{"app":"hablamos","codigo_familia":"DE-ELLOS"}', 'hash-otra');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a6100000-0000-4000-8000-000000000001', 'admin_61', 'Admin'),
  ('a6100000-0000-4000-8000-000000000002', 'ana_61', 'Ana'),
  ('a6100000-0000-4000-8000-000000000003', 'beto_61', 'Beto');
set local session_replication_role = origin;
insert into acompanante.superadmins(usuario_id) values ('a6100000-0000-4000-8000-000000000001');

insert into auth.sessions(id, user_id) values
  ('a61a0000-0000-4000-8000-00000000000a', 'a6100000-0000-4000-8000-000000000002'),
  ('a61b0000-0000-4000-8000-00000000000b', 'a6100000-0000-4000-8000-000000000003'),
  ('a61c0000-0000-4000-8000-00000000000c', 'a6100000-0000-4000-8000-000000000004');
insert into auth.refresh_tokens(token, user_id, revoked, session_id) values
  ('tok-ana', 'a6100000-0000-4000-8000-000000000002', false, 'a61a0000-0000-4000-8000-00000000000a'),
  ('tok-ana-suelto', 'a6100000-0000-4000-8000-000000000002', false, null),
  ('tok-beto', 'a6100000-0000-4000-8000-000000000003', false, 'a61b0000-0000-4000-8000-00000000000b'),
  ('tok-otra', 'a6100000-0000-4000-8000-000000000004', false, 'a61c0000-0000-4000-8000-00000000000c');

select pg_temp.ok(
  not has_function_privilege('anon', 'acompanante.revocar_sesiones(uuid)', 'execute')
  and not has_function_privilege('authenticated', 'acompanante.revocar_sesiones(uuid)', 'execute')
  and (select prosrc from pg_proc where oid = 'acompanante.revocar_sesiones(uuid)'::regprocedure) !~ 'delete from auth[.]users',
  '10.1 revocar_sesiones no es pública y no borra auth.users');

select pg_temp.como('a6100000-0000-4000-8000-000000000001');
select set_config('p.temp', acompanante.admin_reset_password('a6100000-0000-4000-8000-000000000002'), true);
reset role;

select pg_temp.ok(
  not exists (select 1 from auth.sessions where user_id = 'a6100000-0000-4000-8000-000000000002')
  and not exists (select 1 from auth.refresh_tokens where user_id = 'a6100000-0000-4000-8000-000000000002')
  and exists (select 1 from auth.sessions where id = 'a61b0000-0000-4000-8000-00000000000b')
  and exists (select 1 from auth.sessions where id = 'a61c0000-0000-4000-8000-00000000000c')
  and exists (select 1 from auth.refresh_tokens where token = 'tok-beto')
  and exists (select 1 from auth.refresh_tokens where token = 'tok-otra'),
  '10.2 el reset cierra solo las sesiones de esa cuenta');
select pg_temp.ok(
  (select encrypted_password = extensions.crypt(current_setting('p.temp'), encrypted_password)
      and encrypted_password <> 'hash-ana'
      and (raw_user_meta_data->>'debe_cambiar_password')::boolean
      and not (raw_user_meta_data ? 'codigo_familia')
     from auth.users where id = 'a6100000-0000-4000-8000-000000000002')
  and (select raw_user_meta_data->>'codigo_familia' from auth.users where id = 'a6100000-0000-4000-8000-000000000004') = 'DE-ELLOS'
  and not exists (
    select 1 from acompanante.auditoria_admin
     where accion = 'reset_password' and detalle::text like '%' || current_setting('p.temp') || '%'
  ),
  '10.3 la temporal no se guarda, la marca sí, y el código no vuelve');

select pg_temp.con_sesion('a6100000-0000-4000-8000-000000000002', 'a61a0000-0000-4000-8000-00000000000a');
select pg_temp.debe_fallar('select acompanante.mis_funciones()', 'sesión cerrada', '10.4 el access token de esa sesión ya no vale');
reset role;

select pg_temp.como('a6100000-0000-4000-8000-000000000002');
select pg_temp.ok(acompanante.mis_funciones() is not null, '10.5 sin session_id en el JWT la cuenta activa sigue');
reset role;

select pg_temp.como('a6100000-0000-4000-8000-000000000001');
select acompanante.admin_set_activo('a6100000-0000-4000-8000-000000000003', false);
reset role;
select pg_temp.ok(
  not exists (select 1 from auth.sessions where user_id = 'a6100000-0000-4000-8000-000000000003')
  and not exists (select 1 from auth.refresh_tokens where user_id = 'a6100000-0000-4000-8000-000000000003')
  and exists (select 1 from auth.sessions where user_id = 'a6100000-0000-4000-8000-000000000004')
  and (select activo from acompanante.perfiles where id = 'a6100000-0000-4000-8000-000000000003') is false,
  '10.6 desactivar cierra sus sesiones y no las de la otra app');

select pg_temp.con_sesion('a6100000-0000-4000-8000-000000000003', 'a61b0000-0000-4000-8000-00000000000b');
select pg_temp.debe_fallar('select acompanante.mis_funciones()', 'cuenta desactivada', '10.7 desactivada gana a sesión cerrada');
reset role;

select acompanante.revocar_sesiones('a6100000-0000-4000-8000-000000000004');
select pg_temp.ok(
  exists (select 1 from auth.sessions where user_id = 'a6100000-0000-4000-8000-000000000004')
  and exists (select 1 from auth.refresh_tokens where token = 'tok-otra'),
  '10.8 sin perfil, revocar_sesiones no toca a la otra app');

select pg_temp.como('a6100000-0000-4000-8000-000000000004');
select pg_temp.debe_fallar('select acompanante.revocar_sesiones(''a6100000-0000-4000-8000-000000000002'')',
  'permission denied|permiso denegado', '10.9 authenticated no puede revocar');
reset role;

select 'TODAS OK';
rollback;
