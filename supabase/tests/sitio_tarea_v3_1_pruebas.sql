-- Pruebas de acompanante_v3_1_sitio_tarea.sql. Requiere v2 y v3_grupos.
-- Sin meta-comandos de psql. BEGIN … ROLLBACK. Termina con select 'TODAS OK'.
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

insert into auth.users(id, email) values
  ('2a2a2a2a-0000-4000-8000-00000000002a', 's_a@acompanante.invalid'),
  ('2b2b2b2b-0000-4000-8000-00000000002b', 's_b@acompanante.invalid'),
  ('2c2c2c2c-0000-4000-8000-00000000002c', 's_c@acompanante.invalid');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('2a2a2a2a-0000-4000-8000-00000000002a', 's_ana', 'Ana'),
  ('2b2b2b2b-0000-4000-8000-00000000002b', 's_beto', 'Beto'),
  ('2c2c2c2c-0000-4000-8000-00000000002c', 's_cris', 'Cris');
insert into acompanante.sitios(id, duenyo, nombre) values
  ('7a7a7a7a-0000-4000-8000-00000000007a', '2a2a2a2a-0000-4000-8000-00000000002a', 'Mercado'),
  ('7b7b7b7b-0000-4000-8000-00000000007b', '2a2a2a2a-0000-4000-8000-00000000002a', 'Ferretería'),
  ('7c7c7c7c-0000-4000-8000-00000000007c', '2b2b2b2b-0000-4000-8000-00000000002b', 'Casa de Beto');

select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select set_config('p.g', acompanante.crear_grupo('Sitios', 'familia')::text, true);
reset role;
select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select acompanante.unirse_grupo(current_setting('p.g')::jsonb->>'clave');
reset role;
select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select set_config('p.t', acompanante.crear_tarea('Comprar pan', '7a7a7a7a-0000-4000-8000-00000000007a', null, (current_setting('p.g')::jsonb->>'id')::uuid, true)::text, true);
select set_config('p.antes', (select actualizado::text from acompanante.tareas where id = current_setting('p.t')::uuid), true);
reset role;

select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '7c7c7c7c-0000-4000-8000-00000000007c')$q$, 'no autorizado', '1 un miembro del grupo no cambia el sitio');
reset role;
select pg_temp.como('2c2c2c2c-0000-4000-8000-00000000002c');
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, null)$q$, 'no autorizado', '2 quien no es el dueño no está autorizado');
reset role;
select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea('00000000-0000-4000-8000-000000000099', null)$q$, 'no autorizado', '3 una tarea que no existe no se distingue');
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '7c7c7c7c-0000-4000-8000-00000000007c')$q$, 'sitio no válido', '4 el sitio de otra persona no vale');
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '00000000-0000-4000-8000-00000000007f')$q$, 'sitio no válido', '5 un sitio inexistente no vale');

select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '7b7b7b7b-0000-4000-8000-00000000007b');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.t') and e->>'relacion' = 'mia'
      and e->>'sitio_id' = '7b7b7b7b-0000-4000-8000-00000000007b' and e->>'sitio_nombre' = 'Ferretería'),
  '6 el dueño ve el sitio nuevo');
select pg_temp.ok((select actualizado > current_setting('p.antes')::timestamptz from acompanante.tareas where id = current_setting('p.t')::uuid),
  '7 actualizado avanza con clock_timestamp');
reset role;
select pg_temp.ok((select sitio_id = '7b7b7b7b-0000-4000-8000-00000000007b' from acompanante.tareas where id = current_setting('p.t')::uuid),
  '8 el sitio quedó guardado');
select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.t') and e->>'relacion' = 'grupo'
      and e->>'sitio_id' is null and e->>'sitio_nombre' is null)
  and (select sitio_id is null from acompanante.tareas_visibles where id = current_setting('p.t')::uuid),
  '9 en el grupo, sitio_id y sitio_nombre siguen a null');
reset role;

select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, null);
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.t') and e->>'sitio_id' is null and e->>'sitio_nombre' is null),
  '10 el dueño puede quitar el sitio');
select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '7a7a7a7a-0000-4000-8000-00000000007a');
select acompanante.completar_tarea(current_setting('p.t')::uuid);
select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '7b7b7b7b-0000-4000-8000-00000000007b');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.t') and e->>'estado' = 'hecha'
      and e->>'sitio_id' = '7b7b7b7b-0000-4000-8000-00000000007b'),
  '11 una tarea hecha sí puede cambiar de sitio');
update acompanante.tareas set estado = 'cancelada' where id = current_setting('p.t')::uuid;
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, '7a7a7a7a-0000-4000-8000-00000000007a')$q$, 'cancelada', '12 una cancelada no cambia de sitio');
reset role;
select pg_temp.ok((select sitio_id = '7b7b7b7b-0000-4000-8000-00000000007b' and estado = 'cancelada' from acompanante.tareas where id = current_setting('p.t')::uuid),
  '13 la cancelada conservó el sitio');

select set_config('request.jwt.claims', '', true);
reset role;
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, null)$q$, 'sin sesión', '14 sin sesión no cambia el sitio');
set local role anon;
select pg_temp.debe_fallar($q$select acompanante.cambiar_sitio_tarea(current_setting('p.t')::uuid, null)$q$, 'permission denied|permiso denegado', '15 anon no ejecuta la RPC');
reset role;

-- ---------- origen de crear_tarea (6 parámetros; el 5.º sigue valiendo) ----------
select pg_temp.ok((select count(*) = 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'acompanante' and p.proname = 'crear_tarea')
  and to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)') is not null
  and to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)') is null,
  '16 solo existe una crear_tarea, de 6 parámetros');
