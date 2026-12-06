-- Pruebas de acompanante_v3_7_chat_activo.sql.
-- yo_activo() es la RPC del cliente (PR #13): no cambia el boolean de v3.3.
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

set local session_replication_role = replica;
insert into auth.users(id, email, raw_user_meta_data) values
  ('a7100000-0000-4000-8000-000000000001', 'admin71@acompanante.invalid', '{"app":"acompanante"}'),
  ('a7100000-0000-4000-8000-000000000002', 'cata71@acompanante.invalid', '{"app":"acompanante"}'),
  ('a7100000-0000-4000-8000-000000000003', 'otra71@hablamos.invalid', '{"app":"hablamos"}');
insert into acompanante.perfiles(id, usuario, nombre) values
  ('a7100000-0000-4000-8000-000000000001', 'admin_71', 'Admin'),
  ('a7100000-0000-4000-8000-000000000002', 'cata_71', 'Cata');
set local session_replication_role = origin;
insert into acompanante.superadmins(usuario_id) values ('a7100000-0000-4000-8000-000000000001');

insert into acompanante.chat_mensajes(id, usuario_id, origen, tipo, texto, estado, propuestas) values
  ('a71b0000-0000-4000-8000-0000000000b1', 'a7100000-0000-4000-8000-000000000002', 'bot', 'respuesta', 'Te apunto el pan', 'atendido',
   '[{"id":"p1","estado":"pendiente"}]'::jsonb);

select pg_temp.como('a7100000-0000-4000-8000-000000000002');
select pg_temp.ok(
  acompanante.yo_activo() is true
  and (select count(*) > 0 from acompanante.perfiles),
  '11.1 yo_activo verdadero y la RLS deja ver el perfil');
select pg_temp.ok((acompanante.enviar_mensaje('apunta: comprar pan', 'cli-71')->>'estado') = 'nuevo', '11.2 activa puede enviar');
select pg_temp.ok((select count(*) from acompanante.chat_mensajes) = 2, '11.3 ve su chat');
reset role;

select pg_temp.como('a7100000-0000-4000-8000-000000000001');
select acompanante.admin_set_activo('a7100000-0000-4000-8000-000000000002', false);
reset role;

select pg_temp.como('a7100000-0000-4000-8000-000000000002');
select pg_temp.ok(
  acompanante.yo_activo() is false
  and (select count(*) = 0 from acompanante.perfiles)
  and (select count(*) = 0 from acompanante.chat_mensajes),
  '11.4 yo_activo falso y la RLS no devuelve filas');
select pg_temp.debe_fallar($q$select acompanante.enviar_mensaje('apunta: otra')$q$, 'cuenta desactivada', '11.5 enviar_mensaje');
select pg_temp.debe_fallar('select acompanante.borrar_chat()', 'cuenta desactivada', '11.6 borrar_chat');
select pg_temp.debe_fallar(
  $q$select acompanante.resolver_propuesta('a71b0000-0000-4000-8000-0000000000b1', 'p1', true)$q$,
  'cuenta desactivada', '11.7 resolver_propuesta');
select pg_temp.ok((select count(*) from acompanante.chat_mensajes) = 0, '11.8 el SELECT tampoco ve el chat');
reset role;

select pg_temp.ok(
  (select count(*) from acompanante.chat_mensajes where usuario_id = 'a7100000-0000-4000-8000-000000000002') = 2
  and (select propuestas->0->>'estado' from acompanante.chat_mensajes where id = 'a71b0000-0000-4000-8000-0000000000b1') = 'pendiente',
  '11.9 no borró ni resolvió nada');

select pg_temp.como('a7100000-0000-4000-8000-000000000003');
select pg_temp.ok(acompanante.yo_activo() is false, '11.10 sin perfil, yo_activo es false y no lanza');
select pg_temp.debe_fallar($q$select acompanante.enviar_mensaje('hola')$q$, 'sin perfil', '11.11 la otra app no recibe cuenta desactivada');
reset role;

select pg_temp.como('a7100000-0000-4000-8000-000000000001');
select acompanante.admin_set_activo('a7100000-0000-4000-8000-000000000002', true);
reset role;
select pg_temp.como('a7100000-0000-4000-8000-000000000002');
select pg_temp.ok(
  acompanante.yo_activo() is true
  and (select count(*) > 0 from acompanante.perfiles)
  and (acompanante.enviar_mensaje('apunta: ya puedo', 'cli-72')->>'estado') = 'nuevo',
  '11.12 al reactivar, yo_activo vuelve a true y puede escribir');
reset role;

select pg_temp.ok(
  has_function_privilege('authenticated', 'acompanante.yo_activo()', 'execute')
  and not has_function_privilege('anon', 'acompanante.yo_activo()', 'execute')
  and not has_function_privilege('public', 'acompanante.yo_activo()', 'execute')
  and (select prosecdef from pg_proc where oid = 'acompanante.yo_activo()'::regprocedure)
  and (select pg_get_function_identity_arguments(oid) from pg_proc where oid = 'acompanante.yo_activo()'::regprocedure) = ''
  and (select prosrc from pg_proc where oid = 'acompanante.yo_activo()'::regprocedure) ~ 'p\.activo'
  and (select prosrc from pg_proc where oid = 'acompanante.yo_activo()'::regprocedure) !~ 'session',
  '11.13 yo_activo sigue siendo el boolean SECURITY DEFINER de v3.3');

-- REST directo: sin session_id se sigue viendo; con session_id muerto, no.
-- yo_activo() sigue true: la cuenta está activa, la sesión no.
insert into auth.sessions(id, user_id) values
  ('a71a0000-0000-4000-8000-0000000000a1', 'a7100000-0000-4000-8000-000000000002');
select pg_temp.con_sesion('a7100000-0000-4000-8000-000000000002', 'a71a0000-0000-4000-8000-0000000000a1');
select pg_temp.ok(
  acompanante.yo_activo()
  and acompanante.sesion_vigente()
  and (select count(*) > 0 from acompanante.perfiles)
  and (select count(*) > 0 from acompanante.chat_mensajes),
  '11.14 con la sesión viva el REST sigue');
reset role;
delete from auth.sessions where id = 'a71a0000-0000-4000-8000-0000000000a1';
select pg_temp.con_sesion('a7100000-0000-4000-8000-000000000002', 'a71a0000-0000-4000-8000-0000000000a1');
select pg_temp.ok(
  acompanante.yo_activo()
  and not acompanante.sesion_vigente()
  and (select count(*) = 0 from acompanante.perfiles)
  and (select count(*) = 0 from acompanante.chat_mensajes)
  and (select count(*) = 0 from acompanante.tareas_visibles),
  '11.15 session_id sin fila: yo_activo true y el REST vacío');
select pg_temp.debe_fallar('select acompanante.mis_funciones()', 'sesión cerrada', '11.16 la RPC también rechaza esa sesión');
reset role;
select pg_temp.como('a7100000-0000-4000-8000-000000000002');
select pg_temp.ok(
  acompanante.sesion_vigente()
  and (select count(*) > 0 from acompanante.perfiles),
  '11.17 sin session_id no se rechaza');
reset role;

select pg_temp.ok(
  (select bool_and(qual like '%(SELECT acompanante.puede_leer()%' or qual like '%( SELECT acompanante.puede_leer()%')
     from pg_policies
    where schemaname = 'acompanante'
      and policyname in ('perfiles_ver','perfiles_editar','grupos_ver','miembros_ver','sitios_duenyo',
                         'tareas_ver','tareas_editar','tareas_borrar','avisos_ver','chat_ver'))
  and (select count(*) = 10 from pg_policies
        where schemaname = 'acompanante'
          and policyname in ('perfiles_ver','perfiles_editar','grupos_ver','miembros_ver','sitios_duenyo',
                             'tareas_ver','tareas_editar','tareas_borrar','avisos_ver','chat_ver')),
  '11.18 las políticas llaman a puede_leer una vez (SELECT)');

select 'TODAS OK';
rollback;
