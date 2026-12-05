package nextcp.ai.mcp;

import static nextcp.domainmodel.device.mediaserver.search.SearchSupport.ALBUM_CLASS;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.jupnp.support.model.container.MusicAlbum;
import org.jupnp.support.model.item.MusicTrack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import jakarta.annotation.PostConstruct;
import nextcp.config.FileConfigPersistence;
import nextcp.dto.Config;
import nextcp.dto.ContainerItemDto;
import nextcp.dto.McpConfig;
import nextcp.dto.MediaRendererDto;
import nextcp.dto.MediaServerDto;
import nextcp.dto.ItemDto;
import nextcp.dto.PlayRequestDto;
import nextcp.rest.DtoBuilder;
import nextcp.upnp.device.DeviceRegistry;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.device.mediaserver.MediaServerDevice;
import nextcp.util.FailureReason;

/**
 * Exposes UPnP device selection, media search, and playback through MCP.
 *
 * These services are intended to be called by the LLM when it needs to manage
 * or interact with UPnP devices in the system.
 *
 * <p>The selection is persisted to {@link McpConfig#selectedRendererUdn} /
 * {@link McpConfig#selectedServerUdn} so it survives a backend restart. On
 * startup the persisted UDNs are resolved against the {@link DeviceRegistry};
 * if the device is not yet discovered the selection stays unresolved and is
 * re-resolved lazily on the next access.
 */
@Service
public class McpDevices {

	private static final Logger log = LoggerFactory.getLogger(McpDevices.class);
	private static final long MUSIC_SEARCH_LIMIT = 100;

	@Autowired
	private DeviceRegistry deviceRegistry = null;

	@Autowired
	private DtoBuilder dtoBuilder;

	@Autowired
	private MessageSource messageSource;

	@Autowired
	private Config config;

	@Autowired
	private FileConfigPersistence configPersistence;

	private MediaRendererDevice selectedMediaRenderer = null;

	private MediaServerDevice selectedMediaServer = null;

	/**
	 * After bean initialization, try to resolve the persisted UDNs against the
	 * UPnP {@link DeviceRegistry}. UPnP discovery may not have completed yet at
	 * this point. The tools resolve the persisted UDN on demand in that case.
	 */
	@PostConstruct
	private void restoreSelectionFromConfig() {
		McpConfig mcp = getMcpConfig();
		if (mcp == null) {
			return;
		}
		if (mcp.selectedRendererUdn != null && !mcp.selectedRendererUdn.isBlank()) {
			MediaRendererDevice device = resolveRendererByUdn(mcp.selectedRendererUdn);
			if (device != null) {
				selectedMediaRenderer = device;
				log.info("Restored selected Media Renderer from config: udn={}, friendlyName={}", device.getUdnAsString(), device.getFriendlyName());
			} else {
				log.info("Persisted Media Renderer UDN {} not yet available in registry; will resolve lazily", mcp.selectedRendererUdn);
			}
		}
		if (mcp.selectedServerUdn != null && !mcp.selectedServerUdn.isBlank()) {
			MediaServerDevice device = resolveServerByUdn(mcp.selectedServerUdn);
			if (device != null) {
				selectedMediaServer = device;
				log.info("Restored selected Media Server from config: udn={}, friendlyName={}", device.getUdnAsString(), device.getFriendlyName());
			} else {
				log.info("Persisted Media Server UDN {} not yet available in registry; will resolve lazily", mcp.selectedServerUdn);
			}
		}
	}

	@Tool(name = "list_renderer_radio_station", description = """
		Use when the user asks which radio presets are saved on the selected player.
		Lists the player's own presets and returns an empty list if the player has no radio service.
		For stations in the media server library, use search_radio_on_server to find them or play_radio_on_renderer to play one by name.
		""")
	public Collection<ItemDto> listMediaRendererRadioStation() {
		log.info("UPnP command received: list_renderer_radio_station. List Radio Stations provided by media renderer.");
		var radio = requireRenderer().getRadioServiceBridge();
		return radio == null ? List.of() : radio.getRadioStations();
	}

		
	// Renderer
	//
	@Tool(name = "list_renderers", description = """
		Use when the user asks which players are available or names a speaker or player to use.
		Lists discovered UPnP players with their names and UDNs. Use selected_renderer for the active player.
		""")
	public Collection<MediaRendererDto> listMediaRenderer() {
		log.info("UPnP command received: list_renderers. List all available Media Renderer");

		Collection<MediaRendererDto> devices = dtoBuilder.getMediaRendererAsDto(deviceRegistry.getAvailableMediaRenderer());		

		return devices;
	}

