-- Pruebas de acompanante_v3_5_codigo_familia.sql (con v3.6–v3.9 aplicadas).
-- Sin meta-comandos. BEGIN … ROLLBACK. Termina con select 'TODAS OK'.
-- No deja filas. NO ejecutar contra producción sin el OK de Sebas.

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

insert into acompanante.config(clave, valor) values ('codigo_familia_hash', acompanante.hash_clave('FAMILIA-OK1'))
on conflict (clave) do update set valor = excluded.valor;

select pg_temp.ok(
  acompanante.comprobar_codigo_familia('familia-ok1')
  and not acompanante.comprobar_codigo_familia('OTRA-CLAVE'),
  '9.1 el sha256 legado sigue valiendo');

select pg_temp.ok(
  acompanante.hash_clave('ab cd') = encode(extensions.digest('ABCD', 'sha256'), 'hex'),
  '9.2 hash_clave de los grupos no cambia');

select acompanante.reforzar_codigo_familia_guardado();
select pg_temp.ok(
  (select left(valor, 4) = '$2a$' and valor <> acompanante.hash_clave('FAMILIA-OK1')
     from acompanante.config where clave = 'codigo_familia_hash')
  and acompanante.comprobar_codigo_familia('FAMILIA-OK1')
  and not acompanante.comprobar_codigo_familia('OTRA-CLAVE'),
  '9.3 el verificador pasa a bcrypt del sha256 y el código sigue');

select set_config('p.hash', (select valor from acompanante.config where clave = 'codigo_familia_hash'), true);
select acompanante.reforzar_codigo_familia_guardado();
select pg_temp.ok(
  (select valor = current_setting('p.hash') from acompanante.config where clave = 'codigo_familia_hash'),
  '9.4 reforzar otra vez no rehashea el bcrypt');

-- Alta de esta app: el código no queda en la fila. La otra app, sí.
insert into auth.users(id, email, raw_user_meta_data) values (
  'a5100000-0000-4000-8000-000000000001', 'alta_ok@acompanante.invalid',
  jsonb_build_object('app','acompanante','codigo_familia','FAMILIA-OK1','acepta_terminos','1','usuario','alta_ok','nombre','Alta'));
insert into auth.users(id, email, raw_user_meta_data) values (
  'a5100000-0000-4000-8000-000000000002', 'otra@hablamos.invalid',
  '{"app":"hablamos","codigo_familia":"NO-TOCAR","nombre":"Otra"}'::jsonb);

select pg_temp.ok(
  exists (select 1 from acompanante.perfiles where id = 'a5100000-0000-4000-8000-000000000001' and usuario = 'alta_ok')
  and not exists (select 1 from acompanante.perfiles where id = 'a5100000-0000-4000-8000-000000000002'),
  '9.5 alta de Acompañante crea perfil; la otra app no');
select pg_temp.ok(
  (select raw_user_meta_data ? 'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000001') is false
  and (select raw_user_meta_data->>'usuario' from auth.users where id = 'a5100000-0000-4000-8000-000000000001') = 'alta_ok'
  and (select raw_user_meta_data->>'acepta_terminos' from auth.users where id = 'a5100000-0000-4000-8000-000000000001') = '1',
  '9.6 el código no se guarda; el resto de la metadata sí');
select pg_temp.ok(
  (select raw_user_meta_data->>'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000002') = 'NO-TOCAR',
  '9.7 la otra app conserva su codigo_familia');

-- Aunque cambie app, el perfil hace que el trigger quite la clave.
update auth.users
   set raw_user_meta_data = raw_user_meta_data || jsonb_build_object('app','hablamos','codigo_familia','FAMILIA-OK1','ciudad','Madrid')
 where id = 'a5100000-0000-4000-8000-000000000001';
select pg_temp.ok(
  (select raw_user_meta_data ? 'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000001') is false
  and (select raw_user_meta_data->>'ciudad' from auth.users where id = 'a5100000-0000-4000-8000-000000000001') = 'Madrid',
  '9.8 reescribir la metadata no vuelve a guardar el código');

update auth.users
   set raw_user_meta_data = raw_user_meta_data || '{"nombre":"Otro"}'::jsonb
 where id = 'a5100000-0000-4000-8000-000000000002';
select pg_temp.ok(
  (select raw_user_meta_data->>'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000002') = 'NO-TOCAR',
  '9.9 un update de la otra app no le quita la clave');

-- Limpieza de lo ya guardado (la misma sentencia de la migración), saltándose el trigger.
set local session_replication_role = replica;
insert into auth.users(id, email, raw_user_meta_data) values
  ('a5100000-0000-4000-8000-000000000003', 'huerfano@acompanante.invalid', '{"app":"acompanante","codigo_familia":"VIEJO"}'),
  ('a5100000-0000-4000-8000-000000000004', 'legado@acompanante.invalid', '{"codigo_familia":"VIEJO"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a5100000-0000-4000-8000-000000000004', 'legado_ok', 'Legado');
