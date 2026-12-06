-- Quita acompanante.cambiar_sitio_tarea. No toca el resto de v3_grupos.
-- Idempotente. NO ejecutar en el proyecto real sin el OK de Sebas.

drop function if exists acompanante.cambiar_sitio_tarea(uuid, uuid);

select 'v3_1 sitio_tarea revertido';
