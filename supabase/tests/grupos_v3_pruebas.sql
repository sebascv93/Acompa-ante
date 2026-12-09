-- Pruebas de acompanante_v3_grupos.sql. Todo dentro de BEGIN … ROLLBACK.
-- Se puede pegar en el editor SQL (no usa meta-comandos de psql). La primera comprobación que falla aborta.
-- Termina con select 'TODAS OK' y deshace los datos. NO ejecutar en producción sin el OK de Sebas.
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
-- cambia de usuario (rol authenticated + JWT de prueba)
create function pg_temp.como(u text) returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claims', json_build_object('sub', u, 'role', 'authenticated')::text, true);
  perform set_config('role', 'authenticated', true);
end $$;

-- ---------- datos: A, B, C, D (ids fijos de prueba, correo .invalid, sin app=acompanante) ----------
insert into auth.users(id, email) values
  ('1a1a1a1a-0000-4000-8000-00000000001a', 'g_a@acompanante.invalid'), ('1b1b1b1b-0000-4000-8000-00000000001b', 'g_b@acompanante.invalid'),
  ('1c1c1c1c-0000-4000-8000-00000000001c', 'g_c@acompanante.invalid'), ('1d1d1d1d-0000-4000-8000-00000000001d', 'g_d@acompanante.invalid');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('1a1a1a1a-0000-4000-8000-00000000001a', 'g_ana', 'Ana'), ('1b1b1b1b-0000-4000-8000-00000000001b', 'g_beto', 'Beto'),
  ('1c1c1c1c-0000-4000-8000-00000000001c', 'g_cris', 'Cris'), ('1d1d1d1d-0000-4000-8000-00000000001d', 'g_dani', 'Dani');
insert into acompanante.sitios(id, duenyo, nombre, tipo) values
  ('6a6a6a6a-0000-4000-8000-00000000006a', '1a1a1a1a-0000-4000-8000-00000000001a', 'Ferretería', 'otro'),
  ('6b6b6b6b-0000-4000-8000-00000000006b', '1b1b1b1b-0000-4000-8000-00000000001b', 'Casa de Beto', 'casa');

-- ---------- 1. estructura y permisos ----------
select pg_temp.ok(exists (select 1 from information_schema.columns where table_schema = 'acompanante' and table_name = 'tareas' and column_name = 'compartida')
  and exists (select 1 from information_schema.columns where table_schema = 'acompanante' and table_name = 'miembros' and column_name = 'invisible_hasta')
  and exists (select 1 from information_schema.columns where table_schema = 'acompanante' and table_name = 'miembros' and column_name = 'solo_con_tareas')
  and exists (select 1 from information_schema.columns where table_schema = 'acompanante' and table_name = 'grupos' and column_name = 'clave_caduca')
  and exists (select 1 from information_schema.columns where table_schema = 'acompanante' and table_name = 'grupos' and column_name = 'clave_usos_restantes')
  and to_regclass('acompanante.tareas_freno') is not null and to_regclass('acompanante.invitaciones') is not null,
  '1.1 columnas y tablas nuevas (compartida, visibilidad, clave, freno, invitaciones)');
select pg_temp.ok(not exists (
  select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'acompanante'
     and p.proname in ('crear_tarea','completar_tarea','mis_tareas','salir_grupo','transferir_admin','borrar_grupo','fijar_visibilidad',
                       'mis_grupos','actualizar_ubicacion','tiene_tarea_en_grupo','miembro_elegible','purgar_ubicacion_si_no_elegible',
                       'tareas_validar','tareas_alta','miembros_al_salir','comprobar_salida_admin','rotar_clave','regenerar_clave',
                       'unirse_grupo','anadir_miembro','quitar_miembro','mis_invitaciones','aceptar_invitacion','rechazar_invitacion')
     and (not p.prosecdef or not exists (select 1 from unnest(p.proconfig) c where c like 'search_path=%'))), '1.2 funciones: SECURITY DEFINER y search_path fijo');
select pg_temp.ok((select not prosecdef and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
  from pg_proc where oid = 'acompanante.tareas_proteger()'::regprocedure), '1.3 tareas_proteger: invoker (a propósito) con search_path fijo');
select pg_temp.ok(not exists (
  select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'acompanante'
     and p.proname in ('crear_tarea','completar_tarea','mis_tareas','salir_grupo','transferir_admin','borrar_grupo','fijar_visibilidad',
                       'mis_grupos','actualizar_ubicacion','tiene_tarea_en_grupo','miembro_elegible','purgar_ubicacion_si_no_elegible',
                       'tareas_validar','tareas_proteger','tareas_alta','miembros_al_salir','comprobar_salida_admin','rotar_clave',
                       'regenerar_clave','unirse_grupo','anadir_miembro','quitar_miembro','mis_invitaciones','aceptar_invitacion','rechazar_invitacion')
     and (p.prosrc ~* 'pos_cifrada' or p.prosrc ~* 'secretos')), '1.4 ninguna lee pos_cifrada ni secretos');
select pg_temp.ok(not exists (
  select 1 from (values ('completar_tarea(uuid)'), ('mis_tareas()'), ('salir_grupo(uuid)'),
                        ('transferir_admin(uuid,uuid)'), ('borrar_grupo(uuid)'), ('fijar_visibilidad(uuid,timestamptz,boolean)'),
                        ('mis_grupos()'), ('actualizar_ubicacion(double precision,double precision)'),
                        ('quitar_miembro(uuid,uuid)'), ('unirse_grupo(text)'), ('anadir_miembro(uuid,text)'), ('regenerar_clave(uuid)'),
                        ('rotar_clave(uuid,integer,integer)'), ('mis_invitaciones()'), ('aceptar_invitacion(uuid)'), ('rechazar_invitacion(uuid)')) f(s)
   where has_function_privilege('anon', 'acompanante.' || f.s, 'execute') or not has_function_privilege('authenticated', 'acompanante.' || f.s, 'execute'))
  and (select count(*) = 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
        where n.nspname = 'acompanante' and p.proname = 'crear_tarea')
  and case
        when to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)') is not null then
          has_function_privilege('authenticated', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute')
          and not has_function_privilege('anon', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean,text)', 'execute')
        when to_regprocedure('acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)') is not null then
          has_function_privilege('authenticated', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)', 'execute')
          and not has_function_privilege('anon', 'acompanante.crear_tarea(text,uuid,uuid,uuid,boolean)', 'execute')
        else false
      end,
  '1.5 RPC: authenticated sí, anon no');
