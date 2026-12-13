package nextcp.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jupnp.support.contentdirectory.DIDLParser;
import org.junit.jupiter.api.Test;
import org.jupnp.support.model.DIDLAttribute;
import org.jupnp.support.model.DIDLObject.Property;
import org.jupnp.support.model.ProtocolInfo;
import org.jupnp.support.model.Res;
import org.jupnp.support.model.item.MusicTrack;
import org.jupnp.support.model.item.VideoItem;
import nextcp.dto.AudioFormat;
import nextcp.dto.ItemDto;

public class TestDtoBuilder
{
    @Test
    public void testAudioDuration()
    {
        DtoBuilder db = new DtoBuilder();
        Res res = buildResObject("3:20"); // 3*60 + 20 = 200L
        AudioFormat af = db.extractAudioFormatFromResourceField(res);
        assertTrue(af.durationInSeconds.equals(200L));

        res = buildResObject("03:20"); // 3*60 + 20 = 200L
        af = db.extractAudioFormatFromResourceField(res);
        assertTrue(af.durationInSeconds.equals(200L));

        res = buildResObject("3:20.0"); // 3*60 + 20 = 200L
        af = db.extractAudioFormatFromResourceField(res);
        assertTrue(af.durationInSeconds.equals(200L));

        res = buildResObject("3:20.00"); // 3*60 + 20 = 200L
        af = db.extractAudioFormatFromResourceField(res);
        assertTrue(af.durationInSeconds.equals(200L));

        res = buildResObject("0:3:20.0"); // 3*60 + 20 = 200L
        af = db.extractAudioFormatFromResourceField(res);
        assertTrue(af.durationInSeconds.equals(3 * 60L + 20L));

        res = buildResObject("12:4:59.0"); // 3*60 + 20 = 200L
        af = db.extractAudioFormatFromResourceField(res);
        assertTrue(af.durationInSeconds.equals(12 * 60 * 60L + 4 * 60L + 59L));
    }

    @Test
    public void testSelectsLargestAlbumArtProfile()
    {
        DtoBuilder db = new DtoBuilder();
        MusicTrack track = new MusicTrack();
        track.addProperty(albumArtUri("http://ums:5001/get/0$1$5/thumbnail0000JPEG_TN_cover.jpg", "JPEG_TN"));
        track.addProperty(albumArtUri("http://ums:5001/get/0$1$5/thumbnail0000JPEG_MED_cover.jpg", "JPEG_MED"));

        // The largest advertised profile wins, no matter in which order the server lists them.
        assertEquals("http://ums:5001/get/0$1$5/thumbnail0000JPEG_LRG_cover.jpg", db.selectLargeAlbumArtUri(track));
    }

    @Test
    public void testKeepsSingleAlbumArtWithoutProfile()
    {
        DtoBuilder db = new DtoBuilder();
        MusicTrack track = new MusicTrack();
        String uri = "http://minim:9790/minimserver/*/music/album/$!picture-176-167405.jpg";
        track.addProperty(albumArtUri(uri, null));

        assertEquals(uri, db.selectLargeAlbumArtUri(track));
        assertNull(db.selectLargeAlbumArtUri(new MusicTrack()));
    }

    @Test
    public void testRewritesUmsThumbnailProfileOnly()
    {
        DtoBuilder db = new DtoBuilder();
        assertEquals("http://ums:5001/get/0$1$5/thumbnail0000JPEG_LRG_a.jpg",
                db.withUmsThumbnailProfile("http://ums:5001/get/0$1$5/thumbnail0000JPEG_TN_a.jpg", "JPEG_LRG"));
        // A large URL is scaled back down for the grid variant.
        assertEquals("http://ums:5001/get/0$1$5/thumbnail0000JPEG_MED_a.jpg",
                db.withUmsThumbnailProfile("http://ums:5001/get/0$1$5/thumbnail0000JPEG_LRG_a.jpg", "JPEG_MED"));
        // Already the wanted profile, and URLs of other servers, must stay untouched.
        assertEquals("http://ums:5001/get/0$1$5/thumbnail0000JPEG_LRG_a.jpg",
                db.withUmsThumbnailProfile("http://ums:5001/get/0$1$5/thumbnail0000JPEG_LRG_a.jpg", "JPEG_LRG"));
        assertEquals("http://minim:9790/music/$!picture-1-2.jpg",
                db.withUmsThumbnailProfile("http://minim:9790/music/$!picture-1-2.jpg", "JPEG_LRG"));
        assertNull(db.withUmsThumbnailProfile(null, "JPEG_LRG"));
    }

