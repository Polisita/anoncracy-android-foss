import com.anoncracy.android.*;
import org.json.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

class UnifiedCheck {
    static void check(boolean condition) { if (!condition) throw new AssertionError(); }
    static List<FeedEntry<Integer>> batch(JSONObject page) {
        var ids = UnifiedFeedKt.items(page, "items").stream().map(i -> i.getInt("post_id")).toList();
        return UnifiedFeedKt.orderedFeed(page, ids, i -> i);
    }
    public static void main(String[] args) throws Exception {
        var page = new JSONObject("{items:[{post_id:1},{post_id:2}]}");
        check(batch(page).size() == 2);
        check(batch(page.put("rows", JSONObject.NULL)).size() == 2);
        check(batch(page.put("rows", new JSONArray())).isEmpty());
        var remote = new JSONObject("{remote:{id:1,canonical_url:'https://example.org/1',sensitive:false,group:{sensitive:false}}}");
        page.put("rows", new JSONArray().put(remote).put(new JSONObject("{post_id:1}")).put(new JSONObject("{post_id:3}")));
        var rows = batch(page);
        check(rows.size() == 2 && rows.get(0).getRemote() != null);
        check(UnifiedFeedKt.appending(rows,rows,i->i).size() == 2);
        var a = new FeedTarget(1, false);
        var b = new FeedTarget(1, true);
        var c = new FeedTarget(2, true);
        var d = new FeedTarget(2, false);
        var second = new JSONObject(remote.toString());
        second.getJSONObject("remote").put("id", 2);
        var firstPage = batch(page.put("rows", new JSONArray().put(new JSONObject("{post_id:1}")).put(remote)));
        var nextPage = batch(page.put("rows", new JSONArray().put(remote).put(second).put(new JSONObject("{post_id:2}"))));
        var mixed = UnifiedFeedKt.appending(firstPage, nextPage, i -> i);
        var targets = List.of(a, b, c, d);
        for (int i = 0; i < targets.size(); i++) {
            var neighbors = UnifiedFeedKt.neighbors(mixed, targets.get(i), n -> n);
            check(Objects.equals(neighbors.getFirst(), i == 0 ? null : targets.get(i - 1)));
            check(Objects.equals(neighbors.getSecond(), i == targets.size() - 1 ? null : targets.get(i + 1)));
        }
        var localOnly = batch(page.put("federation_enabled", false)
                .put("rows", new JSONArray().put(new JSONObject("{post_id:1}")).put(remote).put(new JSONObject("{post_id:2}"))));
        check(d.equals(UnifiedFeedKt.neighbors(localOnly, a, n -> n).getSecond()));
        var absent = UnifiedFeedKt.neighbors(localOnly, b, n -> n);
        check(absent.getFirst() == null && absent.getSecond() == null);
        page.put("federation_enabled", true).put("rows", new JSONArray().put(remote).put(new JSONObject("{post_id:1}")));
        remote.getJSONObject("remote").put("sensitive",true);
        check(batch(page).size() == 1);
        var previous = IntStream.rangeClosed(1,205).boxed().toList();
        for (String mode : List.of("Home","Popular","Following"))
            for (String order : List.of("best","hot","new","top","rising"))
                for (String cursor : new String[]{null, "abc+/=:"}) {
                    var q = UnifiedFeedKt.frontQuery(mode,order,cursor,previous);
                    check("20".equals(q.get("limit")) && "true".equals(q.get("unified")));
                    check(order.equals(q.get("sort")) && "all".equals(q.get("period")));
                    check(Objects.equals(cursor,q.get("cursor")));
                    check(q.containsKey("home_fill") == mode.equals("Home"));
                    check(q.containsKey("following") != mode.equals("Popular"));
                    check(q.containsKey("after_ids") == (cursor != null && (!order.equals("new") || mode.equals("Home"))));
                    if (q.containsKey("after_ids")) check(q.get("after_ids").startsWith("6,7,") && q.get("after_ids").endsWith(",205"));
                }
        System.out.println("Kotlin query and row checks passed");
        for (String path : args) {
            var pages = new JSONArray(Files.readString(Path.of(path)));
            List<FeedEntry<Integer>> feed = List.of();
            for (int i=0; i<pages.length(); i++)
                feed = UnifiedFeedKt.appending(feed,batch(pages.getJSONObject(i)),id -> id);
            System.out.println(feed.stream().map(row -> row.key(id -> id)).collect(Collectors.joining(",")));
        }
    }
}
