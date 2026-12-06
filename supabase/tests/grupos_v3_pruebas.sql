-- Pruebas de acompanante_v3_grupos.sql: tareas compartidas, RLS del asignado, salir/transferir/borrar grupo,
-- visibilidad y cercanía ampliada. Todo dentro de BEGIN … ROLLBACK. Ejecutar como postgres:
--   psql -v ON_ERROR_STOP=1 -f supabase/tests/grupos_v3_pruebas.sql
-- Cada comprobación imprime «OK …»; la primera que falla aborta con «FALLO …». NO ejecutar en producción sin el OK de Sebas.
\set QUIET on
\o /dev/null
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
  and exists (select 1 from information_schema.columns where table_schema = 'acompanante' and table_name = 'miembros' and column_name = 'solo_con_tareas'),
  '1.1 columnas nuevas (tareas.compartida, miembros.invisible_hasta, miembros.solo_con_tareas)');
select pg_temp.ok(not exists (
  select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'acompanante'
     and p.proname in ('crear_tarea','completar_tarea','mis_tareas','salir_grupo','transferir_admin','borrar_grupo','fijar_visibilidad',
                       'mis_grupos','actualizar_ubicacion','tiene_tarea_en_grupo','miembro_elegible','purgar_ubicacion_si_no_elegible',
                       'tareas_validar','tareas_alta','miembros_al_salir')
     and (not p.prosecdef or not exists (select 1 from unnest(p.proconfig) c where c like 'search_path=%'))), '1.2 funciones: SECURITY DEFINER y search_path fijo');
select pg_temp.ok((select not prosecdef and exists (select 1 from unnest(proconfig) c where c like 'search_path=%')
  from pg_proc where oid = 'acompanante.tareas_proteger()'::regprocedure), '1.3 tareas_proteger: invoker (a propósito) con search_path fijo');
select pg_temp.ok(not exists (
  select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'acompanante'
     and p.proname in ('crear_tarea','completar_tarea','mis_tareas','salir_grupo','transferir_admin','borrar_grupo','fijar_visibilidad',
                       'mis_grupos','actualizar_ubicacion','tiene_tarea_en_grupo','miembro_elegible','purgar_ubicacion_si_no_elegible',
                       'tareas_validar','tareas_proteger','tareas_alta','miembros_al_salir')
     and (p.prosrc ~* 'pos_cifrada' or p.prosrc ~* 'secretos')), '1.4 ninguna lee pos_cifrada ni secretos');
select pg_temp.ok(not exists (
  select 1 from (values ('crear_tarea(text,uuid,uuid,uuid,boolean)'), ('completar_tarea(uuid)'), ('mis_tareas()'), ('salir_grupo(uuid)'),
                        ('transferir_admin(uuid,uuid)'), ('borrar_grupo(uuid)'), ('fijar_visibilidad(uuid,timestamptz,boolean)'),
                        ('mis_grupos()'), ('actualizar_ubicacion(double precision,double precision)')) f(s)
   where has_function_privilege('anon', 'acompanante.' || f.s, 'execute') or not has_function_privilege('authenticated', 'acompanante.' || f.s, 'execute')),
  '1.5 RPC: authenticated sí, anon no');
select pg_temp.ok(not exists (
  select 1 from (values ('tiene_tarea_en_grupo(uuid,uuid)'), ('miembro_elegible(uuid,uuid)'), ('purgar_ubicacion_si_no_elegible(uuid)')) f(s)
   where has_function_privilege('authenticated', 'acompanante.' || f.s, 'execute') or has_function_privilege('anon', 'acompanante.' || f.s, 'execute')),
  '1.6 funciones internas cerradas a la app');
select pg_temp.ok(not has_table_privilege('authenticated', 'acompanante.ubicaciones_aprox', 'select')
  and not has_table_privilege('authenticated', 'acompanante.avisos_throttle', 'select'), '1.7 posiciones y freno sin acceso para authenticated');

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
-- vía directa (INSERT de la app) también validada por el trigger
select pg_temp.debe_fallar($q$insert into acompanante.tareas(duenyo, texto, grupo_id, compartida) values ('1a1a1a1a-0000-4000-8000-00000000001a', 'x', current_setting('p.G2')::uuid, true)$q$,
  'no eres miembro', '3.11 INSERT directo en grupo ajeno');
select pg_temp.debe_fallar($q$insert into acompanante.tareas(duenyo, texto, sitio_id) values ('1a1a1a1a-0000-4000-8000-00000000001a', 'x', '6b6b6b6b-0000-4000-8000-00000000006b')$q$,
  'sitio no válido', '3.12 INSERT directo con sitio ajeno');
