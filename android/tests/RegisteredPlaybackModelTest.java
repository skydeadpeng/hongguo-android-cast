package io.github.jackotom.hongguo.android;

import java.io.*;import java.net.*;import java.nio.charset.StandardCharsets;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.zip.GZIPOutputStream;import org.json.*;

/** Real registration/signing/model class and HTTP framing with offline boundary doubles. */
public final class RegisteredPlaybackModelTest {
 static final JSONArray projectedFlags=new JSONArray();
 static int checks,groups; static final String VID="7694655440692448281",DID="7390000000000000001",IID="7390000000000000002";
 interface Action {void run()throws Exception;}
 static void check(boolean ok,String text){checks++;if(!ok)throw new AssertionError(text);}
 static Exception reject(Action action)throws Exception{try{action.run();}catch(Exception expected){checks++;return expected;}throw new AssertionError("invalid operation accepted");}
 static void group(String title,Action action)throws Exception{try{action.run();groups++;System.out.println("PASS "+title);}finally{Thread.interrupted();}}
 static OfficialApiClient.Response response(int status,String value)throws Exception{return new OfficialApiClient.Response(status,Collections.emptyMap(),value.getBytes(StandardCharsets.UTF_8));}
 static OfficialApiClient.Response registration()throws Exception{return response(200,"{\"device_id\":"+DID+",\"install_id\":"+IID+"}");}
 static JSONObject model()throws Exception{return new JSONObject().put("video_duration",120).put("video_list",new JSONArray().put(new JSONObject().put("main_url","https://cdn.qznovelvod.com/fixture.mp4").put("video_meta",new JSONObject().put("codec_type","bytevc1").put("vwidth",720).put("vheight",1280)).put("encrypt_info",new JSONObject().put("spade_a","fixture-media-metadata"))));}
 static String envelope(JSONObject model)throws Exception{return new JSONObject().put("code",0).put("data",new JSONObject().put(VID,new JSONObject().put("video_model",model))).toString();}
 static final String CDID="00000000-0000-4000-8000-000000000003";
 interface RegFixture{OfficialApiClient.Response run(OfficialApiClient.Request r)throws Exception;}
 /** Adapts the legacy registration-transport fixture style onto the bootstrap hook:
  *  the fixture response body is parsed as the registration payload, same as before. */
 static RegisteredPlaybackModel operation(RegFixture registration,OfficialApiClient.Transport model){return operation(registration,model,System.nanoTime()+20_000_000_000L);}
 static RegisteredPlaybackModel operation(RegFixture registration,OfficialApiClient.Transport model,long deadline){
  OfficialApiClient.Transport noop=new OfficialApiClient.Transport(){public OfficialApiClient.Response execute(OfficialApiClient.Request r)throws Exception{throw new AssertionError("registration transport is not used by the model lane");}public void close(){ }};
  return new RegisteredPlaybackModel(noop,model,()->{
   OfficialApiClient.Response response=registration.run(new OfficialApiClient.Request("https://log5-applog-lf.fqnovel.com/service/2/device_register/","POST",Collections.emptyMap(),new byte[0],deadline));
   JSONObject payload=OfficialApiClient.parse(response.body);
   String did=payload.optString("device_id_str",""),iid=payload.optString("install_id_str","");
   if(did.isEmpty())did=payload.optString("device_id","");
   if(iid.isEmpty())iid=payload.optString("install_id","");
   return new String[]{did,iid,CDID,payload.optString("cookies","")};
  },deadline);
 }
 static Map<String,String> query(String url)throws Exception{Map<String,String>out=new LinkedHashMap<>();for(String row:new URI(url).getRawQuery().split("&")){String[]p=row.split("=",2);out.put(URLDecoder.decode(p[0],"UTF-8"),URLDecoder.decode(p.length>1?p[1]:"","UTF-8"));}return out;}
 static String header(OfficialApiClient.Request r,String name){for(Map.Entry<String,String> e:r.headers.entrySet())if(e.getKey().equalsIgnoreCase(name))return e.getValue();return "";}
 static String tabEnvelope(String id,JSONObject model)throws Exception{return new JSONObject().put("code",0).put("data",new JSONObject().put("video_model_data",new JSONObject().put(id,new JSONObject().put("video_model",model)))).toString();}
 static byte[] gzip(byte[]raw)throws Exception{ByteArrayOutputStream output=new ByteArrayOutputStream();try(GZIPOutputStream gzip=new GZIPOutputStream(output)){gzip.write(raw);}return output.toByteArray();}
 static final class WireConnection extends HttpURLConnection {
  final String expectedMethod;final int status;final byte[] response;
  final Map<String,String> sentHeaders=new LinkedHashMap<>();final ByteArrayOutputStream sentBody=new ByteArrayOutputStream();
  int fixedLength=-1,outputOpens,reads;boolean disconnected,outputClosed;
  WireConnection(URL url,String expectedMethod,int status,byte[] response){super(url);this.expectedMethod=expectedMethod;this.status=status;this.response=response;}
  @Override public void connect(){throw new AssertionError("fixture never opens network connections");}
  @Override public void disconnect(){disconnected=true;}
  @Override public boolean usingProxy(){return false;}
  @Override public void setDoOutput(boolean value){check("POST".equals(expectedMethod)&&value,"GET must not enable request output");super.setDoOutput(value);}
  @Override public void setFixedLengthStreamingMode(int size){check("POST".equals(expectedMethod),"GET must not set body length");fixedLength=size;super.setFixedLengthStreamingMode(size);}
  @Override public void setRequestProperty(String name,String value){sentHeaders.put(name,value);}
  @Override public OutputStream getOutputStream(){
   // Match HttpURLConnection behavior: touching a GET output stream rewrites the wire method.
   if("GET".equals(method))method="POST";
   check("POST".equals(expectedMethod)&&doOutput&&fixedLength>=0,"only configured POST opens an output stream");outputOpens++;
   return new FilterOutputStream(sentBody){@Override public void close(){outputClosed=true;}};
  }
  @Override public int getResponseCode(){check(expectedMethod.equals(method),"wire method must match signed request");check(!getInstanceFollowRedirects()&&getConnectTimeout()>0&&getReadTimeout()>0,"transport preserves redirect and timeout rules");check("GET".equals(method)||outputClosed,"POST body is closed before reading response");return status;}
  @Override public long getContentLengthLong(){return response.length;}
  @Override public InputStream getInputStream(){check(status==200,"non-success response body must not be read");reads++;return new ByteArrayInputStream(response);}
  @Override public Map<String,List<String>> getHeaderFields(){return Collections.singletonMap("Content-Type",Collections.singletonList("application/json"));}
 }
 public static void main(String[]args)throws Exception{
  group("compatibility ConnectException falls through hosts and stays typed when all fail",()->{
   AtomicInteger requests=new AtomicInteger();Exception error=reject(()->operation(r->registration(),r->{requests.incrementAndGet();throw new ConnectException("synthetic connection refusal");}).fetch(VID));
   String code=error instanceof RegisteredPlaybackModel.ModelError?((RegisteredPlaybackModel.ModelError)error).code:error.getClass().getSimpleName();
   System.out.println("TAB_CONNECT_CLASSIFICATION actual="+code+" requests="+requests.get()+" expected=ECONNREFUSED expectedRequests=5 networkRequests=0");
   check(error instanceof RegisteredPlaybackModel.ModelError&&code.equals("ECONNREFUSED")&&requests.get()==5,"all five ladder routes tried once; typed connection refusal without identity rotation");
  });
  group("connection classification preserves cancellation deadline and per-host fallback recovery",()->{
   AtomicInteger calls=new AtomicInteger();Exception canceled=reject(()->operation(r->registration(),r->{calls.incrementAndGet();Thread.currentThread().interrupt();throw new ConnectException("synthetic canceled connect");}).fetch(VID));
   check(canceled instanceof InterruptedIOException&&!(canceled instanceof SocketTimeoutException)&&calls.get()==1,"cancel wins immediately before ECONNREFUSED and no additional request");Thread.interrupted();
   calls.set(0);long stop=System.nanoTime()+100_000_000L;
   Exception expired=reject(()->operation(r->registration(),r->{calls.incrementAndGet();Thread.sleep(150);throw new ConnectException("synthetic late connect");},stop).fetch(VID));
   check(expired instanceof SocketTimeoutException&&calls.get()==1,"original deadline wins before ECONNREFUSED on first stalled host");
   calls.set(0);JSONObject recovered=operation(r->registration(),r->{int n=calls.incrementAndGet();if(n==1)throw new ConnectException("primary refused");return response(200,envelope(model()));}).fetch(VID);
   check(recovered.has("video_model")&&calls.get()==2,"refused primary host falls through to backup preload host and recovers");
   calls.set(0);JSONObject recoveredTimeout=operation(r->registration(),r->{int n=calls.incrementAndGet();if(n==1)throw new SocketTimeoutException("primary stalled");return response(200,envelope(model()));}).fetch(VID);
   check(recoveredTimeout.has("video_model")&&calls.get()==2,"per-host timeout within overall deadline falls through to backup host and recovers");
  });
  group("compatibility GET uses the full DNS list while POST retains its selected pin",()->{
   InetAddress selected=InetAddress.getByAddress(new byte[]{1,1,1,1});AtomicInteger selectors=new AtomicInteger(),engines=new AtomicInteger();List<InetAddress>pins=new ArrayList<>();
   RegisteredPlaybackModel.ModelHttpTransport.Engine engine=(uri,r,timeout,pin)->{engines.incrementAndGet();pins.add(pin);return response(200,"{}");};
   try(RegisteredPlaybackModel.ModelHttpTransport transport=new RegisteredPlaybackModel.ModelHttpTransport(engine,host->{selectors.incrementAndGet();return selected;})){
    long deadline=System.nanoTime()+5_000_000_000L;
    transport.execute(new OfficialApiClient.Request(RegisteredPlaybackModel.VIDEO_TAB_API+"?video_id="+VID,"GET",Collections.emptyMap(),new byte[0],deadline));
    check(selectors.get()==0&&pins.get(0)==null,"GET never resolves/selects a singleton pin before OkHttp");
    transport.execute(new OfficialApiClient.Request(PlaybackSignerV5.PRELOAD_V1_API+"?x=1","POST",Collections.emptyMap(),new byte[]{1},deadline));
    check(selectors.get()==1&&pins.get(1)==selected,"v5 preload POST keeps its selected node");
    transport.execute(new OfficialApiClient.Request(PlaybackSignerV5.PLAYER_V1_API+"?x=1","POST",Collections.emptyMap(),new byte[]{1},deadline));
    check(selectors.get()==2&&pins.get(2)==selected,"v5 player POST keeps its selected node");
    transport.execute(new OfficialApiClient.Request(RegisteredPlaybackModel.API+"?x=1","POST",Collections.emptyMap(),new byte[]{1},deadline));
    check(selectors.get()==3&&pins.get(3)==selected&&engines.get()==4,"legacy POST keeps its selected node and one wire execution per request");
   }
   System.out.println("MODEL_DNS_POLICY_OK getPin=null getSelectorCalls=0 postSelectorCalls=3 engineCalls=4 networkRequests=0");
  });
  group("zero-byte gzip headers preserve empty-model and backoff classification",()->{
   RegisteredPlaybackModel.resetRotationQuotaForTest();
   List<String> mismatches=new ArrayList<>();
   for(String name:new String[]{"recover","backoff","malformed","truncated","unknown-encoding","speculative","double-empty","tab-backoff"}){
    RegisteredPlaybackModel.resetRotationQuotaForTest();
    AtomicInteger calls=new AtomicInteger();
    RegisteredPlaybackModel op=operation(r->registration(),r->{
     calls.incrementAndGet();
     if(r.method.equals("GET")&&name.equals("recover"))return response(200,tabEnvelope(VID,model()));
     Map<String,List<String>>headers=new LinkedHashMap<>();headers.put("Content-Encoding",Arrays.asList(name.equals("unknown-encoding")?"br":"gzip"));
     if(name.equals("backoff")||name.equals("tab-backoff")&&r.method.equals("GET"))headers.put("rEtRy-AfTeR",Arrays.asList("30"));
     byte[] body=name.equals("malformed")?new byte[]{1,2,3}:name.equals("truncated")?new byte[]{31,(byte)139}:new byte[0];
     return new OfficialApiClient.Response(200,headers,body);
    });
    String outcome;
    try{JSONObject out=op.fetch(VID,name.equals("speculative"));outcome=out.has("video_model")?"MODEL":"MISSING";}
    catch(Exception failure){outcome=failure instanceof RegisteredPlaybackModel.ModelError?((RegisteredPlaybackModel.ModelError)failure).code:failure.getClass().getSimpleName();}
    String expected=name.equals("recover")?"MODEL":(name.equals("backoff")||name.equals("tab-backoff"))?"APP_SERVICE_BACKOFF":name.equals("unknown-encoding")?"APP_INVALID_RESPONSE":name.equals("malformed")?"ZipException":name.equals("truncated")?"EOFException":"APP_EMPTY_RESPONSE";
    int expectedRequests=name.equals("backoff")?1:name.equals("recover")||name.equals("tab-backoff")?4:name.equals("double-empty")?10:5;
    System.out.println("ZERO_GZIP_CASE name="+name+" outcome="+outcome+" requests="+calls.get()+" expected="+expected+" expectedRequests="+expectedRequests);
    if(!outcome.equals(expected)||calls.get()!=expectedRequests)mismatches.add(name);
   }
   check(mismatches.isEmpty(),"zero-byte gzip is an empty response, not decompressor EOF; cases="+mismatches);
  });
  group("foreground model is served by the leading V5 7.4.5.32 real-device player/v1 POST",()->{
   AtomicInteger registrations=new AtomicInteger();List<OfficialApiClient.Request> requests=new ArrayList<>();
   RegisteredPlaybackModel op=operation(r->{registrations.incrementAndGet();return response(200,new JSONObject(new String(registration().body,StandardCharsets.UTF_8)).put("cookies","install_id="+IID+"; ttreq=fixture-register; store-region=cn; store-region-src=did; sessionid=private-account-cookie").toString());},r->{
    requests.add(r);return response(200,envelope(model()));});
   JSONObject out=op.fetch(VID);
   check(out.getString("vid").equals(VID)&&out.getJSONObject("video_model").getJSONArray("video_list").length()==1,"current episode model recovered");
   check(registrations.get()==1&&requests.size()==1&&requests.get(0).method.equals("POST"),"one identity and one leading player_v1_device POST only");
   OfficialApiClient.Request req=requests.get(0);Map<String,String>q=query(req.url);
   check(req.url.startsWith(PlaybackSignerV5.PLAYER_V1_API+"?")&&req.body.length>0,"fixed sinfonlinea player/v1 POST target");
   check(q.get("cdid").equals(CDID)&&q.get("device_id").equals(DID)&&q.get("iid").equals(IID)&&!q.containsKey("ts")&&q.containsKey("_rticket"),"profile identity on player_v1_device query");
   check(q.get("version_code").equals("74532")&&q.get("version_name").equals("7.4.5.32")&&q.get("update_version_code").equals("74532")&&q.get("channel").equals("update_64")&&q.get("device_type").equals("25053RT47C")&&q.get("os_version").equals("16"),"player_v1_device POST uses 7.4.5.32 profile");
   for(String name:new String[]{"x-khronos","x-helios","x-medusa","x-ss-stub"})check(!header(req,name).isEmpty(),"player_v1_device signature header "+name);
   check(header(req,"x-ss-stub").equalsIgnoreCase(DanmakuSigner.hex(DanmakuSigner.md5(req.body))),"player_v1_device x-ss-stub hashes exact gzip body");
   long khronos=Long.parseLong(header(req,"x-khronos")),ticket=Long.parseLong(q.get("_rticket"));
   check(ticket>=khronos*1000&&ticket<khronos*1000+1024&&PlaybackSignerV5.branchClass(new URI(req.url).getRawQuery(),req.body,khronos)==12,"player_v1_device ticket search lands on branch class 12");
   for(String retired:new String[]{"X-Ladon","X-Argus","X-SS-Req-Ticket","X-Gorgon","Cookie","X-Tt-Token"})check(!req.headers.containsKey(retired),"v5 player_v1_device POST never sends: "+retired);
   check(PlaybackSignerV5.cronetUserAgent(74532).equals(header(req,"User-Agent"))&&"0".equals(header(req,"x-xs-from-web")),"leading player_v1_device POST uses real-device Cronet UA and x-xs-from-web=0");
   String plainJson;
   try(java.util.zip.GZIPInputStream gz=new java.util.zip.GZIPInputStream(new ByteArrayInputStream(req.body))){plainJson=new String(gz.readAllBytes(),StandardCharsets.UTF_8);}
   JSONObject bodyObj=new JSONObject(plainJson);
   check("player".equals(bodyObj.getString("dr_scene"))&&bodyObj.getJSONObject("biz_param").getInt("device_level")==1&&bodyObj.getJSONObject("mixed_video_id_map").getJSONArray("1004").getString(0).equals(VID),"player_v1_device JSON carries dr_scene=player, device_level=1 and episode vid");
   check(!out.toString().contains("fixture-register")&&!out.toString().contains(DID),"no identity or cookie in result");
  });
  group("preload_device and preload_backup serve in order after hollow leading player_v1_device",()->{
   List<OfficialApiClient.Request> requests=new ArrayList<>();AtomicInteger bootCalls=new AtomicInteger();
   RegisteredPlaybackModel op=operation(r->{bootCalls.incrementAndGet();return registration();},r->{
    requests.add(r);check(bootCalls.get()==1,"register exactly once before model");
    if(requests.size()<3)return response(200,"");
    check(new URI(r.url).getHost().equals("api5-normal-sinfonlineb.fqnovel.com")&&new URI(r.url).getPath().equals("/novel/player/multi_video_model/preload/v1")&&r.method.equals("POST")&&r.body.length>0,"third route is real-device 7.4.5.32 preload/v1 backup POST");
    Map<String,String> q=query(r.url);check(DID.equals(q.get("device_id"))&&IID.equals(q.get("iid"))&&q.get("cdid").equals(CDID),"only registered response identity signs model");
    check(q.get("version_code").equals("74532")&&q.get("version_name").equals("7.4.5.32")&&q.get("aid").equals("8662")&&!q.containsKey("ts")&&q.containsKey("_rticket"),"preload/v1 uses 7.4.5.32 profile");
    for(String header:new String[]{"x-khronos","x-helios","x-medusa","x-ss-stub"})check(r.headers.get(header)!=null&&!r.headers.get(header).isEmpty(),"v5 signing header "+header);
    for(String retired:new String[]{"X-Ladon","X-Argus","X-SS-Req-Ticket","X-Gorgon","Cookie","X-Tt-Token"})check(!r.headers.containsKey(retired),"retired/sensitive header absent: "+retired);
    check(r.headers.get("x-ss-stub").equalsIgnoreCase(DanmakuSigner.hex(DanmakuSigner.md5(r.body))),"preload/v1 signature hashes actual gzip body");
    check(PlaybackSignerV5.cronetUserAgent(74532).equals(header(r,"User-Agent"))&&"0".equals(header(r,"x-xs-from-web")),"preload_backup uses real-device Cronet UA and x-xs-from-web=0 under default device mode");
    return response(200,envelope(model()));});
   JSONObject result=op.fetch(VID);check(requests.size()==3&&result.length()==2&&result.getString("vid").equals(VID),"player_v1_device then preload_device then preload_backup");
   check(new URI(requests.get(0).url).getHost().equals("api5-normal-sinfonlinea.fqnovel.com")&&new URI(requests.get(1).url).getHost().equals("reading.snssdk.com"),"real-device tries sinfonlinea player/v1 then reading.snssdk.com preload/v1");
   check(PlaybackSignerV5.cronetUserAgent(74532).equals(header(requests.get(1),"User-Agent"))&&"0".equals(header(requests.get(1),"x-xs-from-web")),"step 2 preload_device uses real-device Cronet UA and x-xs-from-web=0");
   check(reject(()->op.fetch(VID)) instanceof IOException,"one lookup instance cannot reuse consumed identity");
  });
  group("bodyless V5 7.4.5.32 video_tab GET serves on primary and hl backup after hollow POSTs",()->{
   for(int serveAt:new int[]{4,5}){
    List<OfficialApiClient.Request> requests=new ArrayList<>();
    JSONObject out=operation(r->registration(),r->{requests.add(r);return requests.size()==serveAt?response(200,tabEnvelope(VID,model())):response(200,"");}).fetch(VID);
    check(out.getJSONObject("video_model").getJSONArray("video_list").length()==1,"video_tab recovers at step "+serveAt);
    check(requests.size()==serveAt,"stops as soon as video_tab serves");
    OfficialApiClient.Request tab=requests.get(serveAt-1);Map<String,String>tq=query(tab.url);
    String expectedPrefix=serveAt==4?RegisteredPlaybackModel.VIDEO_TAB_API+"?":PlaybackSignerV5.VIDEO_TAB_ALT_API+"?";
    check(tab.method.equals("GET")&&tab.url.startsWith(expectedPrefix)&&tab.body.length==0,"exact video_tab GET host at step "+serveAt);
    check(tq.get("version_code").equals("74532")&&tq.get("video_id").equals(VID)&&tq.get("device_id").equals(DID)&&tq.get("iid").equals(IID)&&tq.get("cdid").equals(CDID),"video_tab uses 7.4.5.32 profile");
    for(String name:new String[]{"x-khronos","x-helios","x-medusa"})check(!header(tab,name).isEmpty(),"tab V5 header "+name);
    check(header(tab,"x-ss-stub").isEmpty()&&header(tab,"Content-Type").isEmpty(),"bodyless GET omits POST headers x-ss-stub and Content-Type");
    long khronos=Long.parseLong(header(tab,"x-khronos")),ticket=Long.parseLong(tq.get("_rticket"));
    check(ticket>=khronos*1000&&ticket<khronos*1000+1024&&PlaybackSignerV5.branchClass(new URI(tab.url).getRawQuery(),new byte[0],khronos)==12,"tab ticket lands on branch 12");
    check(PlaybackSignerV5.cronetUserAgent(74532).equals(header(tab,"User-Agent")),"tab GET uses real-device Cronet UA under default device mode");
   }
  });
  group("five-shape real-device ladder walks distinct endpoints before one rotation",()->{
   RegisteredPlaybackModel.resetRotationQuotaForTest();AtomicInteger registrations=new AtomicInteger();List<String> wire=new ArrayList<>();List<OfficialApiClient.Request> rawReqs=new ArrayList<>();
   Exception empty=reject(()->operation(r->{registrations.incrementAndGet();return registration();},r->{rawReqs.add(r);wire.add(r.method+" "+new URI(r.url).getHost()+new URI(r.url).getPath());return response(200," ");}).fetch(VID));
   check(empty instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)empty).code.equals("APP_EMPTY_RESPONSE"),"five hollow shapes surface the rotation signal");
   check(registrations.get()==2&&wire.size()==10,"one rotation only: two identities walk the same five shapes; requests="+wire.size());
   List<String> expectedPass=Arrays.asList(
    "POST api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1",
    "POST reading.snssdk.com/novel/player/multi_video_model/preload/v1",
    "POST api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/preload/v1",
    "GET api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/video_tab/multi_video_model/v1/",
    "GET api5-normal-hl.fqnovel.com/reading/bookapi/video_tab/multi_video_model/v1/");
   List<String> expected=new ArrayList<>(expectedPass);expected.addAll(expectedPass);
   check(wire.equals(expected),"ladder order per identity exact; actual="+wire);
   for(int i=0;i<3;i++){
    check(PlaybackSignerV5.cronetUserAgent(74532).equals(header(rawReqs.get(i),"User-Agent"))&&"0".equals(header(rawReqs.get(i),"x-xs-from-web")),"POST step "+(i+1)+" uses real-device Cronet UA and x-xs-from-web=0");
   }
   for(int i=3;i<5;i++){
    check(PlaybackSignerV5.cronetUserAgent(74532).equals(header(rawReqs.get(i),"User-Agent")),"GET step "+(i+1)+" uses real-device Cronet UA");
   }
  });
  group("speculative hollowed paths surface without an identity rotation",()->{
   AtomicInteger registrations=new AtomicInteger();List<OfficialApiClient.Request> requests=new ArrayList<>();
   RegisteredPlaybackModel op=operation(r->{requests.add(r);registrations.incrementAndGet();return registration();},r->{
    requests.add(r);return response(200," ");});
   try { op.fetch(VID,true); check(false,"hollow must throw"); }
   catch (Exception failure) {
     check(failure instanceof RegisteredPlaybackModel.ModelError && "APP_EMPTY_RESPONSE".equals(((RegisteredPlaybackModel.ModelError)failure).code),"hollow error surfaced");
   }
   check(registrations.get()==1&&requests.size()==6,"register plus five V5 shapes, no rotation");
  });
  group("same identity recovers on the retry (UI-level)",()->{
   AtomicInteger models=new AtomicInteger(),registrations=new AtomicInteger();
   RegisteredPlaybackModel.resetRotationQuotaForTest();
   // First fetch hollows all five shapes and spends the rotation (10 calls); second fetch on the SAME identity succeeds (UI retry)
   OfficialApiClient.Transport model=r->{int call=models.incrementAndGet();return response(200,call<=10?" ":envelope(model()));};
   try { operation(r->{registrations.incrementAndGet();return registration();},model).fetch(VID); } catch (Exception expected) { }
   JSONObject result=operation(r->{registrations.incrementAndGet();return registration();},model).fetch(VID);
   check(result.getJSONObject("video_model").getJSONArray("video_list").length()==1&&models.get()==11,"second fetch on same identity succeeds after hollow ladder and one rotated attempt");
  });
  group("foreground gzip empties recover on alternate route and full hollow rotates once",()->{
   RegisteredPlaybackModel.resetRotationQuotaForTest();
   for(boolean packed:new boolean[]{false,true}){
    RegisteredPlaybackModel.resetRotationQuotaForTest();
    AtomicInteger calls=new AtomicInteger();RegisteredPlaybackModel op=operation(r->registration(),r->{
     calls.incrementAndGet();if(r.method.equals("GET"))return response(200,tabEnvelope(VID,model()));
     return packed?new OfficialApiClient.Response(200,Collections.singletonMap("Content-Encoding",Arrays.asList("gzip")),gzip(" \n ".getBytes(StandardCharsets.UTF_8))):response(200,"");});
    check(op.fetch(VID).has("video_model")&&calls.get()==4,"hollow POSTs fall through to leading video_tab GET");
   }
   RegisteredPlaybackModel.resetRotationQuotaForTest();
   AtomicInteger calls=new AtomicInteger();Exception empty=reject(()->operation(r->registration(),r->{calls.incrementAndGet();return response(200," ");}).fetch(VID));
   check(empty instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)empty).code.equals("APP_EMPTY_RESPONSE")&&calls.get()==10,"five hollow shapes rotate once (10 total requests)");
  });
  group("Retry-After whitespace plain and gzip answers stay terminal",()->{
   for(boolean packed:new boolean[]{false,true})for(String spelling:new String[]{"Retry-After","rEtRy-AfTeR"}){
    AtomicInteger calls=new AtomicInteger();Map<String,List<String>>headers=new LinkedHashMap<>();headers.put(spelling,Arrays.asList("30"));if(packed)headers.put("Content-Encoding",Arrays.asList("gzip"));
    byte[] body=" \n\t ".getBytes(StandardCharsets.UTF_8);byte[] wire=packed?gzip(body):body;
    Exception busy=reject(()->operation(r->registration(),r->{calls.incrementAndGet();return new OfficialApiClient.Response(200,headers,wire);}).fetch(VID));
    check(busy instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)busy).code.equals("APP_SERVICE_BACKOFF")&&calls.get()==1,"service backoff stays terminal on the first request");
   }
   AtomicInteger calls=new AtomicInteger();Map<String,List<String>>blank=Collections.singletonMap("Retry-After",Arrays.asList(" \t "));
   check(operation(r->registration(),r->{calls.incrementAndGet();return r.method.equals("POST")?new OfficialApiClient.Response(200,blank,new byte[0]):response(200,tabEnvelope(VID,model()));}).fetch(VID).has("video_model")&&calls.get()==4,"blank Retry-After is treated as hollow and falls through to video_tab");
   calls.set(0);check(operation(r->registration(),r->{calls.incrementAndGet();return new OfficialApiClient.Response(200,Collections.singletonMap("Retry-After",Arrays.asList("30")),envelope(model()).getBytes(StandardCharsets.UTF_8));}).fetch(VID).has("video_model")&&calls.get()==1,"healthy model is not discarded merely because a backoff header exists");
  });
  group("compatibility response cannot substitute another episode or ignore refusal",()->{
   for(String body:new String[]{tabEnvelope("123",model()),"{bad}",tabEnvelope(VID,model().put("item_id","123"))}){
    AtomicInteger calls=new AtomicInteger();Exception bad=reject(()->operation(r->registration(),r->{calls.incrementAndGet();return response(200,body);}).fetch(VID));
    check(bad instanceof RegisteredPlaybackModel.ModelError&&calls.get()==5,"wrong identity or invalid JSON across all hosts stays typed without rotation");
   }
   AtomicInteger trialCalls=new AtomicInteger();Exception trial=reject(()->operation(r->registration(),r->{trialCalls.incrementAndGet();return response(200,new JSONObject(envelope(model())).put("is_trial_video",true).toString());}).fetch(VID));
   check(trial instanceof RegisteredPlaybackModel.ModelError&&"BUSINESS_REJECTED".equals(((RegisteredPlaybackModel.ModelError)trial).code)&&trialCalls.get()==1,"trial refusal stops immediately on first hit");
   for(int code:new int[]{302,403,429,500}){
    AtomicInteger calls=new AtomicInteger();Exception bad=reject(()->operation(r->registration(),r->{calls.incrementAndGet();return response(code,tabEnvelope(VID,model()));}).fetch(VID));
    check(bad instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)bad).code.equals("HTTP_ERROR")&&calls.get()==5,"all-host HTTP failure stays typed without rotation");
   }
   AtomicInteger calls=new AtomicInteger();Exception busy=reject(()->operation(r->registration(),r->{calls.incrementAndGet();return r.method.equals("GET")?new OfficialApiClient.Response(200,Collections.singletonMap("Retry-After",Arrays.asList("30")),new byte[0]):response(200,"");}).fetch(VID));
   check(busy instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)busy).code.equals("APP_SERVICE_BACKOFF")&&calls.get()==4,"service backoff on fallback route is terminal too");
  });
  group("degraded-identity business denial rotates once then stays terminal",()->{
   RegisteredPlaybackModel.resetRotationQuotaForTest();RegisteredPlaybackModel.resetDenialAllowanceForTest();
   AtomicInteger calls=new AtomicInteger();Exception denied=reject(()->operation(r->registration(),r->{calls.incrementAndGet();return response(200,"{\"code\":1,\"data\":{}}");}).fetch(VID));
   check(denied instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)denied).code.equals("BUSINESS_DENIED")&&calls.get()==2,"code!=0 denial registers one fresh identity (1 call each) then surfaces BUSINESS_DENIED");
   AtomicInteger single=new AtomicInteger();RegisteredPlaybackModel.resetRotationQuotaForTest();RegisteredPlaybackModel.resetDenialAllowanceForTest();
   Exception quick=reject(()->operation(r->registration(),r->{single.incrementAndGet();return response(200,"{\"code\":1,\"data\":{}}");},System.nanoTime()+100_000_000L).fetch(VID));
   check(quick instanceof RegisteredPlaybackModel.ModelError&&single.get()==1,"a nearly-expired budget cannot spend a rotation");
  });
  group("compatibility success persists all identity fields without returning them",()->{
   java.io.File slot=java.io.File.createTempFile("hongguo-model-identity-",".json");RegisteredPlaybackModel.identityStore(slot);
   try {
    String cookie="install_id="+IID+"; ttreq=fixture-register";
    RegisteredPlaybackModel op=operation(r->response(200,new JSONObject(new String(registration().body,StandardCharsets.UTF_8)).put("cookies",cookie).toString()),r->response(200,r.method.equals("POST")?"":tabEnvelope(VID,model())));
    JSONObject result=op.fetch(VID);JSONObject stored=new JSONObject(java.nio.file.Files.readString(slot.toPath()));
    check(stored.getString("device_id").equals(DID)&&stored.getString("install_id").equals(IID)&&stored.getString("cdid").equals(CDID)&&stored.getString("cookies").equals(cookie),"successful fallback retains full registered profile for future attempts");
    check(!result.toString().contains("fixture-register")&&!result.toString().contains(DID)&&!result.toString().contains(IID),"persistent identity does not escape projection");
   }finally{RegisteredPlaybackModel.identityStore(null);slot.delete();}
  });
  group("fallback cancellation and deadline never publish late compatibility models",()->{
   AtomicInteger calls=new AtomicInteger();long stop=System.nanoTime()+100_000_000L;
   Exception late=reject(()->operation(r->registration(),r->{calls.incrementAndGet();Thread.sleep(150);return response(200,envelope(model()));},stop).fetch(VID));
   check(late instanceof SocketTimeoutException&&calls.get()==1,"leading preload POST shares the original deadline and rejects late success");
   calls.set(0);long postStop=System.nanoTime()+100_000_000L;
   Exception tooLate=reject(()->operation(r->registration(),r->{int n=calls.incrementAndGet();if(n==1)return response(200,"");Thread.sleep(150);return response(200,"");},postStop).fetch(VID));
   check(tooLate instanceof SocketTimeoutException&&calls.get()==2,"expired backup POST never publishes a late model");
   CountDownLatch entered=new CountDownLatch(1),released=new CountDownLatch(1);AtomicReference<Throwable>result=new AtomicReference<>();AtomicBoolean closed=new AtomicBoolean();
   OfficialApiClient.Transport model=new OfficialApiClient.Transport(){public OfficialApiClient.Response execute(OfficialApiClient.Request r)throws Exception{if(r.method.equals("POST"))return response(200,"");entered.countDown();while(released.getCount()>0)try{released.await();}catch(InterruptedException ignored){}return response(200,tabEnvelope(VID,model()));}public void close(){closed.set(true);released.countDown();}};
   RegisteredPlaybackModel op=operation(r->registration(),model);Thread worker=new Thread(()->{try{op.fetch(VID);result.set(new AssertionError("late fallback success"));}catch(Throwable failure){result.set(failure);}});
   worker.start();check(entered.await(2,TimeUnit.SECONDS),"fallback reached");op.close();worker.join(2000);
   check(!worker.isAlive()&&closed.get()&&result.get() instanceof InterruptedIOException&&!op.current(),"cancel closes fallback transport and rejects deliberately late successful model");
  });
  group("HTTP refusal fails typed across ladder without rotating identity",()->{
   AtomicInteger both=new AtomicInteger();
   Exception failure=reject(()->operation(r->registration(),r->{both.incrementAndGet();return response(404,"");}).fetch(VID));
   check(failure instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)failure).code.equals("HTTP_ERROR"),"refusal stays typed");
   check(both.get()==5,"all five ladder routes checked once without identity rotation");
  });
