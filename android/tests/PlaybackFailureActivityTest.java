package io.github.jackotom.hongguo.android;
import java.io.*;import java.net.SocketTimeoutException;import java.util.*;import java.util.concurrent.*;
/** Executes production Activity methods; only Android/transport/cache boundaries are doubles. */
public final class PlaybackFailureActivityTest {
 static int checks,groups;static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
 static int restoredCeiling(Bundle state)throws Exception {return ((Number)AdaptiveActivityHarness.class.getDeclaredMethod("restoreAutomaticCeiling",Bundle.class).invoke(null,state)).intValue();}
 static int mediaCeiling(Object media)throws Exception {java.lang.reflect.Field f=media.getClass().getDeclaredField("ceiling");f.setAccessible(true);return f.getInt(media);}
 static void armBuffer(AdaptiveActivityHarness p)throws Exception {AdaptiveActivityHarness.class.getDeclaredMethod("updateBufferingWatchdog",int.class,VideoView.class).invoke(p,p.generation,p.video);}
 static void group(String message){groups++;System.out.println("PASS "+message);}
 static AdaptiveActivityHarness fresh()throws Exception{PlaybackSources.reset();return new AdaptiveActivityHarness();}
 static void ready(AdaptiveActivityHarness p,int pixels){p.pump();p.video.complete(pixels,pixels*2);p.main.flush();}
 static void failAll(){for(String q:new String[]{"auto","1080p","720p","480p","360p"})PlaybackSources.failures.put(q,new SocketTimeoutException("temporary source timeout"));}
 static void blockUntilReleased(CountDownLatch release){for(;;)try{release.await();return;}catch(InterruptedException ignored){/* Model a native request ignoring cancellation. */}}
 public static void main(String[]args)throws Exception{
  AdaptiveActivityHarness initial=fresh();initial.quality="auto";initial.actualQuality="auto";initial.requestedSpeed=1.5f;PlaybackSources.onceFailures.put("auto",new SocketTimeoutException("temporary source timeout"));initial.loadAt(1,null,43000,true);initial.pump();
  check(initial.errors==0&&initial.current==1&&PlaybackSources.calls.equals(Arrays.asList("resolve:v2:auto","recover:v2:auto")),"initial prepare failure must re-resolve same selected episode once before final dialog; calls="+PlaybackSources.calls+" errors="+initial.errors);
  initial.video.complete(576,1024);check(initial.prepared&&initial.video.position==43000&&initial.userPaused&&!initial.video.playing&&initial.actualSpeed==1.5f,"fresh initial source retains resume pause and rate");check(initial.quality.equals("auto")&&PlayerOptions.saved.isEmpty(),"automatic recovery preserves preferred setting");group("initial source timeout gets exactly one same-quality fresh resolution");

  AdaptiveActivityHarness frozen=fresh();frozen.actualQuality="auto";frozen.quality="auto";
  long realRetryBudget=AdaptiveActivityHarness.RETRY_LOOKUP_TIMEOUT_MS;
  check(realRetryBudget==30_000,"production retry lookup has a 30s phase budget");
  CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1), finished=new CountDownLatch(1);
  // An unbounded baseline fails its assertion instead of hanging this test process.
  CompletableFuture.delayedExecutor(4,TimeUnit.SECONDS).execute(release::countDown);
  AdaptiveActivityHarness.RETRY_LOOKUP_TIMEOUT_MS=200;
  try {
   PlaybackSources.onceFailures.put("auto",new SocketTimeoutException("https://fixture.invalid/signed?secret=1"));
   PlaybackSources.onResolve=()->PlaybackSources.onResolve=()->{entered.countDown();blockUntilReleased(release);};
   frozen.loadAt(0,null,17000,true);frozen.pump();
   check(entered.getCount()==0&&frozen.errors==1&&frozen.status.text.contains("自动重新取源超时"),"a blocked automatic re-fetch must reach a clear terminal state");
   check(frozen.resumeAt==17000&&frozen.userPaused&&frozen.pendingMedia.isEmpty()&&frozen.cache.fetches.isEmpty()&&frozen.video.uri==null,"timeout preserves playback intent, releases reservation and does not start a transfer");
   check(PlayerLog.warnings.equals(Collections.singletonList("HongguoPlayer: sourceRefetch previous=SocketTimeoutException final=RetryLookupFailure")),"diagnostic log must contain classes only, no fixture secret or URL");
   PlaybackSources.onceFailures.put("auto",new SocketTimeoutException("retry while lane occupied"));
   frozen.loadAt(0,null,17000,true);frozen.pump();
   check(frozen.errors==2&&frozen.status.text.contains("上一次重新取源尚未结束"),"busy retry lane rejects further automatic lookup without queuing");
   frozen.loadAt(1,null,34000,true);frozen.pump();frozen.video.complete(540,960);
   check(frozen.prepared&&frozen.current==1&&frozen.video.position==34000&&frozen.cache.fetches.equals(Collections.singletonList("v2:auto")),"a new ordinary selection can play while the stale retry is still blocked");
   PlaybackSources.onResolvedRetry=finished::countDown;release.countDown();check(finished.await(2,TimeUnit.SECONDS),"late worker returned");frozen.pump();
   check(frozen.errors==2&&frozen.current==1&&frozen.prepared&&frozen.cache.fetches.equals(Collections.singletonList("v2:auto")),"a late re-fetch may not download or replace the active selection");
  } finally { release.countDown();AdaptiveActivityHarness.RETRY_LOOKUP_TIMEOUT_MS=realRetryBudget; }
  group("stalled automatic re-fetch times out once without blocking the ordinary lane or adopting a stale result");

