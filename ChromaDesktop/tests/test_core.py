import io,json,tempfile,time,unittest,sys,base64,urllib.request
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from main import State, normalize, sse_events, server_for

class TestVault:
    def __init__(self):self.data={}
    def encrypt(self,value):
        n='test-slot-'+str(len(self.data));self.data[n]=value;return n
    def decrypt(self,value):return self.data[value]
class Response(io.BytesIO):
    def __init__(self,body,mime):super().__init__(body);self.headers={'Content-Type':mime}
class Fake:
    def __init__(self):self.calls=[]
    def open(self,req,timeout):
        self.calls.append((req.full_url,req.headers.get('Authorization'),json.loads(req.data) if req.data else None))
        if req.full_url.endswith('/models'):return Response(b'{"data":[]}','application/json')
        if json.loads(req.data)['stream']:
            return Response(b'data: {"choices":[{"delta":{"content":"Hello "}}]}\n\ndata: {"choices":[{"delta":{"content":"world"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n','text/event-stream')
        return Response(b'{"choices":[{"message":{"content":"Example title"}}]}','application/json')
class Core(unittest.TestCase):
    def test_routes_stream_and_persistence(self):
        with tempfile.TemporaryDirectory() as tmp:
            vault=TestVault();fake=Fake();s=State(tmp,vault,fake)
            self.assertTrue(s.save_provider(json.dumps({'id':'freecodex','key':'key-a'}))['ok'])
            r=s.save_provider(json.dumps({'name':'Custom','base':'https://example.com/v1','key':'key-b','models':['alpha','beta']}))
            id=r['providers'][1]['id'];self.assertEqual(s.route('gpt-6.3-astra')[2],'key-a')
            self.assertFalse(s.save_provider(json.dumps({'id':id,'name':'Custom','base':'https://new.example.com/v1','models':['alpha']}))['ok'])
            self.assertTrue(s.test_provider(id)['ok'])
            self.assertTrue(s.complete('job1',json.dumps({'chatId':'chat1','model':id+'::alpha','messages':[{'role':'user','content':'Hi'}],'titleSource':'Hi'}))['ok'])
            for _ in range(100):
                jobs=s.jobs()
                if len(jobs)==2 and all(j['status']=='done' for j in jobs):break
                time.sleep(.02)
            self.assertEqual(jobs[0]['result'],'Hello world');self.assertEqual(jobs[1]['result'],'Example title')
            self.assertEqual(fake.calls[-1][0],'https://example.com/v1/chat/completions')
            self.assertEqual(fake.calls[-1][1],'Bearer key-b')
            self.assertNotIn('key-b',(Path(tmp)/'providers.json').read_text())
            self.assertEqual(State(tmp,vault,fake).route('gpt-6.3-astra')[2],'key-a')
    def test_sse_and_urls(self):
        self.assertEqual(list(sse_events(io.BytesIO(b': hi\r\ndata: a\r\ndata: b\r\n\r\ndata: [DONE]\n\n'))),['a\nb','[DONE]'])
        self.assertEqual(normalize('https://x.example/v1/chat/completions'),'https://x.example/v1')
        for bad in ['http://example.com','https://user@host/v1','https://host/v1?x=y']:
            with self.assertRaises(ValueError):normalize(bad)
    def test_server_guard(self):
        with tempfile.TemporaryDirectory() as tmp:
            server=server_for(State(tmp,TestVault()))
            url=f'http://127.0.0.1:{server.server_port}'
            with urllib.request.urlopen(url) as r:self.assertIn(b'Chroma',r.read())
            req=urllib.request.Request(url+'/rpc',data=b'{"method":"initialize"}',method='POST',headers={'Content-Type':'application/json'})
            with self.assertRaises(urllib.error.HTTPError) as err:urllib.request.urlopen(req)
            self.assertEqual(err.exception.code,403);server.shutdown();server.server_close()
if __name__=='__main__':unittest.main()
