package home.qtv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.StringReader;
import java.util.List;
import java.util.Map;

/**
 * Unit tests for {@link Xtream} against the Xtream Codes API in general, not one provider's answers.
 *
 * <p>Every sample below is made up and follows the API's public shape (player_api.php actions get_*_categories,
 * get_live_streams, get_vod_streams, get_series, get_series_info and the login answer). Panels built on it
 * (Xtream Codes, XUI.one and others) differ in small ways, so each test feeds the same data in the variants they
 * send: ids and numbers as numbers or strings, null or false for "nothing", missing optional fields, seasons as
 * an object or an array, the category as category_id or a category_ids array, the name as name or title.
 */
public class XtreamTest {

    // ======================================================================== addresses

    @Test public void baseCleansWhatPeoplePaste() {
        assertEquals("http://tv.example.com:8080", Xtream.base("tv.example.com:8080"));
        assertEquals("http://tv.example.com:8080", Xtream.base(" http://tv.example.com:8080/ "));
        assertEquals("https://tv.example.com", Xtream.base("https://tv.example.com/player_api.php?username=a&password=b"));
        assertEquals("http://tv.example.com:80", Xtream.base("http://tv.example.com:80/get.php?username=a&password=b&type=m3u_plus"));
        assertEquals("", Xtream.base("  "));
    }

    @Test public void apiAndStreamUrls() {
        assertEquals("http://h:8080/player_api.php?username=u%20s&password=p%26w&action=get_live_streams",
                Xtream.api("h:8080", "u s", "p&w", "get_live_streams"));
        assertEquals("http://h:8080/live/u/p/123.ts", Xtream.streamUrl("h:8080", "u", "p", Xtream.LIVE, "123", "ts"));
        assertEquals("http://h:8080/live/u/p/123.m3u8", Xtream.streamUrl("h:8080", "u", "p", Xtream.LIVE, "123", "m3u8"));
        assertEquals("http://h:8080/live/u/p/123.ts", Xtream.streamUrl("h:8080", "u", "p", Xtream.LIVE, "123", ""));
        assertEquals("http://h:8080/movie/u/p/9.mkv", Xtream.streamUrl("h:8080", "u", "p", Xtream.MOVIES, "9", "mkv"));
        assertEquals("http://h:8080/movie/u/p/9.mp4", Xtream.streamUrl("h:8080", "u", "p", Xtream.MOVIES, "9", ""));
        assertEquals("http://h:8080/series/u/p/77.mp4", Xtream.streamUrl("h:8080", "u", "p", Xtream.SERIES, "77", "mp4"));
    }

    // ======================================================================== categories

    @Test public void categoriesInEveryShape() throws Exception {
        List<Xtream.Category> c = Xtream.parseCategories(new StringReader("["
                + "{\"category_id\":\"1\",\"category_name\":\"News \",\"parent_id\":0},"      // string id, padded name
                + "{\"category_id\":2,\"category_name\":\"Sport\"},"                          // number id
                + "{\"category_id\":\"3\",\"category_name\":null,\"parent_id\":\"1\"},"       // no name
                + "{\"category_name\":\"no id\"}]"));                                          // left out
        assertEquals(3, c.size());
        assertEquals("1", c.get(0).id);
        assertEquals("News", c.get(0).name);
        assertEquals("2", c.get(1).id);
        assertEquals("", c.get(2).name);
    }

    @Test public void categoriesEmptyOrNotAList() throws Exception {
        assertTrue(Xtream.parseCategories(new StringReader("[]")).isEmpty());
        // Some panels answer an object (an error or the login) instead of a list.
        assertTrue(Xtream.parseCategories(new StringReader("{\"user_info\":{\"auth\":0}}")).isEmpty());
    }

    // ======================================================================== lists

