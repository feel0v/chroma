"""Chroma Desktop: local WebView2 window and protected native API service."""
from __future__ import annotations
import base64, ctypes, http.server, json, mimetypes, os, re, secrets, sys, threading, time, urllib.error, urllib.parse, urllib.request, uuid
from pathlib import Path
from ctypes import wintypes

ROOT = Path(getattr(sys, '_MEIPASS', Path(__file__).parent)) / 'assets'
DEFAULT_BASE = 'https://freecodex.fun/v1'
MODELS = {'gpt-6.3-astra','gpt-6.2-astra','gpt-6.2-sol','gpt-6.1-sol','gpt-6.1-terra','gpt-6-astra','gpt-6-luna','deepseek-v4.1-flash-1214','deepseek-v4.1-flash-1017','deepseek-v4.1-flash-1017-uncensored','deepseek-v4.1-flash-1214-uncensored','glm-5.3-flash-abliterated','glm-5.3-abliterated'}

def fail(message): return {'ok':False,'error':str(message)}
def success(result=''): return {'ok':True,'result':result}
def load(path, fallback):
    try: return json.loads(path.read_text(encoding='utf-8'))
    except (OSError,ValueError): return fallback
def atomic(path, value):
    tmp=path.with_suffix('.tmp');tmp.write_text(json.dumps(value,ensure_ascii=False),encoding='utf-8');os.replace(tmp,path)

class DPAPI:
    class Blob(ctypes.Structure):
        _fields_=[('cbData',wintypes.DWORD),('pbData',ctypes.POINTER(ctypes.c_ubyte))]
    def _run(self, raw, decrypt=False):
        if os.name!='nt': raise OSError('Windows DPAPI required')
        buf=(ctypes.c_ubyte*len(raw)).from_buffer_copy(raw)
        src=self.Blob(len(raw),buf);out=self.Blob()
        lib=ctypes.windll.crypt32
        fn=lib.CryptUnprotectData if decrypt else lib.CryptProtectData
        fn.argtypes=[ctypes.POINTER(self.Blob),ctypes.c_void_p,ctypes.c_void_p,ctypes.c_void_p,ctypes.c_void_p,wintypes.DWORD,ctypes.POINTER(self.Blob)]
        fn.restype=wintypes.BOOL
        if not fn(ctypes.byref(src),None,None,None,None,1,ctypes.byref(out)):raise OSError('DPAPI operation failed')
        try:return ctypes.string_at(out.pbData,out.cbData)
        finally:
            ctypes.windll.kernel32.LocalFree.argtypes=[ctypes.c_void_p]
            ctypes.windll.kernel32.LocalFree.restype=ctypes.c_void_p
            ctypes.windll.kernel32.LocalFree(out.pbData)
    def encrypt(self,value):return base64.b64encode(self._run(value.encode())).decode()
    def decrypt(self,value):return self._run(base64.b64decode(value),True).decode()

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs): return None
OPENER=urllib.request.build_opener(NoRedirect())

def normalize(value):
    value=str(value).strip().rstrip('/')
    p=urllib.parse.urlsplit(value)
    if p.scheme.lower()!='https' or not p.hostname or p.username or p.password or p.query or p.fragment or any(c.isspace() for c in value) or '\\' in value or len(value)>1024:
        raise ValueError('Укажи HTTPS Base URL без логина и параметров')
    if value.endswith('/chat/completions'):value=value[:-17]
    return value

def sse_events(stream):
    parts=[]
    for raw in stream:
        if len(raw)>2_000_000:raise ValueError('Слишком большой пакет')
        line=raw.decode('utf-8-sig').rstrip('\r\n')
        if not line:
            if parts:yield '\n'.join(parts);parts=[]
        elif line.startswith('data:'):parts.append(line[5:].lstrip(' '))
    if parts:yield '\n'.join(parts)