	@Tool(name = "selected_renderer", description = """
		Use when the user asks which player or speaker nextCP/2 is controlling.
		Reports the saved playback target and whether it is available. Reading the selection has no playback effect.
		""")
	public String getSelectedMediaRenderer() {
		log.info("UPnP command received: selected_renderer. Get selected Media Renderer");
		try {
			return message("mcp.device.renderer.selected.response", requireRenderer().getFriendlyName());
		} catch (IllegalStateException e) {
			return e.getMessage();
		}
	}

	@Tool(name = "select_renderer", description = """
		Use when the user chooses the player or speaker for playback. Saves that player as the target for future MCP calls.
		Resolve a player name with list_renderers and pass the exact UDN from that result. Selecting a player alone leaves playback as it is.
		""")
	public String selectMediaRenderer(
		@ToolParam(description = "The selected player's UDN copied from list_renderers", required = true) String udn) {
		log.info("UPnP command received: select_renderer. Select Media Renderer - {}", udn);
		var found = deviceRegistry.getAvailableMediaRenderer().stream().filter(renderer -> renderer.getUdnAsString().equals(udn))
			.findFirst();

		if (found.isPresent()) {
			selectedMediaRenderer = found.get();
			persistRendererUdn(selectedMediaRenderer.getUdnAsString());
			return messageSource.getMessage("mcp.device.renderer.select.response",
				new Object[] { selectedMediaRenderer.getFriendlyName() }, Locale.ROOT);
		} else {
			// Unknown UDN; produce a friendly response using the requested UDN so
			// the LLM can see what it tried to select. Existing selection stays
			// untouched - we don't clear a valid selection on a typo.
			return messageSource.getMessage("mcp.device.renderer.select.notFound.response", new Object[] { udn }, Locale.ROOT);
		}
	}

	// Server
	//
	@Tool(name = "list_server", description = """
		Use when the user asks which media libraries are available or names a media server to use.
		Lists discovered UPnP media servers with their names and UDNs. Use selected_server for the active media library.
		""")
	public Collection<MediaServerDto> listMediaServer() {
		log.info("Command received: list_server. List all available Media Server");

		Collection<MediaServerDto> devices = dtoBuilder.getMediaServerAsDto(deviceRegistry.getAvailableMediaServer());

		return devices;
	}

	@Tool(name = "selected_server", description = """
		Use when the user asks which media server or library nextCP/2 is searching.
		Reports the saved media source and whether it is available.
		""")
	public String getSelectedMediaServer() {
		log.info("UPnP command received: selected_server. Deliver selected Media Server ...");
		try {
			return message("mcp.device.server.selected.response", requireServer().getFriendlyName());
		} catch (IllegalStateException e) {
			return e.getMessage();
		}
	}

	@Tool(name = "select_server", description = """
		Use when the user chooses the media server or library to search. Saves that server as the source for future MCP calls.
		Resolve a server name with list_server and pass the exact UDN from that result.
		""")
	public String selectMediaServer(
		@ToolParam(description = "The selected media server's UDN copied from list_server", required = true) String udn) {
		log.info("UPnP command received: Select Media Server - {}", udn);
		var found = deviceRegistry.getAvailableMediaServer().stream().filter(server -> server.getUdnAsString().equals(udn))
			.findFirst();

		if (found.isPresent()) {
			selectedMediaServer = found.get();
			persistServerUdn(selectedMediaServer.getUdnAsString());
			return messageSource.getMessage("mcp.device.server.select.response",
				new Object[] { selectedMediaServer.getFriendlyName() }, Locale.ROOT);
		} else {
			// Unknown UDN; keep existing selection intact.
			return messageSource.getMessage("mcp.device.server.select.notFound.response", new Object[] { udn }, Locale.ROOT);
		}
	}

	@Tool(name = "search_radio_on_server", description = """
		Use when the user asks whether the selected media library has a radio station or wants a list of matching stations.
		Returns up to ten playable stations ranked by star rating without starting playback. For a request to play a station,
		use play_radio_on_renderer directly.
		""")
	public String searchRadioStations(@ToolParam(description = "The station name or part of it, for example Smooth Mellow Jazz", required = true) String stationName) {
		try {
			return findRadioStations(stationName).stream().limit(10).map(this::describeStation).collect(Collectors.joining("\n"));
		} catch (IllegalArgumentException | IllegalStateException e) {
			return e.getMessage();
		}
	}

