-- Vuelta atrás de v3.9. admin_set_funcion queda como en v3.3:
-- p_clave nula vuelve a terminar en el error de Postgres, y p_activa nula
-- vuelve a decir «función no válida».

create or replace function acompanante.admin_set_funcion(p_clave text, p_usuario uuid, p_activa boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
begin
  perform acompanante.exigir_superadmin('set_funcion');
  if p_activa is null
     or not (
       p_clave in ('tareas', 'sitios', 'mapa', 'grupos', 'despertador', 'asistente', 'ubicacion_compartida', 'avisos_cercania')
       or p_clave ~ '^campo\.[a-z_]{1,40}$'
     ) then
    raise exception 'función no válida';
  end if;
  if p_usuario is not null and not exists (select 1 from acompanante.perfiles where id = p_usuario) then
    raise exception 'usuario no válido';
  end if;
  if p_usuario is null then
    insert into acompanante.funciones(clave, usuario_id, activa)
    values (p_clave, null, p_activa)
    on conflict (clave) where usuario_id is null
    do update set activa = excluded.activa, actualizado = now();
  else
    insert into acompanante.funciones(clave, usuario_id, activa)
    values (p_clave, p_usuario, p_activa)
    on conflict (clave, usuario_id) where usuario_id is not null
    do update set activa = excluded.activa, actualizado = now();
  end if;
  perform acompanante.auditar_admin(
    'set_funcion', p_usuario, jsonb_build_object('clave', p_clave, 'activa', p_activa)
  );
end $$;
