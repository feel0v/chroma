package com.chroma.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.*;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.security.KeyStore;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

/** Credentials stay native. FreeCodex retains its original encrypted preference. */
final class ProviderStore {
    static final String DEFAULT="freecodex", BASE="https://freecodex.fun/v1", ALIAS="chroma.api.key.v1";
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("chroma",Context.MODE_PRIVATE);}
    private static String slot(String id){return DEFAULT.equals(id)?"key":"provider_key_"+id;}
    private static SecretKey secret() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);
        KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return kg.generateKey();
    }
    private static String key(Context c,String id){
        try{
            String v=prefs(c).getString(slot(id),"");if(v.isEmpty())return "";
            String[] p=v.split(":",2);Cipher x=Cipher.getInstance("AES/GCM/NoPadding");
            x.init(Cipher.DECRYPT_MODE,secret(),new GCMParameterSpec(128,Base64.decode(p[0],Base64.NO_WRAP)));
            return new String(x.doFinal(Base64.decode(p[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
        }catch(Exception e){return "";}
    }
    private static String encrypt(String key)throws Exception{
        if(key.length()>4096||key.matches("(?s).*\\s+.*"))throw new IOException("Некорректный API-ключ");
        Cipher x=Cipher.getInstance("AES/GCM/NoPadding");x.init(Cipher.ENCRYPT_MODE,secret());
        return Base64.encodeToString(x.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(x.doFinal(key.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    private static JSONArray custom(Context c){try{return new JSONArray(prefs(c).getString("providers_v1","[]"));}catch(Exception e){return new JSONArray();}}
    static synchronized JSONArray list(Context c)throws JSONException{
        JSONArray all=new JSONArray().put(new JSONObject().put("id",DEFAULT).put("name","FreeCodex").put("base",BASE).put("models",new JSONArray()).put("configured",!key(c,DEFAULT).isEmpty()));
        JSONArray a=custom(c);
        for(int i=0;i<a.length();i++){JSONObject p=a.getJSONObject(i);p.put("configured",!key(c,p.getString("id")).isEmpty());all.put(p);}
        return all;
    }
    private static JSONObject find(Context c,String id)throws Exception{
        JSONArray a=list(c);for(int i=0;i<a.length();i++){JSONObject p=a.getJSONObject(i);if(id.equals(p.getString("id")))return p;}
        throw new IOException("Провайдер не найден");
    }
    static String normalize(String input)throws Exception{
        URI u=new URI(input.trim());if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null)throw new IOException("Base URL: только HTTPS без логина, параметров и фрагмента");
        String base=u.toASCIIString().replaceAll("/+$","");
        if(base.endsWith("/chat/completions"))base=base.substring(0,base.length()-17);
        if(base.length()>1024)throw new IOException("Base URL слишком длинный");
        return base;
    }
    static synchronized void save(Context c,JSONObject form)throws Exception{
        String id=form.optString("id"), name=form.optString("name").trim(), newKey=form.optString("key").trim();
        boolean clear=form.optBoolean("clearKey");JSONArray a=custom(c);SharedPreferences.Editor ed=prefs(c).edit();
        if(DEFAULT.equals(id)){
            if(clear)ed.remove(slot(id));else if(!newKey.isEmpty())ed.putString(slot(id),encrypt(newKey));
            if(!ed.commit())throw new IOException("Не удалось сохранить");return;
        }
        if(clear&&!id.isEmpty()){find(c,id);if(!ed.remove(slot(id)).commit())throw new IOException("Не удалось удалить ключ");return;}
        if(name.isEmpty()||name.length()>80)throw new IOException("Укажи название (до 80 символов)");
        String base=normalize(form.optString("base"));JSONArray raw=form.getJSONArray("models"),models=new JSONArray();Set<String> seen=new LinkedHashSet<>();
        if(raw.length()==0||raw.length()>60)throw new IOException("Добавь от 1 до 60 Model ID");
        for(int i=0;i<raw.length();i++){String m=raw.getString(i).trim();if(m.isEmpty()||m.length()>200||m.matches("(?s).*\\s+.*"))throw new IOException("Некорректный Model ID");if(seen.add(m))models.put(m);}
        int idx=-1;JSONObject prev=null;
        if(!id.isEmpty()){for(int i=0;i<a.length();i++)if(id.equals(a.getJSONObject(i).getString("id"))){idx=i;prev=a.getJSONObject(i);break;}if(idx<0)throw new IOException("Провайдер не найден");}
        else {if(a.length()>=40)throw new IOException("Лимит провайдеров");id=UUID.randomUUID().toString();}
        if(prev!=null&&!base.equals(prev.getString("base"))&&newKey.isEmpty()&&!clear)throw new IOException("Для нового адреса введи ключ заново или удали его");
        JSONObject p=new JSONObject().put("id",id).put("name",name).put("base",base).put("models",models);
        if(idx<0)a.put(p);else a.put(idx,p);
        if(clear)ed.remove(slot(id));else if(!newKey.isEmpty())ed.putString(slot(id),encrypt(newKey));
        if(!ed.putString("providers_v1",a.toString()).commit())throw new IOException("Не удалось сохранить");
    }
    static final class Route {
        final String base,model,key;
        Route(String b,String m,String k){base=b;model=m;key=k;}
    }
    static synchronized Route resolve(Context c,String model,Set<String> defaults)throws Exception{
        int split=model.indexOf("::");String id=split<0?DEFAULT:model.substring(0,split), raw=split<0?model:model.substring(split+2);
        JSONObject p=find(c,id);
        boolean valid=DEFAULT.equals(id)?defaults.contains(raw):false;
        JSONArray models=p.getJSONArray("models");for(int i=0;i<models.length();i++)if(raw.equals(models.getString(i)))valid=true;
        if(!valid)throw new IOException("Модель недоступна. Выбери модель в меню.");
        String key=key(c,id);if(key.isEmpty())throw new IOException("Добавь API-ключ провайдера "+p.getString("name"));
        return new Route(p.getString("base"),raw,key);
    }
    static JSONObject test(Context c,String id)throws Exception{
        JSONObject p;String k;
        synchronized(ProviderStore.class){p=find(c,id);k=key(c,id);}
        if(k.isEmpty())throw new IOException("Сначала сохрани API-ключ");
        HttpsURLConnection conn=(HttpsURLConnection)new URL(p.getString("base")+"/models").openConnection();
        try{conn.setInstanceFollowRedirects(false);conn.setConnectTimeout(12000);conn.setReadTimeout(15000);conn.setRequestProperty("Authorization","Bearer "+k);conn.setRequestProperty("Accept","application/json");
            int code=conn.getResponseCode();return new JSONObject().put("ok",code==200).put("message",code==200?"Подключение установлено (GET /models)":code==404?"HTTP 404 · сервер не поддерживает /models":("HTTP "+code+" · проверь адрес и ключ"));
        }finally{conn.disconnect();}
    }
}