  AdaptiveActivityHarness workerError=fresh();workerError.quality="auto";workerError.actualQuality="auto";
  PlaybackSources.onceFailures.put("auto",new SocketTimeoutException("fixture initial timeout"));
  PlaybackSources.onResolve=()->PlaybackSources.onResolve=()->{throw new UnsatisfiedLinkError("https://fixture.invalid/secret");};
  workerError.loadAt(0,null,0);workerError.pump();
  check(workerError.errors==1&&workerError.status.text.contains("片源准备异常")&&workerError.pendingMedia.isEmpty(),"linkage failure in retry Future becomes visible terminal state");
  check(PlayerLog.warnings.equals(Arrays.asList("HongguoPlayer: sourceRefetch previous=SocketTimeoutException final=UnsatisfiedLinkError","HongguoPlayer: sourcePreparation failure=UnsatisfiedLinkError")),"both failures are captured diagnostically without raw throwable text");
  group("unexpected non-VM retry worker errors no longer disappear inside a Future");

  AdaptiveActivityHarness transfer=fresh();transfer.quality="auto";transfer.actualQuality="auto";
  PlaybackSources.onceFailures.put("auto",new SocketTimeoutException("fixture initial timeout"));
  transfer.cache.onForegroundTransfer=()->{
   check(PlaybackSources.ACTIVE_PROGRESS.get()!=null,"foreground transfer retains its original progress callback");
   PlaybackSources.ACTIVE_PROGRESS.get().onProgress(1048576,2097152);
  };
  transfer.loadAt(0,null,0);transfer.pump();transfer.video.complete(540,960);
  check(transfer.prepared&&transfer.errors==0&&PlaybackSources.ACTIVE_PROGRESS.get()==null,"refetch timeout applies only to lookup and preserves subsequent transfer/progress");
  group("successful re-fetch leaves media transfer and progress intact");

  AdaptiveActivityHarness chain=fresh();chain.quality="auto";chain.actualQuality="auto";failAll();chain.loadAt(2,null,26000);chain.pump();
  check(PlaybackSources.calls.equals(Arrays.asList("resolve:v3:auto","recover:v3:auto","recover:v3:720p","recover:v3:480p","recover:v3:360p")),"default auto finite grade chain, no high-quality restart: "+PlaybackSources.calls);
  check(chain.errors==1&&chain.current==2&&chain.resumeAt==26000,"exhaustion reports one final error and remains selected episode");check(chain.pendingMedia.isEmpty()&&chain.cache.protectedKeys.isEmpty(),"all failed reservations released");group("default auto exhausts 720 480 360 without looping or skipping episode");

