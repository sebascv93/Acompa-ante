import json,hmac,hashlib,time,uuid,secrets,urllib.request,urllib.error,datetime
B='https://35-209-151-232.sslip.io'
T=open('/workspace/acompanante/secretos/TOKEN-BOT-ACOMPANANTE.txt').read().strip()
def call(m,path,body=None):
    raw=json.dumps(body,ensure_ascii=False).encode() if body is not None else b''
    ts=str(int(time.time()));n=secrets.token_hex(16)
    s='\n'.join(['acompanante.v1',m,'/acompanante'+path,ts,n,hashlib.sha256(raw).hexdigest()])
    sig=hmac.new(T.encode(),s.encode(),hashlib.sha256).hexdigest()
    h={'Content-Type':'application/json','Authorization':'Bearer '+T,'X-Acompanante-Protocolo':'acompanante.v1','X-Acompanante-Idempotency-Key':'idem_'+uuid.uuid4().hex,'X-Acompanante-Timestamp':ts,'X-Acompanante-Nonce':n,'X-Acompanante-Signature':sig,'Cache-Control':'no-store'}
    r=urllib.request.Request(B+'/acompanante'+path,data=raw if m=='POST' else None,method=m,headers=h)
    try:
        with urllib.request.urlopen(r,timeout=30) as x: return x.status,json.loads(x.read() or b'{}')
    except urllib.error.HTTPError as e: return e.code,e.read().decode()[:300]
st,p=call('GET','/v1/bot/pendientes')
print('GET',st)
if st!=200: raise SystemExit
ids=[]
for it in p.get('items',[]):
    s=it['sobre'];ids.append(it['id']);c=s.get('cuerpo',{})
    if s.get('protocolo')!='acompanante.v1' or c.get('tipo_evento') not in ('latido','coche_fin','coche_inicio','movimiento_iniciado'):
        print('skip',c.get('tipo_evento'));continue
    now=datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=1))).isoformat(timespec='seconds')
    env={'protocolo':'acompanante.v1','version':'1.1.1','tipo':'acciones','id_mensaje':str(uuid.uuid4()),'id_correlacion':s['id_mensaje'],'id_idempotencia':'idem_resp_'+s['id_mensaje'][:8],'marca_tiempo':now,'zona_horaria':'Europe/Madrid','id_dispositivo':s['id_dispositivo'],'id_usuario':s['id_usuario'],'version_app':s['version_app'],'version_snapshot':0,'cuerpo':{'acciones':[{'tipo_accion':'nada','id_accion':str(uuid.uuid4()),'motivo':'sin_cambios' if c.get('tipo_evento')=='latido' else 'sin_tareas_pendientes','detalle':'Sin tareas ni sitios.'}],'version_snapshot':0}}
    print('POST',call('POST','/v1/acciones',env)[0])
    open('/workspace/acompanante/datos/historial.jsonl','a').write(json.dumps({'t':now,'ev':c.get('tipo_evento'),'bat':c.get('bateria_pct'),'resp':'nada'})+'\n')
if ids: print('ACK',call('POST','/v1/bot/pendientes/ack',{'ids':ids})[0])