select pg_temp.ok(not exists (
  select 1 from (values ('tiene_tarea_en_grupo(uuid,uuid)'), ('miembro_elegible(uuid,uuid)'), ('purgar_ubicacion_si_no_elegible(uuid)'),
                        ('comprobar_salida_admin(uuid,uuid)')) f(s)
   where has_function_privilege('authenticated', 'acompanante.' || f.s, 'execute') or has_function_privilege('anon', 'acompanante.' || f.s, 'execute')),
  '1.6 funciones internas cerradas a la app');
select pg_temp.ok(not has_table_privilege('authenticated', 'acompanante.ubicaciones_aprox', 'select')
  and not has_table_privilege('authenticated', 'acompanante.avisos_throttle', 'select')
  and not has_table_privilege('authenticated', 'acompanante.tareas_freno', 'select')
  and not has_table_privilege('authenticated', 'acompanante.invitaciones', 'select')
  and (select relrowsecurity from pg_class where oid = 'acompanante.tareas_freno'::regclass)
  and not exists (select 1 from pg_policy where polrelid = 'acompanante.tareas_freno'::regclass)
  and not exists (select 1 from pg_policy where polrelid = 'acompanante.invitaciones'::regclass),
  '1.7 posiciones, freno e invitaciones sin acceso ni políticas para authenticated');
select pg_temp.ok(not has_table_privilege('authenticated', 'acompanante.tareas', 'insert')
  and not exists (select 1 from pg_policy where polrelid = 'acompanante.tareas'::regclass and polname = 'tareas_crear')
  and not has_column_privilege('authenticated', 'acompanante.tareas', 'sitio_id', 'select'),
  '1.8 authenticated no inserta tareas ni lee la columna sitio_id');

-- ---------- 2. grupos de prueba ----------
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.g1', (acompanante.crear_grupo('Familia prueba', 'familia'))::text, true);
reset role;
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.unirse_grupo(current_setting('p.g1')::jsonb->>'clave');
reset role;
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select acompanante.unirse_grupo(current_setting('p.g1')::jsonb->>'clave');
reset role;
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select set_config('p.g2', (acompanante.crear_grupo('Amigos de Dani', 'amigos'))::text, true);
reset role;
select set_config('p.G1', current_setting('p.g1')::jsonb->>'id', true);
select set_config('p.G2', current_setting('p.g2')::jsonb->>'id', true);
select pg_temp.ok((select count(*) from acompanante.miembros where grupo_id = current_setting('p.G1')::uuid) = 3, '2.1 G1 con Ana (admin), Beto y Cris; G2 con Dani');

-- ---------- 3. crear_tarea ----------
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.t_propia', acompanante.crear_tarea('Comprar tacos', '6a6a6a6a-0000-4000-8000-00000000006a', null, null, false)::text, true);
select set_config('p.t_ab', acompanante.crear_tarea('Devolverle el taladro a Beto', null, '1b1b1b1b-0000-4000-8000-00000000001b', current_setting('p.G1')::uuid, false)::text, true);
select set_config('p.t_g', acompanante.crear_tarea('Comprar pan para la comida del domingo', '6a6a6a6a-0000-4000-8000-00000000006a', null, current_setting('p.G1')::uuid, true)::text, true);
select pg_temp.ok(current_setting('p.t_propia') <> '' and current_setting('p.t_ab') <> '' and current_setting('p.t_g') <> '', '3.1 crea tarea propia, asignada y compartida');
select set_config('p.t_yo', acompanante.crear_tarea('Para mí', null, '1a1a1a1a-0000-4000-8000-00000000001a', null, false)::text, true);
select pg_temp.ok((select asignado_a is null from acompanante.tareas where id = current_setting('p.t_yo')::uuid), '3.2 asignarse a uno mismo = sin asignado');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', '6b6b6b6b-0000-4000-8000-00000000006b', null, null, false)$q$, 'sitio no válido', '3.3 sitio de otro usuario');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, '1d1d1d1d-0000-4000-8000-00000000001d', null, false)$q$, 'no comparte grupo', '3.4 asignar a quien no comparte grupo');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, '1d1d1d1d-0000-4000-8000-00000000001d', current_setting('p.G1')::uuid, false)$q$, 'no es de ese grupo', '3.5 asignado fuera del grupo indicado');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, null, null, true)$q$, 'necesita grupo', '3.6 compartida sin grupo');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, '1b1b1b1b-0000-4000-8000-00000000001b', current_setting('p.G1')::uuid, true)$q$, 'no lleva asignado', '3.7 compartida con asignado');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, null, current_setting('p.G2')::uuid, true)$q$, 'no eres miembro', '3.8 grupo ajeno');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('   ', null, null, null, false)$q$, 'texto no válido', '3.9 texto vacío');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea(repeat('a', 501), null, null, null, false)$q$, 'texto no válido', '3.10 texto > 500');
-- authenticated no inserta: las tareas solo nacen en crear_tarea, así el freno no se salta
select pg_temp.debe_fallar($q$insert into acompanante.tareas(duenyo, texto, origen) values ('1a1a1a1a-0000-4000-8000-00000000001a', 'Desde el chat', 'chat')$q$,
  'permission denied|permiso denegado', '3.11 un INSERT directo de authenticated falla');
select pg_temp.ok(not exists (select 1 from acompanante.tareas where texto = 'Desde el chat'), '3.12 el INSERT directo no dejó ninguna fila');
select pg_temp.debe_fallar($q$update acompanante.tareas set grupo_id = current_setting('p.G2')::uuid, compartida = true where id = current_setting('p.t_propia')::uuid$q$,
  'no eres miembro', '3.14 el dueño no puede mover su tarea a un grupo ajeno');