select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select set_config('p.t5', acompanante.crear_tarea('Cinco argumentos', null, null, null, false)::text, true);
select set_config('p.t5n', acompanante.crear_tarea(p_texto => 'Cinco con nombre', p_sitio => null, p_asignado => null, p_grupo => null, p_compartida => false)::text, true);
select set_config('p.tch', acompanante.crear_tarea('Desde el chat', null, null, null, false, 'chat')::text, true);
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('Mala', null, null, null, false, 'x')$q$, 'origen no válido', '19 origen x no vale');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('Bot', null, null, null, false, 'bot')$q$, 'origen no válido', '20 origen bot no entra por esta RPC');
reset role;
select pg_temp.ok((select origen = 'app' from acompanante.tareas where id = current_setting('p.t5')::uuid)
  and (select origen = 'app' from acompanante.tareas where id = current_setting('p.t5n')::uuid),
  '17 con 5 argumentos, posicionales o con nombre, el origen es app');
select pg_temp.ok((select origen = 'chat' from acompanante.tareas where id = current_setting('p.tch')::uuid),
  '18 con p_origen chat, el origen es chat');

-- ---------- reabrir_tarea ----------
select set_config('p.tr', acompanante.crear_tarea('Reabrir la mía', null, null, null, false)::text, true);
select pg_temp.debe_fallar($q$select acompanante.reabrir_tarea(current_setting('p.tr')::uuid)$q$, 'no está hecha', '22 una pendiente no se reabre');
select acompanante.completar_tarea(current_setting('p.tr')::uuid);
select set_config('p.antes_r', (select actualizado::text from acompanante.tareas where id = current_setting('p.tr')::uuid), true);
select acompanante.reabrir_tarea(current_setting('p.tr')::uuid);
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.tr') and e->>'estado' = 'pendiente'
      and e->>'completada_por' is null and e->>'completada_por_nombre' is null and e->>'completada_en' is null)
  and (select actualizado > current_setting('p.antes_r')::timestamptz and completada_por is null and completada_en is null and estado = 'pendiente'
       from acompanante.tareas where id = current_setting('p.tr')::uuid),
  '23 el dueño reabre: pendiente, campos limpiados y actualizado con clock_timestamp');

select set_config('p.ta', acompanante.crear_tarea('Para Beto', null, '2b2b2b2b-0000-4000-8000-00000000002b', (current_setting('p.g')::jsonb->>'id')::uuid, false)::text, true);
reset role;
select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select pg_temp.debe_fallar($q$select acompanante.reabrir_tarea(current_setting('p.ta')::uuid)$q$, 'no está hecha', '24 el asignado no reabre una pendiente');
select acompanante.completar_tarea(current_setting('p.ta')::uuid);
select acompanante.reabrir_tarea(current_setting('p.ta')::uuid);
select pg_temp.ok((select estado = 'pendiente' and completada_por is null and completada_en is null from acompanante.tareas where id = current_setting('p.ta')::uuid),
  '25 el asignado reabre y limpia completada_por y completada_en');
reset role;

select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select set_config('p.ts', acompanante.crear_tarea('Compartida a reabrir', null, null, (current_setting('p.g')::jsonb->>'id')::uuid, true)::text, true);
reset role;
select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select acompanante.completar_tarea(current_setting('p.ts')::uuid);
reset role;
select pg_temp.como('2c2c2c2c-0000-4000-8000-00000000002c');
select pg_temp.debe_fallar($q$select acompanante.reabrir_tarea(current_setting('p.ts')::uuid)$q$, 'no autorizado', '29 un ajeno no reabre');
reset role;
select pg_temp.ok((select estado = 'hecha' from acompanante.tareas where id = current_setting('p.ts')::uuid),
  '29b el ajeno no la dejó pendiente');
select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select acompanante.reabrir_tarea(current_setting('p.ts')::uuid);
reset role;
select pg_temp.ok((select estado = 'pendiente' and completada_por is null and completada_en is null
    from acompanante.tareas where id = current_setting('p.ts')::uuid)
  and (select count(*) = 1 from acompanante.tareas where id = current_setting('p.ts')::uuid),
  '26 un miembro reabre la compartida una vez para todo el grupo');
select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.ts') and e->>'estado' = 'pendiente' and e->>'completada_por' is null),
  '27 la dueña ve la compartida otra vez pendiente');
reset role;
select pg_temp.como('2b2b2b2b-0000-4000-8000-00000000002b');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.ts') and e->>'relacion' = 'grupo' and e->>'estado' = 'pendiente'
      and e->>'completada_por' is null and e->>'sitio_id' is null and e->>'sitio_nombre' is null),
  '28 el otro miembro la ve pendiente y sin sitio');
reset role;
select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
update acompanante.tareas set estado = 'cancelada' where id = current_setting('p.tr')::uuid;
select pg_temp.debe_fallar($q$select acompanante.reabrir_tarea(current_setting('p.tr')::uuid)$q$, 'no está hecha', '30 una cancelada no se reabre');
reset role;
select pg_temp.ok((select estado = 'cancelada' from acompanante.tareas where id = current_setting('p.tr')::uuid),
  '31 la cancelada sigue cancelada');
reset role;
update acompanante.tareas_freno set ts = now() - interval '2 days' where usuario_id = '2a2a2a2a-0000-4000-8000-00000000002a';
insert into acompanante.tareas_freno(usuario_id, ts)
  select '2a2a2a2a-0000-4000-8000-00000000002a', now() from generate_series(1, 60);
select pg_temp.como('2a2a2a2a-0000-4000-8000-00000000002a');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('Una de más', null, null, null, false)$q$, '^demasiadas tareas$', '21 el freno de 60 por hora sigue');
reset role;

select 'TODAS OK';
rollback;
