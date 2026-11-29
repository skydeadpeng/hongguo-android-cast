package io.github.jackotom.hongguo.android;

public final class MobileLayoutTest {
    private static int assertions;
    private static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    private static void eq(int expected,int actual,String message){check(expected==actual,message+" expected="+expected+" actual="+actual);}
    private static void allActionsReachable(PlayerLayoutHarness player, String context) {
        int index=0;
        for(View raw:player.phoneActions.children){
            LinearLayout row=(LinearLayout)raw;
            check(row.children.size()>=1&&row.children.size()<=6,context+" bounded nonempty action rows");
            for(View item:row.children){check(index<player.episodeActions.length&&item==player.episodeActions[index],context+" action order/identity "+index);index++;}
        }
        eq(player.episodeActions.length,index,context+" every action stays reachable exactly once");
    }
    private static void allOptionsReachable(PlayerLayoutHarness player, String context) {
        java.util.List<View> found=new java.util.ArrayList<>();
        for(View raw:player.phoneOptions.children){
            if(raw instanceof LinearLayout) found.addAll(((LinearLayout)raw).children);
            else found.add(raw);
        }
        eq(3,found.size(),context+" all three option chips reachable");
        check(found.get(0)==player.qualityButton&&found.get(1)==player.speedButton&&found.get(2)==player.danmakuButton,context+" option order preserved");
    }
    public static void main(String[] args){
        BuildConfig.IS_TV=false;
        MainLayoutHarness main=new MainLayoutHarness();
        main.applyWebInsets(main.webContainer,12,24,18,24,320);
        eq(320,main.webContainer.bottom,"real MainActivity IME consumes max, not ignored or added");
        main.applyWebInsets(main.webContainer,12,24,18,24,0);
        eq(24,main.webContainer.bottom,"keyboard closing restores system bottom");
        main.applyWebInsets(main.webContainer,12,24,18,24,12);
        eq(24,main.webContainer.bottom,"smaller IME does not remove navigation protection");
        eq(12,main.webContainer.left,"cutout left preserved");eq(18,main.webContainer.right,"cutout right preserved");
        main.onConfigurationChanged(new Configuration(1.2f));eq(1,main.webContainer.insetRequests,"main rotation re-requests insets");eq(0,main.mediaReloads,"main rotation does not reload WebView");
        BuildConfig.IS_TV=true;main.applyWebInsets(main.webContainer,12,24,18,24,320);eq(24,main.webContainer.bottom,"TV retains old system-only inset");
        main.onConfigurationChanged(new Configuration());eq(1,main.webContainer.insetRequests,"TV does not take phone rotation path");
        BuildConfig.IS_TV=false;
        MobileLayoutPolicy.Layout portrait=MobileLayoutPolicy.phone(360,800,1);
        eq(6,portrait.columns,"portrait compact single action row");eq(3,portrait.optionColumns,"normal options single three-chip row");
        check(portrait.buttonHeight>=32&&portrait.buttonHeight<=40,"compact portrait action height");
        check(portrait.optionHeight>=26&&portrait.optionHeight<=34,"compact portrait chip height");
        MobileLayoutPolicy.Layout narrow=MobileLayoutPolicy.phone(320,640,1);
        eq(3,narrow.columns,"narrow portrait wraps cleanly into balanced 3+3");
        MobileLayoutPolicy.Layout landscape=MobileLayoutPolicy.phone(740,330,1);
        eq(6,landscape.columns,"short landscape compact single six-action row");check(landscape.compact,"landscape compact");
        check(MobileLayoutPolicy.phone(360,640,2).optionColumns==1,"large-font options stack");
        for(int width:new int[]{240,280,320,360,411,480,600,740,960})for(int height:new int[]{220,280,330,420,640,800,1000})for(float scale:new float[]{.8f,1,1.3f,1.5f,2,2.5f,3}){
            MobileLayoutPolicy.Layout layout=MobileLayoutPolicy.phone(width,height,scale);
            check(layout.columns>=1&&layout.columns<=6,"bounded columns");check(layout.buttonHeight>=32,"minimum compact action height");check(layout.optionHeight>=26,"minimum compact chip height");
            int control=layout.controlsHeight(height,700,80);check(control>=48,"scroll window remains tappable");
            check(control+80+48<=height||height<176,"controls leave Back bar and video strip");
        }
        PlayerLayoutHarness player=new PlayerLayoutHarness();player.applyPhoneLayout();
        eq(1,player.phoneActions.children.size(),"actual production portrait actions fit in one compact row");
        int actionCount=player.phoneHasCast?6:5;
        eq(actionCount,player.episodeActions.length,"phone action fixture follows production cast affordance");
        eq(actionCount,((LinearLayout)player.phoneActions.children.get(0)).children.size(),"actual single row holds all actions");
        if(player.phoneHasCast)check(player.episodeActions[5].text.equals("投屏"),"phone sixth action is casting");
        allActionsReachable(player,"portrait");
        eq(1,player.phoneOptions.children.size(),"phone fits quality, speed and danmaku into one compact chip row");
        LinearLayout mediaOptions=(LinearLayout)player.phoneOptions.children.get(0);
        eq(3,mediaOptions.children.size(),"all three option chips share one compact row");
        allOptionsReachable(player,"portrait");
        for(Button b:player.episodeActions){check(b.minimumHeight>=32&&b.minimumHeight<=40,"compact portrait action height");check(b.params.height==-2,"action grows for font rather than fixed clipping");}
        check(player.back.minimumHeight>=32&&player.back.params.width>=48,"Back has compact tappable pill");
        Object originalVideo=player.video;player.episodeActions[2].requestFocus();
        player.playerRoot.width=740;player.playerRoot.height=330;
        player.onConfigurationChanged(new Configuration());
        eq(1,player.phoneActions.children.size(),"actual rotation keeps single compact action row");
        eq(actionCount,((LinearLayout)player.phoneActions.children.get(0)).children.size(),"all actions stay in compact landscape row");
        allActionsReachable(player,"short landscape with cast action");
        allOptionsReachable(player,"short landscape options");
        check(player.playerRoot.findFocus()==player.episodeActions[2],"focused existing button preserved during reparent");
        check(player.video==originalVideo&&player.mediaReloads==0&&player.generation==9&&player.position==47000,"rotation retains video object/generation/position without reload");
        check(player.userPaused&&player.autoplay&&player.requestedSpeed==1.5f&&player.quality.equals("1080p")&&player.actualQuality.equals("720p"),"rotation retains pause, speed, queue and fallback stage");
        eq(1,player.playerRoot.insetRequests,"player rotation re-requests safe area");
        player.setPhoneSafeArea(36,0,18,24);
        eq(36,player.bottom.left,"bottom cutout left");eq(18,player.bottom.right,"bottom cutout right");eq(24,player.bottom.bottom,"bottom nav protection");eq(46,player.top.left,"top padding plus left safe area");
        player.playerRoot.width=320;player.playerRoot.height=420;player.onConfigurationChanged(new Configuration(2.5f));
        eq(LinearLayout.VERTICAL,player.phoneOptions.orientation,"actual large-font options stack");
        eq(3,player.phoneOptions.children.size(),"actual large-font options stack into three rows");
        check(player.phoneContent.getMeasuredHeight()>player.phoneScroller.params.height,"oversized production controls scroll instead of covering heading");
        check(player.phoneScroller.params.height+player.top.getMeasuredHeight()+24<=player.playerRoot.height,"actual bounded controls and Back remain disjoint");
        for(Button b:player.episodeActions)check(b.minimumHeight>=73&&b.maxLines==2,"large font gets growing wrapped touch controls");
        allActionsReachable(player,"short screen large font");
        allOptionsReachable(player,"short screen large font options");
        PlayerLayoutHarness highDensity=new PlayerLayoutHarness();highDensity.resources.metrics.density=2.75f;
        highDensity.playerRoot.width=990;highDensity.playerRoot.height=2200;highDensity.applyPhoneLayout();
        eq(1,highDensity.phoneActions.children.size(),"fractional-density phone keeps compact dp columns");
        check(highDensity.back.minimumHeight>=94,"fractional-density Back target >=34dp");
        allActionsReachable(highDensity,"fractional density");
        allOptionsReachable(highDensity,"fractional density options");
        check(highDensity.phoneScroller.params.height+highDensity.top.getMeasuredHeight()<=highDensity.playerRoot.height,"fractional-density controls fit viewport");
        int rows=player.phoneActions.children.size(),requests=player.playerRoot.insetRequests;
        BuildConfig.IS_TV=true;player.playerRoot.width=1920;player.onConfigurationChanged(new Configuration(1));
        eq(rows,player.phoneActions.children.size(),"TV never adopts phone reflow");eq(requests,player.playerRoot.insetRequests,"TV does not enter phone safe-area path");
        PlayerLayoutHarness television=new PlayerLayoutHarness();
        eq(5,television.episodeActions.length,"TV keeps exactly five original controls, no casting affordance");
        for(Button action:television.episodeActions)check(!action.text.equals("投屏"),"TV has no phone cast action");
        System.out.println("MOBILE_LAYOUT_OK assertions="+assertions+" policy=real activityMethods=real views=geometry_doubles SDK35=compiled networkRequests=0 emulator=not_used");
    }
}