reset role;
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, null, current_setting('p.G1')::uuid, true)$q$, 'no eres miembro', '3.15 un extraño no crea en G1');
reset role;

-- ---------- 4. visibilidad de tareas (RLS y mis_tareas) ----------
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.ok((select count(*) from acompanante.tareas where id in (current_setting('p.t_ab')::uuid, current_setting('p.t_g')::uuid)) = 2
  and not exists (select 1 from acompanante.tareas where id = current_setting('p.t_propia')::uuid), '4.1 Beto ve la asignada y la compartida, no la privada de Ana');
select set_config('p.mt_b', acompanante.mis_tareas()::text, true);
select pg_temp.ok(exists (select 1 from jsonb_array_elements(current_setting('p.mt_b')::jsonb) e
    where e->>'id' = current_setting('p.t_ab') and e->>'relacion' = 'para_mi' and e->>'asignado_nombre' = 'Beto' and e->>'duenyo_nombre' = 'Ana')
  and exists (select 1 from jsonb_array_elements(current_setting('p.mt_b')::jsonb) e
    where e->>'id' = current_setting('p.t_g') and e->>'relacion' = 'grupo' and e->>'sitio_id' is null and e->>'sitio_nombre' is null
      and (e->>'compartida')::boolean and e->>'grupo_nombre' = 'Familia prueba'),
  '4.2 mis_tareas: en una compartida, sitio_id y sitio_nombre son null');
select pg_temp.ok((select sitio_id is null from acompanante.tareas_visibles where id = current_setting('p.t_g')::uuid),
  '4.2b la vista de tareas tampoco devuelve sitio_id de una compartida');
select pg_temp.debe_fallar($q$select sitio_id from acompanante.tareas where id = current_setting('p.t_g')::uuid$q$,
  'permission denied|permiso denegado', '4.2c authenticated no lee la columna sitio_id');
select pg_temp.ok(position('lat' in current_setting('p.mt_b')) = 0 and position('pos_' in current_setting('p.mt_b')) = 0, '4.3 mis_tareas sin coordenadas');
reset role;
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select pg_temp.ok(exists (select 1 from acompanante.tareas where id = current_setting('p.t_g')::uuid)
  and not exists (select 1 from acompanante.tareas where id = current_setting('p.t_ab')::uuid), '4.4 Cris ve la compartida pero no la asignada a Beto');
reset role;
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select pg_temp.ok((select count(*) from acompanante.tareas) = 0 and jsonb_array_length(acompanante.mis_tareas()) = 0, '4.5 Dani (otro grupo) no ve nada');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.ok((select count(*) from jsonb_array_elements(acompanante.mis_tareas()) e where e->>'relacion' = 'mia') >= 4, '4.6 Ana ve sus tareas como «mia»');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
  where e->>'id' = current_setting('p.t_g') and e->>'relacion' = 'mia' and e->>'sitio_nombre' = 'Ferretería'
    and e->>'sitio_id' = '6a6a6a6a-0000-4000-8000-00000000006a'),
  '4.7 la dueña de la compartida sí ve el id y el nombre de su sitio');
reset role;

-- ---------- 5. el asignado (y el grupo) solo cambian el estado ----------
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.debe_fallar($q$update acompanante.tareas set texto = 'cambiado' where id = current_setting('p.t_ab')::uuid$q$, 'solo puedes cambiar el estado', '5.1 asignado no cambia el texto');
select pg_temp.debe_fallar($q$update acompanante.tareas set asignado_a = null where id = current_setting('p.t_ab')::uuid$q$, 'solo puedes cambiar el estado', '5.2 asignado no se quita la asignación');
select pg_temp.debe_fallar($q$update acompanante.tareas set sitio_id = '6b6b6b6b-0000-4000-8000-00000000006b' where id = current_setting('p.t_ab')::uuid$q$, 'solo puedes cambiar el estado|sitio no válido', '5.3 asignado no cambia el sitio');
select pg_temp.debe_fallar($q$update acompanante.tareas set estado = 'cancelada' where id = current_setting('p.t_ab')::uuid$q$, 'solo el dueño puede cancelar', '5.4 asignado no cancela');
update acompanante.tareas set estado = 'hecha', completada_por = '1c1c1c1c-0000-4000-8000-00000000001c' where id = current_setting('p.t_ab')::uuid;
reset role;
select pg_temp.ok((select estado = 'hecha' and completada_por = '1b1b1b1b-0000-4000-8000-00000000001b' and completada_en is not null
  from acompanante.tareas where id = current_setting('p.t_ab')::uuid), '5.5 asignado marca hecha; completada_por lo pone el servidor (no se puede falsear)');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
update acompanante.tareas set estado = 'pendiente' where id = current_setting('p.t_ab')::uuid;
select pg_temp.ok((select count(*) from acompanante.tareas where id = current_setting('p.t_ab')::uuid and estado = 'pendiente' and completada_por is null) = 1, '5.6 asignado la vuelve a pendiente');
delete from acompanante.tareas where id = current_setting('p.t_ab')::uuid;
select pg_temp.ok(exists (select 1 from acompanante.tareas where id = current_setting('p.t_ab')::uuid), '5.7 asignado no puede borrarla (RLS)');
select pg_temp.debe_fallar($q$update acompanante.tareas set texto = 'x' where id = current_setting('p.t_g')::uuid$q$, 'solo puedes cambiar el estado', '5.8 miembro no cambia el texto de una compartida');
reset role;
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
update acompanante.tareas set estado = 'hecha' where id = current_setting('p.t_ab')::uuid;
reset role;
select pg_temp.ok((select estado from acompanante.tareas where id = current_setting('p.t_ab')::uuid) = 'pendiente', '5.9 un extraño no puede tocarla (RLS)');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
update acompanante.tareas set texto = 'Devolverle el taladro a Beto (y la escalera)' where id = current_setting('p.t_ab')::uuid;
reset role;
select pg_temp.ok((select texto like '%escalera%' from acompanante.tareas where id = current_setting('p.t_ab')::uuid), '5.10 el dueño sí edita');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.debe_fallar($q$update acompanante.tareas set duenyo = '1b1b1b1b-0000-4000-8000-00000000001b' where id = current_setting('p.t_ab')::uuid$q$, 'dueño', '5.11 ni el dueño puede cambiar duenyo');
select pg_temp.debe_fallar($q$insert into acompanante.tareas(duenyo, texto) values ('1b1b1b1b-0000-4000-8000-00000000001b', 'a nombre de Beto')$q$, 'permission denied|permiso denegado', '5.13 un INSERT directo tampoco crea a nombre de otro');
reset role;
select pg_temp.ok((select duenyo = '1a1a1a1a-0000-4000-8000-00000000001a' from acompanante.tareas where id = current_setting('p.t_ab')::uuid), '5.11b el dueño sigue siendo Ana');
savepoint reabrir;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
update acompanante.tareas set estado = 'cancelada' where id = current_setting('p.t_ab')::uuid;
reset role;
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.debe_fallar($q$update acompanante.tareas set estado = 'pendiente' where id = current_setting('p.t_ab')::uuid$q$, 'reabrir', '5.12 el asignado no reabre una cancelada');
reset role;
select pg_temp.ok((select estado = 'cancelada' from acompanante.tareas where id = current_setting('p.t_ab')::uuid), '5.12b la cancelada sigue cancelada');
rollback to savepoint reabrir;