class State:
    def __init__(self, path, vault=None, opener=None):
        self.path=Path(path);self.path.mkdir(parents=True,exist_ok=True)
        self.vault=vault or DPAPI();self.opener=opener or OPENER
        self.lock=threading.RLock();self.history=self.path/'history.json'
        self.config=load(self.path/'providers.json',{'custom':[],'keys':{}})
        self.jobmap=load(self.path/'jobs.json',{})
        for j in self.jobmap.values():
            if j.get('status')=='running':j.update(status='done',ok=False,error='Приложение было закрыто. Частичный ответ сохранён.')
        self._persist_jobs();self.cold=True;self.workspace=None;self.cancelled=set()
    def _persist_jobs(self):atomic(self.path/'jobs.json',self.jobmap)
    def _key(self,id):
        try:return self.vault.decrypt(self.config['keys'][id])
        except Exception:return ''
    def providers(self):
        with self.lock:
            data=[{'id':'freecodex','name':'FreeCodex','base':DEFAULT_BASE,'models':[]}]+self.config['custom']
            return [{**p,'configured':bool(self._key(p['id']))} for p in data]
    def initialize(self):
        return {'configured':bool(self._key('freecodex')),'providers':self.providers(),'history':json.dumps(load(self.history,{}),ensure_ascii=False),'workspace':self.workspace.name if self.workspace else ''}
    def save_history(self,data):
        if len(data)>10_000_000:return fail('История слишком велика')
        with self.lock:atomic(self.history,json.loads(data))
        return success()
    def take_cold(self):
        with self.lock:r=self.cold;self.cold=False;return r
    def save_provider(self,raw):
        form=json.loads(raw);pid=str(form.get('id',''));key=str(form.get('key','')).strip();clear=bool(form.get('clearKey'))
        if len(key)>4096 or any(c.isspace() or ord(c)<32 for c in key):return fail('Некорректный ключ')
        with self.lock:
            previous=next((x for x in self.config['custom'] if x['id']==pid),None)
            if pid and pid!='freecodex' and previous is None:return fail('Провайдер не найден')
            if clear and pid:self.config['keys'].pop(pid,None)
            else:
                if pid!='freecodex':
                    name=str(form.get('name','')).strip()
                    if not name or len(name)>80:return fail('Укажи название')
                    try:base=normalize(form.get('base',''))
                    except ValueError as e:return fail(e)
                    models=list(dict.fromkeys(str(m).strip() for m in form.get('models',[])))
                    if not 1<=len(models)<=60 or any(not m or len(m)>200 or any(c.isspace() for c in m) for m in models):return fail('Некорректные Model ID')
                    if previous and base!=previous['base'] and not key:return fail('Для нового адреса нужно заново указать ключ или удалить его')
                    if not previous and len(self.config['custom'])>=40:return fail('Лимит провайдеров')
                    pid=pid or str(uuid.uuid4())
                    p={'id':pid,'name':name,'base':base,'models':models}
                    if previous:self.config['custom'][self.config['custom'].index(previous)]=p
                    else:self.config['custom'].append(p)
                if key:self.config['keys'][pid]=self.vault.encrypt(key)
            atomic(self.path/'providers.json',self.config)
            return {'ok':True,'providers':self.providers()}
    def route(self,model):
        pid,raw=model.split('::',1) if '::' in model else ('freecodex',model)
        with self.lock:
            p=next((x for x in self.providers() if x['id']==pid),None)
            if not p or raw not in (MODELS if pid=='freecodex' else p['models']):raise ValueError('Выбери доступную модель')
            key=self._key(pid)
            if not key:raise ValueError('Добавь API-ключ выбранного провайдера')
            return p['base'],raw,key
    def test_provider(self,pid):
        with self.lock:
            p=next((x for x in self.providers() if x['id']==pid),None);key=self._key(pid)
        if not p or not key:return {'ok':False,'message':'Добавь API-ключ'}
        try:
            req=urllib.request.Request(p['base']+'/models',headers={'Authorization':'Bearer '+key,'Accept':'application/json'})
            with self.opener.open(req,timeout=15) as response:
                data=json.loads(response.read(2_000_001))
                if not isinstance(data.get('data'),list):return {'ok':False,'message':'Ответ /models не соответствует ожидаемому формату'}
            return {'ok':True,'message':'Подключение установлено (GET /models)'}
        except urllib.error.HTTPError as e:return {'ok':False,'message':'HTTP '+str(e.code)}
        except Exception:return {'ok':False,'message':'Не удалось проверить подключение'}
    def complete(self,id,raw):
        try:
            p=json.loads(raw);chat=p.get('chatId','');model=p.get('model','');messages=p.get('messages',[])
            if not re.fullmatch('[A-Za-z0-9-]{1,80}',id) or not re.fullmatch('[A-Za-z0-9-]{1,80}',chat):raise ValueError('Некорректный запрос')
            if not 1<=len(messages)<=240 or len(raw)>2_000_000 or any(m.get('role') not in ('system','user','assistant') or not isinstance(m.get('content'),str) for m in messages):raise ValueError('Некорректная история')
            route=self.route(model)
            with self.lock:
                if id in self.jobmap:raise ValueError('Запрос уже существует')
                self.jobmap[id]={'id':id,'chatId':chat,'model':model,'kind':'completion','status':'running','created':int(time.time()*1000)}
                self._persist_jobs()
            threading.Thread(target=self.worker,args=(id,route,messages,str(p.get('titleSource',''))[:1200]),daemon=True).start()
            return success('queued')
        except ValueError as e:return fail(e)
    def update(self,id,**changes):
        with self.lock:
            if id in self.jobmap and self.jobmap[id]['status']=='running':
                self.jobmap[id].update(changes);self._persist_jobs()
    def jobs(self):
        with self.lock:return [dict(j) for j in self.jobmap.values()]
    def ack(self,id):
        with self.lock:
            if self.jobmap.get(id,{}).get('status')=='done':self.jobmap.pop(id);self._persist_jobs()
        return True
    def cancel(self,id):
        with self.lock:self.cancelled.add(id)
        self.update(id,status='done',ok=False,error='Остановлено');return True
    def request(self,id,route,messages,stream):
        base,model,key=route
        body=json.dumps({'model':model,'messages':messages,'stream':stream}).encode()
        req=urllib.request.Request(base+'/chat/completions',data=body,headers={'Authorization':'Bearer '+key,'Content-Type':'application/json','Accept':'text/event-stream, application/json'},method='POST')
        text='';last=0;ended=False
        try:
            with self.opener.open(req,timeout=120) as r:
                if not stream or 'application/json' in r.headers.get('Content-Type',''):
                    data=json.loads(r.read(3_000_001));text=data['choices'][0]['message']['content'];ended=True
                else:
                    for raw in sse_events(r):
                        if id in self.cancelled:return fail('Остановлено')
                        if raw.strip()=='[DONE]':ended=True;break
                        try:d=json.loads(raw)
                        except ValueError:continue
                        if 'error' in d:raise ValueError('Stream error')
                        choices=d.get('choices',[])
                        if not choices:continue
                        c=choices[0];delta=c.get('delta',{}).get('content')
                        if isinstance(delta,str):
                            text+=delta
                            if len(text)>1_500_000:raise ValueError('Response too large')
                            if time.monotonic()-last>.28:self.update(id,partial=text);last=time.monotonic()
                        if c.get('finish_reason') is not None:ended=True;break
            if stream and text:self.update(id,partial=text)
            if not ended:return fail('Поток прерван. Полученный текст сохранён.')
            if not isinstance(text,str) or not text.strip():return fail('API вернул пустой ответ')
            return success(text)
        except urllib.error.HTTPError as e:return fail('API: HTTP '+str(e.code))
        except Exception:
            if stream and text:self.update(id,partial=text)
            return fail('Ошибка API или сетевого потока.')
    def worker(self,id,route,messages,title):
        result=self.request(id,route,messages,True)
        with self.lock:
            if id in self.cancelled:self.cancelled.discard(id);return
            original=self.jobmap.get(id)
            if not original:return
            if result.get('ok') and title:
                tid=id+'-t';self.jobmap[tid]={'id':tid,'chatId':original['chatId'],'model':original['model'],'kind':'title','status':'running'}
            else:tid=None
            self.update(id,status='done',**result)
        if tid:
            r=self.request(tid,route,[{'role':'system','content':'Придумай краткое название чата (2–5 слов). Только название, без пояснений.'},{'role':'user','content':title}],False)
            self.update(tid,status='done',**r)
    def safe_path(self,value):
        if not self.workspace:raise ValueError('Выбери рабочую папку')
        p=(self.workspace/value).resolve()
        if not p.is_relative_to(self.workspace):raise ValueError('Путь вне проекта')
        for part in p.relative_to(self.workspace).parts:
            if part.startswith('.') or part.lower() in ('id_rsa','id_ed25519','credentials.json','secrets.json') or part.lower().endswith(('.pem','.key','.p12','.jks','.pfx')):raise ValueError('Защищённый файл')
        return p
    def list_dir(self,path):
        try:
            p=self.safe_path(path);return success('\n'.join(x.name+('/' if x.is_dir() else '') for x in sorted(p.iterdir())[:200] if not x.name.startswith('.')))
        except Exception:return fail('Папка недоступна')
    def read(self,path):
        try:
            p=self.safe_path(path)
            if p.stat().st_size>200000:return fail('Файл слишком большой')
            return success(p.read_text(encoding='utf-8'))
        except Exception:return fail('Файл недоступен')
    def forget_workspace(self):self.workspace=None;return True

