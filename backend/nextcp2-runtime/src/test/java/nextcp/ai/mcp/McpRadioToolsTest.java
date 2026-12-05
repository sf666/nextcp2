package nextcp.ai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import nextcp.config.SpringAiConfig;
import nextcp.domainmodel.device.mediaserver.search.SearchSupport;
import nextcp.domainmodel.device.services.IRadioService;
import nextcp.dto.Config;
import nextcp.dto.ItemDto;
import nextcp.dto.McpConfig;
import nextcp.dto.PlayRequestDto;
import nextcp.dto.SearchRequestDto;
import nextcp.rest.DtoBuilder;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.DeviceRegistry;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.device.mediaserver.MediaServerDevice;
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

class McpRadioToolsTest {
	private static final String BROADCAST_CLASS = "object.item.audioItem.audioBroadcast";
	private static final String RENDERER_NAME = "Living room player";
	private static final String SERVER_NAME = "Media server";
	private static final String BEST_URL = "http://media.example/jazz-best.mp3";

	private final McpDevices tools = new McpDevices();
	private final ContentDirectoryService contentDirectory = mock(ContentDirectoryService.class);
	private final MediaServerDevice server = mock(MediaServerDevice.class);
	private final MediaRendererDevice renderer = mock(MediaRendererDevice.class);
	private final DeviceRegistry registry = mock(DeviceRegistry.class);

	@BeforeEach
	void configure() {
		var configuration = new Config();
		configuration.mcpConfig = new McpConfig();
		configuration.mcpConfig.selectedServerUdn = "server";
		configuration.mcpConfig.selectedRendererUdn = "renderer";
		var messages = new ResourceBundleMessageSource();
		messages.setBasename("messages");
		ReflectionTestUtils.setField(tools, "config", configuration);
		ReflectionTestUtils.setField(tools, "deviceRegistry", registry);
		ReflectionTestUtils.setField(tools, "messageSource", messages);

		when(registry.getAvailableMediaServer()).thenReturn(List.of(server));
		when(registry.getAvailableMediaRenderer()).thenReturn(List.of(renderer));
		when(server.getUdnAsString()).thenReturn("server");
		when(server.getFriendlyName()).thenReturn(SERVER_NAME);
		when(renderer.getUdnAsString()).thenReturn("renderer");
		when(renderer.getFriendlyName()).thenReturn(RENDERER_NAME);
		when(server.getDtoBuilder()).thenReturn(new DtoBuilder());
		var caps = new GetSearchCapabilitiesOutput();
		caps.SearchCaps = "upnp:class,dc:title,upnp:rating";
		when(contentDirectory.getSearchCapabilities()).thenReturn(caps);
		var search = new SearchSupport(contentDirectory, server);
		when(server.findRadioBroadcasts(any())).thenAnswer(call -> search.findRadioBroadcasts(call.getArgument(0)));
	}

	@Test
	void playsTheHighestRatedBroadcastWhenWordsAreReordered() throws Exception {
		when(contentDirectory.search(any())).thenReturn(didl(), didl(
			item("1", "Mellow Smooth Jazz", BROADCAST_CLASS, 2, "http://media.example/jazz.mp3"),
			item("2", "Mellow Smooth Jazz Plus", BROADCAST_CLASS, 5, BEST_URL),
			item("3", "Smooth Rock", BROADCAST_CLASS, 5, "http://media.example/rock.mp3"),
			item("4", "Mellow Smooth Jazz Song", "object.item.audioItem.musicTrack", 5, "http://media.example/song.mp3")));
		when(renderer.playStream(any())).thenReturn(true);

		String response = callRadioTool("play_radio_on_renderer", "Smooth Mellow Jazz");

		assertTrue(response.contains(RENDERER_NAME + " accepted the playback command for Mellow Smooth Jazz Plus (5 out of 5 stars)"), response);
		var searches = ArgumentCaptor.forClass(SearchInput.class);
		verify(contentDirectory, times(2)).search(searches.capture());
		assertEquals("upnp:class = \"" + BROADCAST_CLASS + "\" and dc:title contains \"Smooth Mellow Jazz\"", searches.getAllValues().getFirst().SearchCriteria);
		assertEquals("upnp:class = \"" + BROADCAST_CLASS + "\" and dc:title contains \"smooth\"", searches.getValue().SearchCriteria);
		assertEquals(0L, searches.getValue().RequestedCount);
		var request = ArgumentCaptor.forClass(PlayRequestDto.class);
		verify(renderer).playStream(request.capture());
		assertEquals(BEST_URL, request.getValue().streamUrl);
		assertTrue(request.getValue().streamMetadata.contains("Mellow Smooth Jazz Plus"));
	}

	@Test
	void canSearchAndRankWithoutStartingPlayback() throws Exception {
		when(contentDirectory.search(any())).thenReturn(didl(
			item("1", "Jazz Low", BROADCAST_CLASS, 1, "http://media.example/jazz.mp3"),
			item("2", "Jazz High", BROADCAST_CLASS, 5, BEST_URL)));

		String response = callRadioTool("search_radio_on_server", "Jazz");

		assertTrue(response.indexOf("Jazz High (5 out of 5 stars)") < response.indexOf("Jazz Low (1 out of 5 stars)"), response);
		assertTrue(response.contains("Jazz High (5 out of 5 stars)"), response);
		assertTrue(response.contains("Jazz Low (1 out of 5 stars)"), response);
		assertFalse(response.contains(BEST_URL), response);
		verify(renderer, never()).playStream(any());
	}