-- ---------- 6. completar_tarea ----------
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select acompanante.completar_tarea(current_setting('p.t_g')::uuid);
select acompanante.completar_tarea(current_setting('p.t_g')::uuid);
reset role;
select pg_temp.ok((select estado = 'hecha' and completada_por = '1c1c1c1c-0000-4000-8000-00000000001c' from acompanante.tareas where id = current_setting('p.t_g')::uuid),
  '6.1 un miembro completa la compartida (idempotente), queda quién la hizo');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(acompanante.mis_tareas()) e
    where e->>'id' = current_setting('p.t_g') and e->>'estado' = 'hecha' and e->>'relacion' = 'grupo'
      and e->>'completada_por' = '1c1c1c1c-0000-4000-8000-00000000001c' and e->>'completada_por_nombre' = 'Cris'),
  '6.1b mis_tareas dice quién la completó, una sola vez para todo el grupo');
select acompanante.completar_tarea(current_setting('p.t_g')::uuid);
reset role;
select pg_temp.ok((select completada_por = '1c1c1c1c-0000-4000-8000-00000000001c' and estado = 'hecha' from acompanante.tareas where id = current_setting('p.t_g')::uuid),
  '6.1c otro miembro no cambia quién la completó');
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select pg_temp.debe_fallar($q$select acompanante.completar_tarea(current_setting('p.t_ab')::uuid)$q$, 'tarea no encontrada', '6.2 un extraño no completa');
reset role;
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select pg_temp.debe_fallar($q$select acompanante.completar_tarea(current_setting('p.t_ab')::uuid)$q$, 'tarea no encontrada', '6.3 otro miembro no completa una asignada a Beto');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
update acompanante.tareas set estado = 'cancelada' where id = current_setting('p.t_propia')::uuid;
select pg_temp.debe_fallar($q$select acompanante.completar_tarea(current_setting('p.t_propia')::uuid)$q$, 'cancelada', '6.4 no se completa una cancelada');
reset role;

-- ---------- 7. cercanía: visibilidad, tareas compartidas y freno ----------
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select acompanante.compartir_ubicacion(current_setting('p.G1')::uuid, true);
select set_config('p.t_g2', acompanante.crear_tarea('Llevar sillas a la comida', null, null, current_setting('p.G1')::uuid, true)::text, true);
select set_config('p.u_a', acompanante.actualizar_ubicacion(40.41680, -3.70380)::text, true);
select pg_temp.ok(not (current_setting('p.u_a')::jsonb ? 'motivo'), '7.1 Ana comparte y tiene tareas: se guarda su posición');
reset role;
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.compartir_ubicacion(current_setting('p.G1')::uuid, true);
select set_config('p.u_b', acompanante.actualizar_ubicacion(40.41700, -3.70400)::text, true);
select pg_temp.ok(jsonb_array_length(current_setting('p.u_b')::jsonb->'avisos') >= 2, '7.2 Beto cerca de Ana: avisos por la asignada y por la compartida de Ana');
select pg_temp.ok(current_setting('p.u_b') !~ '(lat|lon|40\.4|3\.70)', '7.3 la respuesta no lleva posiciones');
select pg_temp.ok(exists (select 1 from jsonb_array_elements(current_setting('p.u_b')::jsonb->'avisos') e where e->>'tarea' = 'Llevar sillas a la comida'), '7.4 la tarea compartida genera aviso');
select pg_temp.debe_fallar($q$select * from acompanante.ubicaciones_aprox$q$, 'permission denied|permiso denegado', '7.5 nadie lee ubicaciones_aprox');
select pg_temp.ok(position('lat' in acompanante.mis_grupos()::text) = 0, '7.6 mis_grupos no lleva posiciones');
select set_config('p.u_b2', acompanante.actualizar_ubicacion(40.41700, -3.70400)::text, true);
select pg_temp.ok(jsonb_array_length(current_setting('p.u_b2')::jsonb->'avisos') = 0, '7.7 freno: no se repite el aviso de la misma pareja+tarea');
reset role;
select pg_temp.ok((select count(*) from acompanante.avisos_cercania where tarea_id = current_setting('p.t_g2')::uuid) = 2
  and exists (select 1 from acompanante.avisos_cercania where tarea_id = current_setting('p.t_g2')::uuid and texto like '%tarea del grupo%'),
  '7.8 aviso de compartida para ambos con texto de grupo');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.u_a2', acompanante.actualizar_ubicacion(40.41680, -3.70380)::text, true);
select pg_temp.ok(jsonb_array_length(current_setting('p.u_a2')::jsonb->'avisos') = 0, '7.9 freno simétrico: tampoco avisa cuando se mueve la otra persona');
reset role;

