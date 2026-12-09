-- Pruebas de acompanante_v3_4_maestro_consentimiento.sql.
-- Requiere v2, v3_grupos, v3.1, v3.2 y v3.3. Sin meta-comandos. BEGIN … ROLLBACK.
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
  ('9a9a9a9a-0000-4000-8000-00000000009a', 'maestro@acompanante.invalid', '{"app":"hablamos"}', '2026-03-01 12:00:00+00'),
  ('9b9b9b9b-0000-4000-8000-00000000009b', 'hijo@acompanante.invalid', '{"app":"hablamos"}', '2026-03-02 08:00:00+00'),
  ('9c9c9c9c-0000-4000-8000-00000000009c', 'ajena@hablamos.invalid', '{"app":"hablamos"}', '2026-03-03 08:00:00+00');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('9a9a9a9a-0000-4000-8000-00000000009a', 'maestro_u', 'Maestro'),
  ('9b9b9b9b-0000-4000-8000-00000000009b', 'hijo_u', 'Hijo');
insert into acompanante.superadmins(usuario_id) values ('9a9a9a9a-0000-4000-8000-00000000009a');
insert into acompanante.config(clave, valor) values ('codigo_familia_hash', acompanante.hash_clave('FAMILIA-ALTA'))
on conflict (clave) do update set valor = excluded.valor;

select pg_temp.ok((select valor = '1' from acompanante.config where clave = 'terminos_version_vigente'),
  '0 hay una versión vigente');

-- 1. alta sin términos o con versión vieja
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '9d9d9d9d-0000-4000-8000-00000000009d', 'sinterminos@acompanante.invalid',
  jsonb_build_object('app','acompanante','codigo_familia','FAMILIA-ALTA','usuario','sinterminos','nombre','Sin'))$q$,
  'hay que aceptar los terminos', '1.1 sin términos');
select pg_temp.debe_fallar($q$insert into auth.users(id, email, raw_user_meta_data) values (
  '9d9d9d9d-0000-4000-8000-00000000009e', 'vieja@acompanante.invalid',
  jsonb_build_object('app','acompanante','codigo_familia','FAMILIA-ALTA','acepta_terminos','0','usuario','termvieja','nombre','Vieja'))$q$,
  'hay que aceptar los terminos', '1.2 versión vieja');
select pg_temp.ok(not exists (select 1 from auth.users where email in ('sinterminos@acompanante.invalid','vieja@acompanante.invalid')),
  '1.3 el alta rechazada no deja usuario');
insert into auth.users(id, email, raw_user_meta_data) values (
  '9e9e9e9e-0000-4000-8000-00000000009e', 'conterminos@acompanante.invalid',
  jsonb_build_object('app','acompanante','codigo_familia','FAMILIA-ALTA','acepta_terminos','1','usuario','conterminos','nombre','Con'));
select pg_temp.ok(
  (select consentimiento_version = '1' and consentimiento_fecha is not null
     from acompanante.perfiles where usuario = 'conterminos'),
  '1.4 el alta guarda versión y fecha');
insert into auth.users(id, email, raw_user_meta_data) values
  ('9f9f9f9f-0000-4000-8000-00000000009f', 'otraapp@hablamos.invalid', '{"app":"hablamos"}');
select pg_temp.ok(
  exists (select 1 from auth.users where id = '9f9f9f9f-0000-4000-8000-00000000009f')
  and not exists (select 1 from acompanante.perfiles where id = '9f9f9f9f-0000-4000-8000-00000000009f'),
  '1.5 la otra app sigue sin perfil');

-- 2. subida sin consentimiento
select pg_temp.como('9b9b9b9b-0000-4000-8000-00000000009b');
select pg_temp.debe_fallar($q$select acompanante.reportar_ubicacion(40.4, -3.7, 15)$q$, 'hay que aceptar los terminos', '2.1 ubicación');
select pg_temp.debe_fallar($q$select acompanante.sync_alarmas('[]'::jsonb)$q$, 'hay que aceptar los terminos', '2.2 alarmas');
select pg_temp.debe_fallar($q$select acompanante.registrar_alerta('sos', '{}'::jsonb)$q$, 'hay que aceptar los terminos', '2.3 alerta');
select pg_temp.debe_fallar($q$select acompanante.aceptar_terminos('0')$q$, 'hay que aceptar los terminos', '2.4 aceptar una versión vieja');
select acompanante.aceptar_terminos('1');
select pg_temp.ok((acompanante.mi_consentimiento()->>'version') = '1'
  and (acompanante.mi_consentimiento()->>'vigente') = '1'
  and (acompanante.mi_consentimiento()->>'fecha') is not null, '2.5 mi_consentimiento');

-- 3. quien no es superadmin
select pg_temp.debe_fallar('select acompanante.maestro_resumen()', 'solo el administrador general', '3.1 resumen');
select pg_temp.debe_fallar($q$select acompanante.maestro_usuario('9a9a9a9a-0000-4000-8000-00000000009a')$q$, 'solo el administrador general', '3.2 ficha');

-- 4. el grupo no comparte ubicación; el maestro igual ve el punto
select set_config('p.g', (acompanante.crear_grupo('Casa', 'familia')->>'id'), true);
select acompanante.reportar_ubicacion(40.4168, -3.7038, 12);
select pg_temp.debe_fallar(
  format('select acompanante.fijar_visibilidad(%L::uuid, now() + interval ''2 hours'', null)', current_setting('p.g')),
  'el modo invisible ya no existe', '4.1 no puede ponerse invisible');
