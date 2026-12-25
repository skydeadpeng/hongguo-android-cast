#!/usr/bin/env python3
"""Extract complete production methods. Doubles implement only Android/cache/transport boundaries."""
from pathlib import Path
import re,sys
source=Path(sys.argv[1]).read_text()
def blocks(pattern):
    results=[]
    for m in re.finditer(pattern,source,re.M):
        start=m.start();i=source.index('{',m.start());depth=0;quote=None;escaped=False;comment=None
        while i<len(source):
            ch=source[i];pair=source[i:i+2]
            if comment=='line':
                if ch=='\n':comment=None
            elif comment=='block':
                if pair=='*/':comment=None;i+=1
            elif quote:
                if escaped:escaped=False
                elif ch=='\\':escaped=True
                elif ch==quote:quote=None
            elif pair=='//':comment='line';i+=1
            elif pair=='/*':comment='block';i+=1
            elif ch in ('"',"'"):quote=ch
            elif ch=='{':depth+=1
            elif ch=='}':
                depth-=1
                if depth==0:
                    results.append(source[start:i+1].replace('private ',''));break
            i+=1
    return results
modern='AdaptiveQuality.prepare(' in source
playlist='PlaybackPlaylist.' in source
names=['selectEpisode']
if modern:
    names+=['releaseCurrent','reserveMedia','releasePrepared','discardPendingMedia','adoptMedia','prepareMedia','stageProgress','loadAt','loadAtInternal','attachPreparedListener','bindPlayback','recoverMedia','lowerCurrentMedia','validSwitch','releaseSwitch','cancelQualitySwitch','failQualitySwitch','selectQuality','switchQuality','resolveQualitySwitch','prepareQualitySwitch','validCandidate','lowerQualitySwitch','finishQualitySwitch','schedulePrefetch','renderStatus','qualityLabel']
for extra in ['resetDownloadMarks','reportDownloadProgress','stageCeiling','prepareStage','resolveRetry','logRefetch','cancelPlaybackWatchdogs','validPlaybackCallback','armPreparationTimeout','updateBufferingWatchdog','observedShortEdge','failCurrentMedia','handleVideoNotPlaying','restoreAutomaticCeiling','cacheEpisode','isVideoForeground','canPrewarmVideoView','armPrewarmRenderWatchdog','retireOldVideo','cancelPrewarm','clearQueuedSoftNext','advanceQueuedSoftNext','maybePrepareNextTransition','scheduleSecondLookahead','startPrewarm','promotePrewarm']:
    if re.search(r'\b'+extra+r'\(',source): names.append(extra)
if playlist: names+=['owner','mediaKey','closeLocalWindow','pruneReleasedWindow','saveProgress','restoreSelection','savePlaybackState']
if 'void recordProgress(' in source: names+=['recordProgress','watchProgressSeeks']
methods=[]
for name in names:
    found=blocks(r'^    (?:private|public|protected) (?:synchronized )?(?:static )?[^\n{]*\b'+re.escape(name)+r'\([^;\n]*\)(?: throws [^\n{]+)?\s*\{')
    if not found:raise SystemExit('MISSING_ACTUAL_ACTIVITY_METHOD '+name)
    methods.extend(method.replace('android.util.Log.w(', 'PlayerLog.w(') for method in found)
nested=[]
for name in (['RecoveryBudget','PreparedMedia','QualitySwitch'] if modern else [])+(['RetryLookupFailure'] if 'class RetryLookupFailure' in source else [])+(['PrewarmJob'] if 'class PrewarmJob' in source else []):
    found=blocks(r'^    (?:private )?static (?:final )?class '+name+r'(?: extends [\w.]+)?\s*\{')
    if not found:raise SystemExit('MISSING_ACTUAL_ACTIVITY_CLASS '+name)
    nested+=found