  AdaptiveActivityHarness hard=fresh();PlaybackSources.failures.put("1080p",new javax.net.ssl.SSLHandshakeException("certificate"));hard.loadAt(0,null,0);hard.pump();check(hard.errors==1&&PlaybackSources.calls.equals(Collections.singletonList("resolve:v1:1080p")),"TLS cannot be repaired by retry or resolution fallback");
  AdaptiveActivityHarness invalid=fresh();PlaybackSources.failures.put("1080p",new IllegalArgumentException("identity metadata invalid"));invalid.loadAt(0,null,0);invalid.pump();check(invalid.errors==1&&PlaybackSources.calls.size()==1,"identity/metadata failures remain terminal");group("terminal errors do not spend fresh or lower-grade network attempts");

  AdaptiveActivityHarness healthy=fresh();healthy.quality="720p";healthy.actualQuality="720p";PlaybackSources.pixelEdges.put("720p",1080);healthy.loadAt(0,null,0);ready(healthy,1080);check(healthy.prepared&&healthy.errors==0&&PlaybackSources.playbackRequests.equals(Collections.singletonList("720p:0:false:false")),"public healthy720 remains minimum semantics with1080 source");check(healthy.actualQuality.equals("720p")&&healthy.videoWidth==1080,"actual decoded pixels remain visible independently of preferred floor");group("healthy initial 720p preference still accepts a 1080p-only source");

  AdaptiveActivityHarness low=fresh();low.quality="auto";low.actualQuality="auto";PlaybackSources.pixelEdges.put("auto",576);low.loadAt(0,null,34000);ready(low,576);low.video.position=49000;low.userPaused=true;low.actualSpeed=2f;low.mediaPlayer.rate=2f;low.cache.hits.add("v1:480p");low.video.fail(-1010,-1010);low.pump();
  check(PlaybackSources.calls.equals(Arrays.asList("resolve:v1:auto","recover:v1:480p")),"unsupported decoder skips same-grade retry and skips nonlower720");check(PlaybackSources.ceilings.get("480p")==575,"actual576 bounds new source strictly below576, not just a low label");check(low.actualQuality.equals("480p")&&low.cache.fetches.contains("v1:480p"),"old low-quality cache is bypassed and replaced");low.video.complete(480,854);check(low.prepared&&low.video.position==49000&&low.userPaused&&low.actualSpeed==2f,"lower stage preserves progress pause and confirmed speed");check(low.quality.equals("auto")&&PlayerOptions.saved.isEmpty(),"automatic lower does not write user preference");group("default auto descends using observed short-edge and strict dynamic ceiling");

  AdaptiveActivityHarness decoder=fresh();decoder.loadAt(0,null,18000);ready(decoder,1080);decoder.video.position=67000;decoder.userPaused=true;decoder.mediaPlayer.rate=1.25f;decoder.video.fail(1,-1004);ready(decoder,1080);check(decoder.actualQuality.equals("1080p")&&decoder.video.position==67000,"first media failure gets same-grade reconnect at current position");
  for(String q:new String[]{"720p","480p","360p"}){decoder.video.fail(1,-1004);decoder.pump();check(decoder.actualQuality.equals(q),"next error moves down once to "+q);decoder.video.complete(Integer.parseInt(q.substring(0,q.length()-1)),1280);check(decoder.prepared&&decoder.video.position==67000&&decoder.userPaused&&decoder.actualSpeed==1.25f,"state preserved at "+q);}
  int before=PlaybackSources.calls.size();decoder.video.fail(1,-1004);decoder.pump();check(decoder.errors==1&&PlaybackSources.calls.size()==before,"lowest decoder failure is terminal with no new request");check(PlaybackSources.calls.size()==5&&decoder.quality.equals("1080p"),"single logical selection consumes only one same-grade reconnect across four grades");group("media decoder failures consume one reconnect then each remaining grade once");

  AdaptiveActivityHarness prepare=fresh();prepare.quality="auto";prepare.actualQuality="auto";prepare.loadAt(0,null,0);prepare.pump();Runnable old=prepare.playbackPrepareTimeout;check(old!=null&&prepare.main.delays.get(old)==20000L,"main VideoView preparation arms20s after URI publication");old.run();prepare.pump();check(PlaybackSources.calls.equals(Arrays.asList("resolve:v1:auto","recover:v1:auto")),"prepare timeout enters same source recovery");Runnable newer=prepare.playbackPrepareTimeout;old.run();check(prepare.playbackPrepareTimeout==newer&&PlaybackSources.calls.size()==2,"old timeout cannot clear new timeout or consume another attempt");prepare.video.complete(576,1024);check(prepare.playbackPrepareTimeout==null&&!prepare.decoderPreparing&&!prepare.main.delayed.contains(newer),"prepared callback cancels main timer");group("main preparation watchdog recovers and rejects stale timer identities");

