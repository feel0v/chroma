import com.chroma.mobile.SseReader;
import java.io.*;import java.nio.charset.StandardCharsets;import java.util.*;
public class SseFixture {
 public static void main(String[] args)throws Exception{
  String wire="\uFEFF: heartbeat\r\nevent: message\r\ndata: {\r\ndata: \"x\":\"Привет\"}\r\n\r\ndata: second\n\ndata: [DONE]\n\ndata: ignored\n\n";
  List<String> got=new ArrayList<>();
  SseReader.read(new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8)),v->{got.add(v);return !v.equals("[DONE]");});
  if(!got.equals(Arrays.asList("{\n\"x\":\"Привет\"}","second","[DONE]")))throw new AssertionError(got);
  List<String> end=new ArrayList<>();
  SseReader.read(new ByteArrayInputStream("data: trailing".getBytes(StandardCharsets.UTF_8)),v->{end.add(v);return true;});
  if(!end.equals(Arrays.asList("trailing")))throw new AssertionError(end);
  System.out.println("SSE fixtures passed: CRLF, BOM, Unicode, multi-line data, DONE, EOF.");
 }
}
