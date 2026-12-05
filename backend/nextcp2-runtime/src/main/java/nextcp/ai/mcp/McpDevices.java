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

	private Collection<ItemDto> availableMediaRendererRadioStations = null;
	
	private MediaRendererDevice selectedMediaRenderer = null;

	private MediaServerDevice selectedMediaServer = null;

	/**
	 * After bean initialization, try to resolve the persisted UDNs against the
	 * UPnP {@link DeviceRegistry}. UPnP discovery may not have completed yet at
	 * this point - in that case the DTOs remain null and are populated lazily
	 * via {@link #getSelectedMediaRendererDto()} / {@link #getSelectedMediaServerDto()}.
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
				setSelectedMediaRenderer(device);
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

	private void setSelectedMediaRenderer(MediaRendererDevice device) {
		this.selectedMediaRenderer = device;
		var radio = device.getRadioServiceBridge();
		if (radio != null) {
			availableMediaRendererRadioStations = radio.getRadioStations();
		}
	}

	@Tool(name = "list_renderer_radio_station", description = """
		Returns a list of available Media Renderer Radio Stations. Use this tool to collect preset readio stations from the currently selected
		Media Renderer. The station names can then be used to play a station via the "play_radio_on_renderer" tool.
		
		This tool can return NULL or an empty list, if no preset radio stations are available on the selected Media Renderer.
		In that case, use the "play_radio_on_renderer" tool to play a station by name without preset.
			""")
	public Collection<ItemDto> listMediaRendererRadioStation() {
		log.info("UPnP command received: list_renderer_radio_station. List Radio Stations provided by media renderer.");
		
		if (availableMediaRendererRadioStations == null) {
			log.info("No radio stations available from media renderer.");
		}
		return availableMediaRendererRadioStations;
	}

		
	// Renderer
	//
	@Tool(name = "list_renderers", description = """
		Returns a list of available Media Renderer UPnP devices (also called players) which are online.

		Do not use this tool for getting the active or currently selected Media Renderer.
			""")
	public Collection<MediaRendererDto> listMediaRenderer() {
		log.info("UPnP command received: list_renderers. List all available Media Renderer");

		Collection<MediaRendererDto> devices = dtoBuilder.getMediaRendererAsDto(deviceRegistry.getAvailableMediaRenderer());		

		return devices;
	}

	@Tool(name = "selected_renderer",     description = """
        Returns the currently selected Media Renderer (UPnP device, also called player).

        Use this tool when:
        - The user asks about the active playback device.
        - You need to know which speaker/player is currently controlled.
        """)
	public String getSelectedMediaRenderer() {
		log.info("UPnP command received: selected_renderer. Get selected Media Renderer");
		// Refresh from registry in case the device was persisted but only just discovered.
		MediaRendererDto current = getSelectedMediaRendererDto();
		if (current == null) {
			return messageSource.getMessage("mcp.device.renderer.select.noSelection.response", null, Locale.ROOT);
		}

		var found = deviceRegistry.getAvailableMediaRenderer().stream().filter(renderer -> renderer.getUdnAsString().equals(current.udn))
			.findFirst();

		if (found.isPresent()) {
			return messageSource.getMessage("mcp.device.renderer.select.response", new Object[] { current.friendlyName }, Locale.ROOT);
		} else {
			return messageSource.getMessage("mcp.device.renderer.select.notFound.response", new Object[] { current.friendlyName }, Locale.ROOT);
		}
	}

	@Tool(name = "select_renderer", description = "Selects a Media Renderer for subsequent MCP tool calls.")
	public String selectMediaRenderer(
		@ToolParam(description = "The exact UDN of the Media Renderer to control", required = true) String udn) {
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
		Returns a list of available Media Server UPnP devices which are online.

		Do not use this tool for getting the active or currently selected Media Server.
		""")
	public Collection<MediaServerDto> listMediaServer() {
		log.info("Command received: list_server. List all available Media Server");

		Collection<MediaServerDto> devices = dtoBuilder.getMediaServerAsDto(deviceRegistry.getAvailableMediaServer());

		return devices;
	}

	@Tool(name = "selected_server", description = """
        Returns the currently selected Media Server (UPnP device).
        Use this tool when:
        - The user wants to know on which server music, videos, or photos come from.
        - You need to know the source/library where media files are stream from.
        - The user asks 'Where is my music coming from?' or 'Which media server is active? '.
        """)
	public String getSelectedMediaServer() {
		log.info("UPnP command received: selected_server. Deliver selected Media Server ...");

		MediaServerDto current = getSelectedMediaServerDto();
		if (current == null) {
			return messageSource.getMessage("mcp.device.server.select.noSelection.response", null, Locale.ROOT);
		}

		var found = deviceRegistry.getAvailableMediaServer().stream().filter(server -> server.getUdnAsString().equals(current.udn))
			.findFirst();

		if (found.isPresent()) {
			return messageSource.getMessage("mcp.device.server.select.response", new Object[] { current.friendlyName }, Locale.ROOT);
		} else {
			return messageSource.getMessage("mcp.device.server.select.notFound.response", new Object[] { current.friendlyName }, Locale.ROOT);
		}
	}

	@Tool(name = "select_server", description = "Selects a Media Server for subsequent MCP tool calls.")
	public String selectMediaServer(
		@ToolParam(description = "The exact UDN of the Media Server to control", required = true) String udn) {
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
		Searches the selected Media Server for playable radio stations by name using UPnP ContentDirectory Search.
		Returns up to ten matches ordered by star rating. This tool only searches and never starts playback.
		Use selected_server or select_server to check or set the Media Server if needed.
		""")
	public String searchRadioStations(@ToolParam(description = "The station name or part of it", required = true) String stationName) {
		try {
			return findRadioStations(stationName).stream().limit(10).map(this::describeStation).collect(Collectors.joining("\n"));
		} catch (IllegalArgumentException | IllegalStateException e) {
			return e.getMessage();
		}
	}

	@Tool(name = "play_radio_on_renderer", description = """
		Use this tool when the user asks to play a named radio station. It searches the selected Media Server for
		UPnP audioBroadcast items and plays the highest-rated match on the selected Media Renderer. Pass the station
		name as spoken, including when the word order differs from the catalog. No separate search tool call is needed.
		Use selected_renderer or select_renderer and selected_server or select_server if a selection is needed.
		""")
	public String playRadioStation(@ToolParam(description = "The name of the radio station to play", required = true) String stationName) {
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
		Finds songs by full or partial title on the selected Media Server, optionally filtered by artist.
		Returns up to ten matches with their artist, album and UPnP object ID. Does not start playback.
		Use selected_server or select_server if a server selection is needed.
		""")
	public String searchSongs(
		@ToolParam(description = "The song title or part of it") String title,
		@ToolParam(description = "The song artist, if known", required = false) String artist) {
		return searchMusic(title, artist, false);
	}

	@Tool(name = "search_albums_on_server", description = """
		Finds albums by full or partial title on the selected Media Server, optionally filtered by album artist.
		Returns up to ten matches with their artist and UPnP object ID. Does not start playback.
		Use selected_server or select_server if a server selection is needed.
		""")
	public String searchAlbums(
		@ToolParam(description = "The album title or part of it") String title,
		@ToolParam(description = "The album artist, if known", required = false) String artist) {
		return searchMusic(title, artist, true);
	}

	@Tool(name = "play_song_on_renderer", description = """
		Use this tool when the user asks to play a song by title. Searches the selected Media Server and plays
		the song on the selected Media Renderer. No separate search call is needed. Include the artist if known.
		If multiple equally good matches remain, ask the user which version to play and retry with its object ID
		and the same title query. Use select_server or select_renderer if a device selection is needed.
		""")
	public String playSong(
		@ToolParam(description = "The song title") String title,
		@ToolParam(description = "The song artist, if known", required = false) String artist,
		@ToolParam(description = "The UPnP object ID from a song search or ambiguity response", required = false) String objectId) {
		return playMusic(title, artist, objectId, false);
	}

	@Tool(name = "play_album_on_renderer", description = """
		Use this tool when the user asks to play an album by title. Searches the selected Media Server and
		replaces the selected Media Renderer's queue with the album tracks in album order. Include the album
		artist if known. If multiple equally good matches remain, ask the user which album to play and retry
		with its object ID and the same title query. Use select_server or select_renderer if needed.
		""")
	public String playAlbum(
		@ToolParam(description = "The album title") String title,
		@ToolParam(description = "The album artist, if known", required = false) String artist,
		@ToolParam(description = "The UPnP object ID from an album search or ambiguity response", required = false) String objectId) {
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
			Plays a preset radio station on the selected Media Renderer. Get alle available preset radio stations via the "list_renderer_radio_station" tool first.
			If no presets are available, use the "play_radio_on_renderer" tool to play a station by name.
			
		 	- Don't call this tool, if no media renderer is selected yet 
			    - use get_selected_renderer to check if a renderer is already selected
				- use the "select_renderer" tool first to select a renderer
			
			  
			Use this tool when:
		      - The user asks to play a specific radio station which matches to a preset on the selected Media Renderer.
		""")
	public String playRadioStationPreset(@ToolParam(description = "The preset object of the radio station to play. ", required = true) ItemDto station) {
		log.info("Command received: play_preset_radio_on_renderer - {}", station.title);
		if (selectedMediaRenderer.hasOhPlaylistService()) {
			log.info("Request : Playing preset radio station '{}'", station.title);
			return "ok";
		}
		return "ok";
	}

	/**
	 * Returns the currently selected Media Renderer as DTO. Resolves the persisted UDN lazily
	 * if the device was not yet discovered at startup time.
	 *
	 * @return the selected {@link MediaRendererDto} or {@code null} if none is selected
	 */
	private MediaRendererDto getSelectedMediaRendererDto() {
		if (selectedMediaRenderer == null) {
			McpConfig mcp = getMcpConfig();
			if (mcp != null && mcp.selectedRendererUdn != null && !mcp.selectedRendererUdn.isBlank()) {
				selectedMediaRenderer = resolveRendererByUdn(mcp.selectedRendererUdn);
			}
		}
		return selectedMediaRenderer == null ? null : selectedMediaRenderer.getAsDto();
	}

	/**
	 * Returns the currently selected Media Server as DTO. Resolves the persisted UDN lazily
	 * if the device was not yet discovered at startup time.
	 *
	 * @return the selected {@link MediaServerDto} or {@code null} if none is selected
	 */
	private MediaServerDto getSelectedMediaServerDto() {
		if (selectedMediaServer == null) {
			McpConfig mcp = getMcpConfig();
			if (mcp != null && mcp.selectedServerUdn != null && !mcp.selectedServerUdn.isBlank()) {
				selectedMediaServer = resolveServerByUdn(mcp.selectedServerUdn);
			}
		}
		return selectedMediaServer == null ? null : selectedMediaServer.getAsDto();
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