-- invisible hasta… Con v3.4 el modo ya no existe (check miembros_sin_invisible):
-- se rechaza y el resto de la visibilidad (solo_con_tareas, compartir) sigue.
do $$
declare g uuid := current_setting('p.G1')::uuid;
begin
  if exists (select 1 from pg_constraint where conname = 'miembros_sin_invisible') then
    perform pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
    perform pg_temp.debe_fallar(
      format('select acompanante.fijar_visibilidad(%L::uuid, now() + interval ''1 hour'', null)', g),
      'el modo invisible ya no existe', '7.10 v3.4 rechaza invisible');
    perform pg_temp.ok((select (e->>'invisible_hasta') is null and (e->>'solo_con_tareas')::boolean
      from jsonb_array_elements(acompanante.mis_grupos()) e where e->>'id' = g::text),
      '7.11 sigue visible y solo_con_tareas no cambia');
    perform set_config('role', 'postgres', true);
    perform pg_temp.ok(not exists (select 1 from acompanante.miembros where usuario_id = '1b1b1b1b-0000-4000-8000-00000000001b' and grupo_id = g and invisible_hasta is not null),
      '7.12 no queda invisible_hasta');
    perform pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
    perform acompanante.crear_tarea('Pedirle a Beto la llave inglesa', null, '1b1b1b1b-0000-4000-8000-00000000001b', g, false);
    perform pg_temp.ok(true, '7.13 la tarea se crea igual; el maestro no depende de invisible');
  else
    perform pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
    perform acompanante.fijar_visibilidad(g, now() + interval '1 hour', null);
    perform pg_temp.ok((select (e->>'invisible_hasta') is not null and (e->>'solo_con_tareas')::boolean
      from jsonb_array_elements(acompanante.mis_grupos()) e where e->>'id' = g::text),
      '7.10 mis_grupos muestra invisible_hasta y solo_con_tareas');
    perform pg_temp.ok((acompanante.actualizar_ubicacion(40.41700, -3.70400)->>'motivo') is not null, '7.11 invisible: no se guarda su posición');
    perform set_config('role', 'postgres', true);
    perform pg_temp.ok(not exists (select 1 from acompanante.ubicaciones_aprox where usuario_id = '1b1b1b1b-0000-4000-8000-00000000001b'), '7.12 fijar_visibilidad borra la posición guardada');
    perform pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
    perform acompanante.crear_tarea('Pedirle a Beto la llave inglesa', null, '1b1b1b1b-0000-4000-8000-00000000001b', g, false);
    perform pg_temp.ok(jsonb_array_length(acompanante.actualizar_ubicacion(40.41680, -3.70380)->'avisos') = 0, '7.13 nadie recibe avisos de un miembro invisible');
  end if;
end $$;
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.fijar_visibilidad(current_setting('p.G1')::uuid, null, null);
select set_config('p.u_b3', acompanante.actualizar_ubicacion(40.41700, -3.70400)::text, true);
select pg_temp.ok(exists (select 1 from jsonb_array_elements(current_setting('p.u_b3')::jsonb->'avisos') e where e->>'tarea' = 'Pedirle a Beto la llave inglesa'),
  '7.14 al volver a ser visible, avisa de la tarea nueva');
reset role;

-- solo_con_tareas
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select acompanante.compartir_ubicacion(current_setting('p.G2')::uuid, true);
select pg_temp.ok((acompanante.actualizar_ubicacion(41.3851, 2.1734)->>'motivo') = 'invisible o sin tareas con tus grupos', '7.15 solo_con_tareas (por defecto) y sin tareas: no se guarda');
select acompanante.fijar_visibilidad(current_setting('p.G2')::uuid, null, false);
select pg_temp.ok(not (acompanante.actualizar_ubicacion(41.3851, 2.1734) ? 'motivo'), '7.16 con solo_con_tareas=false sí se guarda (sin avisos)');
select pg_temp.debe_fallar($q$select acompanante.fijar_visibilidad(current_setting('p.G1')::uuid, null, true)$q$, 'no eres miembro', '7.17 fijar_visibilidad en grupo ajeno');
select pg_temp.debe_fallar($q$select acompanante.fijar_visibilidad(current_setting('p.G2')::uuid, now() + interval '2 years', null)$q$, 'fecha no válida|modo invisible', '7.18 fecha más allá de un año, o el modo invisible ya no existe');
reset role;