    @Test public void liveStreamsWithLooseTypes() throws Exception {
        String json = "["
                + "{\"num\":1,\"name\":\"Channel 1\",\"stream_type\":\"live\",\"stream_id\":101,"
                + "\"stream_icon\":\"http://img.example.com/1.png\",\"epg_channel_id\":null,\"category_id\":\"1\",\"tv_archive\":0},"
                + "{\"num\":\"2\",\"name\":\"Channel 2\",\"stream_id\":\"102\",\"stream_icon\":null,\"category_id\":1,"
                + "\"direct_source\":false},"
                + "{\"num\":3.0,\"name\":\"Channel 3\",\"stream_id\":103,\"stream_icon\":\"\",\"category_id\":\"2\"},"
                + "{\"name\":\"no id\",\"category_id\":\"2\"}]";
        List<Xtream.Item> l = Xtream.parseItems(new StringReader(json), Xtream.LIVE);
        assertEquals(3, l.size());
        assertEquals("101", l.get(0).id);
        assertEquals("http://img.example.com/1.png", l.get(0).icon);
        assertEquals("", l.get(1).icon);
        assertEquals(1, l.get(0).num);
        assertEquals(2, l.get(1).num);
        assertEquals(3, l.get(2).num);
        Map<String, List<Xtream.Item>> by = Xtream.byCategory(l);
        assertEquals(2, by.get("1").size());
        assertEquals("Channel 3", by.get("2").get(0).name);
    }

    @Test public void filmsKeepTheirContainer() throws Exception {
        List<Xtream.Item> l = Xtream.parseItems(new StringReader("["
                + "{\"num\":1,\"name\":\"Film A\",\"stream_type\":\"movie\",\"stream_id\":9,\"stream_icon\":\"http://img.example.com/a.jpg\","
                + "\"rating\":\"7.1\",\"added\":\"1700000000\",\"category_id\":\"5\",\"container_extension\":\"mkv\"},"
                + "{\"num\":2,\"name\":\"Film B\",\"stream_id\":\"10\",\"category_id\":\"5\",\"container_extension\":null}]"),
                Xtream.MOVIES);
        assertEquals(2, l.size());
        assertEquals("mkv", l.get(0).ext);
        assertEquals("", l.get(1).ext);   // streamUrl() then falls back to mp4
    }

    @Test public void seriesUseSeriesIdAndCover() throws Exception {
        List<Xtream.Item> l = Xtream.parseItems(new StringReader("["
                + "{\"num\":1,\"name\":\"Show\",\"series_id\":555,\"cover\":\"http://img.example.com/c.jpg\",\"category_id\":\"7\","
                + "\"stream_id\":999}]"), Xtream.SERIES);
        assertEquals("555", l.get(0).id);   // series_id, never stream_id
        assertEquals("http://img.example.com/c.jpg", l.get(0).icon);
    }

    @Test public void newerPanelsCategoryIdsAndTitle() throws Exception {
        List<Xtream.Item> l = Xtream.parseItems(new StringReader("["
                + "{\"stream_id\":1,\"title\":\"Film C\",\"category_id\":null,\"category_ids\":[8,9]},"   // title, category_ids
                + "{\"stream_id\":2,\"name\":\"Film D\",\"title\":\"Film D (2020)\",\"category_ids\":[\"8\"]},"  // name wins
                + "{\"stream_id\":3,\"name\":\"Film E\",\"category_id\":\"4\",\"category_ids\":[8]}]"),     // category_id wins
                Xtream.MOVIES);
        assertEquals("Film C", l.get(0).name);
        assertEquals("8", l.get(0).categoryId);
        assertEquals("Film D", l.get(1).name);
        assertEquals("8", l.get(1).categoryId);
        assertEquals("4", l.get(2).categoryId);
    }

    @Test public void listsEmptyOrNotAList() throws Exception {
        assertTrue(Xtream.parseItems(new StringReader("[]"), Xtream.LIVE).isEmpty());
        assertTrue(Xtream.parseItems(new StringReader("{}"), Xtream.MOVIES).isEmpty());
    }

    // ======================================================================== series episodes