	@Tool(name = "play_radio_on_renderer", description = """
		Use when the user asks to play a named radio station, for example "Play the radio station Smooth Mellow Jazz".
		Searches the selected media server and plays the highest-rated matching station on the selected player in one call.
		Pass the station name as spoken. For a named recording or album, use play_song_on_renderer or play_album_on_renderer.
		""")
	public String playRadioStation(@ToolParam(description = "Only the station name, for example Smooth Mellow Jazz", required = true) String stationName) {
		MediaRendererDevice renderer;
		ItemDto station;
		try {
			renderer = requireRenderer();
			station = findRadioStations(stationName).getFirst();
		} catch (IllegalArgumentException | IllegalStateException e) {
			return e.getMessage();
		}

		try {
			var request = new PlayRequestDto(renderer.getAsDto(), station.streamingURL, station.currentTrackMetadata);
			if (renderer.playStream(request)) {
				return message("mcp.radio.play.accepted", describeStation(station), renderer.getFriendlyName());
			}
			return message("mcp.radio.play.unavailable", station.title, renderer.getFriendlyName());
		} catch (RuntimeException e) {
			String reason = FailureReason.of(e);
			log.warn("Radio playback failed on {}: {}", renderer.getFriendlyName(), reason);
			return message("mcp.radio.play.failed", station.title, renderer.getFriendlyName(), reason);
		}
	}

	@Tool(name = "search_songs_on_server", description = """
		Use when the user asks to find songs or check which recordings are available on the selected media server.
		Searches by full or partial song title and accepts an optional artist filter. Returns up to ten matches with
		their artist, album and object ID without starting playback. To play a song, use play_song_on_renderer directly.
		""")
	public String searchSongs(
		@ToolParam(description = "The song title or part of it") String title,
		@ToolParam(description = "The song artist, if known", required = false) String artist) {
		return searchMusic(title, artist, false);
	}

	@Tool(name = "search_albums_on_server", description = """
		Use when the user asks to find albums or check which editions are available on the selected media server.
		Searches by full or partial album title and accepts an optional album artist filter. Returns up to ten matches with
		their artist and object ID without starting playback. To play an album, use play_album_on_renderer directly.
		""")
	public String searchAlbums(
		@ToolParam(description = "The album title or part of it") String title,
		@ToolParam(description = "The album artist, if known", required = false) String artist) {
		return searchMusic(title, artist, true);
	}

	@Tool(name = "play_song_on_renderer", description = """
		Use when the user asks to play a single song or track by title. Searches the selected media server and plays
		the matching recording on the selected player in one call. Pass the title and, if known, the artist separately.
		If the tool returns a list of choices, ask which recording to play and retry with its object ID and the original query.
		""")
	public String playSong(
		@ToolParam(description = "Only the song title, for example Blue in Green") String title,
		@ToolParam(description = "The song artist, if known", required = false) String artist,
		@ToolParam(description = "The UPnP object ID of the chosen song from a search or choice response for the same server and query", required = false) String objectId) {
		return playMusic(title, artist, objectId, false);
	}

	@Tool(name = "play_album_on_renderer", description = """
		Use when the user asks to play a whole album by title. Searches the selected media server in the same call.
		Replaces the selected player's queue and starts the album in track order. Pass the title and, if known,
		the album artist separately. If the tool returns a list of choices, ask which album to play and retry with
		its object ID and the original query.
		""")
	public String playAlbum(
		@ToolParam(description = "Only the album title, for example Kind of Blue") String title,
		@ToolParam(description = "The album artist, if known", required = false) String artist,
		@ToolParam(description = "The UPnP object ID of the chosen album from a search or choice response for the same server and query", required = false) String objectId) {
		return playMusic(title, artist, objectId, true);
	}

	private record MusicMatch(String id, String title, String artist, String detail, ItemDto song) {
		String label() {
			String label = title;
			if (StringUtils.isNotBlank(artist)) {
				label += " — " + artist;
			}
			return StringUtils.isBlank(detail) ? label : label + " (" + detail + ")";
		}
	}

	private record MusicMatches(List<MusicMatch> candidates, boolean partial) {}

	private String searchMusic(String title, String artist, boolean album) {
		try {
			MusicMatches matches = findMusic(requireServer(), title, artist, album);
			return describeMusic(matches.candidates());
		} catch (IllegalArgumentException | IllegalStateException e) {
			return e.getMessage();
		}
	}