class Native:
    def __init__(self,state):self.state=state;self.window=None
    def pick_workspace(self):
        import webview
        result=self.window.create_file_dialog(webview.FOLDER_DIALOG)
        if result:self.state.workspace=Path(result[0]).resolve()
        return {'type':'workspace','name':self.state.workspace.name if self.state.workspace else ''}
    def pick_files(self):
        import webview
        result=self.window.create_file_dialog(webview.OPEN_DIALOG,allow_multiple=True)
        files=[];errors=[]
        for name in (result or [])[:8]:
            p=Path(name)
            try:
                if p.stat().st_size>200000:raise ValueError()
                files.append({'name':p.name,'content':p.read_text(encoding='utf-8')})
            except Exception:errors.append(p.name+' · не удалось прочитать')
        return {'type':'attachments','files':files,'errors':errors}
    def confirm_write(self,path,content):
        try:
            if not isinstance(content,str) or len(content)>500000:return fail('Некорректное содержимое')
            p=self.state.safe_path(path)
            if not self.window.create_confirmation_dialog('Chroma · запись файла',f'Разрешить сохранить файл?\n{p}'):return fail('Запись отклонена')
            p=self.state.safe_path(path);p.parent.mkdir(parents=True,exist_ok=True);p.write_text(content,encoding='utf-8')
            return success('Сохранено: '+str(p.relative_to(self.state.workspace)))
        except Exception:return fail('Не удалось записать файл')
    def copy(self,text):return False