-- ---------- 8. transferir_admin y salir_grupo ----------
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select set_config('p.t_ba', acompanante.crear_tarea('Recoger a Ana en la estación', null, '1a1a1a1a-0000-4000-8000-00000000001a', current_setting('p.G1')::uuid, false)::text, true);
select pg_temp.debe_fallar($q$select acompanante.transferir_admin(current_setting('p.G1')::uuid, '1b1b1b1b-0000-4000-8000-00000000001b')$q$, 'solo el administrador', '8.1 un miembro no transfiere');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.debe_fallar($q$select acompanante.salir_grupo(current_setting('p.G1')::uuid)$q$, 'transferir_admin', '8.2 el único admin no puede salir sin transferir');
select pg_temp.debe_fallar($q$select acompanante.quitar_miembro(current_setting('p.G1')::uuid, '1a1a1a1a-0000-4000-8000-00000000001a')$q$, 'transferir_admin', '8.2b el único admin no se expulsa a sí mismo');
reset role;
select pg_temp.ok((select rol = 'admin' from acompanante.miembros where grupo_id = current_setting('p.G1')::uuid and usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a'), '8.2c Ana sigue siendo la administradora');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.debe_fallar($q$select acompanante.transferir_admin(current_setting('p.G1')::uuid, '1d1d1d1d-0000-4000-8000-00000000001d')$q$, 'no es miembro', '8.3 transferir a quien no es miembro');
select acompanante.transferir_admin(current_setting('p.G1')::uuid, '1b1b1b1b-0000-4000-8000-00000000001b');
reset role;
select pg_temp.ok((select rol from acompanante.miembros where grupo_id = current_setting('p.G1')::uuid and usuario_id = '1b1b1b1b-0000-4000-8000-00000000001b') = 'admin'
  and (select rol from acompanante.miembros where grupo_id = current_setting('p.G1')::uuid and usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a') = 'miembro',
  '8.4 transferir_admin: Beto admin, Ana miembro');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select acompanante.salir_grupo(current_setting('p.G1')::uuid);
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.G1')::uuid and usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a'), '8.5 Ana sale del grupo');
select pg_temp.ok((select grupo_id is null and asignado_a is null from acompanante.tareas where id = current_setting('p.t_ab')::uuid)
  and (select grupo_id is null and not compartida from acompanante.tareas where id = current_setting('p.t_g2')::uuid),
  '8.6 sus tareas del grupo se desligan (sin asignado ni compartida); las conserva');
select pg_temp.ok((select asignado_a is null and grupo_id = current_setting('p.G1')::uuid from acompanante.tareas where id = current_setting('p.t_ba')::uuid), '8.7 la de Beto asignada a Ana queda sin asignado');
select pg_temp.ok(not exists (select 1 from acompanante.ubicaciones_aprox where usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a'), '8.8 se borra la posición de Ana (ya no comparte en ningún grupo)');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.ok(not exists (select 1 from acompanante.tareas where id in (current_setting('p.t_ab')::uuid, current_setting('p.t_g2')::uuid)), '8.9 Beto deja de ver las tareas de Ana');
reset role;

-- ---------- 9. quitar_miembro (v2) también limpia, y borrar_grupo ----------
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select set_config('p.t_c', acompanante.crear_tarea('Traer el postre', null, null, current_setting('p.G1')::uuid, true)::text, true);
select pg_temp.debe_fallar($q$select acompanante.borrar_grupo(current_setting('p.G1')::uuid)$q$, 'solo el administrador', '9.1 un miembro no borra el grupo');
reset role;
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.quitar_miembro(current_setting('p.G1')::uuid, '1c1c1c1c-0000-4000-8000-00000000001c');
reset role;
select pg_temp.ok((select grupo_id is null and not compartida and duenyo = '1c1c1c1c-0000-4000-8000-00000000001c' from acompanante.tareas where id = current_setting('p.t_c')::uuid),
  '9.2 expulsado: su compartida pasa a privada suya');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select set_config('p.t_b2', acompanante.crear_tarea('Limpiar el trastero', null, null, current_setting('p.G1')::uuid, true)::text, true);
select acompanante.borrar_grupo(current_setting('p.G1')::uuid);
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.grupos where id = current_setting('p.G1')::uuid)
  and not exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.G1')::uuid), '9.3 borrar_grupo elimina grupo y miembros');
select pg_temp.ok((select grupo_id is null and not compartida from acompanante.tareas where id = current_setting('p.t_b2')::uuid)
  and not exists (select 1 from acompanante.avisos_cercania where grupo_id = current_setting('p.G1')::uuid), '9.4 las tareas se conservan desligadas; avisos del grupo borrados');

-- ---------- 10. último miembro: no sale ni se expulsa; se le pide borrar_grupo ----------
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select pg_temp.debe_fallar($q$select acompanante.salir_grupo(current_setting('p.G2')::uuid)$q$, 'borrar_grupo', '10.1 el único miembro no sale: el error pide borrar_grupo');
select pg_temp.debe_fallar($q$select acompanante.quitar_miembro(current_setting('p.G2')::uuid, '1d1d1d1d-0000-4000-8000-00000000001d')$q$, 'borrar_grupo', '10.2 tampoco puede expulsarse');
reset role;
select pg_temp.ok(exists (select 1 from acompanante.grupos where id = current_setting('p.G2')::uuid)
  and exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.G2')::uuid and usuario_id = '1d1d1d1d-0000-4000-8000-00000000001d' and rol = 'admin'),
  '10.3 el grupo sigue, con su admin');
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select acompanante.borrar_grupo(current_setting('p.G2')::uuid);
select pg_temp.debe_fallar($q$select acompanante.salir_grupo(current_setting('p.G2')::uuid)$q$, 'no eres miembro', '10.4 salir de un grupo del que ya no eres miembro');
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.grupos where id = current_setting('p.G2')::uuid)
  and not exists (select 1 from acompanante.ubicaciones_aprox where usuario_id = '1d1d1d1d-0000-4000-8000-00000000001d'), '10.5 borrar_grupo sí elimina el grupo y la posición');

-- ---------- 11. anon ----------
set local role anon;
select pg_temp.debe_fallar($q$select acompanante.mis_tareas()$q$, 'permission denied|permiso denegado', '11.1 anon no usa las RPC');
reset role;
select pg_temp.como('00000000-0000-4000-8000-000000000000');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, null, null, false)$q$, 'violates foreign key|clave foránea|perfiles', '11.2 JWT sin perfil no crea tareas');
reset role;

-- ---------- 12. clave fija, rotar_clave, caducidad, usos y freno de unirse ----------
insert into auth.users(id, email) values ('1e1e1e1e-0000-4000-8000-00000000001e', 'g_e@acompanante.invalid');
insert into acompanante.perfiles(id, usuario, nombre) values ('1e1e1e1e-0000-4000-8000-00000000001e', 'g_eva', 'Eva');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.gkjson', acompanante.crear_grupo('Claves', 'amigos')::text, true);
reset role;
select set_config('p.gkid', current_setting('p.gkjson')::jsonb->>'id', true);
select set_config('p.k0', current_setting('p.gkjson')::jsonb->>'clave', true);
select pg_temp.ok((select clave_caduca is null and clave_usos_restantes is null from acompanante.grupos where id = current_setting('p.gkid')::uuid),
  '12.1 crear_grupo deja una clave fija, compatible con las que ya existen');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.unirse_grupo(current_setting('p.k0'));