    @Test
    public void testSelectsMediumProfileForGridTiles()
    {
        DtoBuilder db = new DtoBuilder();
        MusicTrack track = new MusicTrack();
        track.addProperty(albumArtUri("http://ums:5001/get/0$1$5/thumbnail0000JPEG_TN_cover.jpg", "JPEG_TN"));

        // A grid tile is small, so it asks UMS for the mid size, not the full size cover.
        assertEquals("http://ums:5001/get/0$1$5/thumbnail0000JPEG_MED_cover.jpg", db.selectMediumAlbumArtUri(track));

        // A server that offers no profiles at all can only be taken as-is.
        MusicTrack minim = new MusicTrack();
        String uri = "http://minim:9790/minimserver/*/music/album/$!picture-176-167405.jpg";
        minim.addProperty(albumArtUri(uri, null));
        assertEquals(uri, db.selectMediumAlbumArtUri(minim));
        assertNull(db.selectMediumAlbumArtUri(new MusicTrack()));
    }

    @Test
    public void testWebRadioEntryStaysPlayableWithoutAudioContentFormat()
    {
        DtoBuilder db = new DtoBuilder();

        // A server side radio playlist regularly announces something generic instead of audio/*.
        // Refusing that left the entry without a stream URL, and the UI could only do nothing.
        assertEquals("http://radio.example/stream/piano",
                db.extractXmlAsMusicItem(radioEntry("http-get:*:application/octet-stream:*")).streamingURL);
        assertEquals("http://radio.example/stream/piano",
                db.extractXmlAsMusicItem(radioEntry("http-get:*:audio/mpeg:*")).streamingURL);

        // Without any resource there is nothing to fall back to.
        String withoutRes = radioEntry("http-get:*:audio/mpeg:*").replaceAll("<res[^>]*>[^<]*</res>", "");
        assertEquals("", db.extractXmlAsMusicItem(withoutRes).streamingURL);
    }

    @Test
    public void testWebRadioIsMarkedAsStreamingAndKeepsStationMetadata()
    {
        DtoBuilder db = new DtoBuilder();

        // A live stream announces neither a size nor a duration, so the size heuristic cannot decide.
        // The audioBroadcast class can, and the station tags arrive as upnp:genre.
        ItemDto item = db.extractXmlAsMusicItem(radioEntry("http-get:*:audio/mpeg:*"));
        assertTrue(item.audioFormat.isStreaming);
        assertNull(item.audioFormat.durationInSeconds);
        assertEquals("classic rock / oldies", item.genre);
        assertEquals(Integer.valueOf(4), item.rating);

        // A server that does not even announce an audio content format still yields the flag.
        item = db.extractXmlAsMusicItem(radioEntry("http-get:*:application/octet-stream:*"));
        assertTrue(item.audioFormat.isStreaming);
    }

