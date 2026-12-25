import com.anoncracy.android.*;
import java.util.*;
import java.nio.file.*;
import org.json.*;

// Run against compiled FederationLink, FederationPreview, UnifiedFeed, DiscussionPermalink and
// optional public replay pages. Never navigate to a peer or post a mutation.
class RemoteCardCheck {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        String canonical = "https://lemmy.ml/post/56826589";
        for (String hidden : List.of("", canonical, canonical + "?q=1", canonical + "/#reply",
                "https://www.lemmy.ml:443/post/56826589", "https://lemmy.ml/post/./56826589",
                "https://lemmy.ml/pictrs/image/3", "https://host.test/%70ictrs/image/3",
                "https://host.test/one.MP4", "https://host.test/one%252ewebp",
                "https://user:password@host.test/post", "javascript:alert(1)",
                "https://host.test:0/post", "http://host.test/post", "https://host.test/p.png?v=1"))
            check(FederationLinkKt.peerArticle(hidden, canonical) == null);
        String raw = "https://www.commondreams.org/news/a?x=1&y=2#jump";
        var article = FederationLinkKt.peerArticle(raw, canonical);
        check(article.getPublisher().equals("commondreams.org") && article.getUrl().equals(raw) && !article.getVideo());
        String video = "https://youtu.be/RY7S6EgSlCI?list=A#time";
        check(FederationLinkKt.peerArticle(video, canonical).getVideo());
        check(FederationLinkKt.peerArticle(video, canonical).getUrl().equals(video));
        check(FederationLinkKt.peerArticle(raw, "") == null);
        String shortLink = "https://anoncracy.com/fediverse/threads/12996";
        check(DiscussionPermalinkKt.remoteShareUrl(12996,"Memes","LEMMY.ml","Life costs $300 a day")
                .equals("https://anoncracy.com/fediverse/memes/lemmy.ml/comments/a10/life_costs_300_a_day"));
        check(DiscussionPermalinkKt.remoteShareUrl(12996,"memes","lemmy.ml",null).equals(shortLink));
        check(DiscussionPermalinkKt.remoteShareUrl(12996,"memes","invalid/path","private").equals(shortLink));
        var card = new JSONObject().put("id", 1).put("canonical_url", canonical).put("url", raw)
            .put("sensitive", false).put("group", new JSONObject().put("sensitive", false));
        // A feed card has no thread ID. The same post exposes the canonical
        // destination only in its own thread, unaffected by the article target.
        card.getJSONObject("group").put("domain","not-the-source.test");
        check(FederationLinkKt.originalDiscussion(card, null) == null);
        check(FederationLinkKt.originalDiscussion(card, 2) == null);
        var source = FederationLinkKt.originalDiscussion(card, 1);
        check(source.getHost().equals("lemmy.ml") && source.getUrl().equals(canonical));
        check(FederationLinkKt.peerArticle(card).getUrl().equals(raw));
        card.put("canonical_url","HTTPS://Other.Source.TEST:444/Post/AbCd?x=a%2Fb&item=2#r");
        var actual = FederationLinkKt.originalDiscussion(card, 1);
        check(actual.getHost().equals("other.source.test"));
        check(actual.getUrl().equals("https://other.source.test:444/Post/AbCd?x=a%2Fb&item=2#r"));
        for (String unsafe : List.of("", "javascript:alert(1)", "http://peer.test/post", "https://a:b@host.test/x",
                "https://host.test:0/x", "https://host.test/pictrs/image", "https://host.test/%70ictrs/image/2",
                "https://host.test/x%252ejpg?y=1", "https://host.test/movie.MP4", "https://host.test/file.pdf",
                "https://host.test/video.webm/", "https://127.0.0.1/post", "https://host.test/path%00",
                "https://anoncracy.com/post", "https://www.anoncracy.com/p", "https://host.test/",
                "https://host.test?p=42", "https://host.test/post/..", "https://host.local/post",
                "https://site.localhost/x", "https://test.tld1/p")) {
            check(FederationLinkKt.originalDiscussion(card.put("canonical_url", unsafe), 1) == null);
        }
        card.put("canonical_url", canonical);
        for (String key : List.of("parent_id", "local_parent_id")) {
            check(FederationLinkKt.originalDiscussion(card.put(key, 4), 1) == null);
            card.remove(key);
        }
        for (String key : List.of("sensitive", "is_filtered", "removed_by_site", "deleted", "held")) {
            check(FederationLinkKt.originalDiscussion(card.put(key, true), 1) == null);
            card.put(key,false);
        }
        for (String bad : List.of("", "https://third.party/photo", "data:image/webp;base64,QUJD")) {
            card.put("preview_image", bad);
            check(FederationPreviewKt.previewBytes(bad) == null);
            check(FederationLinkKt.peerArticle(card).getPublisher().equals("commondreams.org"));
        }
        check(FederationLinkKt.peerArticle(card.put("sensitive",true)) == null);
        check(FederationLinkKt.peerArticle(card.put("sensitive",false).put("held",true)) == null);
        card.put("held",false).getJSONObject("group").put("sensitive",true);
        check(FederationLinkKt.peerArticle(card) == null);
        check(FederationLinkKt.originalDiscussion(card, 1) == null);
        int remote = 0, attached = 0, withPhoto = 0, onlyPhoto = 0;
        var verified = new TreeSet<Integer>();
        for (String arg : args) {
            var pages = new JSONArray(Files.readString(Path.of(arg)));
            for (int i = 0; i < pages.length(); i++) {
                for (JSONObject row : UnifiedFeedKt.items(pages.getJSONObject(i),"rows")) {
                    var post = row.optJSONObject("remote");
                    if (post == null || !UnifiedFeedKt.safeRemote(post)) continue;
                    remote++;
                    var original = post.getString("canonical_url");
                    var link = FederationLinkKt.peerArticle(post);
                    boolean preview = FederationPreviewKt.previewBytes(UnifiedFeedKt.string(post, "preview_image")) != null;
                    if (preview) {
                        if (link == null) onlyPhoto++;
                        else withPhoto++;
                    }
                    int id = post.getInt("id");
                    check(FederationLinkKt.originalDiscussion(post, null) == null);
                    var discussion = FederationLinkKt.originalDiscussion(post, id);
                    check(discussion != null && discussion.getUrl().equals(original));
                    check(discussion.getHost().equals(java.net.URI.create(original).getHost().toLowerCase(Locale.ROOT)));
                    switch (id) {
                        case 12903 -> check(link.getPublisher().equals("commondreams.org"));
                        case 13039 -> check(link.getPublisher().equals("noemamag.com"));
                        case 12949 -> check(link.getPublisher().equals("scmp.com") && preview);
                        case 12996 -> check(link == null && preview);
                        default -> { }
                    }
                    if (List.of(12903, 13039, 12949, 12996).contains(id)) verified.add(id);
                    if (link != null) {
                        attached++;
                        check(!link.getUrl().equals(original));
                    }
                }
            }
        }
        System.out.println("PASS distinct thread-menu and article destinations, feed exclusion, filtered raw media, safe local share, "
            + remote + " replayed remote rows, " + attached + " distinct attachments, "
            + withPhoto + " with previews, " + (attached - withPhoto) + " fallback, "
            + onlyPhoto + " photos without articles. Verified " + verified);
    }
}