	@Test
	void libraryRadioSearchKeepsItsScopeAndPagesRankedResults() {
		when(contentDirectory.hasAction("Search")).thenReturn(true);
		when(contentDirectory.search(any())).thenReturn(didl(
			item("1", "Jazz Low", BROADCAST_CLASS, 1, "http://media.example/jazz.mp3"),
			item("2", "Jazz High", BROADCAST_CLASS, 5, BEST_URL),
			item("3", "Jazz Middle", BROADCAST_CLASS, 3, "http://media.example/jazz-middle.mp3")));
		var request = new SearchRequestDto();
		request.parentObjectID = "radio-folder";
		request.searchRequest = "Jazz";
		request.startElement = 1L;
		request.requestCount = 2L;

		var result = new SearchSupport(contentDirectory, server).searchAllRadio(request);

		assertEquals(3, result.radioItemsTotal);
		assertEquals(List.of("Jazz Middle", "Jazz Low"), result.radioItems.stream().map(station -> station.title).toList());
		assertTrue(result.musicItems.isEmpty());
		var search = ArgumentCaptor.forClass(SearchInput.class);
		verify(contentDirectory).search(search.capture());
		assertEquals("radio-folder", search.getValue().ContainerID);
		assertEquals("upnp:class = \"" + BROADCAST_CLASS + "\" and dc:title contains \"Jazz\"", search.getValue().SearchCriteria);
	}

	@Test
	void doesNotPlayOnMissingBroadcastOrFailedSearch() {
		when(contentDirectory.search(any())).thenReturn(didl(
			item("1", "Jazz", "object.item.audioItem.musicTrack", 5, "http://media.example/song.mp3")))
			.thenThrow(new GenActionException(708, "Unsupported search criteria"));

		assertEquals("No playable radio station matched Jazz on " + SERVER_NAME + ".", tools.playRadioStation("Jazz"));
		assertEquals("Radio station search failed on " + SERVER_NAME + ". Unsupported search criteria", tools.playRadioStation("Jazz"));
		verify(renderer, never()).playStream(any());
	}

	@Test
	void reportsWhenTheSelectedRendererCannotPlayTheStation() {
		when(contentDirectory.search(any())).thenReturn(didl(item("2", "Jazz", BROADCAST_CLASS, 5, BEST_URL)));

		assertEquals(RENDERER_NAME + " could not play Jazz through its radio or playback services.", tools.playRadioStation("Jazz"));
	}

	@Test
	void requiresAnExplicitRendererSelectionEvenWhenAPlayerIsAvailable() {
		Config configuration = (Config) ReflectionTestUtils.getField(tools, "config");
		configuration.mcpConfig.selectedRendererUdn = null;

		assertEquals("No media player was selected. Please select a media player first.", tools.playRadioStation("Jazz"));
		verify(contentDirectory, never()).search(any());
		verify(renderer, never()).playStream(any());
	}

	@Test
	void listsPresetsFromTheCurrentlySelectedPlayer() {
		var radio = mock(IRadioService.class);
		var preset = new ItemDto();
		preset.title = "Jazz Preset";
		when(renderer.getRadioServiceBridge()).thenReturn(radio);
		when(radio.getRadioStations()).thenReturn(List.of(preset));

		assertEquals(List.of(preset), tools.listMediaRendererRadioStation());

		var otherRenderer = mock(MediaRendererDevice.class);
		when(otherRenderer.getUdnAsString()).thenReturn("other-player");
		when(otherRenderer.getFriendlyName()).thenReturn("Other player");
		when(registry.getAvailableMediaRenderer()).thenReturn(List.of(renderer, otherRenderer));
		tools.selectMediaRenderer("other-player");

		assertTrue(tools.listMediaRendererRadioStation().isEmpty());
		verify(radio, times(1)).getRadioStations();
	}

	@Test
	void presetPlaybackCompatibilityToolReportsUnavailability() throws Exception {
		String response = callRadioTool("play_preset_radio_on_renderer", Map.of("title", "Jazz Preset"));

		assertTrue(response.contains("Playback of renderer presets is unavailable"), response);
		verify(renderer, never()).playStream(any());
		verify(renderer, never()).getRadioServiceBridge();
	}

	@Test
	void readsSavedDeviceSelectionsAsStatus() {
		assertEquals("The selected player is " + RENDERER_NAME + ".", tools.getSelectedMediaRenderer());
		assertEquals("The selected media server is " + SERVER_NAME + ".", tools.getSelectedMediaServer());
	}

	private String callRadioTool(String name, Object input) throws Exception {
		ToolCallback tool = Arrays.stream(new SpringAiConfig().upnpControlPointTools(tools).getToolCallbacks())
			.filter(callback -> callback.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
		var mapper = new ObjectMapper();
		String parameter = mapper.readTree(tool.getToolDefinition().inputSchema()).get("required").get(0).asText();
		return tool.call(mapper.writeValueAsString(Map.of(parameter, input)));
	}

	private static String item(String id, String title, String objectClass, int rating, String url) {
		return """
			<item id="%s" parentID="0" restricted="1">
			  <dc:title>%s</dc:title><upnp:class>%s</upnp:class><upnp:rating>%s</upnp:rating>
			  <res protocolInfo="http-get:*:audio/mpeg:*">%s</res>
			</item>
			""".formatted(id, title, objectClass, rating, url);
	}

	private static SearchOutput didl(String... items) {
		var output = new SearchOutput();
		output.Result = """
			<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
			 xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
			%s</DIDL-Lite>""".formatted(String.join("", items));
		output.NumberReturned = (long) items.length;
		output.TotalMatches = output.NumberReturned;
		return output;
	}
}