def server_for(state,root=ROOT):
    token=secrets.token_urlsafe(32)
    methods={'initialize':state.initialize,'cold':state.take_cold,'save_history':state.save_history,'save_provider':state.save_provider,'test_provider':state.test_provider,'complete':state.complete,'jobs':state.jobs,'ack':state.ack,'cancel':state.cancel,'list':state.list_dir,'read':state.read,'forget_workspace':state.forget_workspace}
    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self,*a):pass
        def reply(self,code,content,kind='application/json'):
            self.send_response(code);self.send_header('Content-Type',kind);self.send_header('Content-Length',str(len(content)));self.send_header('Cache-Control','no-store');self.send_header('X-Content-Type-Options','nosniff');self.send_header('Content-Security-Policy',"default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; script-src 'self'; connect-src 'self'; frame-ancestors 'none'");self.end_headers();self.wfile.write(content)
        def allowed(self):return self.headers.get('Host')==f'127.0.0.1:{self.server.server_port}'
        def do_GET(self):
            if not self.allowed():self.reply(403,b'{}');return
            path=urllib.parse.urlsplit(self.path).path
            if path=='/bootstrap.js':self.reply(200,('window.__CHROMA_TOKEN='+json.dumps(token)+';').encode(),'text/javascript');return
            name='index.html' if path=='/' else path[1:]
            if name not in {'index.html','app.js','style.css','elastic-physics.js','desktop-bridge.js','Literata-Regular.ttf','Literata-Semibold.ttf'}:self.reply(404,b'{}');return
            try:self.reply(200,(root/name).read_bytes(),mimetypes.guess_type(name)[0] or 'application/octet-stream')
            except OSError:self.reply(404,b'{}')
        def do_POST(self):
            origin=self.headers.get('Origin')
            if self.path!='/rpc' or not self.allowed() or (origin and origin!=f'http://127.0.0.1:{self.server.server_port}') or not secrets.compare_digest(self.headers.get('X-Chroma-Token',''),token):
                self.reply(403,b'{}');return
            try:
                size=int(self.headers.get('Content-Length','0'))
                if size<1 or size>12_000_000:raise ValueError()
                data=json.loads(self.rfile.read(size));fn=methods.get(data['method'])
                if fn is None:raise ValueError()
                result=fn(*data.get('args',[]))
            except Exception:result=fail('Не удалось выполнить локальную операцию')
            self.reply(200,json.dumps(result,ensure_ascii=False).encode())
    server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    return server

def main():
    import webview
    data=Path(os.environ.get('LOCALAPPDATA',str(Path.home()))) / 'ChromaDesktop'
    state=State(data)
    server=server_for(state)
    native=Native(state)
    native.window=webview.create_window('Chroma',f'http://127.0.0.1:{server.server_port}',js_api=native,width=1200,height=820,min_size=(760,520),background_color='#F7F6F3')
    try:webview.start(gui='edgechromium',debug=False)
    finally:server.shutdown()

if __name__=='__main__':
    if '--self-test' in sys.argv:
        import tempfile
        with tempfile.TemporaryDirectory() as test_dir:
            vault=DPAPI(); sample='chroma-self-test'
            if vault.decrypt(vault.encrypt(sample))!=sample:raise SystemExit(2)
            state=State(test_dir);server=server_for(state)
            try:
                with urllib.request.urlopen(f'http://127.0.0.1:{server.server_port}/',timeout=5) as response:
                    if b'Chroma' not in response.read():raise SystemExit(3)
            finally:server.shutdown();server.server_close()
        raise SystemExit(0)
    main()