select acompanante.unirse_grupo(current_setting('p.k0'));
reset role;
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select acompanante.unirse_grupo(current_setting('p.k0'));
reset role;
select pg_temp.ok((select count(*) = 3 and bool_and(clave_usos_restantes is null) from acompanante.miembros m join acompanante.grupos g on g.id = m.grupo_id where g.id = current_setting('p.gkid')::uuid),
  '12.2 la clave fija sigue valiendo y no consume usos');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.debe_fallar($q$select acompanante.rotar_clave(current_setting('p.gkid')::uuid)$q$, 'solo el administrador', '12.3 un miembro no rota la clave');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.debe_fallar($q$select acompanante.rotar_clave(current_setting('p.gkid')::uuid, 23, 10)$q$, 'caducidad no válida', '12.4 menos de 24 h');
select pg_temp.debe_fallar($q$select acompanante.rotar_clave(current_setting('p.gkid')::uuid, 73, 10)$q$, 'caducidad no válida', '12.5 más de 72 h');
select pg_temp.debe_fallar($q$select acompanante.rotar_clave(current_setting('p.gkid')::uuid, 48, 0)$q$, 'usos no válidos', '12.6 cero usos');
select pg_temp.debe_fallar($q$select acompanante.rotar_clave(current_setting('p.gkid')::uuid, 48, 101)$q$, 'usos no válidos', '12.7 más de 100 usos');
select set_config('p.k1', acompanante.rotar_clave(current_setting('p.gkid')::uuid, 24, 1), true);
select pg_temp.ok(current_setting('p.k1') ~ '^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$', '12.8 la clave nueva se muestra una vez, formato ABCD-EFGH');
select pg_temp.ok(position(current_setting('p.k1') in acompanante.mis_grupos()::text) = 0
  and exists (select 1 from jsonb_array_elements(acompanante.mis_grupos()) e
    where e->>'id' = current_setting('p.gkid') and (e->>'clave_usos_restantes')::int = 1 and e->>'clave_caduca' is not null),
  '12.9 mis_grupos del admin enseña caducidad y usos, nunca la clave');
reset role;
select pg_temp.ok((select clave_hash = acompanante.hash_clave(current_setting('p.k1')) and clave_usos_restantes = 1
    and clave_caduca > now() + interval '23 hours' and clave_caduca <= now() + interval '25 hours'
  from acompanante.grupos where id = current_setting('p.gkid')::uuid)
  and not exists (select 1 from acompanante.grupos where clave_hash = current_setting('p.k1') or clave_pista = current_setting('p.k1')),
  '12.10 solo se guarda el hash');
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select pg_temp.debe_fallar($q$select acompanante.unirse_grupo(current_setting('p.k0'))$q$, 'clave no válida', '12.11 la clave anterior ya no vale');
select acompanante.unirse_grupo(current_setting('p.k1'));
select acompanante.unirse_grupo(current_setting('p.k1'));
reset role;
select pg_temp.ok((select clave_usos_restantes = 0 from acompanante.grupos where id = current_setting('p.gkid')::uuid), '12.12 el alta consume un uso; repetirla, no');
select pg_temp.como('1e1e1e1e-0000-4000-8000-00000000001e');
select pg_temp.debe_fallar($q$select acompanante.unirse_grupo(current_setting('p.k1'))$q$, 'clave sin usos', '12.13 sin usos no entra');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.k2', acompanante.rotar_clave(current_setting('p.gkid')::uuid, 72, 2), true);
reset role;
update acompanante.grupos set clave_caduca = now() - interval '1 minute' where id = current_setting('p.gkid')::uuid;
select pg_temp.como('1e1e1e1e-0000-4000-8000-00000000001e');
select pg_temp.debe_fallar($q$select acompanante.unirse_grupo(current_setting('p.k2'))$q$, 'clave caducada', '12.14 clave caducada');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.k3', acompanante.regenerar_clave(current_setting('p.gkid')::uuid), true);
select pg_temp.ok((select clave_caduca is null and clave_usos_restantes is null and clave_hash = acompanante.hash_clave(current_setting('p.k3'))
  from acompanante.grupos where id = current_setting('p.gkid')::uuid), '12.15 regenerar_clave vuelve a una clave fija');
reset role;
select pg_temp.como('1e1e1e1e-0000-4000-8000-00000000001e');
select acompanante.unirse_grupo(current_setting('p.k3'));
reset role;
select pg_temp.ok(exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.gkid')::uuid and usuario_id = '1e1e1e1e-0000-4000-8000-00000000001e')
  and (select clave_usos_restantes is null from acompanante.grupos where id = current_setting('p.gkid')::uuid), '12.16 la clave regenerada no tiene tope');
insert into acompanante.intentos_clave(usuario_id) select '1e1e1e1e-0000-4000-8000-00000000001e' from generate_series(1, 10);
select pg_temp.como('1e1e1e1e-0000-4000-8000-00000000001e');
select pg_temp.debe_fallar($q$select acompanante.unirse_grupo('ZZZZ-ZZZZ')$q$, 'demasiados intentos', '12.17 freno de 10 intentos cada 10 min');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select acompanante.borrar_grupo(current_setting('p.gkid')::uuid);
reset role;

-- ---------- 13. anadir_miembro es una invitación ----------
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.GI', (acompanante.crear_grupo('Invitaciones', 'familia')->>'id'), true);
select set_config('p.inv', acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'g_beto')::text, true);
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.GI')::uuid and usuario_id = '1b1b1b1b-0000-4000-8000-00000000001b')
  and (select estado = 'pendiente' from acompanante.invitaciones where id = (current_setting('p.inv')::jsonb->>'invitacion')::uuid)
  and (current_setting('p.inv')::jsonb->>'id') = '1b1b1b1b-0000-4000-8000-00000000001b',
  '13.1 anadir_miembro invita y no mete a nadie sin su consentimiento');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.ok(jsonb_array_length(acompanante.mis_invitaciones()) = 1
  and exists (select 1 from jsonb_array_elements(acompanante.mis_invitaciones()) e
    where e->>'id' = current_setting('p.inv')::jsonb->>'invitacion' and e->>'grupo_nombre' = 'Invitaciones' and e->>'de_nombre' = 'Ana'),
  '13.2 mis_invitaciones enseña la pendiente a quien la recibe');
