import com.anoncracy.android.*;
import org.json.JSONObject;
import java.util.*;

class YouTubeCheck {
    static final String ID = "LaYetjSjGho";
    static final String WATCH = "https://www.youtube.com/watch?v=" + ID;
    static final String ORIGIN = "https://lemmy.ml/post/56951346";
    static final String PLAYER = "https://www.youtube-nocookie.com/embed/" + ID + "?autoplay=1&playsinline=1&rel=0";
    static int count;
    static void test(String raw, String expected) {
        var article = FederationLinkKt.peerArticle(raw, ORIGIN);
        var result = article == null ? null : FederationLinkKt.youtubeEmbed(article);
        if (!Objects.equals(result, expected)) throw new AssertionError(raw + " gave " + result);
        count++;
    }
    public static void main(String[] args) throws Exception {
        for (String link : List.of(WATCH, "https://youtu.be/" + ID, "https://www.youtube-nocookie.com/embed/" + ID,
                "https://m.youtube.com/shorts/" + ID, "https://music.youtube.com/watch?list=PLx&v=" + ID,
                "https://www.youtube.com/live/" + ID, WATCH + "&feature=share#tracking",
                WATCH + "&autoplay=0&origin=somewhere.example&list=PLx&other=untrusted",
                WATCH + "&start=1%26autoplay%3D0")) test(link, PLAYER);
        test("https://youtu.be/" + ID + "?t=32", PLAYER + "&start=32");
        test(WATCH + "&t=1h2m3s", PLAYER + "&start=3723");
        test(WATCH + "&start=62", PLAYER + "&start=62");
        test(WATCH + "#t=40s", PLAYER + "&start=40");
        for (String invalid : List.of("", ORIGIN, "http://youtube.com/watch?v=" + ID,
                "https://youtube.com.evil.invalid/watch?v=" + ID, "https://youtube.com:444/watch?v=" + ID,
                "https://person@youtube.com/watch?v=" + ID, "https://www.youtu.be/" + ID,
                "https://www.youtube.com/playlist?list=PL123", "https://youtube.com/watch?v=short",
                WATCH + "extra", WATCH + "&v=" + ID, "https://youtu.be/" + ID + "/edited",
                WATCH + "%22", "https://youtu.be/abcdefghij!", "https://vimeo.com/123",
                "https://www.youtube.com/redirect?v=" + ID,
                "https://www.youtube.com/pictrs/image/watch?v=" + ID)) test(invalid, null);
        var post = new JSONObject().put("id", 18690).put("url", WATCH).put("sensitive", false)
            .put("canonical_url", ORIGIN).put("group",new JSONObject().put("sensitive",false));
        if (!PLAYER.equals(FederationLinkKt.youtubeEmbed(FederationLinkKt.peerArticle(post)))) throw new AssertionError();
        for (String flag : List.of("sensitive","held","is_filtered","removed_by_site","deleted","is_deleted")) {
            if (FederationLinkKt.peerArticle(post.put(flag,true)) != null) throw new AssertionError(flag);
            post.put(flag,false);
        }
        post.getJSONObject("group").put("sensitive", true);
        if (FederationLinkKt.peerArticle(post) != null || FederationLinkKt.peerArticle(WATCH,WATCH) != null)
            throw new AssertionError();
        System.out.println("PASS " + count + " YouTube link cases, no poster, duplicate destination and visibility gates");
    }
}