  AdaptiveActivityHarness waits=fresh();waits.quality="auto";waits.actualQuality="auto";waits.loadAt(0,null,0);waits.pump();int timeouts=0;while(waits.playbackPrepareTimeout!=null&&timeouts<10){waits.playbackPrepareTimeout.run();waits.pump();timeouts++;}check(timeouts==5&&waits.errors==1&&PlaybackSources.calls.size()==5,"prepare-timeout exhaustion has five attempts maximum");check(waits.playbackPrepareTimeout==null&&waits.bufferingTimeout==null,"terminal state clears watchdogs");group("repeated preparation watchdogs terminate at the lowest grade");

  AdaptiveActivityHarness buffer=fresh();buffer.loadAt(0,null,0);ready(buffer,1080);buffer.video.info.info(buffer.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);Runnable pending=buffer.bufferingTimeout;check(pending!=null&&buffer.main.delays.get(pending)==30000L,"active playing buffer arms30s timer");buffer.video.info.info(buffer.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_END,0);check(buffer.bufferingTimeout==null&&!buffer.main.delayed.contains(pending),"buffer-end cancels timer");int reads=PlaybackSources.calls.size();pending.run();check(PlaybackSources.calls.size()==reads,"late canceled buffering timer is inert");buffer.video.info.info(buffer.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);pending=buffer.bufferingTimeout;pending.run();buffer.pump();check(PlaybackSources.calls.size()==reads+1&&buffer.current==0,"sustained buffering re-resolves same episode");group("buffering watchdog responds only to continuous foreground buffering");

  AdaptiveActivityHarness pause=fresh();pause.loadAt(0,null,0);ready(pause,1080);pause.userPaused=true;pause.video.info.info(pause.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);check(pause.bufferingTimeout==null,"user-paused media does not schedule reconnect");pause.userPaused=false;pause.video.info.info(pause.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);Runnable suspended=pause.bufferingTimeout;pause.active=false;suspended.run();check(PlaybackSources.calls.size()==1,"background timeout never reconnects");pause.active=true;armBuffer(pause);check(pause.bufferingTimeout!=null,"resume can arm a new continuous-buffer deadline");group("pause background and resume preserve playback intent");

  AdaptiveActivityHarness stale=fresh();stale.loadAt(0,null,0);stale.pump();Runnable staleTimer=stale.playbackPrepareTimeout;VideoView.Error staleError=stale.video.error;stale.loadAt(1,null,0);stale.pump();int freshCount=PlaybackSources.calls.size();staleTimer.run();staleError.error(null,1,-1004);check(stale.current==1&&PlaybackSources.calls.size()==freshCount&&stale.errors==0,"old generation timeout and error cannot hijack next episode");check(stale.pendingMedia.isEmpty()&&stale.cache.protectedKeys.size()==1,"replacement retains only current reservation");group("stale selection callbacks cannot add work or leak media reservations");

  AdaptiveActivityHarness cancel=fresh();PlaybackSources.onResolve=()->{cancel.destroyed=true;cancel.generation++;};cancel.loadAt(0,null,0);cancel.pump();check(cancel.errors==0&&PlaybackSources.calls.size()==1&&cancel.pendingMedia.isEmpty()&&cancel.cache.protectedKeys.isEmpty(),"destroy during resolution prevents publication and retries");
  AdaptiveActivityHarness cast=fresh();cast.loadAt(0,null,0);cast.pump();Runnable castTimer=cast.playbackPrepareTimeout;cast.castWasActive=true;castTimer.run();cast.video.fail(1,-1004);check(PlaybackSources.calls.size()==1&&cast.errors==0,"active cast transition does not restart local source");group("cancel destroy and cast transitions suppress late local recovery");

