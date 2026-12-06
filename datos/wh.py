
import json,uuid,datetime
src=open('/workspace/acompanante/datos/procesar.py').read().split("st,p=call('GET'")[0]
exec(src)
now=datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=1))).isoformat(timespec='seconds')
mid='452d8f5b-cfc9-4b9a-a517-60c5d5b237aa'
env={'protocolo':'acompanante.v1','version':'1.1.1','tipo':'acciones','id_mensaje':str(uuid.uuid4()),'id_correlacion':mid,'id_idempotencia':'idem_resp_452d8f5b','marca_tiempo':now,'zona_horaria':'Europe/Madrid','id_dispositivo':'dev_86cb0c366818','id_usuario':'sebas','version_app':'0.1.0','version_snapshot':0,'cuerpo':{'acciones':[{'tipo_accion':'nada','id_accion':str(uuid.uuid4()),'motivo':'sin_tareas_pendientes','detalle':'Sin tareas ni sitios.'}],'version_snapshot':0}}
print('POST',call('POST','/v1/acciones',env)[0])
open('/workspace/acompanante/datos/historial.jsonl','a').write(json.dumps({'t':now,'ev':'coche_inicio','resp':'nada'})+'\n')