    @Test
    public void testPrefersUmsOriginalConsistentlyAndKeepsTheFixedAlternatives() throws Exception
    {
        DtoBuilder builder = new DtoBuilder();
        String base = "http://ums:5001/ums/media/controller/123/variant/";
        MusicTrack track = new MusicTrack("123", "0", "Track", "Artist", "Album", "Artist");
        Res originalResource = resource("audio/flac", base + "original/song.flac", "DLNA.ORG_CI=0");
        originalResource.setDuration("0:03:20.000");
        track.addResource(originalResource);
        track.addResource(resource("audio/mpeg", base + "mp3/song.flac.mp3", "DLNA.ORG_CI=1"));
        track.addResource(resource("audio/L16;rate=48000;channels=2", base + "lpcm/song.flac.pcm"));
        Res auto = resource("*", base + "auto/song.flac");
        auto.setDuration("0:03:20.000");
        track.addResource(auto);
        track.addResource(resource("image/jpeg", "http://ums/cover.jpg"));
        List<Res> original = new ArrayList<>(track.getResources());

        for (int order = 0; order < 2; order++)
        {
            ItemDto dto = builder.buildItemDto(track, "server");
            assertEquals(originalResource.getValue(), dto.streamingURL);
            assertEquals(originalResource.getValue(), builder.readStreamingUrl(track));
            assertEquals("audio/flac", dto.audioFormat.contentFormat);
            assertEquals(Long.valueOf(200), dto.audioFormat.durationInSeconds);
            assertNull(dto.audioFormat.sampleFrequency);
            assertNull(dto.audioFormat.nrAudioChannels);
            assertNull(dto.audioFormat.bitrate);
            assertNull(dto.audioFormat.size);
            var metadata = new DIDLParser().parse(dto.currentTrackMetadata).getItems().get(0);
            assertEquals(4, metadata.getResources().size());
            assertEquals(originalResource.getValue(), metadata.getResources().getFirst().getValue());
            assertEquals("audio/flac", metadata.getResources().getFirst().getProtocolInfo().getContentFormat());
            assertTrue(metadata.getResources().stream().noneMatch(resource -> auto.getValue().equals(resource.getValue())));
            assertEquals(track.getClazz().getValue(), metadata.getClazz().getValue());
            assertEquals(original.size(), track.getResources().size());
            assertTrue(track.getResources().containsAll(original));
            Collections.reverse(track.getResources());
        }
    }