insert into acompanante.tareas(duenyo, texto, sitio_id, origen) values ('1a1a1a1a-0000-4000-8000-00000000001a', 'Desde el chat', '6a6a6a6a-0000-4000-8000-00000000006a', 'chat');
select pg_temp.ok(exists (select 1 from acompanante.tareas where texto = 'Desde el chat' and origen = 'chat'), '3.13 alta directa normal (flujo del chat) sigue funcionando');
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
    where e->>'id' = current_setting('p.t_g') and e->>'relacion' = 'grupo' and e->>'sitio_nombre' = 'Ferretería' and (e->>'compartida')::boolean
      and e->>'grupo_nombre' = 'Familia prueba'), '4.2 mis_tareas: para_mi y grupo, con sitio_nombre, asignado_nombre y grupo');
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

-- ---------- 6. completar_tarea ----------
select pg_temp.como('1c1c1c1c-0000-4000-8000-00000000001c');
select acompanante.completar_tarea(current_setting('p.t_g')::uuid);
select acompanante.completar_tarea(current_setting('p.t_g')::uuid);
reset role;
select pg_temp.ok((select estado = 'hecha' and completada_por = '1c1c1c1c-0000-4000-8000-00000000001c' from acompanante.tareas where id = current_setting('p.t_g')::uuid),
  '6.1 un miembro completa la compartida (idempotente), queda quién la hizo');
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

-- invisible hasta…
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select acompanante.fijar_visibilidad(current_setting('p.G1')::uuid, now() + interval '1 hour', null);
select pg_temp.ok((select (e->>'invisible_hasta') is not null and (e->>'solo_con_tareas')::boolean from jsonb_array_elements(acompanante.mis_grupos()) e
  where e->>'id' = current_setting('p.G1')), '7.10 mis_grupos muestra invisible_hasta y solo_con_tareas');
select pg_temp.ok((acompanante.actualizar_ubicacion(40.41700, -3.70400)->>'motivo') is not null, '7.11 invisible: no se guarda su posición');
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.ubicaciones_aprox where usuario_id = '1b1b1b1b-0000-4000-8000-00000000001b'), '7.12 fijar_visibilidad borra la posición guardada');
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select acompanante.crear_tarea('Pedirle a Beto la llave inglesa', null, '1b1b1b1b-0000-4000-8000-00000000001b', current_setting('p.G1')::uuid, false);
select pg_temp.ok(jsonb_array_length(acompanante.actualizar_ubicacion(40.41680, -3.70380)->'avisos') = 0, '7.13 nadie recibe avisos de un miembro invisible');
reset role;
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
select pg_temp.debe_fallar($q$select acompanante.fijar_visibilidad(current_setting('p.G2')::uuid, now() + interval '2 years', null)$q$, 'fecha no válida', '7.18 fecha más allá de un año');
reset role;

-- ---------- 8. transferir_admin y salir_grupo ----------
select pg_temp.como('1b1b1b1b-0000-4000-8000-00000000001b');
select set_config('p.t_ba', acompanante.crear_tarea('Recoger a Ana en la estación', null, '1a1a1a1a-0000-4000-8000-00000000001a', current_setting('p.G1')::uuid, false)::text, true);
select pg_temp.debe_fallar($q$select acompanante.transferir_admin(current_setting('p.G1')::uuid, '1b1b1b1b-0000-4000-8000-00000000001b')$q$, 'solo el administrador', '8.1 un miembro no transfiere');
reset role;
select pg_temp.como('1a1a1a1a-0000-4000-8000-00000000001a');
select pg_temp.debe_fallar($q$select acompanante.salir_grupo(current_setting('p.G1')::uuid)$q$, 'único administrador', '8.2 el único admin no puede salir sin transferir');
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

-- ---------- 10. último miembro ----------
select pg_temp.como('1d1d1d1d-0000-4000-8000-00000000001d');
select acompanante.salir_grupo(current_setting('p.G2')::uuid);
select pg_temp.debe_fallar($q$select acompanante.salir_grupo(current_setting('p.G2')::uuid)$q$, 'no eres miembro', '10.1 salir de un grupo del que no eres miembro');
reset role;
select pg_temp.ok(not exists (select 1 from acompanante.grupos where id = current_setting('p.G2')::uuid)
  and not exists (select 1 from acompanante.ubicaciones_aprox where usuario_id = '1d1d1d1d-0000-4000-8000-00000000001d'), '10.2 si sale el último, el grupo desaparece y su posición también');

-- ---------- 11. anon ----------
set local role anon;
select pg_temp.debe_fallar($q$select acompanante.mis_tareas()$q$, 'permission denied|permiso denegado', '11.1 anon no usa las RPC');
reset role;
select pg_temp.como('00000000-0000-4000-8000-000000000000');
select pg_temp.debe_fallar($q$select acompanante.crear_tarea('x', null, null, null, false)$q$, 'violates foreign key|clave foránea|perfiles', '11.2 JWT sin perfil no crea tareas');
reset role;

\echo 'TODAS LAS PRUEBAS OK (se deshace todo con ROLLBACK)'
rollback;