    @Test public void episodesKeyedBySeason() throws Exception {
        String json = "{\"seasons\":[],\"info\":{\"name\":\"S\"},\"episodes\":{"
                + "\"2\":[{\"id\":\"9002\",\"episode_num\":1,\"title\":\"Two\",\"container_extension\":\"mkv\",\"season\":2,"
                + "\"info\":{\"plot\":\"p\",\"duration\":\"00:42:00\"}}],"
                + "\"1\":[{\"id\":\"9001\",\"episode_num\":\"1\",\"title\":\"One\",\"container_extension\":\"mp4\",\"info\":[]}]}}";
        Map<Integer, List<Xtream.Episode>> m = Xtream.parseEpisodes(new StringReader(json));
        assertEquals(List.of(1, 2), List.copyOf(m.keySet()));   // sorted
        assertEquals("9001", m.get(1).get(0).id);
        assertEquals("mkv", m.get(2).get(0).ext);
        assertEquals("p", m.get(2).get(0).plot);
        assertEquals("", m.get(1).get(0).plot);                 // info as an empty array
    }

    @Test public void episodesAsArrayOfSeasons() throws Exception {
        String json = "{\"episodes\":[[{\"id\":\"1\",\"episode_num\":1,\"title\":\"A\"}],"
                + "[{\"id\":\"2\",\"episode_num\":1,\"title\":\"B\"}],"
                + "[{\"id\":\"3\",\"episode_num\":1,\"title\":\"C\",\"season\":\"5\"}]]}";   // own season field wins
        Map<Integer, List<Xtream.Episode>> m = Xtream.parseEpisodes(new StringReader(json));
        assertEquals(List.of(1, 2, 5), List.copyOf(m.keySet()));
        assertEquals("B", m.get(2).get(0).title);
        assertEquals("C", m.get(5).get(0).title);
    }

    @Test public void seriesWithoutEpisodes() throws Exception {
        assertTrue(Xtream.parseEpisodes(new StringReader("{\"info\":{},\"episodes\":[]}")).isEmpty());
        assertTrue(Xtream.parseEpisodes(new StringReader("{\"info\":{},\"episodes\":null}")).isEmpty());
        assertTrue(Xtream.parseEpisodes(new StringReader("[]")).isEmpty());
    }

    // ======================================================================== login

    @Test public void accountWithNumbersAsStrings() throws Exception {
        Xtream.Account a = Xtream.parseAccount(new StringReader("{\"user_info\":{\"username\":\"u\",\"auth\":1,\"status\":\"Active\","
                + "\"exp_date\":\"1900000000\",\"active_cons\":\"0\",\"max_connections\":\"1\","
                + "\"allowed_output_formats\":[\"m3u8\",\"ts\"]},\"server_info\":{\"url\":\"tv.example.com\",\"port\":\"8080\"}}"));
        assertTrue(a.auth);
        assertEquals("Active", a.status);
        assertEquals(1900000000L, a.expires);
        assertEquals(1, a.maxConnections);
        assertEquals(List.of("m3u8", "ts"), a.formats);
    }

    @Test public void accountWithNumbersAndNoExpiry() throws Exception {
        Xtream.Account a = Xtream.parseAccount(new StringReader("{\"user_info\":{\"auth\":\"1\",\"status\":\"Active\","
                + "\"exp_date\":null,\"max_connections\":3,\"active_cons\":1}}"));
        assertTrue(a.auth);
        assertEquals(0L, a.expires);          // null: no expiry
        assertEquals(3, a.maxConnections);
        assertEquals(1, a.activeConnections);
        assertTrue(a.formats.isEmpty());       // field missing
        assertTrue(Xtream.parseAccount(new StringReader("{\"user_info\":{\"auth\":true}}")).auth);
    }

    @Test public void refusedLogins() throws Exception {
        assertFalse(Xtream.parseAccount(new StringReader("{\"user_info\":{\"auth\":0}}")).auth);
        assertFalse(Xtream.parseAccount(new StringReader("{\"user_info\":{\"auth\":\"0\"}}")).auth);
        assertFalse(Xtream.parseAccount(new StringReader("{\"user_info\":[]}")).auth);
        assertFalse(Xtream.parseAccount(new StringReader("[]")).auth);
        assertFalse(Xtream.parseAccount(new StringReader("{}")).auth);
    }
}