    @Test
    public void testUmsPlaybackChoosesAnAdvertisedFormatAndKeepsUrlAndMetadataTogether() throws Exception
    {
        DtoBuilder builder = new DtoBuilder();
        String base = "http://ums:5001/ums/media/cp/123/variant/";
        Res original = resource("audio/flac", base + "original/song.flac", "DLNA.ORG_CI=0");
        Res mp3 = resource("audio/mpeg", base + "mp3/song.flac.mp3", "DLNA.ORG_CI=1");
        Res lpcm = resource("audio/L16;rate=48000;channels=2", base + "lpcm/song.flac.pcm", "DLNA.ORG_CI=1");
        MusicTrack track = new MusicTrack("123", "0", "Track", "Artist", "Album", "Artist");
        track.addResource(lpcm);
        track.addResource(mp3);
        track.addResource(original);
        ItemDto item = builder.buildItemDto(track, "server");

        assertEquals(original.getValue(), item.streamingURL);
        var playback = builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "http-get:*:audio/L16;rate=44100;channels=2:*,http-get:*:audio/mpeg:*").orElseThrow();
        assertEquals(mp3.getValue(), playback.url());
        var didl = new DIDLParser().parse(playback.metadata()).getItems().getFirst();
        assertEquals(1, didl.getResources().size());
        assertEquals(mp3.getValue(), didl.getResources().getFirst().getValue());
        assertEquals("audio/mpeg", didl.getResources().getFirst().getProtocolInfo().getContentFormat());
        assertEquals(original.getValue(), builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "http-get:*:audio/mpeg:*,http-get:*:audio/flac:*").orElseThrow().url());
        assertEquals(original.getValue(), builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "").orElseThrow().url());
        assertEquals(original.getValue(), builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "rtsp-rtp-udp:*:audio/mpeg:*,http-get:*:audio/aac:*").orElseThrow().url());
    }

    @Test
    public void testUmsPlaybackUsesOriginalFlacWithRendererMimeAlias() throws Exception
    {
        DtoBuilder builder = new DtoBuilder();
        String base = "http://ums:5001/ums/media/cp/123/variant/";
        MusicTrack track = new MusicTrack("123", "0", "Track", "Artist", "Album", "Artist");
        Res original = resource("audio/flac", base + "original/song.flac", "DLNA.ORG_CI=0");
        original.setDuration("0:04:28.000");
        track.addResource(original);
        track.addResource(resource("audio/wav", base + "wav/song.flac.wav", "DLNA.ORG_CI=1"));
        ItemDto item = builder.buildItemDto(track, "server");

        var playback = builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "http-get:*:audio/wav:*,http-get:*:audio/x-flac:*").orElseThrow();
        assertEquals(original.getValue(), playback.url());
        Res selected = new DIDLParser().parse(playback.metadata()).getItems().getFirst().getResources().getFirst();
        assertEquals("audio/x-flac", selected.getProtocolInfo().getContentFormat());
        assertEquals("DLNA.ORG_CI=0", selected.getProtocolInfo().getAdditionalInfo());
        assertEquals("0:04:28.000", selected.getDuration());
        assertEquals("audio/flac", original.getProtocolInfo().getContentFormat());

        var exact = builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "http-get:*:audio/x-flac:*,http-get:*:audio/flac:*").orElseThrow();
        assertEquals("audio/flac", new DIDLParser().parse(exact.metadata()).getItems().getFirst()
                .getResources().getFirst().getProtocolInfo().getContentFormat());
        var fallback = builder.selectUmsPlayback(item.streamingURL, item.currentTrackMetadata,
                () -> "http-get:*:audio/wav:*,http-get:*:audio/x-flac:DLNA.ORG_PN=OTHER").orElseThrow();
        assertEquals(base + "wav/song.flac.wav", fallback.url());
    }

    @Test
    public void testWithoutAutoUsesTheFirstNonemptyAudioForUrlAndFormat()
    {
        DtoBuilder builder = new DtoBuilder();
        MusicTrack track = new MusicTrack();
        track.addResource(resource("image/jpeg", "http://server/cover.jpg"));
        track.addResource(resource("audio/mpeg", ""));
        Res flac = resource("audio/flac", "http://server/original.flac");
        flac.setSampleFrequency(96000L);
        track.addResource(flac);
        track.addResource(resource("audio/mpeg", "http://server/output.mp3"));
        ItemDto dto = builder.buildItemDto(track, "server");
        assertEquals(flac.getValue(), dto.streamingURL);
        assertEquals(flac.getValue(), builder.readStreamingUrl(track));
        assertEquals("audio/flac", dto.audioFormat.contentFormat);
        assertEquals(Long.valueOf(96000), dto.audioFormat.sampleFrequency);
    }

    @Test
    public void testFixedAudioUsesConversionIndicatorForUrlFormatAndMetadata() throws Exception
    {
        DtoBuilder builder = new DtoBuilder();
        MusicTrack track = new MusicTrack("123", "0", "Track", "Artist", "Album", "Artist");
        Res converted = resource("audio/mpeg", "http://server/converted.mp3", "DLNA.ORG_PN=MP3;DLNA.ORG_CI=1");
        Res unmarked = resource("audio/mpeg", "http://server/unmarked.mp3");
        Res differentFormat = resource("audio/wav", "http://server/original.wav", "DLNA.ORG_CI=0");
        Res original = resource("audio/mpeg", "http://server/original.mp3", "DLNA.ORG_CI=0");
        original.setSampleFrequency(48000L);
        List<Res> resources = List.of(converted, unmarked, differentFormat, original);
        track.setResources(new ArrayList<>(resources));

        ItemDto dto = builder.buildItemDto(track, "server");
        assertEquals(original.getValue(), dto.streamingURL);
        assertEquals("audio/mpeg", dto.audioFormat.contentFormat);
        assertEquals(Long.valueOf(48000L), dto.audioFormat.sampleFrequency);
        var metadata = new DIDLParser().parse(dto.currentTrackMetadata).getItems().getFirst();
        assertEquals(original.getValue(), metadata.getResources().getFirst().getValue());
        assertEquals(resources, track.getResources());

        track.getResources().remove(original);
        assertEquals(unmarked.getValue(), builder.readStreamingUrl(track));
        track.getResources().remove(unmarked);
        assertEquals(converted.getValue(), builder.readStreamingUrl(track));
    }

    @Test
    public void testFixedVideoUsesConversionIndicatorWithoutReplacingHlsWithDirectVideo()
    {
        DtoBuilder builder = new DtoBuilder();
        VideoItem item = new VideoItem();
        String hlsMime = "application/vnd.apple.mpegurl";
        Res converted = resource("video/mp4", "http://server/converted.mp4", "DLNA.ORG_CI=1");
        Res hlsConverted = resource(hlsMime, "http://server/converted.m3u8", "DLNA.ORG_CI=1");
        Res original = resource("video/mp4", "http://server/original.mp4", "DLNA.ORG_CI=0");
        Res hlsOriginal = resource(hlsMime, "http://server/original.m3u8", "DLNA.ORG_CI=0");
        item.setResources(new ArrayList<>(List.of(converted, hlsConverted, original, hlsOriginal)));

        assertEquals(original.getValue(), builder.readStreamingUrl(item));
        assertEquals(hlsOriginal.getValue(), builder.readVideo(item).hlsUrl);
        item.getResources().remove(hlsOriginal);
        assertEquals(hlsConverted.getValue(), builder.readVideo(item).hlsUrl);
    }

    @Test
    public void testGenericAndMisleadingUrlsDoNotOverrideAudio()
    {
        DtoBuilder builder = new DtoBuilder();
        MusicTrack track = new MusicTrack();
        track.addResource(resource("*", "http://other/file?path=/ums/media/cp/123/variant/auto/song"));
        track.addResource(resource("*", "http://other/variant/auto/song"));
        track.addResource(resource("*", "invalid URI /ums/media/cp/123/variant/auto/song"));
        track.addResource(resource("audio/mpeg", "http://server/song.mp3"));
        assertEquals("http://server/song.mp3", builder.readStreamingUrl(track));
    }

    @Test
    public void testAutoRadioKeepsItsLiveFlag()
    {
        DtoBuilder builder = new DtoBuilder();
        String xml = radioEntry("http-get:*:*:*").replace("http://radio.example/stream/piano",
                "http://ums:5001/ums/media/cp/123/variant/auto/radio");
        ItemDto dto = builder.extractXmlAsMusicItem(xml);
        assertTrue(dto.streamingURL.contains("/variant/auto/"));
        assertEquals("Auto", dto.audioFormat.contentFormat);
        assertTrue(dto.audioFormat.isStreaming);
    }

    @Test
    public void testUmsRadioPrefersOriginalAudioWithMatchingPlaybackMetadata() throws Exception
    {
        DtoBuilder builder = new DtoBuilder();
        String base = "http://ums:5001/ums/media/cp/123/variant/";
        String autoUrl = base + "auto/mellowsmoothjazz";
        String originalUrl = base + "original/mellowsmoothjazz";
        String xml = radioEntry("http-get:*:*:*")
                .replace("Radio Art - Piano", "Mellow Smooth Jazz")
                .replace("http://radio.example/stream/piano", autoUrl)
                .replace("</item>", "<res protocolInfo=\"http-get:*:audio/mpeg:*\">" + originalUrl + "</res>"
                        + "<res protocolInfo=\"http-get:*:image/jpeg:*\">http://ums:5001/cover.jpg</res></item>");

        var station = new DIDLParser().parse(xml).getItems().getFirst();
        ItemDto dto = builder.buildItemDto(station, "server");

        assertEquals(originalUrl, dto.streamingURL);
        assertEquals("audio/mpeg", dto.audioFormat.contentFormat);
        assertTrue(dto.audioFormat.isStreaming);
        var metadata = new DIDLParser().parse(dto.currentTrackMetadata).getItems().getFirst();
        assertEquals("Mellow Smooth Jazz", metadata.getTitle());
        assertEquals(station.getClazz().getValue(), metadata.getClazz().getValue());
        assertEquals(2, metadata.getResources().size());
        assertEquals(originalUrl, metadata.getResources().getFirst().getValue());
        assertEquals("audio/mpeg", metadata.getResources().getFirst().getProtocolInfo().getContentFormat());
        assertEquals(3, station.getResources().size());
    }

    @Test
    public void testUmsRadioUsesDlnaConversionIndicatorBeforeLegacyUrl() throws Exception
    {
        DtoBuilder builder = new DtoBuilder();
        String base = "http://ums:5001/ums/media/cp/123/variant/";
        String originalUrl = "http://ums:5001/media/radio.mp3";
        String oldOriginalUrl = base + "original/legacy";
        String originalResource = "<res protocolInfo=\"http-get:*:audio/mpeg:DLNA.ORG_CI=0\">" + originalUrl + "</res>";
        String xml = radioEntry("http-get:*:*:*")
                .replace("http://radio.example/stream/piano", base + "auto/radio")
                .replace("</item>",
                        "<res protocolInfo=\"http-get:*:audio/mpeg:DLNA.ORG_CI=1\">" + base + "original/radio</res>"
                        + "<res protocolInfo=\"http-get:*:audio/mpeg:*\">" + oldOriginalUrl + "</res>"
                        + originalResource + "</item>");

        ItemDto dto = builder.extractXmlAsMusicItem(xml);

        assertEquals(originalUrl, dto.streamingURL);
        var metadata = new DIDLParser().parse(dto.currentTrackMetadata).getItems().getFirst();
        assertEquals(3, metadata.getResources().size());
        var selected = metadata.getResources().getFirst();
        assertEquals(originalUrl, selected.getValue());
        assertEquals("DLNA.ORG_CI=0", selected.getProtocolInfo().getAdditionalInfo());

        assertEquals(oldOriginalUrl, builder.extractXmlAsMusicItem(xml.replace(originalResource, "")).streamingURL);
    }

    private Res resource(String mime, String url)
    {
        return resource(mime, url, "*");
    }

    private Res resource(String mime, String url, String additionalInfo)
    {
        Res resource = new Res();
        resource.setProtocolInfo(new ProtocolInfo("http-get:*:" + mime + ":" + additionalInfo));
        resource.setValue(url);
        return resource;
    }

    private String radioEntry(String protocolInfo)
    {
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
                + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"pl$3$1\" parentID=\"pl$3\" restricted=\"1\">"
                + "<dc:title>Radio Art - Piano</dc:title>"
                + "<upnp:genre>classic rock / oldies</upnp:genre>"
                + "<upnp:rating>4</upnp:rating>"
                + "<upnp:class>object.item.audioItem.audioBroadcast</upnp:class>"
                + "<res protocolInfo=\"" + protocolInfo + "\">http://radio.example/stream/piano</res>"
                + "</item></DIDL-Lite>";
    }

    private Property<URI> albumArtUri(String uri, String dlnaProfile)
    {
        Property<URI> property = new Property.UPNP.ALBUM_ART_URI(URI.create(uri));
        if (dlnaProfile != null)
        {
            property.addAttribute(new Property.DLNA.PROFILE_ID(
                    new DIDLAttribute(Property.DLNA.NAMESPACE.URI, "dlna", dlnaProfile)));
        }
        return property;
    }

    private Res buildResObject(String duration)
    {
        Res res = new Res();
        res.setProtocolInfo(new ProtocolInfo("*:*:audio:*"));
        res.setBitsPerSample(2L);
        res.setBitrate(192 * 125L);
        res.setSampleFrequency(1140L);
        res.setNrAudioChannels(2L);
        res.setDuration(duration);
        return res;
    }
}
