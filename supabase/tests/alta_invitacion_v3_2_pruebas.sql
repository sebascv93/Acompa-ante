-- Pruebas de acompanante_v3_2_alta_invitacion.sql. Requiere v2, el trigger de alta, v3_grupos y v3.1.
-- Sin meta-comandos de psql. BEGIN … ROLLBACK. Termina con select 'TODAS OK'.
-- La carrera de dos altas con el último uso se comprueba con dos sesiones: FOR UPDATE
-- deja entrar solo a una y la otra recibe «codigo de familia no valido».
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

-- Admin ya existente: el alta no es de Acompañante, el perfil se inserta a mano.
insert into auth.users(id, email, raw_user_meta_data) values
  ('3a3a3a3a-0000-4000-8000-00000000003a', 'adm@acompanante.invalid', '{"app":"hablamos"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('3a3a3a3a-0000-4000-8000-00000000003a', 's_admin', 'Admin');
select pg_temp.ok(not exists (select 1 from acompanante.perfiles where usuario = 'adm'),
  '0 el insert de preparación no dispara un perfil de más');

insert into acompanante.config(clave, valor) values ('codigo_familia_hash', acompanante.hash_clave('FamiliaSecreta'))
  on conflict (clave) do update set valor = excluded.valor;

select pg_temp.como('3a3a3a3a-0000-4000-8000-00000000003a');
select set_config('p.g', acompanante.crear_grupo('Altas', 'familia')::text, true);
select set_config('p.k', acompanante.rotar_clave((current_setting('p.g')::jsonb->>'id')::uuid, 48, 2), true);
reset role;
select set_config('p.gid', current_setting('p.g')::jsonb->>'id', true);

-- 1. código global: perfil, sin grupo
insert into auth.users(id, email, raw_user_meta_data) values (
  '3b3b3b3b-0000-4000-8000-00000000003b', 'global@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', 'familiasecreta', 'acepta_terminos', '1', 'usuario', 's_global', 'nombre', 'Global'));
select pg_temp.ok(exists (select 1 from acompanante.perfiles where id = '3b3b3b3b-0000-4000-8000-00000000003b' and usuario = 's_global' and nombre = 'Global')
  and not exists (select 1 from acompanante.miembros where usuario_id = '3b3b3b3b-0000-4000-8000-00000000003b'),
  '1 código global válido: perfil sí, grupo no');

-- 2. clave de grupo vigente: gasta un uso y entra como miembro
insert into auth.users(id, email, raw_user_meta_data) values (
  '3c3c3c3c-0000-4000-8000-00000000003c', 'miembro@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', lower(current_setting('p.k')), 'acepta_terminos', '1', 'usuario', 's_miembro', 'nombre', 'Miembro'));
select pg_temp.ok((select rol = 'miembro' from acompanante.miembros
    where grupo_id = current_setting('p.gid')::uuid and usuario_id = '3c3c3c3c-0000-4000-8000-00000000003c')
  and (select clave_usos_restantes = 1 from acompanante.grupos where id = current_setting('p.gid')::uuid)
  and not exists (select 1 from acompanante.intentos_alta where sujeto = current_setting('p.k')),
  '2 clave de grupo: miembro, un uso gastado, la clave no queda en claro');
select pg_temp.como('3c3c3c3c-0000-4000-8000-00000000003c');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_grupos()) e
    where e->>'id' = current_setting('p.gid') and e->>'mi_rol' = 'miembro'),
  '3 mis_grupos muestra el grupo al recién llegado');
select acompanante.unirse_grupo(current_setting('p.k'));
reset role;
select pg_temp.ok((select count(*) = 1 from acompanante.miembros
    where grupo_id = current_setting('p.gid')::uuid and usuario_id = '3c3c3c3c-0000-4000-8000-00000000003c')
  and (select clave_usos_restantes = 1 from acompanante.grupos where id = current_setting('p.gid')::uuid),
  '4 unirse_grupo después no duplica ni gasta otro uso');

-- 5. caducada
update acompanante.grupos set clave_caduca = now() - interval '1 minute' where id = current_setting('p.gid')::uuid;
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '3d3d3d3d-0000-4000-8000-00000000003d', 'caduca@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', current_setting('p.k'), 'acepta_terminos', '1', 'usuario', 's_caduca', 'nombre', 'Caduca'))$q$,
  'codigo de familia no valido', '5 clave caducada: error genérico');