update auth.users set raw_user_meta_data = raw_user_meta_data || '{"codigo_familia":"NO-TOCAR"}'::jsonb
 where id = 'a5100000-0000-4000-8000-000000000002';
set local session_replication_role = origin;

update auth.users u
   set raw_user_meta_data = u.raw_user_meta_data - 'codigo_familia'
 where u.raw_user_meta_data ? 'codigo_familia'
   and (
     u.raw_user_meta_data->>'app' = 'acompanante'
     or exists (select 1 from acompanante.perfiles p where p.id = u.id)
   );

select pg_temp.ok(
  (select raw_user_meta_data ? 'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000003') is false
  and (select raw_user_meta_data ? 'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000004') is false
  and (select raw_user_meta_data->>'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000002') = 'NO-TOCAR',
  '9.10 la limpieza quita el código de esta app y no el de la otra');

-- Sin el BEFORE, el AFTER igual lo quita y el alta sigue creando el perfil.
alter table auth.users disable trigger acompanante_ocultar_codigo_familia;
insert into auth.users(id, email, raw_user_meta_data) values (
  'a5100000-0000-4000-8000-000000000005', 'alta_bis@acompanante.invalid',
  jsonb_build_object('app','acompanante','codigo_familia','FAMILIA-OK1','acepta_terminos','1','usuario','alta_bis','nombre','Bis'));
alter table auth.users enable trigger acompanante_ocultar_codigo_familia;
select pg_temp.ok(
  exists (select 1 from acompanante.perfiles where usuario = 'alta_bis')
  and (select raw_user_meta_data ? 'codigo_familia' from auth.users where id = 'a5100000-0000-4000-8000-000000000005') is false,
  '9.11 sin el BEFORE, el AFTER tampoco deja el código');

select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  'a5100000-0000-4000-8000-000000000006', 'mala@acompanante.invalid',
  jsonb_build_object('app','acompanante','codigo_familia','ZZZZ-ZZZZ','acepta_terminos','1','usuario','alta_mala','nombre','Mala'))$q$,
  'codigo de familia no valido', '9.12 código malo sigue rechazando el alta');
select pg_temp.ok(
  not exists (select 1 from auth.users where id = 'a5100000-0000-4000-8000-000000000006'),
  '9.13 el alta rechazada no deja la fila');

-- La clave de grupo sigue buscándose con hash_clave, no con bcrypt.
select pg_temp.como('a5100000-0000-4000-8000-000000000001');
select set_config('p.gclave', acompanante.crear_grupo('Fam seg', 'familia')->>'clave', true);
select set_config('p.gunion', acompanante.unirse_grupo(current_setting('p.gclave'))->>'nombre', true);
reset role;
select pg_temp.ok(
  (select clave_hash = acompanante.hash_clave(current_setting('p.gclave'))
     and left(clave_hash, 4) <> '$2a$'
     from acompanante.grupos where nombre = 'Fam seg')
  and current_setting('p.gunion') = 'Fam seg',
  '9.14 la clave de grupo sigue siendo sha256');

set local session_replication_role = replica;
insert into auth.users(id, email, raw_user_meta_data) values
  ('a5100000-0000-4000-8000-000000000007', 'admin51@acompanante.invalid', '{"app":"acompanante"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a5100000-0000-4000-8000-000000000007', 'admin_51', 'Admin');
set local session_replication_role = origin;
insert into acompanante.superadmins(usuario_id) values ('a5100000-0000-4000-8000-000000000007');
select pg_temp.como('a5100000-0000-4000-8000-000000000007');
select set_config('p.nuevo', acompanante.admin_rotar_codigo_familia(), true);
reset role;
-- Sustituye la 3.1b de admin_v3_3_pruebas.sql («solo se guarda el hash»),
-- que exigía valor = hash_clave(codigo). Desde v3.5 el valor es el bcrypt de ese sha256.
select pg_temp.ok(
  (select left(valor, 4) = '$2a$'
      and valor = extensions.crypt(acompanante.hash_clave(current_setting('p.nuevo')), valor)
      and valor <> acompanante.hash_clave(current_setting('p.nuevo'))
      and valor <> current_setting('p.nuevo')
     from acompanante.config where clave = 'codigo_familia_hash')
  and acompanante.comprobar_codigo_familia(current_setting('p.nuevo'))
  and not acompanante.comprobar_codigo_familia('FAMILIA-OK1')
  and not exists (
    select 1 from acompanante.auditoria_admin
     where accion = 'rotar_codigo_familia' and detalle::text like '%' || current_setting('p.nuevo') || '%'
  ),
  '3.1b solo se guarda el hash con sal (crypt del sha256, no el sha256 pelado)');

select 'TODAS OK';
rollback;
