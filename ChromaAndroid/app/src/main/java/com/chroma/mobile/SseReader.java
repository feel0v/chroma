package com.chroma.mobile;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** SSE framing, independent of Android; handles comments, CRLF and multi-line data. */
public final class SseReader {
    private SseReader(){}
    public interface Handler { boolean onData(String data) throws Exception; }
    public static void read(InputStream source, Handler handler) throws Exception {
        try(BufferedReader in=new BufferedReader(new InputStreamReader(source,StandardCharsets.UTF_8))){
            StringBuilder event=new StringBuilder();String line;boolean first=true;
            while((line=in.readLine())!=null){
                if(first){first=false;if(line.startsWith("\uFEFF"))line=line.substring(1);}
                if(line.isEmpty()){
                    if(event.length()>0){String data=event.substring(0,event.length()-1);event.setLength(0);if(!handler.onData(data))return;}
                }else if(line.startsWith("data:")||line.equals("data")){
                    String data=line.length()>4?line.substring(5):"";
                    if(data.startsWith(" "))data=data.substring(1);
                    if(event.length()+data.length()>4_000_000)throw new IOException("Слишком большое SSE-событие");
                    event.append(data).append('\n');
                }
            }
            if(event.length()>0)handler.onData(event.substring(0,event.length()-1));
        }
    }
}
