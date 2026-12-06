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

select 'TODAS OK';
rollback;
