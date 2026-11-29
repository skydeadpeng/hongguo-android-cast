package io.github.jackotom.hongguo.android;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Offline contract for the near-seven-day new-release catalog. */
public final class NewReleaseCatalogTest {
    static int groups,checks;
    interface Checked {void run()throws Exception;}
    static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    static void group(String name,Checked test)throws Exception{test.run();groups++;System.out.println("PASS "+name);}
    static JSONObject ok(JSONObject data)throws JSONException{return new JSONObject().put("code",0).put("data",data);}
    static JSONObject row(String id,String title,String tagText,String subtitle,boolean today)throws JSONException{
        JSONObject item=new JSONObject().put("series_id",id).put("title",title).put("episode_cnt",12)
            .put("video_desc"," 简介 ").put("cover","https://cdn.example.net/"+id+".jpg");
        if(tagText!=null)item.put("tag_info",new JSONObject().put("text",tagText));
        JSONArray subs=new JSONArray();subs.put(new JSONObject().put("content",today?"今日上新":subtitle==null?"爱情":subtitle));
        item.put("sub_title_list",subs);return item;
    }
    static JSONObject page(Object... rows)throws JSONException{
        JSONArray list=new JSONArray();for(Object item:rows)list.put(item);
        return ok(new JSONObject().put("video_data",list).put("has_more",false).put("next_offset",0).put("session_id","s1"));
    }
    static final class Replies implements OfficialApiClient.Cloud {
        final Queue<Object> replies=new ArrayDeque<>();final AtomicInteger posts=new AtomicInteger();
        final java.util.List<String> bodies=new java.util.ArrayList<>();
        final java.util.List<String> queries=new java.util.ArrayList<>();
        String lastPath=null,lastMethod=null;
        public JSONObject call(String path,String method,JSONObject query,JSONObject body)throws Exception{
            posts.incrementAndGet();lastPath=path;lastMethod=method;
            queries.add(query==null?"":query.toString());
            bodies.add(body==null?"":body.toString());
            Object next=replies.isEmpty()?page():replies.remove();
            if(next instanceof Exception)throw(Exception)next;
            return(JSONObject)next;
        }
    }
    public static void main(String[]args)throws Exception{
        group("the catalog posts the online-time seven-day body to the fixed endpoint",()->{
            Replies replies=new Replies();replies.replies.add(page(row("7702453391682702360","合成新剧",null,null,true)));
            try(OfficialApiClient client=new OfficialApiClient(replies)){NewReleaseCatalog.fetch(client,1,System.nanoTime()+1_000_000_000L);}
            check(replies.posts.get()==2,"one request per genre");
            check("/reading/distribution/category/landpage/v/".equals(replies.lastPath),"the fixed category endpoint");
            JSONObject body=new JSONObject(replies.bodies.get(0));
            check(body.optInt("limit")==50&&body.optInt("offset")==0&&"default".equals(body.optString("req_scene")),"the page body bounds and scene");
            check("online_time".equals(body.optJSONObject("select_items").optJSONArray("sort").opt(0)),"online-time order");
            check("days_7".equals(body.optJSONObject("select_items").optJSONArray("online_time").opt(0)),"the seven-day window");
            check("short_play".equals(body.optJSONObject("select_items").optJSONArray("genre").opt(0)),"the real-drama genre first");
        });
        group("rows are strictly projected and unknown shapes are skipped",()->{
            Replies replies=new Replies();replies.replies.add(page(
                row("7702453391682702360"," 合成新剧 ","红果首发","爱情",true),
                new JSONObject().put("series_id","bad").put("title","非数字编号"),
                new JSONObject().put("title","缺编号"),
                new JSONObject().put("series_id","7702453391682702361"),
                null));
            JSONArray items;
            try(OfficialApiClient client=new OfficialApiClient(replies)){items=NewReleaseCatalog.fetch(client,1,System.nanoTime()+1_000_000_000L);}
            check(items.length()==1,"only the valid row survives");
            JSONObject item=items.optJSONObject(0);
            check("7702453391682702360".equals(item.optString("series_id"))&&"合成新剧".equals(item.optString("title")),"identity and cleaned title");
            check(item.optBoolean("released_today"),"今日上新 is promoted out of the subtitles");
            check(!item.optJSONArray("tags").toString().contains("今日上新")&&!item.optJSONArray("tags").toString().contains("新剧"),"marker labels never become tags");
            check("https://cdn.example.net/7702453391682702360.jpg".equals(item.optString("cover")),"the https cover");
        });
        group("both genres are read, deduped and capped",()->{
            Replies replies=new Replies();
            replies.replies.add(page(row("7001","真人新剧",null,null,false)));
            replies.replies.add(new JSONObject(page(row("7002","AI新剧",null,null,true)).toString().replace("\"has_more\":false","\"has_more\":true").replace("\"next_offset\":0","\"next_offset\":50")));
            replies.replies.add(page(row("7001","真人新剧",null,null,true)));
            JSONArray items;
            try(OfficialApiClient client=new OfficialApiClient(replies)){items=NewReleaseCatalog.fetch(client,2,System.nanoTime()+1_000_000_000L);}
            check(replies.posts.get()==3,"two genres plus the AI second page");
            check(items.length()==2,"deduped across genres");
            check(items.optJSONObject(0).optString("series_id").equals("7001")&&items.optJSONObject(0).optBoolean("released_today"),"the today mark merges across genres");
            check(items.optJSONObject(1).optString("series_id").equals("7002"),"the AI row follows");
        });
        group("cursor stalls and business failures end a genre without killing the other",()->{
            Replies replies=new Replies();
            replies.replies.add(new JSONObject().put("code",7).put("message","error"));
            replies.replies.add(page(row("7003","AI 恢复剧",null,null,false)));
            JSONArray items;
            try(OfficialApiClient client=new OfficialApiClient(replies)){items=NewReleaseCatalog.fetch(client,1,System.nanoTime()+1_000_000_000L);}
            check(items.length()==1&&"7003".equals(items.optJSONObject(0).optString("series_id")),"a real-drama failure keeps the AI results");
            Replies stalled=new Replies();
            stalled.replies.add(new JSONObject(ok(new JSONObject().put("video_data",new JSONArray()).put("has_more",true).put("next_offset",0).put("session_id","")).toString()));
            try(OfficialApiClient client=new OfficialApiClient(stalled)){NewReleaseCatalog.fetch(client,1,System.nanoTime()+1_000_000_000L);}
            check(stalled.posts.get()==2,"the stalled genre stops and the other genre still runs");
        });
        group("hot ranking feed queries official rank endpoint, preserves order/heat and rejects mismatched boards",()->{
            JSONObject v1=row("7701","热播冠军",null,"玄幻",false).put("content_type",1004).put("score","8.6")
                .put("rec_text_item",new JSONObject().put("RecommendText","10790万热度"));
            JSONObject v2=row("7702","热播亚军",null,"爱情",false).put("content_type",1);
            JSONObject cell=new JSONObject().put("video_data",new JSONArray().put(v1).put(v2));
            JSONObject rankReply=ok(new JSONObject().put("cell_view",new JSONObject()
                .put("cell_data",new JSONArray().put(cell)).put("has_more",true).put("next_offset",10).put("session_id","rs1")));
            Replies replies=new Replies();replies.replies.add(rankReply);
            JSONObject res;
            try(OfficialApiClient client=new OfficialApiClient(replies)){res=NewReleaseCatalog.feed(client,"rank","hot-drama","short_play","hot_score","",0,"");}
            check("GET".equals(replies.lastMethod)&&NewReleaseCatalog.RANK_API.equals(replies.lastPath),"uses GET rank endpoint");
            JSONObject q=new JSONObject(replies.queries.get(0));
            check("all".equals(q.optString("selected_items"))&&"ranklist_hot_play_sc".equals(q.optString("sub_selected_items"))&&"26".equals(q.optString("tab_type")),"all-board query params");
            JSONArray items=res.getJSONArray("items");
            check(items.length()==2&&items.getJSONObject(0).getInt("rank")==1&&items.getJSONObject(1).getInt("rank")==2,"sequential rank numbers");
            check("10790万热度".equals(items.getJSONObject(0).optString("heat"))&&"8.6".equals(items.getJSONObject(0).optString("score")),"heat and score projected");
            check(res.optBoolean("hasMore")&&res.optInt("offset")==10&&"rs1".equals(res.optString("sessionId")),"rank cursor preserved");
            // Real-drama board filters out comic/AI content_type 1004.
            Replies realReplies=new Replies();realReplies.replies.add(rankReply);
            try(OfficialApiClient client=new OfficialApiClient(realReplies)){res=NewReleaseCatalog.feed(client,"rank","hot-real-drama","short_play","hot_score","",10,"rs1");}
            JSONObject q2=new JSONObject(realReplies.queries.get(0));
            check("human".equals(q2.optString("selected_items"))&&"human_hot_play".equals(q2.optString("sub_selected_items"))&&"18".equals(q2.optString("tab_type")),"real-board page 2 query");
            check(res.getJSONArray("items").length()==1&&res.getJSONArray("items").getJSONObject(0).getInt("rank")==11,"offset rank and content_type filter");
            // Actor-only list is rejected.
            Replies actorReplies=new Replies();
            actorReplies.replies.add(ok(new JSONObject().put("cell_view",new JSONObject().put("cell_data",new JSONArray().put(new JSONObject().put("ugc_user_data",new JSONArray().put(new JSONObject())))))));
            boolean rejected=false;
            try(OfficialApiClient client=new OfficialApiClient(actorReplies)){NewReleaseCatalog.feed(client,"rank","hot-drama","short_play","hot_score","",0,"");}
            catch(Exception ignored){rejected=true;}
            check(rejected,"actor-only board rejected");
        });
        group("category discover feed defaults to hot_score, maps req_scene, extracts themes and supports 7-day new mode",()->{
            JSONArray selectors=new JSONArray()
                .put(new JSONObject().put("type","genre").put("items",new JSONArray()
                    .put(new JSONObject().put("selector_item_id","short_play").put("show_name","真人剧"))
                    .put(new JSONObject().put("selector_item_id","comic_series").put("show_name","漫剧"))))
                .put(new JSONObject().put("type","category_dim_theme").put("items",new JSONArray()
                    .put(new JSONObject().put("selector_item_id","cate_101").put("show_name","都市"))
                    .put(new JSONObject().put("selector_item_id","cate_202").put("show_name","古装"))));
            JSONObject catReply=ok(new JSONObject().put("video_data",new JSONArray().put(row("7801","热门漫剧",null,"玄幻",false)))
                .put("selector_rows",selectors).put("has_more",true).put("next_offset",24).put("session_id","cs1"));
            Replies replies=new Replies();replies.replies.add(catReply);
            JSONObject res;
            try(OfficialApiClient client=new OfficialApiClient(replies)){res=NewReleaseCatalog.feed(client,"category","hot-drama","comic_series","hot_score","cate_101",0,"");}
            JSONObject body=new JSONObject(replies.bodies.get(0));
            check("comic_series".equals(body.optString("req_scene"))&&body.optBoolean("need_selector_panel"),"comic req_scene and first-page selector panel");
            JSONObject sel=body.getJSONObject("select_items");
            check("hot_score".equals(sel.getJSONArray("sort").getString(0)),"category defaults to hot_score");
            check("cate_101".equals(sel.getJSONArray("category_dim_theme").getString(0)),"theme filter sent");
            check(sel.getJSONArray("online_time").length()==0,"category mode does not lock to days_7");
            check(res.getJSONArray("themes").length()==2&&"cate_101".equals(res.getJSONArray("themes").getJSONObject(0).getString("id")),"themes parsed from selector_rows");
            // New-release mode applies days_7 + online_time.
            Replies newReplies=new Replies();newReplies.replies.add(page(row("7802","今日新剧",null,"甜宠",true)));
            try(OfficialApiClient client=new OfficialApiClient(newReplies)){res=NewReleaseCatalog.feed(client,"new","hot-drama","ai_series","hot_score","cate_101",0,"");}
            JSONObject newBody=new JSONObject(newReplies.bodies.get(0));
            check("ai_series".equals(newBody.optString("req_scene")),"ai req_scene in new mode");
            check("online_time".equals(newBody.getJSONObject("select_items").getJSONArray("sort").getString(0)),"new mode forces online_time");
            check("days_7".equals(newBody.getJSONObject("select_items").getJSONArray("online_time").getString(0)),"new mode sets days_7");
            check(newBody.getJSONObject("select_items").getJSONArray("category_dim_theme").length()==0,"new mode omits theme");
            check(res.getJSONArray("items").getJSONObject(0).optBoolean("released_today"),"released_today preserved in new mode");
        });
        System.out.println("NEW_RELEASE_CATALOG_OK groups="+groups+" checks="+checks+" networkRequests=0");
    }
}