group("only media projection reaches RPC and source objects are deeply isolated",()->{
   JSONObject source=model();source.put("device_id",DID).put("token","private-token").put("cookies",new JSONObject().put("sessionid","private-session"));JSONObject row=source.getJSONArray("video_list").getJSONObject(0);row.put("install_id",IID);row.getJSONObject("video_meta").put("session","private-meta");row.getJSONObject("encrypt_info").put("token","private-encryption-token");
   RegisteredPlaybackModel op=operation(r->registration(),r->response(200,envelope(source)));JSONObject result=op.fetch(VID);String text=result.toString();check(!text.contains(DID)&&!text.contains(IID)&&!text.contains("private-")&&!text.contains("device_id")&&!text.contains("session")&&!text.contains("cookies")&&!text.contains("token"),"identity credentials and unrelated model fields discarded");
   check(result.getJSONObject("video_model").getJSONArray("video_list").getJSONObject(0).getJSONObject("encrypt_info").getString("spade_a").equals("fixture-media-metadata"),"media preparation information retained");source.getJSONArray("video_list").getJSONObject(0).put("main_url","mutated");check(!result.toString().contains("mutated"),"result has no mutable source alias");
  });
  group("explicit clear and encrypted flags survive real fetch projection without coercion",()->{
   for(Object flag:new Object[]{false,0,"0","false",true,1,"1","true",JSONObject.NULL,"", "False",2}){
    JSONObject m=model();JSONObject encryption=m.getJSONArray("video_list").getJSONObject(0).getJSONObject("encrypt_info");encryption.remove("spade_a");encryption.put("encrypt",flag).put("token","private-flag-token").put("device_id",DID);
    JSONObject result=operation(r->registration(),r->response(200,envelope(m))).fetch(VID);
    projectedFlags.put(new JSONObject().put("clear",Boolean.FALSE.equals(flag)||Integer.valueOf(0).equals(flag)||"0".equals(flag)||"false".equals(flag)).put("reply",result));
    JSONObject clean=result.getJSONObject("video_model").getJSONArray("video_list").getJSONObject(0).getJSONObject("encrypt_info");
    check(clean.has("encrypt"),"explicit encrypt flag must survive projection: "+flag);
    Object actual=clean.get("encrypt");check(flag instanceof Number ? actual instanceof Number&&((Number)actual).doubleValue()==((Number)flag).doubleValue() : actual.getClass()==flag.getClass()&&actual.equals(flag),"encrypt flag retains JSON scalar type and value: "+flag);
    check(clean.length()==1&&!result.toString().contains("private-")&&!result.toString().contains(DID),"retaining encrypt never exposes unrelated sensitive fields");
   }
   for(boolean includeInfo:new boolean[]{false,true}){
    JSONObject m=model();JSONObject row=m.getJSONArray("video_list").getJSONObject(0);if(includeInfo)row.put("encrypt_info",new JSONObject());else row.remove("encrypt_info");
    JSONObject result=operation(r->registration(),r->response(200,envelope(m))).fetch(VID);
    projectedFlags.put(new JSONObject().put("clear",false).put("reply",result));
    JSONObject clean=result.getJSONObject("video_model").getJSONArray("video_list").getJSONObject(0);
    check(includeInfo? !clean.getJSONObject("encrypt_info").has("encrypt"):!clean.has("encrypt_info"),"missing encryption flag is never invented as clear");
   }
   for(Object bad:new Object[]{new JSONObject().put("encrypt",false),new JSONArray().put(false),"0".repeat(16385)}){
    JSONObject m=model();m.getJSONArray("video_list").getJSONObject(0).getJSONObject("encrypt_info").put("encrypt",bad);
    Exception failure=reject(()->operation(r->registration(),r->response(200,envelope(m))).fetch(VID));
    check(failure instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)failure).code.equals("APP_INVALID_RESPONSE"),"non-scalar or oversized flag rejected, never coerced to clear");
   }
  });
  group("trial markers fail closed at envelope data and model before projection",()->{
   for(String location:new String[]{"envelope","data","model"})for(Object flag:new Object[]{true,1,"false",JSONObject.NULL,false}){
    JSONObject body=new JSONObject(envelope(model()));JSONObject target=location.equals("envelope")?body:location.equals("data")?body.getJSONObject("data"):body.getJSONObject("data").getJSONObject(VID).getJSONObject("video_model");
    // android-json keeps JSONObject.NULL on put (unlike upstream): inject explicit null textually.
    if(flag==JSONObject.NULL)body=new JSONObject(body.toString().replaceFirst("\\}$",",\"is_trial_video\":null}"));
    else target.put("is_trial_video",flag);
    final JSONObject trialBody=body;
    AtomicInteger registrations=new AtomicInteger(),requests=new AtomicInteger();RegisteredPlaybackModel op=operation(r->{registrations.incrementAndGet();return registration();},r->{requests.incrementAndGet();return response(200,trialBody.toString());});
    if(Boolean.FALSE.equals(flag)){check(op.fetch(VID).has("video_model"),"explicit non-trial marker succeeds at "+location);}
    else {Exception failure=reject(()->op.fetch(VID));check(failure instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)failure).code.equals(Boolean.TRUE.equals(flag)?"BUSINESS_REJECTED":"APP_INVALID_RESPONSE"),"trial or malformed marker never publishes model at "+location+": "+flag);}
    check(registrations.get()==1&&requests.get()==(Boolean.FALSE.equals(flag)||Boolean.TRUE.equals(flag)?1:5),"trial handling stops immediately on explicit trial or succeeds on non-trial; malformed checks ladder without rotation");
   }
  });
  group("string JSON and object-keyed quality models normalize without fallback network",()->{for(boolean text:new boolean[]{false,true}){JSONObject m=model();if(!text)m.put("video_list",new JSONObject().put("video_1",m.getJSONArray("video_list").get(0)));Object value=text?m.toString():m;String body=new JSONObject().put("code","0").put("data",new JSONObject().put(VID,new JSONObject().put("video_model",value))).toString();JSONObject result=operation(r->registration(),r->response(200,body)).fetch(VID);check(result.getJSONObject("video_model").getJSONArray("video_list").length()==1,"either upstream quality shape supported");}});
  group("VOD video_id is a distinct namespace and never mistaken for item ID",()->{JSONObject m=model().put("video_id","v0300f0000fictionalvodidentity").put("vid","v0vodmeta");JSONObject value=operation(r->registration(),r->response(200,envelope(m))).fetch(VID);check(value.getString("vid").equals(VID)&&!value.toString().contains("fictionalvodidentity"),"actual request vid binds RPC independently of VOD metadata");});
  group("parameters only accept one string vid before any registration",()->{for(JSONObject bad:new JSONObject[]{null,new JSONObject(),new JSONObject().put("vid",12),new JSONObject().put("vid","../"),new JSONObject().put("vid",VID).put("url","https://else.invalid/"),new JSONObject().put("vid","1".repeat(31))}){check(reject(()->RegisteredPlaybackModel.requestedVid(bad)) instanceof RegisteredPlaybackModel.ModelError,"invalid RPC shape rejected");}check(RegisteredPlaybackModel.requestedVid(new JSONObject().put("vid",VID)).equals(VID),"numeric string only accepted");});
  group("registration failure never makes a model request or invents IDs",()->{for(String bad:new String[]{"{}","{\"device_id\":0,\"install_id\":1}","{\"device_id_str\":\"abc\",\"install_id\":9}","{\"device_id\":7,\"install_id_str\":\"\"}"}){AtomicInteger calls=new AtomicInteger();reject(()->operation(r->response(200,bad),r->{calls.incrementAndGet();return response(200,envelope(model()));}).fetch(VID));check(calls.get()==0,"failed registered identity blocks model");}AtomicInteger calls=new AtomicInteger();reject(()->operation(r->{throw new IOException("fixture registration failure");},r->{calls.incrementAndGet();return registration();}).fetch(VID));check(calls.get()==0,"network registration failure blocks model");});
  group("business denials missing status invalid JSON and contradictory identity remain failures",()->{
   List<String> bad=new ArrayList<>(Arrays.asList("{}","[]","{bad}","{\"code\":1,\"data\":{}}","{\"code\":false,\"data\":{}}","{\"code\":0,\"error_code\":1,\"data\":{}}","{\"code\":0,\"data\":{\"error_code\":1}}"));
   for(String key:new String[]{"item_id","episode_id"}){bad.add(new JSONObject().put("code",0).put(key,"123").put("data",new JSONObject().put("video_model",model())).toString());bad.add(envelope(model().put(key,"123")));}
   for(String body:bad)check(reject(()->operation(r->registration(),r->response(200,body)).fetch(VID)) instanceof RegisteredPlaybackModel.ModelError,"invalid response cannot appear successful");
   for(int status:new int[]{301,302,307,403,500}){AtomicInteger calls=new AtomicInteger();check(reject(()->operation(r->registration(),r->{calls.incrementAndGet();return response(status,envelope(model()));}).fetch(VID)) instanceof RegisteredPlaybackModel.ModelError,"non200 refused");check(calls.get()==5,"all five ladder routes tried once for an HTTP refusal");}
  });
  group("empty and oversized raw or gzip model bodies have precise bounded failures",()->{
   Exception empty=reject(()->operation(r->registration(),r->response(200,"  ")).fetch(VID));check(empty instanceof RegisteredPlaybackModel.ModelError&&((RegisteredPlaybackModel.ModelError)empty).code.equals("APP_EMPTY_RESPONSE"),"empty model typed not success");
   byte[] huge=new byte[RegisteredPlaybackModel.MAX_BYTES+1];check(reject(()->operation(r->registration(),r->new OfficialApiClient.Response(200,Collections.emptyMap(),huge)).fetch(VID)) instanceof RegisteredPlaybackModel.ModelError,"raw bound rejects before parse");byte[] packed=gzip(huge);check(reject(()->operation(r->registration(),r->new OfficialApiClient.Response(200,Collections.singletonMap("Content-Encoding",Arrays.asList("gzip")),packed)).fetch(VID)) instanceof RegisteredPlaybackModel.ModelError,"gzip expansion bounded too");
   byte[] normal=gzip(envelope(model()).getBytes(StandardCharsets.UTF_8));check(operation(r->registration(),r->new OfficialApiClient.Response(200,Collections.singletonMap("Content-Encoding",Arrays.asList("gzip")),normal)).fetch(VID).has("video_model"),"bounded gzip actual model accepted");
  });
  group("shared total deadline blocks late registration and model responses",()->{
   AtomicInteger models=new AtomicInteger();long stop=System.nanoTime()+25_000_000L;RegisteredPlaybackModel lateRegister=operation(r->{Thread.sleep(40);return registration();},r->{models.incrementAndGet();return response(200,envelope(model()));},stop);check(reject(()->lateRegister.fetch(VID)) instanceof SocketTimeoutException&&models.get()==0,"late registration never starts model stage");
   stop=System.nanoTime()+25_000_000L;RegisteredPlaybackModel lateModel=operation(r->registration(),r->{Thread.sleep(40);return response(200,envelope(model()));},stop);check(reject(()->lateModel.fetch(VID)) instanceof SocketTimeoutException,"late model never publishes result");
   AtomicInteger all=new AtomicInteger();RegisteredPlaybackModel expired=operation(r->{all.incrementAndGet();return registration();},r->{all.incrementAndGet();return registration();},System.nanoTime()-1);check(reject(()->expired.fetch(VID)) instanceof SocketTimeoutException&&all.get()==0,"already expired budget sends zero bootstrap or model requests");
  });
  group("cancel closes each stage and rejects deliberately late successful replies",()->{
   for(boolean duringModel:new boolean[]{false,true}){CountDownLatch entered=new CountDownLatch(1),released=new CountDownLatch(1);AtomicInteger modelCalls=new AtomicInteger();AtomicReference<Throwable> result=new AtomicReference<>();AtomicBoolean transportClosed=new AtomicBoolean();OfficialApiClient.Transport blockingModel=new OfficialApiClient.Transport(){public OfficialApiClient.Response execute(OfficialApiClient.Request r)throws Exception{entered.countDown();while(released.getCount()>0)try{released.await();}catch(InterruptedException ignored){}return response(200,envelope(model()));}public void close(){transportClosed.set(true);released.countDown();}};
    RegisteredPlaybackModel.DeviceBootstrap blockingBootstrap=()->{entered.countDown();while(released.getCount()>0)try{released.await();}catch(InterruptedException ignored){}return new String[]{DID,IID,CDID};};
    OfficialApiClient.Transport noop=new OfficialApiClient.Transport(){public OfficialApiClient.Response execute(OfficialApiClient.Request r)throws Exception{throw new AssertionError("registration transport is not used by the model lane");}public void close(){transportClosed.set(true);released.countDown();}};
    RegisteredPlaybackModel op=duringModel?operation(r->registration(),blockingModel):new RegisteredPlaybackModel(noop,new OfficialApiClient.Transport(){public OfficialApiClient.Response execute(OfficialApiClient.Request r)throws Exception{modelCalls.incrementAndGet();return response(200,envelope(model()));}public void close(){}},blockingBootstrap,System.nanoTime()+20_000_000_000L);
    Thread worker=new Thread(()->{try{op.fetch(VID);result.set(new AssertionError("late success"));}catch(Throwable failure){result.set(failure);}});worker.start();check(entered.await(2,TimeUnit.SECONDS),"stage reached");op.close();worker.join(2000);check(!worker.isAlive()&&result.get() instanceof InterruptedIOException&&transportClosed.get(),"cancel promptly closes real operation boundary and rejects late body");check(modelCalls.get()==0&&!op.current(),"canceled registration never reaches model and operation inactive");
   }
  });
  group("fixed model transport rejects alternate host path scheme auth port method before network",()->{for(String url:new String[]{"http://api5-normal-sinfonlineb.fqnovel.com/novel/player/video_model/v1/","https://evil.invalid/novel/player/video_model/v1/","https://api5-normal-sinfonlineb.fqnovel.com/reading/user/info/v1/","https://a@api5-normal-sinfonlineb.fqnovel.com/novel/player/video_model/v1/","https://api5-normal-sinfonlineb.fqnovel.com:443/novel/player/video_model/v1/","https://api5-normal-sinfonlineb.fqnovel.com/novel/player/video_model/v1/#x","https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/v1/","https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/player/v1","https://reading.snssdk.com/novel/player/multi_video_model/player/v1","https://api5-normal-hl.fqnovel.com/novel/player/multi_video_model/preload/v1"})reject(()->RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(url,"POST",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)));reject(()->RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(RegisteredPlaybackModel.API,"GET",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)));reject(()->RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(PlaybackSignerV5.PLAYER_V1_API+"?x=1","GET",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)));reject(()->RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(PlaybackSignerV5.PRELOAD_V1_API+"?x=1","GET",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)));check(RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(RegisteredPlaybackModel.API+"?x=1","POST",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)).getHost().equals("api5-normal-sinfonlineb.fqnovel.com"),"only intended fixed model target accepted");check(RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(PlaybackSignerV5.PLAYER_V1_API+"?x=1","POST",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)).getHost().equals("api5-normal-sinfonlinea.fqnovel.com"),"v5 player target accepted on its own host");check(RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(PlaybackSignerV5.PRELOAD_V1_API+"?x=1","POST",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)).getHost().equals("reading.snssdk.com"),"v5 preload primary host accepted");check(RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(PlaybackSignerV5.PRELOAD_V1_BACKUP_API+"?x=1","POST",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)).getHost().equals("api5-normal-sinfonlineb.fqnovel.com"),"v5 preload backup host accepted");check(RegisteredPlaybackModel.ModelHttpTransport.validate(new OfficialApiClient.Request(PlaybackSignerV5.VIDEO_TAB_ALT_API+"?video_id="+VID,"GET",Collections.emptyMap(),new byte[0],Long.MAX_VALUE)).getHost().equals("api5-normal-hl.fqnovel.com"),"video_tab hl backup host accepted");});
  group("validated video_tab GET never carries a body and signed POST preserves its gzip bytes",()->{
   List<String[]>wire=new ArrayList<>();byte[] payload=gzip("fixture-request".getBytes(StandardCharsets.UTF_8));
   byte[] reply="fixture-response".getBytes(StandardCharsets.UTF_8);
   String getUrl=RegisteredPlaybackModel.VIDEO_TAB_API+"?video_id="+VID+"&x=%2B",postUrl=RegisteredPlaybackModel.API+"?aid=8662&x=%20",playerUrl=PlaybackSignerV5.PLAYER_V1_API+"?aid=8662&x=%20";
   Map<String,String> tabHeaders=Collections.singletonMap("X-Argus","fixture-tab-signature");
   Map<String,String> postHeaders=new LinkedHashMap<>();postHeaders.put("Content-Encoding","gzip");postHeaders.put("X-SS-STUB","fixture-body-signature");
   RegisteredPlaybackModel.ModelHttpTransport.Engine fake=(uri,request,timeoutMs,pin)->{
    wire.add(new String[]{request.method,uri.toString(),new String(request.body,StandardCharsets.UTF_8),request.headers.toString(),Integer.toString(timeoutMs)});
    if(request.method.equals("GET"))return new OfficialApiClient.Response(404,Collections.emptyMap(),new byte[0]);
    return new OfficialApiClient.Response(200,Collections.singletonMap("Content-Type",Collections.singletonList("application/json")),reply);
   };
   try(RegisteredPlaybackModel.ModelHttpTransport transport=new RegisteredPlaybackModel.ModelHttpTransport(fake)){
    long deadline=System.nanoTime()+5_000_000_000L;
    Exception getBody=reject(()->transport.execute(new OfficialApiClient.Request(getUrl,"GET",tabHeaders,new byte[]{1},deadline)));
    Exception wrongMethod=reject(()->transport.execute(new OfficialApiClient.Request(getUrl,"POST",tabHeaders,new byte[0],deadline)));
    Exception wrongHost=reject(()->transport.execute(new OfficialApiClient.Request(postUrl.replace("api5-normal-sinfonlineb.fqnovel.com","fixture.invalid"),"POST",postHeaders,payload,deadline)));
    Exception wrongPlayerHost=reject(()->transport.execute(new OfficialApiClient.Request(playerUrl.replace("api5-normal-sinfonlinea.fqnovel.com","api5-normal-sinfonlineb.fqnovel.com"),"POST",postHeaders,payload,deadline)));
    for(Exception invalid:new Exception[]{getBody,wrongMethod,wrongHost,wrongPlayerHost})check(invalid instanceof RegisteredPlaybackModel.ModelError&&"INVALID_INPUT".equals(((RegisteredPlaybackModel.ModelError)invalid).code),"wire request validated before connection");
    check(wire.isEmpty(),"invalid request opens zero connections");
    OfficialApiClient.Response tab=transport.execute(new OfficialApiClient.Request(getUrl,"GET",tabHeaders,new byte[0],deadline));
    String[] get=wire.get(0);check(tab.status==404&&tab.body.length==0,"GET returns its HTTP refusal");
    check(get[0].equals("GET")&&get[2].isEmpty()&&get[1].equals(getUrl),"GET forwards its exact URL and never carries a request body");
    check(get[3].contains("X-Argus=fixture-tab-signature"),"GET forwards its exact headers");
    OfficialApiClient.Response post=transport.execute(new OfficialApiClient.Request(postUrl,"POST",postHeaders,payload,deadline));
    String[] send=wire.get(1);check(post.status==200&&Arrays.equals(reply,post.body)&&"application/json".equals(post.header("Content-Type")),"POST keeps response body and headers");
    check(send[0].equals("POST")&&send[1].equals(postUrl)&&send[2].equals(new String(payload,StandardCharsets.UTF_8)),"POST keeps exactly its signed gzip request bytes");
    check(send[3].contains("X-SS-STUB=fixture-body-signature"),"POST forwards exact headers");
    check(Integer.parseInt(send[4])>0&&Integer.parseInt(send[4])<=7000,"engine timeout stays within the shared deadline budget");
    OfficialApiClient.Response player=transport.execute(new OfficialApiClient.Request(playerUrl,"POST",postHeaders,payload,deadline));
    String[] v5=wire.get(2);check(player.status==200&&Arrays.equals(reply,player.body)&&v5[2].equals(new String(payload,StandardCharsets.UTF_8)),"v5 POST keeps exactly its signed gzip request bytes");
   }
  });
  group("PlaybackRuntimeConfig hot-switches channel order version and real-device Medusa",()->{
   try{
    // 1. channel=v5 skips preload/v1 and leads with real-device player/v1 (Cronet UA)
    PlaybackRuntimeConfig.setForTest(PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"v5\",\"versionCode\":74732,\"versionName\":\"7.4.7.32\",\"playerDeviceLevel\":2}}"));
    List<OfficialApiClient.Request> v5Reqs=new ArrayList<>();
    JSONObject v5Out=operation(r->registration(),r->{v5Reqs.add(r);return response(200,envelope(model()));}).fetch(VID);
    check(v5Out.has("video_model")&&v5Reqs.size()==1,"channel=v5 hits player_v1_device directly");
    OfficialApiClient.Request v5Req=v5Reqs.get(0);Map<String,String> v5Q=query(v5Req.url);
    check(v5Req.url.startsWith(PlaybackSignerV5.PLAYER_V1_API+"?"),"channel=v5 targets player/v1");
    check("74732".equals(v5Q.get("version_code"))&&"7.4.7.32".equals(v5Q.get("version_name")),"runtime version hot override applied to query");
    check(PlaybackSignerV5.cronetUserAgent(74732).equals(header(v5Req,"User-Agent"))&&"0".equals(header(v5Req,"x-xs-from-web")),"real-device player/v1 applies Cronet UA with overridden versionCode");
    String v5Plain;try(java.util.zip.GZIPInputStream gz=new java.util.zip.GZIPInputStream(new ByteArrayInputStream(v5Req.body))){v5Plain=new String(gz.readAllBytes(),StandardCharsets.UTF_8);}
    check(new JSONObject(v5Plain).getJSONObject("biz_param").getInt("device_level")==2,"runtime playerDeviceLevel applied");

    // 2. channel=video_tab skips all POST routes
    PlaybackRuntimeConfig.setForTest(PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"video_tab\"}}"));
    List<OfficialApiClient.Request> tabReqs=new ArrayList<>();
    JSONObject tabOut=operation(r->registration(),r->{tabReqs.add(r);return response(200,tabEnvelope(VID,model()));}).fetch(VID);
    check(tabOut.has("video_model")&&tabReqs.size()==1&&"GET".equals(tabReqs.get(0).method)&&tabReqs.get(0).url.startsWith(RegisteredPlaybackModel.VIDEO_TAB_API+"?"),"channel=video_tab hits GET directly");

    // 3. AppEpisodeList inherits runtime version + medusaMode override
    PlaybackRuntimeConfig.setForTest(PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"auto\",\"medusaMode\":\"device\",\"detailVersionCode\":74832,\"detailVersionName\":\"7.4.8.32\",\"detailField21\":369}}"));
    AppEpisodeList.Request detailReq=AppEpisodeList.request(DID,IID,CDID,"7000000000000000001",1800000000000L);
    Map<String,String> dq=query(detailReq.url);
    check("74832".equals(dq.get("version_code"))&&"7.4.8.32".equals(dq.get("version_name")),"AppEpisodeList applies runtime detailVersion override");
    check(PlaybackSignerV5.cronetUserAgent(74832).equals(detailReq.headers.get("User-Agent")),"AppEpisodeList switches to Cronet UA under medusaMode=device");

    // 4. All-hollow foreground fetch auto-refreshes remote config and recovers in-place
    PlaybackRuntimeConfig.resetForTest();
    RegisteredPlaybackModel.resetRotationQuotaForTest();
    PlaybackRuntimeConfig.setForTest(PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"auto\",\"order\":[\"preload_primary\"],\"medusaMode\":\"classic\",\"field21\":312,\"sdkFallback\":false}}"));
    PlaybackRuntimeConfig.setLiveTransportForTest(url->"{\"schema\":1,\"updatedAt\":\"2026-12-03T11:20:00Z\",\"playback\":{\"channel\":\"auto\",\"order\":[\"player_v1_device\"],\"medusaMode\":\"device\",\"field21\":369,\"deviceField21\":369,\"sdkFallback\":false}}",null);
    List<String> recoveryUas=new ArrayList<>();
    JSONObject recovered=operation(r->registration(),r->{
     recoveryUas.add(header(r,"User-Agent"));
     return PlaybackSignerV5.cronetUserAgent(74532).equals(header(r,"User-Agent"))?response(200,envelope(model())):response(200,"");
    }).fetch(VID);
    check(recovered.has("video_model")&&recoveryUas.size()==3,"hollow classic route rotates once then hot-refreshes to device route and recovers in-place");
    check(PlaybackSignerV5.CURRENT_APP_UA.equals(recoveryUas.get(0))&&PlaybackSignerV5.cronetUserAgent(74532).equals(recoveryUas.get(2)),"recovered attempt uses refreshed real-device Cronet policy");
   }finally{
    PlaybackRuntimeConfig.resetForTest();
   }
  });
  group("dual-stack node pinning prefers IPv4 and keeps failover addresses",()->{
   InetAddress v4a=InetAddress.getByAddress(new byte[]{49,67,72,(byte)149});
   InetAddress v4b=InetAddress.getByAddress(new byte[]{(byte)180,105,58,104});
   InetAddress v6a=InetAddress.getByAddress(new byte[]{0x24,0x0e,0x09,0x79,0,0,0,0,0,0,0,0,0,0,0,1});
   InetAddress v6b=InetAddress.getByAddress(new byte[]{0x24,0x0e,0x09,0x79,0,0,0,0,0,0,0,0,0,0,0,2});
   InetAddress[] dual={v4a,v4b,v6a,v6b};
   for(int c=0;c<8;c++){
    InetAddress picked=RegisteredPlaybackModel.ModelHttpTransport.selectNode(dual,c);
    check(picked instanceof Inet4Address,"dual-stack node rotation stays on IPv4 at cursor="+c);
    check(picked.equals(c%2==0?v4a:v4b),"dual-stack node rotation alternates across IPv4 nodes at cursor="+c);
   }
   InetAddress[] v6Only={v6a,v6b};
   check(RegisteredPlaybackModel.ModelHttpTransport.selectNode(v6Only,0).equals(v6a)&&RegisteredPlaybackModel.ModelHttpTransport.selectNode(v6Only,1).equals(v6b),"IPv6-only networks still rotate across IPv6 nodes");
   List<InetAddress> ordered=RegisteredPlaybackModel.ModelHttpTransport.orderPinnedAddresses(v4b,dual);
   check(ordered.equals(Arrays.asList(v4b,v4a,v6a,v6b)),"pinned node leads with remaining IPv4 then IPv6 failover addresses");
  });
  group("bytevc2-only fallback route yields to playable bytevc1 sibling and degrades cleanly when all incompatible",()->{
   JSONObject vvcOnly=new JSONObject().put("video_duration",120).put("video_list",new JSONArray().put(
    new JSONObject().put("main_url","https://cdn.qznovelvod.com/vvc.mp4").put("video_meta",new JSONObject().put("codec_type","bytevc2").put("vwidth",1280).put("vheight",720)).put("encrypt_info",new JSONObject().put("spade_a","fixture-media-metadata"))));
   check(!RegisteredPlaybackModel.hasCompatibleCodec(vvcOnly)&&RegisteredPlaybackModel.hasCompatibleCodec(model()),"hasCompatibleCodec distinguishes bytevc2-only from bytevc1");
   AtomicInteger calls=new AtomicInteger();
   JSONObject recovered=operation(r->registration(),r->{
    int n=calls.incrementAndGet();
    return response(200,n==1?envelope(vvcOnly):envelope(model()));
   }).fetch(VID);
   check(calls.get()==2&&RegisteredPlaybackModel.hasCompatibleCodec(recovered.getJSONObject("video_model")),"bytevc2-only leading reply continues ladder and adopts playable sibling");
   AtomicInteger allVvcCalls=new AtomicInteger();
   JSONObject allVvc=operation(r->registration(),r->{allVvcCalls.incrementAndGet();return response(200,envelope(vvcOnly));}).fetch(VID,true);
   check(allVvcCalls.get()==5&&!RegisteredPlaybackModel.hasCompatibleCodec(allVvc.getJSONObject("video_model")),"when every route is bytevc2-only, projected model is still returned for honest QUALITY_UNAVAILABLE classification");
  });
  if(args.length==1)java.nio.file.Files.write(java.nio.file.Paths.get(args[0]),projectedFlags.toString().getBytes(StandardCharsets.UTF_8));
  System.out.println("REGISTERED_PLAYBACK_MODEL_OK groups="+groups+" checks="+checks+" actualRegistrationAndSigner=true oneSharedDeadline=true projectedModelOnly=true networkRequests=0");
 }
}
