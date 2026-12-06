# Orden de los SQL de Acompañante

No ejecutes nada de esto en el proyecto real hasta que Lumi revise la seguridad y Sebas dé el OK.

1. `supabase/acompanante_v2.sql`
2. `supabase/acompanante_v2_auth_trigger.sql` — alta de perfil al registrarse. Va después de v2.
3. `supabase/acompanante_v3_grupos.sql` — **siempre después de v2.** Tareas compartidas, grupos, invitaciones y frenos.
4. `supabase/acompanante_v3_1_sitio_tarea.sql` — **después de v3_grupos.** La app cambia el sitio con `cambiar_sitio_tarea` (no con un PATCH de `sitio_id`), marca hecha con `completar_tarea` y reabre una hecha con `reabrir_tarea` (no con un PATCH de estado). Sustituye `crear_tarea` por una sola firma de 6 parámetros (`p_origen text default 'app'`, solo `app` o `chat`) y ajusta `tareas_proteger` para no pisar `actualizado`. Si se vuelve a ejecutar v3_grupos, hay que volver a ejecutar v3.1: si no, conviven las dos firmas de `crear_tarea` y el trigger vuelve a poner `actualizado = now()`. El rollback de v3.1 restaura la `crear_tarea` de 5 parámetros y el trigger de v3_grupos, y quita `cambiar_sitio_tarea` y `reabrir_tarea`: `supabase/acompanante_v3_1_sitio_tarea_rollback.sql`.
5. `supabase/acompanante_v3_2_alta_invitacion.sql` — **después de v3_grupos** (y de v3.1 si está). El alta con `app=acompanante` acepta el código de familia o una clave de grupo vigente en el mismo campo `codigo_familia`. El resto de apps no cambia. Rollback: `supabase/acompanante_v3_2_alta_invitacion_rollback.sql`. Si se vuelve a ejecutar el trigger de v2, hay que volver a ejecutar v3.2.
6. `supabase/acompanante_v3_3_admin.sql` — **después de v3.2.** Administrador general (`sebascv93`, si ya tiene perfil), cuentas activas y funciones remotas. Rollback: `supabase/acompanante_v3_3_admin_rollback.sql`. Si se vuelve a ejecutar v3.1 o v3_grupos, hay que volver a ejecutar v3.3: si no, las RPC dejan de comprobar que la cuenta está activa.

El chat (`acompanante_v3_chat.sql`, en la rama `ronda1/bot-canal-chat`) es independiente: puede aplicarse antes o después de v3_grupos. No hace falta para los grupos.

Si se vuelve a ejecutar v2, hay que volver a ejecutar v3_grupos justo después. v2 restaura funciones, el `GRANT INSERT` de `tareas` y políticas que v3 sustituye o retira (`unirse_grupo`, `quitar_miembro`, `anadir_miembro`, `regenerar_clave`, `mis_grupos`, `actualizar_ubicacion`, `tareas_crear`, `tareas_ver`, `tareas_editar`). El rollback devuelve ese `GRANT INSERT` y la política `tareas_crear` de v2.

Para dejar el esquema otra vez como en v2: primero el rollback de v3.3 si se aplicó, luego el de v3.2, luego el de v3.1, y después `supabase/acompanante_v3_grupos_rollback.sql`. Ese rollback de grupos borra las columnas y las invitaciones de v3. No deshace el chat.
