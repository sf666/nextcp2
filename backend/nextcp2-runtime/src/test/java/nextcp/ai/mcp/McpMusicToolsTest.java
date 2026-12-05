package nextcp.ai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.List;
import nextcp.config.SpringAiConfig;
import nextcp.domainmodel.device.mediaserver.search.SearchSupport;
import nextcp.dto.Config;
import nextcp.dto.ContainerItemDto;
import nextcp.dto.ItemDto;
import nextcp.dto.McpConfig;
import nextcp.rest.DtoBuilder;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.DeviceRegistry;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.device.mediarenderer.playlist.CpPlaylistService;
import nextcp.upnp.device.mediarenderer.playlist.OhPlaylistBridge;
import nextcp.upnp.device.mediaserver.MediaServerDevice;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.PlaylistService;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.actions.IdOutput;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.actions.InsertInput;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.actions.InsertOutput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.ContentDirectoryService;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.GetSearchCapabilitiesOutput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.SearchInput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.SearchOutput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.test.util.ReflectionTestUtils;

class McpMusicToolsTest {
	private static final String TRACK_CLASS = "object.item.audioItem.musicTrack";
	private static final String ALBUM_CLASS = "object.container.album.musicAlbum";
	private static final String MEDIA_URL = "http://media.example/";

	private final McpDevices tools = new McpDevices();
	private final ContentDirectoryService contentDirectory = mock(ContentDirectoryService.class);
	private final MediaServerDevice server = mock(MediaServerDevice.class);
	private final MediaRendererDevice renderer = mock(MediaRendererDevice.class);
	private final CpPlaylistService queue = mock(CpPlaylistService.class);
	private final McpConfig config = new McpConfig();
	private ToolCallback[] callbacks;

	@BeforeEach
	void configure() {
		var deviceRegistry = mock(DeviceRegistry.class);
		var settings = new Config();
		settings.mcpConfig = config;
		config.selectedServerUdn = "server";
		config.selectedRendererUdn = "renderer";
		var messages = new ResourceBundleMessageSource();
		messages.setBasename("messages");
		ReflectionTestUtils.setField(tools, "config", settings);
		ReflectionTestUtils.setField(tools, "deviceRegistry", deviceRegistry);
		ReflectionTestUtils.setField(tools, "messageSource", messages);

		when(deviceRegistry.getAvailableMediaServer()).thenReturn(List.of(server));
		when(deviceRegistry.getAvailableMediaRenderer()).thenReturn(List.of(renderer));
		when(server.getUdnAsString()).thenReturn("server");
		when(server.getFriendlyName()).thenReturn("Media server");
		when(server.getDtoBuilder()).thenReturn(new DtoBuilder());
		when(renderer.getUdnAsString()).thenReturn("renderer");
		when(renderer.getFriendlyName()).thenReturn("Player");
		when(renderer.getPlaylist()).thenReturn(queue);
		when(renderer.getPlaylistServiceBridge()).thenReturn(queue);
		doCallRealMethod().when(renderer).playTrack(any());
		doCallRealMethod().when(renderer).playContainer(any(), any());
		var capabilities = new GetSearchCapabilitiesOutput();
		capabilities.SearchCaps = "upnp:class,dc:title";
		when(contentDirectory.getSearchCapabilities()).thenReturn(capabilities);
		var search = new SearchSupport(contentDirectory, server);
		when(server.searchMusicByTitle(anyString(), anyBoolean(), anyLong()))
			.thenAnswer(call -> search.searchMusicByTitle(call.getArgument(0), call.getArgument(1), call.getArgument(2)));
		callbacks = new SpringAiConfig().upnpControlPointTools(tools).getToolCallbacks();
	}

	@Test
	void searchesSongsByTitleAndArtistWithoutRequiringARenderer() throws Exception {
		config.selectedRendererUdn = null;
		when(contentDirectory.search(any())).thenReturn(didl(
			song("first", "Say \"Hello\"", "First Artist"),
			song("second", "Say \"Hello\"", "Second Artist")));

		String response = call("search_songs_on_server", "Say \"Hello\"", "Second Artist", null);

		assertTrue(response.contains("Second Artist (Demo Album) [object ID: second]"), response);
		assertFalse(response.contains("First Artist"), response);
		assertFalse(response.contains(MEDIA_URL), response);
		var search = ArgumentCaptor.forClass(SearchInput.class);
		verify(contentDirectory).search(search.capture());
		assertEquals("0", search.getValue().ContainerID);
		assertEquals("( upnp:class = \"object.item.audioItem.musicTrack\" and dc:title contains \"Say \"\"Hello\"\"\")",
			search.getValue().SearchCriteria);
		verifyNoInteractions(queue);
	}

	@Test
	void waitsForAnExplicitChoiceWhenSongTitlesAreEqual() throws Exception {
		when(contentDirectory.search(any())).thenReturn(didl(
			song("first", "Overture", "First Artist"),
			song("second", "Overture", "Second Artist")));

		String response = call("play_song_on_renderer", "Overture", null, null);
		assertTrue(response.contains("Choose a match"), response);
		assertTrue(response.contains("object ID: first"), response);
		assertTrue(response.contains("object ID: second"), response);
		verifyNoInteractions(queue);

		response = call("play_song_on_renderer", "Overture", null, "second");
		assertTrue(response.contains("Player accepted the playback command for Overture"), response);
		var metadata = ArgumentCaptor.forClass(String.class);
		verify(queue).playResource(eq(MEDIA_URL + "second.mp3"), metadata.capture());
		assertTrue(metadata.getValue().contains("Second Artist"));
	}

