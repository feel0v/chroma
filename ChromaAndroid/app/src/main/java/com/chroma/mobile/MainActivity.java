package com.chroma.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.RenderProcessGoneDetail;
import android.view.View;
import android.widget.FrameLayout;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebSettings;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

public class MainActivity extends Activity {
    private static final java.util.concurrent.atomic.AtomicBoolean INTRO_PLAYED=new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final String ENDPOINT = "https://freecodex.fun/v1/chat/completions";
    private static final String KEY_ALIAS = "chroma.api.key.v1";
    private static final int PICK_FILES=41, PICK_TREE=42;
    private static final int MAX_FILE=200000, MAX_WRITE=500000;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private static final Set<String> MODELS = new HashSet<>(Arrays.asList(
      "gpt-6.3-astra","gpt-6.2-astra","gpt-6.2-sol","gpt-6.1-sol","gpt-6.1-terra","gpt-6-astra","gpt-6-luna",
      "deepseek-v4.1-flash-1214","deepseek-v4.1-flash-1017","deepseek-v4.1-flash-1017-uncensored","deepseek-v4.1-flash-1214-uncensored",
      "glm-5.3-flash-abliterated","glm-5.3-abliterated"));
    private WebView web;
    private FrameLayout container;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private boolean foreground=false, pageReady=false, destroyed=false;
    private int resumeEpoch=0, recoveries=0;
    private int themeColor(){return Color.parseColor(prefs.getBoolean("ui_dark",false)?"#181A19":"#F7F6F3");}
    private void refreshBackground(int color){
        if(container!=null)container.setBackgroundColor(color);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(color));
        if(web!=null)web.setBackgroundColor(color);
    }
    private SharedPreferences prefs;
    private AtomicFile history;
    private volatile Uri tree;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences("chroma", MODE_PRIVATE);
        history=new AtomicFile(new File(getFilesDir(),"history.json"));
        String savedTree=prefs.getString("workspace","");
        if(!savedTree.isEmpty()) try { Uri u=Uri.parse(savedTree); for(android.content.UriPermission p:getContentResolver().getPersistedUriPermissions()) if(p.getUri().equals(u)&&p.isReadPermission()){tree=u;break;} }catch(Exception ignored){}
        int initialColor=themeColor();
        getWindow().setStatusBarColor(initialColor);
        getWindow().setNavigationBarColor(initialColor);
        container=new FrameLayout(this);
        setContentView(container);
        refreshBackground(initialColor);
        createWeb();
        if(android.os.Build.VERSION.SDK_INT>=33&&!prefs.getBoolean("asked_notifications",false)){
            prefs.edit().putBoolean("asked_notifications",true).apply();
            if(checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},77);
        }
    }
    private void createWeb(){
        if(destroyed)return;
        pageReady=false;
        final WebView w=new WebView(this);
        web=w;
        w.setBackgroundColor(themeColor());
        WebSettings settings=w.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setBlockNetworkLoads(true);
        w.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req){ return !req.getUrl().toString().startsWith("file:///android_asset/"); }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req){
                if(req.getUrl().toString().startsWith("file:///android_asset/")) return null;
                return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageFinished(WebView view,String url){
                if(view!=web||destroyed)return;
                pageReady=true;
                if(foreground)checkRender(view,resumeEpoch);
            }
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                if(view==web&&!destroyed){
                    removeWeb(view);
                    if(foreground){if(recoveries<2){recoveries++;createWeb();}else showRecovery();}
                }else{removeWeb(view);}
                return true;
            }
        });
        w.addJavascriptInterface(new Bridge(),"ChromaNative");
        container.removeAllViews();
        container.addView(w,new FrameLayout.LayoutParams(-1,-1));
        w.loadUrl("file:///android_asset/index.html");
        refreshBackground(themeColor());
        if(foreground){w.onResume();watchLoad(w,resumeEpoch);}
    }
    private void showRecovery(){
        if(destroyed)return;
        container.removeAllViews();
        android.widget.Button retry=new android.widget.Button(this);
        retry.setText("Восстановить Chroma");
        FrameLayout.LayoutParams layout=new FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER);
        container.addView(retry,layout);
        retry.setOnClickListener(v->{recoveries=0;createWeb();});
    }
    private void watchLoad(WebView view,int epoch){
        ui.postDelayed(()->{
            if(!current(view,epoch)||pageReady)return;
            if(recoveries<1){recoveries++;removeWeb(view);createWeb();}
            else{removeWeb(view);showRecovery();}
        },9000);
    }
    private void removeWeb(WebView view){
        if(view==null)return;
        if(view==web){web=null;pageReady=false;}
        if(view.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)view.getParent()).removeView(view);
        view.removeJavascriptInterface("ChromaNative");
        view.destroy();
    }
    private boolean current(WebView view,int epoch){
        return !destroyed&&foreground&&web==view&&resumeEpoch==epoch;
    }
    private void checkRender(WebView view,int epoch){
        if(!current(view,epoch)||!pageReady)return;
        final boolean[] painted={false};
        view.requestLayout();view.invalidate();
        view.evaluateJavascript("window.resumeUI ? window.resumeUI() : false",result->{
            if(!current(view,epoch)||!"true".equals(result))return;
            view.postVisualStateCallback(epoch,new WebView.VisualStateCallback(){
                @Override public void onComplete(long requestId){
                    if(!current(view,epoch))return;
                    painted[0]=true;
                    view.invalidate();container.invalidate();
                }
            });
        });
        ui.postDelayed(()->{
            if(!current(view,epoch)||painted[0])return;
            // Rendering/JS no longer responds. Jobs live in the service, not in this WebView.
            if(recoveries>=1){removeWeb(view);showRecovery();return;}
            recoveries++;
            removeWeb(view);
            createWeb();
        },3800);
    }
    private static JSONObject obj(String key,Object val){
        JSONObject x=new JSONObject();try{x.put(key,val);}catch(Exception ignored){}return x;
    }
    private static JSONObject success(String result){JSONObject j=obj("ok",true);try{j.put("result",result);}catch(Exception ignored){}return j;}
    private static JSONObject fail(String error){JSONObject j=obj("ok",false);try{j.put("error",error);}catch(Exception ignored){}return j;}
    private void event(JSONObject data){
        runOnUiThread(()->{if(web!=null&&!isFinishing())web.evaluateJavascript("window.nativeEvent && window.nativeEvent("+JSONObject.quote(data.toString())+");",null);});
    }
    private SecretKey secretKey() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(KEY_ALIAS))return (SecretKey)ks.getKey(KEY_ALIAS,null);
        KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return kg.generateKey();
    }
    private String apiKey(){
        try{
            String stored=prefs.getString("key","");
            if(stored.isEmpty())return "";
            String[] parts=stored.split(":",2);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,secretKey(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
        }catch(Exception ex){return "";}
    }
    private void storeKey(String key)throws Exception{
        if(key.isEmpty()){prefs.edit().remove("key").apply();return;}
        if(key.length()>4096)throw new IOException("Слишком длинный API-ключ");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,secretKey());
        String value=Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(key.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
        if(!prefs.edit().putString("key",value).commit())throw new IOException("Не удалось сохранить ключ");
    }
    private static byte[] readLimit(InputStream stream,int max)throws IOException{
        if(stream==null)throw new IOException("Файл недоступен");
        try(InputStream in=stream; ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1){if(out.size()+n>max)throw new IOException("Превышен допустимый размер");out.write(buf,0,n);}return out.toByteArray();
        }
    }
    private static String textFile(InputStream in,int max)throws IOException{
        byte[] bytes=readLimit(in,max);
        String s=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        if(s.indexOf(0)>=0)throw new IOException("Поддерживаются только текстовые файлы");
        return s;
    }
    private String name(Uri uri){
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst())return c.getString(0);
        }catch(Exception ignored){}
        return "Файл";
    }
    private String workspaceName(){
        if(tree==null)return "";
        try{return name(rootDoc());}catch(Exception ex){return "Проект";}
    }
    private Uri rootDoc()throws IOException{
        if(tree==null)throw new IOException("Сначала выбери папку проекта");
        return DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
    }
    private static void validatePart(String s)throws IOException{
        String low=s.toLowerCase(Locale.ROOT);
        if(s.isEmpty()||s.startsWith(".")||s.contains("\\")||s.indexOf(0)>=0||s.length()>180||
           low.equals("id_rsa")||low.equals("id_ed25519")||low.contains("credential")||low.contains("secret")||
           low.equals("secrets.json")||low.endsWith(".pem")||low.endsWith(".key")||low.endsWith(".p12")||low.endsWith(".jks"))throw new IOException("Недопустимый путь или защищённый файл");
    }
    private static String[] parts(String path)throws IOException{
        if(path.equals(".")||path.isEmpty())return new String[0];
        if(path.startsWith("/")||path.endsWith("/")||path.length()>1000)throw new IOException("Нужен относительный путь проекта");
        String[] parts=path.split("/",-1);if(parts.length>15)throw new IOException("Путь слишком длинный");
        for(String p:parts)validatePart(p);return parts;
    }
    private static class Doc{
        final Uri uri; final String name,mime;
        Doc(Uri u,String n,String m){uri=u;name=n;mime=m;}
        boolean isDir(){return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);}
    }
    private java.util.ArrayList<Doc> children(Uri parent)throws IOException{
        Uri t=tree;if(t==null)throw new IOException("Папка не выбрана");
        Uri query=DocumentsContract.buildChildDocumentsUriUsingTree(t,DocumentsContract.getDocumentId(parent));
        java.util.ArrayList<Doc> list=new java.util.ArrayList<>();
        String[] cols={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE};
        try(Cursor c=getContentResolver().query(query,cols,null,null,null)){
            if(c==null)throw new IOException("Папка недоступна");
            int count=0;while(c.moveToNext()&&count++<5000){
                String n=c.getString(1); if(n==null)continue; try{validatePart(n);}catch(IOException ignored){continue;}
                list.add(new Doc(DocumentsContract.buildDocumentUriUsingTree(t,c.getString(0)),n,c.getString(2)));
            }
        }
        list.sort((a,b)->a.name.compareToIgnoreCase(b.name));return list;
    }
    private Doc find(Uri parent,String name)throws IOException{
        for(Doc d:children(parent))if(d.name.equals(name))return d;return null;
    }
    private Doc resolve(String path)throws IOException{
        Uri cur=rootDoc();Doc result=new Doc(cur,".",DocumentsContract.Document.MIME_TYPE_DIR);
        for(String p:parts(path)){
            if(!result.isDir())throw new IOException("Не папка");
            result=find(result.uri,p);if(result==null)throw new IOException("Не найдено: "+p);
        }return result;
    }
    private JSONObject readWorkspace(String path){
        try{Doc d=resolve(path);if(d.isDir())throw new IOException("Это папка");return success(textFile(getContentResolver().openInputStream(d.uri),MAX_FILE));}
        catch(Exception ex){return fail(ex.getMessage()==null?"Ошибка чтения":ex.getMessage());}
    }
    private JSONObject listWorkspace(String path){
        try{Doc d=resolve(path);if(!d.isDir())throw new IOException("Это файл");StringBuilder out=new StringBuilder();int n=0;for(Doc f:children(d.uri)){if(n++>=200){out.append("…\n");break;}out.append(f.name).append(f.isDir()?"/":"").append("\n");}return success(out.length()==0?"(пусто)":out.toString());}
        catch(Exception ex){return fail(ex.getMessage()==null?"Ошибка просмотра":ex.getMessage());}
    }
    private JSONObject writeWorkspace(String path,String content){
        try{
            byte[] bytes=content.getBytes(StandardCharsets.UTF_8);if(bytes.length>MAX_WRITE)throw new IOException("Файл слишком большой");
            String[] names=parts(path);if(names.length==0)throw new IOException("Укажи имя файла");
            Uri parent=rootDoc();for(int i=0;i<names.length-1;i++){
                Doc existing=find(parent,names[i]);
                if(existing==null){Uri folder=DocumentsContract.createDocument(getContentResolver(),parent,DocumentsContract.Document.MIME_TYPE_DIR,names[i]);if(folder==null)throw new IOException("Не удалось создать папку");parent=folder;}
                else{if(!existing.isDir())throw new IOException("Не папка: "+names[i]);parent=existing.uri;}
            }
            Doc existing=find(parent,names[names.length-1]);Uri dest;
            if(existing!=null){if(existing.isDir())throw new IOException("Это папка");dest=existing.uri;}
            else{dest=DocumentsContract.createDocument(getContentResolver(),parent,"application/octet-stream",names[names.length-1]);if(dest==null)throw new IOException("Не удалось создать файл");}
            try(OutputStream out=getContentResolver().openOutputStream(dest,"rwt")){if(out==null)throw new IOException("Запись недоступна");out.write(bytes);}
            return success("Сохранено: "+path);
        }catch(Exception ex){return fail(ex.getMessage()==null?"Ошибка записи":ex.getMessage());}
    }
    public final class Bridge {
        @JavascriptInterface public boolean takeColdStart(){return INTRO_PLAYED.compareAndSet(false,true);}
        @JavascriptInterface public void setSystemTheme(boolean dark){prefs.edit().putBoolean("ui_dark",dark).apply();runOnUiThread(()->{int color=Color.parseColor(dark?"#181A19":"#F7F6F3");refreshBackground(color);getWindow().setStatusBarColor(color);getWindow().setNavigationBarColor(color);getWindow().getDecorView().setSystemUiVisibility(dark?0:android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);});}
        @JavascriptInterface public String initialize(){
            JSONObject out=new JSONObject();try{
                out.put("configured",!apiKey().isEmpty()).put("workspace",workspaceName()).put("providers",ProviderStore.list(MainActivity.this));
                String data="";try{data=new String(readLimit(history.openRead(),12*1024*1024),StandardCharsets.UTF_8);}catch(Exception ignored){}
                out.put("history",data);
            }catch(Exception ignored){}return out.toString();
        }
        @JavascriptInterface public String setKey(String value){
            try{storeKey(value.trim());return obj("ok",true).put("configured",!value.trim().isEmpty()).toString();}
            catch(Exception e){return fail("Не удалось сохранить ключ в Android Keystore.").toString();}
        }
        @JavascriptInterface public String providers(){try{return ProviderStore.list(MainActivity.this).toString();}catch(Exception e){return "[]";}}
        @JavascriptInterface public String saveProvider(String json){
            try{ProviderStore.save(MainActivity.this,new JSONObject(json));return obj("ok",true).put("providers",ProviderStore.list(MainActivity.this)).toString();}
            catch(Exception e){return fail(e instanceof IOException?e.getMessage():"Не удалось сохранить провайдер. Проверь поля.").toString();}
        }
        @JavascriptInterface public void testProvider(String id,String token){
            executor.execute(()->{try{event(ProviderStore.test(MainActivity.this,id).put("type","providerTest").put("token",token));}
              catch(Exception e){try{event(obj("type","providerTest").put("token",token).put("ok",false).put("message",e instanceof IOException&&e.getClass()==IOException.class?e.getMessage():"Не удалось проверить подключение"));}catch(Exception ignored){}}});
        }
        @JavascriptInterface public synchronized String saveHistory(String data){
            if(data.length()>10*1024*1024)return fail("История слишком велика").toString();
            FileOutputStream out=null;try{out=history.startWrite();out.write(data.getBytes(StandardCharsets.UTF_8));history.finishWrite(out);return obj("ok",true).toString();}
            catch(Exception e){if(out!=null)history.failWrite(out);return fail("Не удалось сохранить историю").toString();}
        }
        @JavascriptInterface public String complete(String id,String json){return GenerationService.enqueue(MainActivity.this,id,json);}
        @JavascriptInterface public String jobs(){return GenerationService.snapshot(MainActivity.this);}
        @JavascriptInterface public void ackJob(String id){GenerationService.acknowledge(MainActivity.this,id);}
        @JavascriptInterface public void cancel(String id){GenerationService.cancel(MainActivity.this,id);}
        @JavascriptInterface public void copy(String text){runOnUiThread(()->{ClipboardManager c=(ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);c.setPrimaryClip(ClipData.newPlainText("Chroma",text));Toast.makeText(MainActivity.this,"Скопировано",Toast.LENGTH_SHORT).show();});}
        @JavascriptInterface public void pickFiles(){runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);try{startActivityForResult(i,PICK_FILES);}catch(Exception e){event(errorEvent("attachments","Файловый менеджер недоступен"));}});}
        @JavascriptInterface public void pickWorkspace(){runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);try{startActivityForResult(i,PICK_TREE);}catch(Exception e){event(errorEvent("workspace","Файловый менеджер недоступен"));}});}
        @JavascriptInterface public void forgetWorkspace(){Uri current=tree;tree=null;prefs.edit().remove("workspace").apply();if(current!=null)try{getContentResolver().releasePersistableUriPermission(current,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}catch(Exception ignored){}event(obj("type","workspace"));}
        @JavascriptInterface public String list(String path){return listWorkspace(path).toString();}
        @JavascriptInterface public String read(String path){return readWorkspace(path).toString();}
        @JavascriptInterface public void write(String id,String path,String content){
            runOnUiThread(()->{new AlertDialog.Builder(MainActivity.this).setTitle("Разрешить запись файла?").setMessage("Chroma сохранит или перезапишет файл в выбранной папке:\n\n"+path+"\n\nРазмер: "+content.getBytes(StandardCharsets.UTF_8).length+" Б")
                .setPositiveButton("Сохранить",(d,w)->executor.execute(()->sendWrite(id,writeWorkspace(path,content))))
                .setNegativeButton("Отказать",(d,w)->sendWrite(id,fail("Пользователь отклонил запись.")))
                .setOnCancelListener(d->sendWrite(id,fail("Пользователь отклонил запись."))).show();});
        }
    }
    private JSONObject errorEvent(String type,String error){JSONObject data=fail(error);try{data.put("type",type);}catch(Exception ignored){}return data;}
    private void sendWrite(String id,JSONObject data){try{data.put("type","write").put("id",id);}catch(Exception ignored){}event(data);}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null)return;
        if(request==PICK_TREE&&data.getData()!=null){
            try{
                Uri u=data.getData();int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                getContentResolver().takePersistableUriPermission(u,flags);tree=u;prefs.edit().putString("workspace",u.toString()).apply();
                event(obj("type","workspace").put("name",workspaceName()));
            }catch(Exception ex){event(errorEvent("workspace","Не удалось получить доступ к папке."));}
        }else if(request==PICK_FILES){
            java.util.ArrayList<Uri> uris=new java.util.ArrayList<>();
            if(data.getClipData()!=null){for(int i=0;i<Math.min(8,data.getClipData().getItemCount());i++)uris.add(data.getClipData().getItemAt(i).getUri());}
            else if(data.getData()!=null)uris.add(data.getData());
            executor.execute(()->{
                JSONArray files=new JSONArray(), errors=new JSONArray();
                for(Uri u:uris){String n=name(u);try{validatePart(n);files.put(new JSONObject().put("name",n).put("content",textFile(getContentResolver().openInputStream(u),MAX_FILE)));}
                catch(Exception ex){errors.put(n+": текстовый файл до 200 КБ без защищённых имён");}}
                try{event(obj("type","attachments").put("files",files).put("errors",errors));}catch(Exception ignored){}
            });
        }
    }
    @Override protected void onResume(){
        super.onResume();foreground=true;recoveries=0;resumeEpoch++;
        refreshBackground(themeColor());
        if(web==null){createWeb();return;}
        web.onResume();
        if(pageReady)checkRender(web,resumeEpoch);else watchLoad(web,resumeEpoch);
    }
    @Override protected void onPause(){
        foreground=false;resumeEpoch++;
        WebView w=web;
        if(w!=null){w.evaluateJavascript("window.prepareBackground && window.prepareBackground();",null);w.onPause();}
        super.onPause();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus&&foreground&&web!=null){
            web.requestLayout();web.invalidate();container.invalidate();
        }
    }
    @Override public void onBackPressed(){
        if(web==null){super.onBackPressed();return;}
        web.evaluateJavascript("window.handleBack ? window.handleBack() : false",r->{if(!"true".equals(r))super.onBackPressed();});
    }
    @Override protected void onDestroy(){
        destroyed=true;foreground=false;ui.removeCallbacksAndMessages(null);executor.shutdownNow();
        if(web!=null)removeWeb(web);
        super.onDestroy();
    }
}