header='''package io.github.jackotom.hongguo.android;
import java.io.*;import java.util.*;import java.util.concurrent.*;import org.json.*;
final class AdaptiveActivityHarness {
 final MainLoop main=new MainLoop();final Worker resolver=new Worker(),cacheWorker=new Worker();Future<?> resolution;
 RETRY_FIELDS
 final Set<String> caching=new HashSet<>();final PlaybackCache cache=new PlaybackCache();final LibraryStore store=new LibraryStore();
 VideoView video=new VideoView(this);FrameLayout playerRoot=new FrameLayout();MediaPlayer mediaPlayer;
 String quality="1080p",actualQuality="1080p",protectedQuality="auto",currentKind="fixture",lastMediaError;float requestedSpeed=1,actualSpeed=1;boolean systemSpeedUnsupported;
 final Label title=new Label(),status=new Label(),time=new Label();final SeekBar seek=new SeekBar();
 JSONObject series,episode,queueSeries,protectedEpisode;String protectedSeriesId="",queueIdentity="";PlaybackCache.QueueWindow localWindow,protectedWindow;boolean cleanup=true;final List<JSONObject>queue=new ArrayList<>();int current,generation=7,resumeAt,lastGoodPosition,qualitySerial,videoWidth,videoHeight,sourceShortEdge,automaticCeiling,protectedCeiling;Runnable playbackPrepareTimeout,bufferingTimeout;boolean decoderPreparing;
 boolean destroyed,offline,autoplay,prepared,completed,userPaused,active=true,started=true,inPipMode,enteringPip,protectedCurrent,currentManual,currentCache,currentWeb,buffering,castWasActive;
 String pendingPipErrorMessage;
 boolean quietEpisodeSwitch,silentEpisodeTransition,suppressActivityBarsOnSoftSwitch,screenLocked,dragging,touchingControls;int hudDialogs,showControlsCalls,quietHudCalls;
 long lastProgressSavedAt,downloadMarkNano,downloadMarkBytes,lastKnownDuration;
 int pendingSeekTarget=-1,externalModuleVariant=-1,externalHlsVariant=-1,externalPreferredHlsHeight;
 boolean externalSource,softActive,sessionSoftFallback,episodeVlcFallback,listenMode,audioOnlyActive;Object softLayer;PreparedMedia adoptedMedia;SourcePlaybackSessions.Session activeExternalSession;
 static final int MEDIA_INFO_VIDEO_NOT_PLAYING=805;
 String mockDecoderMode="hw";boolean allowSoftLaunch,lowerBeforeCpuSoft,directAutoMedia3;int softLaunchCalls,detachStuckCalls,baseVideoVisibilityChanges;boolean baseVideoVisible=true;
 void setBaseVideoVisible(boolean visible){baseVideoVisible=visible;baseVideoVisibilityChanges++;}
 void detachStuckNuPlayer(VideoView v,MediaPlayer p){detachStuckCalls++;}
 boolean prefersDirectSoftDecoder(String mode){return "sw".equals(mode)||SoftDecoder.isMedia3Mode(mode)||(directAutoMedia3&&"auto".equals(mode));}
 boolean shouldLowerBeforeCpuSoftDecode(){return lowerBeforeCpuSoft;}
 float audioDuckScale=1.0f;
 static final class BackgroundAudioPolicy{static final float VOLUME_FULL=1.0f;}
 static final class PlayerPipHelper{static boolean isVideoPlaybackForeground(boolean r,boolean s,boolean p,boolean e){return r||(s&&(p||e));}static void updateAspectRatio(Object a,int w,int h){}}
 void stopAudioOnlyPlayer(){}
 boolean launchBackgroundAudioIfNeeded(int token,JSONObject targetSeries,JSONObject target,PreparedMedia media,String playedQuality){return false;}
 int audioOnlyPosition(){return lastGoodPosition;}
 long audioOnlyDuration(){return lastKnownDuration;}
 final SleepTimerStub sleepTimer=new SleepTimerStub();
 static final class SleepTimerStub{boolean consumeEndOfEpisode(){return false;}boolean isEndOfEpisode(){return false;}}
 PrewarmJob prewarm;VideoView retiringVideo;Runnable retireVideoTask,prewarmRenderWatchdog;
 boolean prewarmDisabled,deviceEmitsRenderStart,promotedAwaitingRenderStart;long currentPreparedAtMs;
 volatile boolean prewarmLookupBusy;
 PreparedMedia queuedSoftMedia;int queuedSoftIndex=-1;String queuedSoftVid;int lookaheadStartedGen=-1;
 VideoView newPrewarmVideoView(){return new VideoView(this);}
 String decoderMode(){return mockDecoderMode;}boolean launchSoftDecoder(int token,PreparedMedia media){if(!allowSoftLaunch)return false;softLaunchCalls++;softActive=true;return true;}
 void applyAspectRatio(){}void updateSleepButton(){}void selectExternalQuality(){}String externalQualitySummary(){return "";}
 long safeDuration(){int d=video==null?0:video.getDuration();return d>0?d:lastKnownDuration;}
 int safeCurrentPosition(){int p=video==null?0:video.getCurrentPosition();return p>=0?p:lastGoodPosition;}
 void persistProgress(JSONObject s,JSONObject e,long pos,long dur,boolean flush){store.history(s,e,pos,dur);saves++;}
 void flushProgress(){saveProgress();}
 int loads,loadedAt,loadedPosition,errors,updates,saves,prunes;Uri manualFile;AlertDialog dialog;
 // Danmaku is an independent display boundary, certified by DanmakuControllerTest.
 DanmakuLayer danmaku;static final class DanmakuLayer{void suspend(){}}
 NESTED
 MODERN_FIELD
 AdaptiveActivityHarness()throws Exception{series=new JSONObject().put("seriesId","123").put("title","fixture");for(int i=1;i<=3;i++)queue.add(new JSONObject().put("vid","v"+i).put("index",i));episode=queue.get(0);MODERN_INIT}
 // DLNA is an external boundary here: this existing harness certifies only
 // local playback. Dedicated DlnaUi tests execute the real cast methods.
 boolean casting(){return false;}boolean castCommand(String command,long value){return false;}
 boolean renderCastControls(){return false;}void detachCast(){}
 boolean singleDecoderMode;boolean singleDecoderSwitch(){return singleDecoderMode;}
 void setVideoUri(VideoView v,Uri u,Map<String,String> h){v.setVideoURI(u,h);}
 boolean isInPipMode(){return inPipMode;}
 void showPlayerDialog(AlertDialog d){dialog=d;}void showControls(){silentEpisodeTransition=false;suppressActivityBarsOnSoftSwitch=false;showControlsCalls++;}void hideControlsQuietly(){quietHudCalls++;}void showControlsUnlessQuiet(){if(!silentEpisodeTransition&&!suppressActivityBarsOnSoftSwitch)showControls();}void updateControlsState(){}void installVideoTouch(VideoView v){}
 void updateButtons(){updates++;}void pruneCache(){prunes++;}void saveProgress(){saves++;}
 Uri downloaded(JSONObject e){return manualFile;}void playbackError(int token,String message){if(token==generation&&!destroyed){errors++;status.setText(message);}}
 Intent getIntent(){return new Intent();}static class Intent{String getStringExtra(String name){return null;}}
 void pump(){for(int i=0;i<8;i++){resolver.flush();main.flush();cacheWorker.flush();main.flush();}}
 BASELINE_LOAD
 METHODS
}
'''
if playlist: header=header.replace('void saveProgress(){saves++;}','')
header=header.replace('NESTED','\n'.join(nested))
retry=re.search(r'^    private static final ExecutorService RETRY_LOOKUP = .*?; \}\);\n    private static final long RETRY_LOOKUP_TIMEOUT_MS = \d[\d_]*L;',source,re.M|re.S)
header=header.replace('RETRY_FIELDS',retry[0].replace('private static final long RETRY_LOOKUP_TIMEOUT_MS', 'static long RETRY_LOOKUP_TIMEOUT_MS') if retry else 'static long RETRY_LOOKUP_TIMEOUT_MS = 30_000L;')
header=header.replace('MODERN_FIELD','final Set<PreparedMedia> pendingMedia=new HashSet<>();QualitySwitch qualitySwitch;final RecoveryBudget recoveryBudget=new RecoveryBudget();' if modern else '')
header=header.replace('MODERN_INIT','recoveryBudget.reset(generation);' if modern else '')
header=header.replace('BASELINE_LOAD','' if modern else 'void loadAt(int index,String url,int position){loads++;loadedAt=index;loadedPosition=position;}')
header=header.replace('METHODS','\n'.join(methods))
Path(sys.argv[2]).write_text(header)
print('ADAPTIVE_ACTIVITY_BINDING actualMethods=true modern='+str(modern).lower()+' methods='+str(len(methods))+' source='+sys.argv[1])