  AdaptiveActivityHarness manual=fresh();manual.offline=true;manual.manualFile=Uri.parse("file:owned-manual.mp4");manual.loadAt(0,manual.manualFile.value,0);ready(manual,480);manual.video.fail(1,-1004);manual.pump();check(PlaybackSources.calls.isEmpty()&&manual.errors==1&&manual.cache.invalidations.isEmpty(),"offline local failure never requests network or invalidates local media");
  AdaptiveActivityHarness stored=fresh();stored.quality="auto";stored.actualQuality="auto";stored.manualFile=Uri.parse("file:owned-manual.mp4");stored.loadAt(0,null,0);ready(stored,480);stored.video.fail(1,-1004);stored.pump();check(stored.currentManual&&PlaybackSources.calls.isEmpty()&&stored.errors==1,"auto-selected manual download also never enters network recovery");group("offline and manually downloaded files stay local and untouched");

  AdaptiveActivityHarness replacement=fresh();replacement.currentManual=true;replacement.currentWeb=true;replacement.quality="auto";replacement.actualQuality="auto";PlaybackSources.onceFailures.put("auto",new SocketTimeoutException("temporary"));replacement.loadAt(1,null,0);replacement.pump();check(!replacement.currentManual&&replacement.errors==0&&PlaybackSources.calls.equals(Arrays.asList("resolve:v2:auto","recover:v2:auto")),"previous episode manual/web flags do not suppress new episode initial recovery");group("new logical selection resets previous source identity flags");
  AdaptiveActivityHarness retained=fresh();retained.quality="auto";retained.actualQuality="auto";retained.loadAt(0,null,35000);ready(retained,576);retained.video.fail(-1010,-1010);ready(retained,480);check(retained.automaticCeiling==575&&retained.protectedCeiling==575,"adopted lower media carries actual bound in current reservation");
  retained.cache.hits.add("v2:480p");retained.loadAt(1,null,0);ready(retained,480);check(retained.automaticCeiling==575&&PlaybackSources.playbackRequests.get(PlaybackSources.playbackRequests.size()-1).equals("480p:575:false:false"),"next episode retains session cap instead of reverting to high source");check(retained.cache.scopedReservations.containsKey("123:v2:2:480p:575")&&retained.cache.hits.contains("v2:480p"),"bounded cache namespace does not read or delete legacy unbounded file");
  Bundle saved=new Bundle();retained.video.position=58000;retained.userPaused=true;retained.savePlaybackState(saved);check(saved.getInt("automaticCeiling",0)==575&&restoredCeiling(saved)==575,"rotation bundle preserves dynamic source ceiling");
  AdaptiveActivityHarness rotated=fresh();rotated.quality="auto";rotated.actualQuality=saved.getString("actualQuality","auto");rotated.automaticCeiling=restoredCeiling(saved);rotated.loadAt(1,null,saved.getInt("position",0),true);ready(rotated,480);check(rotated.actualQuality.equals("480p")&&rotated.automaticCeiling==575&&rotated.video.position==58000&&rotated.userPaused,"restored internal low grade cap position and pause survive actual load");rotated.releaseCurrent();check(rotated.cache.scopedReservations.isEmpty(),"current media releases exact bounded reservation");
  saved.putInt("automaticCeiling",-1);check(restoredCeiling(saved)==0,"negative restored cap rejected");saved.putInt("automaticCeiling",20000);check(restoredCeiling(saved)==0,"unbounded restored cap rejected");group("next episode rotation and bounded cache ownership retain strict session ceiling");

  AdaptiveActivityHarness prefetch=fresh();prefetch.actualQuality="480p";prefetch.automaticCeiling=539;prefetch.loadAt(0,null,0);ready(prefetch,480);prefetch.cache.hits.add("v2:480p");prefetch.autoplay=true;PlaybackSources.calls.clear();prefetch.schedulePrefetch(prefetch.generation);prefetch.pump();check(PlaybackSources.calls.equals(Collections.singletonList("resolve:v2:480p"))&&PlaybackSources.playbackRequests.get(PlaybackSources.playbackRequests.size()-1).equals("480p:539:false:false"),"prefetch resolves exact inherited quality ceiling and ignores legacy cache");check(prefetch.cache.backgroundFetches.equals(Collections.singletonList("v2:480p"))&&prefetch.cache.scopedFetches.contains("123:v2:2:480p:539"),"background transfer uses inherited bounded namespace");PlaybackSources.Plan captured=prefetch.cache.fetchedPlans.get(prefetch.cache.fetchedPlans.size()-1);check(captured.playbackCeiling==539,"prefetch passes captured immutable plan instead of global URL lookup");
  AdaptiveActivityHarness obsolete=fresh();obsolete.actualQuality="480p";obsolete.automaticCeiling=575;obsolete.loadAt(0,null,0);ready(obsolete,480);obsolete.autoplay=true;PlaybackSources.onResolve=()->obsolete.automaticCeiling=539;obsolete.schedulePrefetch(obsolete.generation);obsolete.pump();check(obsolete.cache.backgroundFetches.isEmpty()&&obsolete.caching.isEmpty(),"same-generation ceiling change discards obsolete prefetch result");group("prefetch captures immutable plan ceiling and rejects stale contract publication");