	private String playMusic(String title, String artist, String objectId, boolean album) {
		MediaRendererDevice renderer;
		MediaServerDevice server;
		MusicMatches matches;
		try {
			renderer = requireRenderer();
			server = requireServer();
			matches = findMusic(server, title, artist, album);
		} catch (IllegalArgumentException | IllegalStateException e) {
			return e.getMessage();
		}

		List<MusicMatch> candidates = matches.candidates();
		MusicMatch match;
		if (StringUtils.isNotBlank(objectId)) {
			match = candidates.stream().filter(candidate -> objectId.equals(candidate.id())).findFirst().orElse(null);
			if (match == null) {
				return message("mcp.music.search.unknownId", objectId, title);
			}
		} else {
			match = candidates.getFirst();
			if (matches.partial() || (candidates.size() > 1 && musicMatchOrder(title, artist).compare(match, candidates.get(1)) == 0)) {
				return message("mcp.music.search.choose", describeMusic(candidates));
			}
		}

		try {
			if (album) {
				ContainerItemDto tracks = server.browseChildren(match.id(), 0);
				tracks.items = tracks.items.stream().filter(McpDevices::isPlayableTrack).toList();
				if (tracks.items.isEmpty()) {
					return message("mcp.music.album.empty", match.label());
				}
				renderer.playContainer(tracks, false);
			} else {
				ItemDto song = match.song();
				renderer.playTrack(new PlayRequestDto(renderer.getAsDto(), song.streamingURL, song.currentTrackMetadata));
			}
			return message("mcp.music.play.accepted", match.label(), renderer.getFriendlyName());
		} catch (RuntimeException e) {
			String reason = FailureReason.of(e);
			log.warn("Music playback failed on {}: {}", renderer.getFriendlyName(), reason);
			return message("mcp.music.play.failed", match.label(), renderer.getFriendlyName(), reason);
		}
	}

	private MusicMatches findMusic(MediaServerDevice server, String title, String artist, boolean album) {
		if (StringUtils.isBlank(title)) {
			throw new IllegalArgumentException(message("mcp.music.search.titleRequired"));
		}
		List<MusicMatch> matches;
		boolean partial;
		try {
			var result = server.searchMusicByTitle(title.strip(), album, MUSIC_SEARCH_LIMIT);
			if (album) {
				partial = result.albumItemsTotal > result.albumItems.size();
				matches = result.albumItems.stream()
					.filter(item -> ALBUM_CLASS.equals(item.objectClass) || isUpnpClass(item.objectClass, MusicAlbum.CLASS.getValue()))
					.map(item -> new MusicMatch(item.id, item.title, StringUtils.firstNonBlank(item.artist, item.creator), item.media_date, null))
					.toList();
			} else {
				partial = result.musicItemsTotal > result.musicItems.size();
				matches = result.musicItems.stream().filter(McpDevices::isPlayableTrack)
					.map(item -> new MusicMatch(item.objectID, item.title, item.artistName, item.album, item)).toList();
			}
		} catch (RuntimeException e) {
			String reason = FailureReason.of(e);
			log.warn("Music search failed on {}: {}", server.getFriendlyName(), reason);
			throw new IllegalStateException(message("mcp.music.search.failed", server.getFriendlyName(), reason), e);
		}

		var seenIds = new HashSet<String>();
		List<MusicMatch> candidates = matches.stream()
			.filter(match -> StringUtils.isNotBlank(match.id()) && StringUtils.isNotBlank(match.title()))
			.filter(match -> StringUtils.isBlank(artist) || StringUtils.containsIgnoreCase(match.artist(), artist.strip()))
			.sorted(musicMatchOrder(title, artist))
			.filter(match -> seenIds.add(match.id())).toList();
		if (candidates.isEmpty()) {
			throw new IllegalStateException(message(partial ? "mcp.music.search.refine" : "mcp.music.search.noMatch",
				title, server.getFriendlyName()));
		}
		return new MusicMatches(candidates, partial);
	}

	private static Comparator<MusicMatch> musicMatchOrder(String title, String artist) {
		return Comparator.<MusicMatch, Boolean>comparing(match -> !title.strip().equalsIgnoreCase(match.title()))
			.thenComparing(match -> StringUtils.isNotBlank(artist) && !artist.strip().equalsIgnoreCase(match.artist()));
	}

	private static boolean isPlayableTrack(ItemDto item) {
		return isUpnpClass(item.objectClass, MusicTrack.CLASS.getValue()) && StringUtils.isNotBlank(item.streamingURL);
	}

	private static boolean isUpnpClass(String value, String base) {
		return base.equals(value) || StringUtils.startsWith(value, base + ".");
	}

	private String describeMusic(List<MusicMatch> matches) {
		return matches.stream().limit(10)
			.map(match -> message("mcp.music.search.result", match.label(), match.id())).collect(Collectors.joining("\n"));
	}

