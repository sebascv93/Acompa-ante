-- Marcha atrás de v3.4. Restaura el alta de v3.2 y fijar_visibilidad de v3.3.
-- Quita el check que impide invisible. No puede devolver a invisible a quien
-- ya estaba: esas fechas se borraron al aplicar v3.4 y no se copiaron a ningún sitio.
-- Idempotente.

create or replace function acompanante.al_crear_usuario_auth() returns trigger
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare
  u text;
  codigo text;
  g acompanante.grupos;
  familia boolean;
  vigente boolean;
  hmail text;
begin
  -- Mismo criterio que v2: cualquier otra app no pasa por aquí.
  if coalesce(new.raw_user_meta_data->>'app', '') <> 'acompanante' then
    return new;
  end if;

  -- Mismo freno que unirse_grupo: 10 intentos / 10 min. Va por hash del email,
  -- no por la clave, para no guardarla. El fallo no dice si la clave existía.
  hmail := encode(extensions.digest(lower(btrim(coalesce(new.email, ''))), 'sha256'), 'hex');
  if (select count(*) from acompanante.intentos_alta where sujeto = hmail and ts > now() - interval '10 minutes') >= 10 then
    raise exception 'demasiados intentos';
  end if;
  insert into acompanante.intentos_alta(sujeto) values (hmail);
  delete from acompanante.intentos_alta where sujeto = hmail and ts < now() - interval '2 days';

  codigo := coalesce(new.raw_user_meta_data->>'codigo_familia', '');
  familia := acompanante.comprobar_codigo_familia(codigo);
  select * into g from acompanante.grupos where clave_hash = acompanante.hash_clave(codigo) for update;
  vigente := false;
  if found then
    vigente := (g.clave_caduca is null or g.clave_caduca > now())
           and (g.clave_usos_restantes is null or g.clave_usos_restantes >= 1);
  end if;

  u := lower(coalesce(nullif(new.raw_user_meta_data->>'usuario', ''), split_part(new.email, '@', 1)));

  if familia then
    insert into acompanante.perfiles(id, usuario, nombre)
      values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u));
    return new;
  end if;

  if vigente then
    if g.clave_usos_restantes is not null then
      update acompanante.grupos set clave_usos_restantes = clave_usos_restantes - 1 where id = g.id;
    end if;
    insert into acompanante.perfiles(id, usuario, nombre)
      values (new.id, u, coalesce(nullif(new.raw_user_meta_data->>'nombre', ''), u));
    insert into acompanante.miembros(grupo_id, usuario_id, rol) values (g.id, new.id, 'miembro');
    return new;
  end if;

  raise exception 'codigo de familia no valido';
end $$;

revoke all on function acompanante.al_crear_usuario_auth() from public, anon, authenticated;

create or replace function acompanante.fijar_visibilidad(p_grupo uuid, p_hasta timestamptz, p_solo_con_tareas boolean) returns void
language plpgsql security definer set search_path = acompanante, pg_temp as $$
declare yo uuid := auth.uid();
begin
  perform acompanante.exigir_activo();
  if yo is null then raise exception 'sin sesión'; end if;
  if p_hasta is not null and p_hasta > now() + interval '1 year' then raise exception 'fecha no válida'; end if;
  update acompanante.miembros
     set invisible_hasta = case when p_hasta is null or p_hasta <= now() then null else p_hasta end,
         solo_con_tareas = coalesce(p_solo_con_tareas, solo_con_tareas)
   where grupo_id = p_grupo and usuario_id = yo;
  if not found then raise exception 'no eres miembro de ese grupo'; end if;
  perform acompanante.purgar_ubicacion_si_no_elegible(yo);
end $$;

drop function if exists acompanante.aceptar_terminos(text);
drop function if exists acompanante.mi_consentimiento();
drop function if exists acompanante.reportar_ubicacion(double precision, double precision, real);
drop function if exists acompanante.sync_alarmas(jsonb);
drop function if exists acompanante.registrar_alerta(text, jsonb);
drop function if exists acompanante.purgar_ubicaciones();
drop function if exists acompanante.maestro_resumen();
drop function if exists acompanante.maestro_usuario(uuid);
drop function if exists acompanante.mi_supervision();
drop function if exists acompanante.exigir_consentimiento();
drop function if exists acompanante.exigir_ritmo_subida();

drop table if exists acompanante.intentos_subida;
drop table if exists acompanante.alertas;
drop table if exists acompanante.alarmas;
drop table if exists acompanante.ubicaciones_usuario;

alter table acompanante.miembros drop constraint if exists miembros_sin_invisible;

delete from acompanante.config where clave = 'terminos_version_vigente';

alter table acompanante.perfiles drop column if exists consentimiento_fecha;
alter table acompanante.perfiles drop column if exists consentimiento_version;

select 'v3_4 maestro_consentimiento revertido';