  AdaptiveActivityHarness override=fresh();override.quality="auto";override.actualQuality="480p";override.automaticCeiling=539;override.loadAt(0,null,0);ready(override,480);override.switchQuality("720p");override.pump();check(mediaCeiling(override.qualitySwitch.media)==0,"explicit public quality choice uses normal minimum semantics");override.qualitySwitch.view.complete(1080,1920);check(override.prepared&&override.quality.equals("720p")&&override.actualQuality.equals("720p")&&override.automaticCeiling==0&&PlayerOptions.saved.equals(Collections.singletonList("720p")),"successful explicit user switch clears automatic descent bound and commits chosen preference");group("explicit successful user override resets only the automatic session bound");

  AdaptiveActivityHarness pixels=fresh();pixels.quality="auto";pixels.actualQuality="auto";pixels.loadAt(0,null,0);ready(pixels,576);pixels.video.fail(-1010,-1010);pixels.pump();pixels.video.complete(800,1400);pixels.pump();check(!pixels.prepared&&pixels.actualQuality.equals("360p")&&PlaybackSources.playbackRequests.contains("360p:479:true:false"),"a mislabeled low source with oversized decoded pixels is rejected, not called successful lower playback");pixels.video.complete(360,640);check(pixels.prepared&&pixels.videoWidth==360&&pixels.quality.equals("auto"),"only actual in-bound decoded low media is adopted");group("decoded pixels enforce upper ceiling even if source metadata is wrong");