select pg_temp.ok(not exists (select 1 from auth.users where id = '3d3d3d3d-0000-4000-8000-00000000003d')
  and not exists (select 1 from acompanante.perfiles where id = '3d3d3d3d-0000-4000-8000-00000000003d')
  and (select clave_usos_restantes = 1 from acompanante.grupos where id = current_setting('p.gid')::uuid),
  '6 la caducada no crea usuario ni gasta el uso');
update acompanante.grupos set clave_caduca = now() + interval '48 hours' where id = current_setting('p.gid')::uuid;

-- 7. sin usos
update acompanante.grupos set clave_usos_restantes = 0 where id = current_setting('p.gid')::uuid;
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '3e3e3e3e-0000-4000-8000-00000000003e', 'usos@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', current_setting('p.k'), 'acepta_terminos', '1', 'usuario', 's_usos', 'nombre', 'Usos'))$q$,
  'codigo de familia no valido', '7 clave sin usos: el mismo error');
select pg_temp.ok(not exists (select 1 from acompanante.perfiles where usuario = 's_usos'), '8 sin usos no crea perfil');
update acompanante.grupos set clave_usos_restantes = 1 where id = current_setting('p.gid')::uuid;

-- 9. grupo borrado
select pg_temp.como('3a3a3a3a-0000-4000-8000-00000000003a');
select set_config('p.g2', acompanante.crear_grupo('Borrar', 'amigos')::text, true);
select set_config('p.k2', acompanante.rotar_clave((current_setting('p.g2')::jsonb->>'id')::uuid, 24, 3), true);
select acompanante.borrar_grupo((current_setting('p.g2')::jsonb->>'id')::uuid);
reset role;
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '3f3f3f3f-0000-4000-8000-00000000003f', 'borrado@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', current_setting('p.k2'), 'acepta_terminos', '1', 'usuario', 's_borrado', 'nombre', 'Borrado'))$q$,
  'codigo de familia no valido', '9 grupo borrado: el mismo error');
select pg_temp.ok(not exists (select 1 from auth.users where id = '3f3f3f3f-0000-4000-8000-00000000003f'),
  '10 el grupo borrado no deja usuario');

-- 11. inexistente
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '41414141-0000-4000-8000-000000000041', 'nada@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', 'ZZZZ-ZZZZ', 'acepta_terminos', '1', 'usuario', 's_nada', 'nombre', 'Nada'))$q$,
  'codigo de familia no valido', '11 clave inexistente: el mismo error');
select pg_temp.ok(not exists (select 1 from acompanante.perfiles where usuario = 's_nada'), '12 la inexistente no crea perfil');

-- 13. límite de intentos (10 / 10 min, por hash del email, como el freno de unirse_grupo)
insert into acompanante.intentos_alta(sujeto, ts)
select encode(extensions.digest('limite@acompanante.invalid', 'sha256'), 'hex'), now() from generate_series(1, 10);
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '42424242-0000-4000-8000-000000000042', 'limite@acompanante.invalid',
  jsonb_build_object('app', 'acompanante', 'codigo_familia', 'FamiliaSecreta', 'acepta_terminos', '1', 'usuario', 's_limite', 'nombre', 'Limite'))$q$,
  'demasiados intentos', '13 a la undécima, demasiados intentos');
select pg_temp.ok(not exists (select 1 from auth.users where email = 'limite@acompanante.invalid'),
  '14 el freno no crea el usuario');

-- 15. alta ajena
insert into auth.users(id, email, raw_user_meta_data) values
  ('43434343-0000-4000-8000-000000000043', 'otra@hablamos.invalid', '{"app":"hablamos","codigo_familia":"no-importa"}'),
  ('44444444-0000-4000-8000-000000000044', 'sinmeta@example.invalid', '{}');
select pg_temp.ok(exists (select 1 from auth.users where id = '43434343-0000-4000-8000-000000000043')
  and exists (select 1 from auth.users where id = '44444444-0000-4000-8000-000000000044')
  and not exists (select 1 from acompanante.perfiles where id in (
    '43434343-0000-4000-8000-000000000043', '44444444-0000-4000-8000-000000000044')),
  '15 un alta de otra app, o sin app, sigue igual y no crea perfil');

select 'TODAS OK';
rollback;