	@Test
	void searchesAlbumsAndPlaysTheExactTitleInServerTrackOrder() throws Exception {
		when(contentDirectory.search(any())).thenReturn(didl(
			album("live", "Demo Album Live"), album("studio", "Demo Album")));
		var tracks = new ContainerItemDto();
		tracks.items = List.of(track("two"), track("one"));
		when(server.browseChildren("studio", 0)).thenReturn(tracks);

		String response = call("search_albums_on_server", "Demo Album", null, null);
		assertTrue(response.contains("Demo Album — First Artist [object ID: studio]"), response);
		assertTrue(response.contains("object ID: live"), response);
		verifyNoInteractions(queue);

		response = call("play_album_on_renderer", "Demo Album", null, null);
		assertTrue(response.contains("Player accepted the playback command for Demo Album"), response);
		verify(server).browseChildren("studio", 0);
		var content = ArgumentCaptor.forClass(ContainerItemDto.class);
		verify(queue).insertAndPlayContainer(content.capture(), eq(false));
		assertEquals(List.of("two", "one"), content.getValue().items.stream().map(item -> item.objectID).toList());
	}

	@Test
	void leavesTheQueueAloneForEmptyAlbumsAndSearchFailures() throws Exception {
		when(contentDirectory.search(any())).thenReturn(didl(album("empty", "Empty Album")))
			.thenThrow(new GenActionException(708, "Unsupported search criteria"));
		var tracks = new ContainerItemDto();
		tracks.items = List.of();
		when(server.browseChildren("empty", 0)).thenReturn(tracks);

		assertTrue(call("play_album_on_renderer", "Empty Album", null, null).contains("has no playable tracks"));
		assertTrue(call("play_song_on_renderer", "Overture", null, null).contains("Unsupported search criteria"));
		verifyNoInteractions(queue);
	}

	@Test
	void replacesTheOpenHomeQueueAndStartsFromTheFirstAlbumTrack() throws Exception {
		var nativePlaylist = mock(PlaylistService.class);
		var first = new InsertOutput();
		first.NewId = 101L;
		var second = new InsertOutput();
		second.NewId = 102L;
		var current = new IdOutput();
		current.Value = 0L;
		when(nativePlaylist.id()).thenReturn(current);
		when(nativePlaylist.insert(any())).thenReturn(first, second);
		var nativeQueue = new OhPlaylistBridge(nativePlaylist, new DtoBuilder(), renderer);
		when(renderer.getPlaylistServiceBridge()).thenReturn(nativeQueue);
		when(contentDirectory.search(any())).thenReturn(didl(album("studio", "Demo Album")));
		var tracks = new ContainerItemDto();
		tracks.items = List.of(track("one"), track("two"));
		when(server.browseChildren("studio", 0)).thenReturn(tracks);

		assertTrue(call("play_album_on_renderer", "Demo Album", null, null).contains("accepted the playback command"));

		var order = inOrder(nativePlaylist);
		var inserts = ArgumentCaptor.forClass(InsertInput.class);
		order.verify(nativePlaylist).deleteAll();
		order.verify(nativePlaylist).setShuffle(any());
		order.verify(nativePlaylist, times(2)).insert(inserts.capture());
		order.verify(nativePlaylist).play();
		assertEquals(List.of(0L, 101L), inserts.getAllValues().stream().map(input -> input.AfterId).toList());
		assertEquals(List.of(MEDIA_URL + "one.mp3", MEDIA_URL + "two.mp3"),
			inserts.getAllValues().stream().map(input -> input.Uri).toList());
	}

	private String call(String name, String title, String artist, String id) throws Exception {
		ToolCallback tool = Arrays.stream(callbacks).filter(callback -> callback.getToolDefinition().name().equals(name))
			.findFirst().orElseThrow();
		var mapper = new ObjectMapper();
		var schema = mapper.readTree(tool.getToolDefinition().inputSchema());
		var args = mapper.createObjectNode();
		args.put(schema.get("required").get(0).asText(), title);
		for (var property : schema.get("properties").properties()) {
			String description = property.getValue().get("description").asText();
			if (artist != null && description.endsWith("artist, if known")) {
				args.put(property.getKey(), artist);
			} else if (id != null && description.startsWith("The UPnP object ID")) {
				args.put(property.getKey(), id);
			}
		}
		return tool.call(args.toString());
	}

	private static ItemDto track(String id) {
		var track = new ItemDto();
		track.objectID = id;
		track.objectClass = TRACK_CLASS;
		track.streamingURL = MEDIA_URL + id + ".mp3";
		return track;
	}

	private static String song(String id, String title, String artist) {
		return """
			<item id="%s" parentID="0" restricted="1">
			  <dc:title>%s</dc:title><upnp:class>%s</upnp:class>
			  <upnp:artist>%s</upnp:artist><upnp:album>Demo Album</upnp:album>
			  <res protocolInfo="http-get:*:audio/mpeg:*">%s</res>
			</item>
			""".formatted(id, title, TRACK_CLASS, artist, MEDIA_URL + id + ".mp3");
	}

	private static String album(String id, String title) {
		return """
			<container id="%s" parentID="0" restricted="1">
			  <dc:title>%s</dc:title><upnp:class>%s</upnp:class><upnp:artist>First Artist</upnp:artist>
			</container>
			""".formatted(id, title, ALBUM_CLASS);
	}

	private static SearchOutput didl(String... entries) {
		var result = new SearchOutput();
		result.Result = """
			<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
			 xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
			%s</DIDL-Lite>""".formatted(String.join("", entries));
		result.NumberReturned = (long) entries.length;
		result.TotalMatches = result.NumberReturned;
		return result;
	}
}