	private MediaRendererDevice requireRenderer() {
		McpConfig mcp = getMcpConfig();
		MediaRendererDevice selected = selectedMediaRenderer;
		String udn = selected == null ? (mcp == null ? null : mcp.selectedRendererUdn) : selected.getUdnAsString();
		if (udn == null || udn.isBlank()) {
			throw new IllegalStateException(message("mcp.device.renderer.select.noSelection.response"));
		}
		MediaRendererDevice renderer = resolveRendererByUdn(udn);
		if (renderer == null) {
			throw new IllegalStateException(message("mcp.device.renderer.select.notFound.response", selected == null ? udn : selected.getFriendlyName()));
		}
		return renderer;
	}

	private MediaServerDevice requireServer() {
		McpConfig mcp = getMcpConfig();
		MediaServerDevice selected = selectedMediaServer;
		String udn = selected == null ? (mcp == null ? null : mcp.selectedServerUdn) : selected.getUdnAsString();
		if (udn == null || udn.isBlank()) {
			throw new IllegalStateException(message("mcp.device.server.select.noSelection.response"));
		}
		MediaServerDevice server = resolveServerByUdn(udn);
		if (server == null) {
			throw new IllegalStateException(message("mcp.device.server.select.notFound.response", selected == null ? udn : selected.getFriendlyName()));
		}
		return server;
	}

	private List<ItemDto> findRadioStations(String stationName) {
		if (stationName == null || stationName.isBlank()) {
			throw new IllegalArgumentException(message("mcp.radio.search.nameRequired"));
		}
		MediaServerDevice server = requireServer();
		List<ItemDto> stations;
		try {
			stations = server.findRadioBroadcasts(stationName);
		} catch (RuntimeException e) {
			String reason = FailureReason.of(e);
			log.warn("Radio search failed on {}: {}", server.getFriendlyName(), reason);
			throw new IllegalStateException(message("mcp.radio.search.failed", server.getFriendlyName(), reason), e);
		}
		if (stations.isEmpty()) {
			throw new IllegalStateException(message("mcp.radio.search.noMatch", stationName, server.getFriendlyName()));
		}
		return stations;
	}

	private String describeStation(ItemDto station) {
		return station.rating == null ? station.title : message("mcp.radio.search.ratedStation", station.title, station.rating);
	}

	private String message(String key, Object... args) {
		return messageSource.getMessage(key, args, Locale.ROOT);
	}
	
	@Tool(name = "play_preset_radio_on_renderer", description = """
		Legacy compatibility endpoint. Renderer preset playback is unavailable through this tool.
		Use list_renderer_radio_station to list the player's presets. Use play_radio_on_renderer to play a named
		station from the selected media server library.
		""")
	public String playRadioStationPreset(@ToolParam(description = "Legacy renderer preset object", required = true) ItemDto station) {
		return message("mcp.radio.preset.play.unavailable");
	}

	private McpConfig getMcpConfig() {
		if (config == null) {
			return null;
		}
		if (config.mcpConfig == null) {
			config.mcpConfig = new McpConfig();
		}
		return config.mcpConfig;
	}

	private void persistRendererUdn(String udn) {
		McpConfig mcp = getMcpConfig();
		if (mcp == null) {
			return;
		}
		if (Objects.equals(mcp.selectedRendererUdn, udn)) {
			return;
		}
		mcp.selectedRendererUdn = udn;
		writeConfigSafely();
	}

	private void persistServerUdn(String udn) {
		McpConfig mcp = getMcpConfig();
		if (mcp == null) {
			return;
		}
		if (Objects.equals(mcp.selectedServerUdn, udn)) {
			return;
		}
		mcp.selectedServerUdn = udn;
		writeConfigSafely();
	}

	private void writeConfigSafely() {
		try {
			if (configPersistence != null) {
				configPersistence.writeConfig();
			}
		} catch (Exception e) {
			log.warn("Could not persist MCP selection to config file: {}", e.getMessage());
		}
	}

	private MediaRendererDevice resolveRendererByUdn(String udn) {
		if (udn == null || udn.isBlank()) {
			return null;
		}
		for (MediaRendererDevice dev : deviceRegistry.getAvailableMediaRenderer()) {
			if (udn.equals(dev.getUdnAsString())) {
				return dev;
			}
		}
		return null;
	}

	private MediaServerDevice resolveServerByUdn(String udn) {
		if (udn == null || udn.isBlank()) {
			return null;
		}
		for (MediaServerDevice dev : deviceRegistry.getAvailableMediaServer()) {
			if (udn.equals(dev.getUdnAsString())) {
				return dev;
			}
		}
		return null;
	}

}