  AdaptiveActivityHarness choosing=fresh();choosing.loadAt(0,null,0);ready(choosing,1080);choosing.video.info.info(choosing.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);Runnable priorBuffer=choosing.bufferingTimeout;int choiceReads=PlaybackSources.calls.size();choosing.switchQuality("720p");check(choosing.bufferingTimeout==null&&!choosing.main.delayed.contains(priorBuffer),"explicit quality candidate cancels old playback-buffer timer");priorBuffer.run();choosing.pump();check(PlaybackSources.calls.size()==choiceReads+1&&choosing.qualitySwitch!=null,"canceled old timer cannot append a main-player recovery during candidate work");choosing.qualitySwitch.view.complete(1080,1920);check(choosing.qualitySwitch==null&&choosing.playbackPrepareTimeout==null&&choosing.bufferingTimeout==null,"successful candidate leaves no main watchdog behind");group("quality candidate hand-off cancels unrelated main playback watchdogs");
  AdaptiveActivityHarness intent=fresh();intent.quality="auto";intent.actualQuality="480p";intent.automaticCeiling=539;intent.loadAt(1,"https://fixture.invalid/legacy-1080.mp4",0);intent.pump();check(PlaybackSources.playbackRequests.equals(Collections.singletonList("480p:539:false:false"))&&intent.cache.fetchedPlans.get(0).playbackCeiling==539&&intent.protectedCeiling==539,"restored bounded playback never adopts unbounded legacy Intent URL/Plan into mismatched cache namespace");group("bounded restored Intent resolves a matching immutable plan instead of reusing legacy URL");
  // Issue #22 regression: MEDIA_INFO_VIDEO_NOT_PLAYING (805) triggers auto soft/Media3 fallback + session stickiness, lowers/surfaces error in hw mode, ignores background/listen, and rejects broken quality candidates.
  AdaptiveActivityHarness blackAuto=fresh();blackAuto.mockDecoderMode="auto";blackAuto.allowSoftLaunch=true;blackAuto.loadAt(0,null,0);ready(blackAuto,1080);blackAuto.video.position=1200;
  VideoView.Info blackInfo=blackAuto.video.info;
  blackInfo.info(blackAuto.mediaPlayer,805,Integer.MIN_VALUE);
  check(blackAuto.softLaunchCalls==1&&blackAuto.softActive&&blackAuto.sessionSoftFallback&&blackAuto.lastGoodPosition==1200&&blackAuto.video.info==null&&blackAuto.errors==0,"805 in auto mode hands off immediately to soft/Media3 decode and marks session fallback");
  blackInfo.info(blackAuto.mediaPlayer,805,Integer.MIN_VALUE);
  check(blackAuto.softLaunchCalls==1,"duplicate 805 cannot re-trigger soft fallback");
  Uri ep1Uri=blackAuto.video.uri;
  blackAuto.loadAt(1,null,0);blackAuto.pump();
  check(blackAuto.softLaunchCalls==2&&blackAuto.softActive&&blackAuto.video.uri==ep1Uri,"subsequent episode in same auto session goes directly to soft/Media3 without VideoView black screen");
  AdaptiveActivityHarness blackBg=fresh();blackBg.mockDecoderMode="auto";blackBg.allowSoftLaunch=true;blackBg.loadAt(0,null,0);ready(blackBg,1080);
  blackBg.active=false;blackBg.video.info.info(blackBg.mediaPlayer,805,Integer.MIN_VALUE);
  check(blackBg.softLaunchCalls==0&&blackBg.errors==0,"805 while inactive/background never triggers fallback");
  blackBg.active=true;blackBg.listenMode=true;blackBg.video.info.info(blackBg.mediaPlayer,805,Integer.MIN_VALUE);
  check(blackBg.softLaunchCalls==0&&blackBg.errors==0,"805 during audio listen mode never triggers fallback");
  AdaptiveActivityHarness blackHw=fresh();blackHw.mockDecoderMode="hw";blackHw.allowSoftLaunch=true;blackHw.loadAt(0,null,0);ready(blackHw,1080);
  blackHw.video.info.info(blackHw.mediaPlayer,805,Integer.MIN_VALUE);blackHw.pump();
  check(blackHw.softLaunchCalls==0&&blackHw.actualQuality.equals("720p")&&!blackHw.sessionSoftFallback,"805 in explicit hw mode respects hw preference and lowers quality instead of silent black screen");
  AdaptiveActivityHarness blackSwitch=fresh();blackSwitch.quality="720p";blackSwitch.actualQuality="720p";blackSwitch.loadAt(0,null,0);ready(blackSwitch,720);
  blackSwitch.switchQuality("1080p");blackSwitch.pump();
  VideoView cand=blackSwitch.qualitySwitch.view;
  check(cand!=null&&cand.info!=null,"quality switch candidate attaches info listener");
  cand.info.info(new MediaPlayer(),805,Integer.MIN_VALUE);blackSwitch.pump();
  check(blackSwitch.qualitySwitch==null||blackSwitch.qualitySwitch.view!=cand,"805 on quality switch candidate rejects broken candidate instead of promoting black screen");
  group("MEDIA_INFO_VIDEO_NOT_PLAYING (805) recovers black-screen audio-only playback across auto, hw, background and quality switch");
  // Issue #38 regression: prepare/buffer timeouts and errors detach stuck NuPlayer before recovery,
  // and legacy Android 6.0 HW-capable TVs lower 1080p -> 720p before falling back to CPU software decode.
  AdaptiveActivityHarness detachPrep=fresh();detachPrep.quality="auto";detachPrep.actualQuality="auto";detachPrep.loadAt(0,null,0);detachPrep.pump();
  int detBefore=detachPrep.detachStuckCalls;
  detachPrep.playbackPrepareTimeout.run();detachPrep.pump();
  check(detachPrep.detachStuckCalls==detBefore+1,"20s prepare timeout detaches stuck NuPlayer before recovery");
  detachPrep.video.complete(720,1280);
  detachPrep.video.info.info(detachPrep.mediaPlayer,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);
  int detBuf=detachPrep.detachStuckCalls;
  detachPrep.bufferingTimeout.run();detachPrep.pump();
  check(detachPrep.detachStuckCalls==detBuf+1,"30s buffering timeout detaches stuck NuPlayer before recovery");
  AdaptiveActivityHarness lowerFirst=fresh();lowerFirst.quality="auto";lowerFirst.actualQuality="auto";lowerFirst.mockDecoderMode="auto";lowerFirst.allowSoftLaunch=true;lowerFirst.lowerBeforeCpuSoft=true;
  lowerFirst.loadAt(0,null,0);ready(lowerFirst,1080);
  int detErr=lowerFirst.detachStuckCalls;
  lowerFirst.video.fail(-38,-38);lowerFirst.pump();
  check(lowerFirst.detachStuckCalls==detErr+1&&lowerFirst.softLaunchCalls==0&&lowerFirst.actualQuality.equals("720p"),"Android 6.0 HW-HEVC TV lowers 1080p -> 720p on -38 error before falling back to CPU soft decode");
  lowerFirst.video.complete(720,1282);
  lowerFirst.lowerBeforeCpuSoft=false;
  lowerFirst.video.info.info(lowerFirst.mediaPlayer,805,Integer.MIN_VALUE);
  check(lowerFirst.softLaunchCalls==1&&lowerFirst.softActive&&lowerFirst.sessionSoftFallback,"720p 805 still hands off to soft decode when lowering no longer applies");
  group("Issue #38 watchdogs and errors detach stuck NuPlayer and lower 1080p before CPU soft decode");
  // Issue #39 regression: media3_gl launches soft/Media3 layer directly, and SpeedUnsupportedException
  // marks systemSpeedUnsupported once without spamming repeated toasts on subsequent episodes.
  AdaptiveActivityHarness m3gl=fresh();m3gl.mockDecoderMode="media3_gl";m3gl.allowSoftLaunch=true;
  m3gl.loadAt(0,null,0);m3gl.pump();
  check(m3gl.softLaunchCalls==1&&m3gl.softActive,"media3_gl decoder mode launches Media3 TextureView layer directly");
  // Issue #40 regression: tvNative Android 5–7 auto mode launches Media3 directly without VideoView,
  // and a single-episode last-resort libVLC fallback does NOT poison subsequent episodes.
  AdaptiveActivityHarness tvAutoM3=fresh();tvAutoM3.mockDecoderMode="auto";tvAutoM3.allowSoftLaunch=true;tvAutoM3.directAutoMedia3=true;
  tvAutoM3.loadAt(0,null,0);tvAutoM3.pump();
  check(tvAutoM3.softLaunchCalls==1&&tvAutoM3.softActive&&tvAutoM3.video.uri==null,"tvNative legacy auto mode launches Media3 directly without touching VideoView");
  tvAutoM3.episodeVlcFallback=true;
  tvAutoM3.loadAt(1,null,0);tvAutoM3.pump();
  check(tvAutoM3.softLaunchCalls==2&&tvAutoM3.softActive&&!tvAutoM3.episodeVlcFallback,"next episode clears per-episode libVLC fallback flag and returns to Media3");
  // Cached episode infers sourceShortEdge from ceiling/quality even when media.plan == null
  AdaptiveActivityHarness cachedEdge=fresh();cachedEdge.quality="1080p";cachedEdge.actualQuality="1080p";cachedEdge.cache.hits.add("v1:1080p");
  cachedEdge.loadAt(0,null,0);cachedEdge.pump();
  check(cachedEdge.sourceShortEdge==1080,"cached 1080p episode populates sourceShortEdge even with null plan");
  AdaptiveActivityHarness spd=fresh();spd.requestedSpeed=1.5f;PlayerOptions.speedUnsupported=true;
  try {
   spd.loadAt(0,null,0);ready(spd,1080);
   check(spd.systemSpeedUnsupported&&Toast.messages.size()==1&&Toast.messages.get(0).contains("不支持倍速"),"first episode records systemSpeedUnsupported and toasts once");
   spd.loadAt(1,null,0);ready(spd,1080);
   check(spd.systemSpeedUnsupported&&Toast.messages.size()==1,"subsequent episode skips repeated speed failure toast");
  } finally { PlayerOptions.speedUnsupported=false; }
  group("Issue #39 media3_gl launch and single-notice system speed-unsupported guard");
  System.out.println("PLAYBACK_FAILURE_ACTIVITY_OK groups="+groups+" checks="+checks+" actualMethods=true boundedFreshAndGrades=true watchdog20s30s=true statePreserved=true manualUntouched=true networkRequests=0");
 }
}