select pg_temp.ok(not (select bool_or(comparte_ubicacion) from acompanante.miembros where usuario_id = '9b9b9b9b-0000-4000-8000-00000000009b'),
  '4.0 el grupo no comparte ubicación');
select pg_temp.como('9a9a9a9a-0000-4000-8000-00000000009a');
select set_config('p.ficha', acompanante.maestro_usuario('9b9b9b9b-0000-4000-8000-00000000009b')::text, true);
select pg_temp.ok(
  (select (e->>'lat')::float = 40.4168 and (e->>'precision')::float = 12
     from jsonb_array_elements(current_setting('p.ficha')::jsonb->'ubicaciones') e)
  and exists (select 1 from jsonb_array_elements(current_setting('p.ficha')::jsonb->'grupos') g where g->>'nombre' = 'Casa')
  and not exists (select 1 from jsonb_array_elements(acompanante.maestro_resumen()) r where r->>'id' = '9c9c9c9c-0000-4000-8000-00000000009c'),
  '4.2 el maestro ve la ubicación y no ve a la otra app');
select pg_temp.debe_fallar(
  $q$select acompanante.maestro_usuario('9c9c9c9c-0000-4000-8000-00000000009c')$q$,
  'usuario no válido', '4.3 ficha de alguien sin perfil');

-- 5. auditoría y aviso de supervisión
reset role;
select pg_temp.ok(
  exists (select 1 from acompanante.auditoria_admin
           where accion = 'maestro_usuario' and objetivo = '9b9b9b9b-0000-4000-8000-00000000009b' and detalle = '{}'::jsonb)
  and not exists (select 1 from acompanante.auditoria_admin where detalle::text like '%40.4168%' or accion like '%40.4168%'),
  '5.1 la auditoría no guarda la ubicación');
select pg_temp.como('9b9b9b9b-0000-4000-8000-00000000009b');
select set_config('p.sup', acompanante.mi_supervision()::text, true);
reset role;
select pg_temp.ok(
  (current_setting('p.sup')::jsonb->>'version') = '1'
  and current_setting('p.sup')::jsonb->'categorias' ? 'ubicacion'
  and current_setting('p.sup')::jsonb->'categorias' ? 'alarmas'
  and (current_setting('p.sup')::jsonb->>'ultima_consulta') is not null
  and (current_setting('p.sup')::jsonb->>'ultima_consulta')::timestamptz
      = (select max(creado) from acompanante.auditoria_admin
          where accion = 'maestro_usuario' and objetivo = '9b9b9b9b-0000-4000-8000-00000000009b'),
  '5.2 mi_supervision enseña la última consulta');

-- 6. alarmas, alertas y purga
select acompanante.sync_alarmas('[{"id":"a1","hora":"07:30","etiqueta":"despertar","activa":true,"dias":[1,2,3]}]'::jsonb);
select pg_temp.debe_fallar($q$select acompanante.sync_alarmas('{"hora":"07:30"}'::jsonb)$q$, 'alarma no válida', '6.1 forma');
select pg_temp.debe_fallar(
  $q$select acompanante.sync_alarmas((select jsonb_agg(jsonb_build_object('hora','07:00')) from generate_series(1,101)))$q$,
  'alarma no válida', '6.2 más de 100');
reset role;
select pg_temp.ok((select count(*) = 1 and bool_and(activa) from acompanante.alarmas where usuario_id = '9b9b9b9b-0000-4000-8000-00000000009b'),
  '6.3 la forma mala no sustituyó el espejo');
select pg_temp.como('9b9b9b9b-0000-4000-8000-00000000009b');
select acompanante.registrar_alerta('sos', '{"desde":"boton"}'::jsonb);
select pg_temp.debe_fallar($q$select acompanante.registrar_alerta('grito', '{}'::jsonb)$q$, 'alerta no válida', '6.4 tipo');
select pg_temp.debe_fallar(
  format('select acompanante.registrar_alerta(''sos'', jsonb_build_object(''t'', %L))', repeat('x', 5000)),
  'alerta no válida', '6.5 más de 4 KB');
reset role;
insert into acompanante.ubicaciones_usuario(usuario_id, lat, lon, "precision", creado) values
  ('9b9b9b9b-0000-4000-8000-00000000009b', 1, 1, 5, now() - interval '25 hours');
insert into acompanante.alertas(usuario_id, tipo, datos, creado) values
  ('9b9b9b9b-0000-4000-8000-00000000009b', 'bateria', '{}', now() - interval '8 days');
select acompanante.purgar_ubicaciones();
select pg_temp.ok(
  not exists (select 1 from acompanante.ubicaciones_usuario where lat = 1)
  and exists (select 1 from acompanante.ubicaciones_usuario where usuario_id = '9b9b9b9b-0000-4000-8000-00000000009b' and lat = 40.4168)
  and not exists (select 1 from acompanante.alertas where tipo = 'bateria')
  and exists (select 1 from acompanante.alertas where tipo = 'sos'),
  '6.6 purga 24 h y 7 días, y deja lo reciente');

-- 7. límite de subida
delete from acompanante.intentos_subida where usuario_id = '9b9b9b9b-0000-4000-8000-00000000009b';
insert into acompanante.intentos_subida(usuario_id, ts)
select '9b9b9b9b-0000-4000-8000-00000000009b', now() from generate_series(1, 60);
select pg_temp.como('9b9b9b9b-0000-4000-8000-00000000009b');
select pg_temp.debe_fallar($q$select acompanante.reportar_ubicacion(40.4, -3.7, 10)$q$, 'demasiados intentos', '7 límite de subida');

select 'TODAS OK';
rollback;