select pg_temp.debe_fallar($q$select acompanante.aceptar_invitacion('00000000-0000-4000-8000-000000000099')$q$, 'invitación no encontrada', '13.3 no aceptas la invitación de otro');
select acompanante.aceptar_invitacion((current_setting('p.inv')::jsonb->>'invitacion')::uuid);
select pg_temp.debe_fallar($q$select acompanante.aceptar_invitacion((current_setting('p.inv')::jsonb->>'invitacion')::uuid)$q$, 'ya resuelta', '13.4 no se acepta dos veces');
reset role;
select pg_temp.ok(exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.GI')::uuid and usuario_id = '1b1b1b1b-0000-4000-8000-00000000001b'),
  '13.5 aceptar_invitacion lo hace miembro');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.inv2', acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'g_cris')::text, true);
select pg_temp.ok((acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'g_cris')->>'invitacion') = current_setting('p.inv2')::jsonb->>'invitacion',
  '13.6 repetir la invitación no duplica');
select pg_temp.debe_fallar($q$select acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'nadie')$q$, 'no existe ese usuario', '13.7 usuario inexistente');
reset role;
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select acompanante.rechazar_invitacion((current_setting('p.inv2')::jsonb->>'invitacion')::uuid);
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.GI')::uuid and usuario_id = '1c1c1c1c-0000-4000-8000-00000000001c')
  and (select estado = 'rechazada' from acompanante.invitaciones where id = (current_setting('p.inv2')::jsonb->>'invitacion')::uuid),
  '13.8 rechazar no añade al grupo');
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select pg_temp.debe_fallar($q$select acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'g_eva')$q$, 'solo el administrador', '13.9 un miembro no invita');
select pg_temp.ok(jsonb_array_length(acompanante.mis_invitaciones()) = 0, '13.10 no ves las invitaciones de otros');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.ok((acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'g_beto')->>'estado') = 'ya es miembro', '13.11 quien ya está no recibe otra invitación');
select set_config('p.inv8', acompanante.anadir_miembro(current_setting('p.GI')::uuid, 'g_eva')::text, true);
reset role;
update acompanante.invitaciones set creado = now() - interval '8 days' where id = (current_setting('p.inv8')::jsonb->>'invitacion')::uuid;
select pg_temp.como('1e1e1e1e-0000-4000-8000-00000000001e');
select pg_temp.ok(not exists (select 1 from jsonb_array_elements(acompanante.mis_invitaciones()) e
    where e->>'id' = current_setting('p.inv8')::jsonb->>'invitacion'), '13.12 mis_invitaciones no muestra una invitación de 8 días');
select pg_temp.debe_fallar($q$select acompanante.aceptar_invitacion((current_setting('p.inv8')::jsonb->>'invitacion')::uuid)$q$, 'invitación caducada', '13.13 una invitación de 8 días no se acepta');
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.miembros where grupo_id = current_setting('p.GI')::uuid and usuario_id = '1e1e1e1e-0000-4000-8000-00000000001e'),
  '13.14 la invitación caducada no la hizo miembro');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select acompanante.borrar_grupo(current_setting('p.GI')::uuid);
reset role;

-- ---------- 14. frenos de crear_tarea ----------
update acompanante.tareas_freno set ts = now() - interval '2 days' where usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a';
insert into acompanante.tareas_freno(usuario_id, ts) select '1a1a1a1a-0000-4000-8000-00000000001a', now() from generate_series(1, 59);
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select acompanante.crear_tarea('La número 60 de esta hora', null, null, null, false);
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('La número 61', null, null, null, false)$q$, '^demasiadas tareas$', '14.1 60 tareas por hora');
delete from acompanante.tareas where texto = 'La número 60 de esta hora';
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('Otra tras borrar', null, null, null, false)$q$, '^demasiadas tareas$', '14.2 borrar la tarea no reinicia el freno');
select pg_temp.debe_fallar($q$insert into acompanante.tareas(duenyo, texto, origen) values ('1a1a1a1a-0000-4000-8000-00000000001a', 'Chat con el freno lleno', 'chat')$q$,
  'permission denied|permiso denegado', '14.3 ni con el freno lleno se puede insertar al margen de crear_tarea');
select pg_temp.debe_fallar($q$select * from acompanante.tareas_freno$q$, 'permission denied|permiso denegado', '14.4 authenticated no lee el freno');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.gfjson', acompanante.crear_grupo('Freno', 'amigos')::text, true);
reset role;
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.unirse_grupo(current_setting('p.gfjson')::jsonb->>'clave');
reset role;
update acompanante.tareas_freno set ts = now() - interval '2 days' where usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a';
insert into acompanante.tareas_freno(usuario_id, asignado_a, ts)
  select '1a1a1a1a-0000-4000-8000-00000000001a', '1b1b1b1b-0000-4000-8000-00000000001b', now() from generate_series(1, 19);
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select set_config('p.asig', acompanante.crear_tarea('La asignación 20', null, '1b1b1b1b-0000-4000-8000-00000000001b', null, false)::text, true);
delete from acompanante.tareas where id = current_setting('p.asig')::uuid;
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('La asignación 21', null, '1b1b1b1b-0000-4000-8000-00000000001b', null, false)$q$, 'para esa persona', '14.5 20 al día para la misma persona, y borrar no reinicia');
select acompanante.crear_tarea('Sin asignar, con el cupo de Beto lleno', null, null, null, false);
reset role;
select pg_temp.ok(exists (select 1 from acompanante.tareas where texto = 'Sin asignar, con el cupo de Beto lleno'), '14.6 el cupo por persona no bloquea una tarea sin asignar');
savepoint pendientes;
update acompanante.tareas_freno set ts = now() - interval '2 days' where usuario_id = '1a1a1a1a-0000-4000-8000-00000000001a';
insert into acompanante.tareas(duenyo, texto) select '1a1a1a1a-0000-4000-8000-00000000001a', 'pendiente de relleno ' || g from generate_series(1, 500) g;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('La 501', null, null, null, false)$q$, 'pendientes', '14.7 tope de 500 tareas pendientes');
reset role;
rollback to savepoint pendientes;

select 'TODAS OK';
rollback;
