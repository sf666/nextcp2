package nextcp.upnp.device.mediaserver;

import java.io.File;
import java.net.URI;
import java.net.URL;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetWebStreamIcyOrderInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetWebStreamIcyOrderOutput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetWebStreamIcyOrderInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SearchRadioStationsOutput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SearchRadioStationsInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetRadioFilterValuesOutput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetRadioFilterValuesInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.AddRadioStationToPlaylistOutput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.AddRadioStationToPlaylistInput;
import nextcp.dto.RadioBrowserStationDto;
import nextcp.dto.RadioBrowserSearchRequest;
import nextcp.dto.RadioBrowserFilterValueDto;
import nextcp.dto.RadioBrowserFilterRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.List;
import java.util.ArrayList;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringEscapeUtils;
import org.apache.commons.lang3.StringUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.MultiPartRequestContent;
import org.eclipse.jetty.client.PathRequestContent;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.MultiPart;
import org.eclipse.jetty.util.component.LifeCycle;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.types.ServiceType;
import org.jupnp.support.contentdirectory.DIDLParser;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.DIDLObject.Class;
import org.jupnp.support.model.Res;
import org.jupnp.support.model.container.Container;
import org.jupnp.support.model.container.StorageFolder;
import org.jupnp.support.model.item.Item;
import org.jupnp.support.model.item.PlaylistItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import nextcp.config.ServerConfig;
import nextcp.dto.Config;
import nextcp.dto.ContainerDto;
import nextcp.dto.ContainerItemDto;
import nextcp.dto.MediaServerDto;
import nextcp.dto.MusicAlbumIds;
import nextcp.dto.ItemDto;
import nextcp.dto.ServerDeviceConfiguration;
import nextcp.dto.UpdateAlbumArtUriRequest;
import nextcp.dto.UpdateStarRatingRequest;
import nextcp.service.ToastEventPublisher;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.mediaserver.ums.UmsExtendedServicesServiceEventListener;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.BrowseInput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.BrowseOutput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.CreateObjectInput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.CreateObjectOutput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.CreateReferenceInput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.CreateReferenceOutput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.DestroyObjectInput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.UpdateObjectInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.UmsExtendedServicesService;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.DislikeAlbumInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetAudioArtistDirOutput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.IsAlbumLikedInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.IsAlbumLikedOutput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.LikeAlbumInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.RescanMediaStoreFolderInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetAnonymousDevicesWriteInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetAudioAddictPassInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetAudioAddictUserInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetAudioArtistDirInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetAudioUpdateRatingTagInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetPreferEuropeanServerInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.SetUpnpCdsWriteInput;
import nextcp.util.BackendException;
import nextcp.util.FailureReason;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetWebStreamNowPlayingInput;
import nextcp.upnp.modelGen.schemasupnporg.umsExtendedServices1.actions.GetWebStreamNowPlayingOutput;
import nextcp.service.WebRadioNowPlayingService;

public class UmsServerDevice extends MediaServerDevice implements ExtendedApiMediaDevice {

	private static final Logger log = LoggerFactory.getLogger(UmsServerDevice.class.getName());

	private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
	private HttpClient httpClient = null;

	private volatile UmsExtendedServicesService umsServices = null;
	private volatile UmsExtendedServicesServiceEventListener umsServiceEventListener = null;
	private volatile boolean subscribing = false;
	private volatile boolean pendingConfigEvent = false;
	
	private static final Long BROWSE_PAGE_SIZE = 200l;

	@Autowired
	private ServerConfig serverConfig = null;

	@Autowired
	private Config config = null;

	@Autowired
	private ToastEventPublisher toast = null;

	@Autowired
	private WebRadioNowPlayingService webRadioNowPlayingService = null;


	private volatile boolean initialConfigUpdateDone = false;

	public UmsServerDevice(RemoteDevice device) {
		super(device);
	}

	@PostConstruct
	private void init() {
		try {
			httpClient = new HttpClient();
			httpClient.start();
		} catch (Exception e) {
			log.error("Failed to start Jetty HTTP client", e);
		}

		try {
			createExtendedSubscription();
			if (umsServices.getUmsExtendedServicesService() == null) {
				umsServiceEventListener = null;
				log.warn(
					"This UMS version has no UPnP extended UMS services. Please use the fork from https://github.com/ik666/UniversalMediaServer or you can try a current version of UMS.");
			}
		} catch (Exception e) {
			log.info("This UMS version has no UPnP extended UMS services.");
		}
	}

	private void createExtendedSubscription() {
		subscribing = true;
		try {
			umsServiceEventListener = new UmsExtendedServicesServiceEventListener(getDevice(), this);
			umsServices = new UmsExtendedServicesService(getUpnpService(), getDevice(), umsServiceEventListener);
		} finally {
			subscribing = false;
		}
		if (pendingConfigEvent) {
			pendingConfigEvent = false;
			newUmsConfig();
		}
	}

	/** Restores metadata pushes after a failed initial subscription or a server restart. */
	public synchronized void ensureExtendedSubscription() {
		if (umsServices == null) {
			if (getDevice().findService(new ServiceType("schemas-upnp-org", "UmsExtendedServices")) != null) {
				createExtendedSubscription();
			}
			return;
		}
		if (umsServices.getUmsExtendedServicesService() == null ||
			(umsServiceEventListener != null && umsServiceEventListener.isReceivingEvents())) {
			return;
		}
		log.info("UMS extended events missing for {}, subscribing again", getFriendlyName());
		try {
			umsServices.unsubscribeService(getUpnpService(), getDevice());
		} catch (Exception e) {
			log.debug("Could not remove previous UMS extended subscription", e);
		}
		createExtendedSubscription();
	}

	@PreDestroy
	private void destroy() {
		if (httpClient != null) {
			try {
				new Thread(() -> LifeCycle.stop(httpClient)).start();
			} catch (Exception e) {
				log.error("Failed to stop Jetty HTTP client", e);
			}
		}
	}

	/**
	 * Rating ID3 is stored in the UMS configuration.
	 */
	private void updateServerConfig() {
		ServerDeviceConfiguration sd = serverConfig.getMediaServerConfig(getUdnAsString());
		if (sd == null) {
			log.debug("[UmsServerDevice-{}] no configuration entry yet. Skipping update.", getFriendlyName());
			return;
		}

		Boolean updateRatingInFile = getUpdateRatingInFile();
		if (updateRatingInFile != null) {
			sd.updateRatingInFile = updateRatingInFile;
		}

		serverConfig.updateServerDevice(sd);
	}

	private void configureUmsOnce() {
		initialConfigUpdateDone = true;

		if (umsServiceEventListener.getStateVariable().UpnpCdsWrite != null && !umsServiceEventListener.getStateVariable().UpnpCdsWrite) {
			log.info("UMS server -> activating UPnP create object ability ...");
			SetUpnpCdsWriteInput inp = new SetUpnpCdsWriteInput();
			inp.UpnpCdsWrite = Boolean.TRUE;
			umsServices.setUpnpCdsWrite(inp);
		}

		if (umsServiceEventListener.getStateVariable().AnonymousDevicesWrite != null &&
			!umsServiceEventListener.getStateVariable().AnonymousDevicesWrite) {
			log.info("UMS server -> activating UPnP create object ability for all UPnP devices ...");
			SetAnonymousDevicesWriteInput inp = new SetAnonymousDevicesWriteInput();
			inp.AnonymousDevicesWrite = Boolean.TRUE;
			umsServices.setAnonymousDevicesWrite(inp);
		}

		if (!StringUtils.isAllBlank(config.audioAddictConfig.user) && !StringUtils.isAllBlank(config.audioAddictConfig.pass)) {
			log.debug("[AudioAddict Config] updating UMS.conf with user & password ...");
			try {
				if (config.audioAddictConfig.preferEuropeanServer != null) {
					SetPreferEuropeanServerInput inp = new SetPreferEuropeanServerInput();
					log.info("UMS server -> prefer european server : {}", config.audioAddictConfig.preferEuropeanServer);
					inp.PreferEuropeanServer = config.audioAddictConfig.preferEuropeanServer;
					umsServices.setPreferEuropeanServer(inp);
				} else {
					log.info("AudioAddict Europe server preference not set. Not updating UMS server.");
				}

				SetAudioAddictUserInput inp_user = new SetAudioAddictUserInput();
				inp_user.AudioAddictUser = config.audioAddictConfig.user;
				umsServices.setAudioAddictUser(inp_user);

				SetAudioAddictPassInput inp_pass = new SetAudioAddictPassInput();
				inp_pass.AudioAddictPass = new String(Base64.getDecoder().decode(config.audioAddictConfig.pass));
				umsServices.setAudioAddictPass(inp_pass);
			} catch (Exception e) {
				log.warn("couldn't update AudioAddict Network.", e);
			}
		} else {
			log.debug("[AudioAddict Config] disabled. Please set username & password to activate AudioAddict network support.");
		}
	}

	/**
	 * The live title a web radio served by this UMS is announcing, pushed as a GENA event.
	 */
	public void webStreamNowPlaying(String nowPlaying) {
		webRadioNowPlayingService.onWebStreamNowPlaying(nowPlaying);
	}

	@Override
	public String getWebStreamNowPlaying(String objectId) {
		GetWebStreamNowPlayingInput inp = new GetWebStreamNowPlayingInput();
		inp.ObjectID = objectId;
		try {
			GetWebStreamNowPlayingOutput out = umsServices.getWebStreamNowPlaying(inp);
			return out != null ? StringUtils.trimToEmpty(out.NowPlaying) : "";
		} catch (GenActionException e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, FailureReason.of(e), e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	private static final Pattern MEDIA_RESOURCE_PATH =
			Pattern.compile("^/ums/media/[0-9a-fA-F-]{36}/([0-9]+)(?:/.*)?$");

	/**
	 * Recovers a live stream's library entry from the URI reported by a renderer. UMS puts a
	 * renderer-specific UUID before the shared library ID in its playback URIs.
	 */
	public ItemDto findWebStream(URI uri) {
		URL descriptor = getDevice().getIdentity().getDescriptorURL();
		int defaultPort = descriptor.getDefaultPort();
		int descriptorPort = descriptor.getPort() == -1 ? defaultPort : descriptor.getPort();
		int streamPort = uri.getPort() == -1 ? defaultPort : uri.getPort();
		if (uri.getHost() == null || !uri.getHost().equalsIgnoreCase(descriptor.getHost())
				|| !descriptor.getProtocol().equalsIgnoreCase(uri.getScheme())
				|| streamPort != descriptorPort) {
			return null;
		}
		var resource = MEDIA_RESOURCE_PATH.matcher(uri.getPath());
		if (!resource.matches()) {
			return null;
		}
		BrowseInput input = new BrowseInput();
		input.ObjectID = resource.group(1);
		input.BrowseFlag = "BrowseMetadata";
		input.StartingIndex = 0L;
		input.RequestedCount = 0L;
		input.SortCriteria = "";
		input.Filter = "*";
		try {
			BrowseOutput output = getContentDirectoryService().browse(input);
			if (output == null || StringUtils.isBlank(output.Result)) {
				return null;
			}
			DIDLContent metadata = generateDidlContent(output.Result);
			if (metadata == null || metadata.getItems().isEmpty()) {
				return null;
			}
			ItemDto item = getDtoBuilder().buildItemDto(metadata.getItems().getFirst(), getUdnAsString());
			boolean broadcast = item.objectClass != null
					&& item.objectClass.startsWith("object.item.audioItem.audioBroadcast");
			boolean streaming = item.audioFormat != null && Boolean.TRUE.equals(item.audioFormat.isStreaming);
			return input.ObjectID.equals(item.objectID) && (broadcast || streaming) ? item : null;
		} catch (Exception e) {
			log.debug("Cannot recover radio metadata for object {}", input.ObjectID, e);
			return null;
		}
	}

	/**
	 * received new UMS config ...
	 */
	public void newUmsConfig() {
		// The initial event can arrive while the generated service constructor is still subscribing.
		if (subscribing || umsServices == null) {
			pendingConfigEvent = true;
			return;
		}
		updateServerConfig();

		if (!initialConfigUpdateDone) {
			configureUmsOnce();
		}

		log.info("anonwrite : {} ", umsServiceEventListener.getStateVariable().AnonymousDevicesWrite);
		log.info("like in root  : {} ", umsServiceEventListener.getStateVariable().AudioLikesVisibleRoot);
		log.info("update rating : {} ", umsServiceEventListener.getStateVariable().AudioUpdateRating);
		log.info("upnp cds write : {} ", umsServiceEventListener.getStateVariable().UpnpCdsWrite);
	}

	@Override
	public void rescan() {
		umsServices.rescanMediaStore();
	}

	@Override
	public void rescanFile(String objectId) {
		RescanMediaStoreFolderInput inp = new RescanMediaStoreFolderInput();
		inp.ObjectID = objectId;
		umsServices.rescanMediaStoreFolder(inp);
	}

	@Override
	public boolean isAlbumLiked(MusicAlbumIds albumIds) {
		IsAlbumLikedInput inp = new IsAlbumLikedInput();
		inp.MusicBrainzId = albumIds.musicBrainzAlbumId;
		inp.DiscogsId = albumIds.discogsReleaseId;
		
		IsAlbumLikedOutput out = umsServices.isAlbumLiked(inp);
		if (out.AlbumLikedValue != null) {
			return out.AlbumLikedValue;
		}
		return false;
	}

	@Override
	public void setUmsAlbumDirectory(String objectId) {
		log.debug("setting UMS album directory to object id {} ...", objectId);
		SetAudioArtistDirInput inp = new SetAudioArtistDirInput();
		inp.ObjectID = objectId;
		umsServices.setAudioArtistDir(inp);
	}

	@Override
	public String getUmsAlbumDirectory() {
		GetAudioArtistDirOutput out = umsServices.getAudioArtistDir();
		log.debug("current UMS album directory is {}", out.ObjectID);
		return out.ObjectID;
	}

	@Override
	public List<RadioBrowserStationDto> searchRadioStations(RadioBrowserSearchRequest request) {
		SearchRadioStationsInput inp = new SearchRadioStationsInput();
		inp.Name = trimToNull(request.name);
		inp.CountryCode = trimToNull(request.countryCode);
		inp.Language = trimToNull(request.language);
		inp.Tag = trimToNull(request.tag);
		inp.Offset = request.offset != null ? request.offset.longValue() : null;
		inp.Limit = request.limit != null ? request.limit.longValue() : null;
		try {
			SearchRadioStationsOutput out = umsServices.searchRadioStations(inp);
			List<RadioBrowserStationDto> result = new ArrayList<>();
			for (JsonNode node : readArray(out == null ? null : out.Result)) {
				RadioBrowserStationDto dto = new RadioBrowserStationDto();
				dto.uuid = node.path("uuid").asText("");
				dto.name = node.path("name").asText("");
				dto.url = node.path("url").asText("");
				dto.favicon = node.path("favicon").asText("");
				dto.countryCode = node.path("countryCode").asText("");
				dto.language = node.path("language").asText("");
				dto.tags = node.path("tags").asText("");
				dto.codec = node.path("codec").asText("");
				dto.bitrate = node.path("bitrate").asInt(0);
				dto.votes = node.path("votes").asInt(0);
				result.add(dto);
			}
			return result;
		} catch (GenActionException e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, FailureReason.of(e), e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	@Override
	public List<RadioBrowserFilterValueDto> getRadioFilterValues(RadioBrowserFilterRequest request) {
		GetRadioFilterValuesInput inp = new GetRadioFilterValuesInput();
		inp.Kind = trimToNull(request.kind);
		inp.Search = trimToNull(request.search);
		try {
			GetRadioFilterValuesOutput out = umsServices.getRadioFilterValues(inp);
			List<RadioBrowserFilterValueDto> result = new ArrayList<>();
			for (JsonNode node : readArray(out == null ? null : out.Result)) {
				RadioBrowserFilterValueDto dto = new RadioBrowserFilterValueDto();
				dto.value = node.path("value").asText("");
				// only countries carry one; the search filters by code, the user picks the name
				dto.code = node.path("code").asText(null);
				dto.stationCount = node.path("stationCount").asInt(0);
				result.add(dto);
			}
			return result;
		} catch (GenActionException e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, FailureReason.of(e), e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	@Override
	public String addRadioStationToPlaylist(String playlistObjectId, String stationUuid, String title) {
		AddRadioStationToPlaylistInput inp = new AddRadioStationToPlaylistInput();
		inp.ObjectID = playlistObjectId;
		inp.StationUuid = stationUuid;
		inp.Title = trimToNull(title);
		try {
			AddRadioStationToPlaylistOutput out = umsServices.addRadioStationToPlaylist(inp);
			return out != null ? StringUtils.trimToEmpty(out.Result) : "";
		} catch (GenActionException e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, FailureReason.of(e), e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	/** The actions carry their payload as a JSON string, so an empty answer is an empty list. */
	private JsonNode readArray(String json) throws JsonProcessingException {
		if (StringUtils.isBlank(json)) {
			return OBJECT_MAPPER.createArrayNode();
		}
		return OBJECT_MAPPER.readTree(json);
	}

	private static String trimToNull(String value) {
		return StringUtils.isBlank(value) ? null : value.trim();
	}

	@Override
	public void likeAlbum(MusicAlbumIds albumIds) {
		log.debug("likeAlbum : musicBrainzId {} / discogsId {} ", albumIds.musicBrainzAlbumId, albumIds.discogsReleaseId);
		LikeAlbumInput inp = new LikeAlbumInput();
		inp.MusicBrainzId = albumIds.musicBrainzAlbumId;
		inp.DiscogsId = albumIds.discogsReleaseId;
		umsServices.likeAlbum(inp);
	}

	@Override
	public void dislikeAlbum(MusicAlbumIds albumIds) {
		log.debug("dislikeAlbum : musicBrainzId {} / discogsId {} ", albumIds.musicBrainzAlbumId, albumIds.discogsReleaseId);
		DislikeAlbumInput inp = new DislikeAlbumInput();
		inp.MusicBrainzId = albumIds.musicBrainzAlbumId;
		inp.DiscogsId = albumIds.discogsReleaseId;
		umsServices.dislikeAlbum(inp);
	}

	@Override
	public void likeSong(String musicBrainzTrackId) {
		// NOT IMPLEMENETD
	}

	@Override
	public void dislikeSong(String musicBrainzTrackId) {
		// NOT IMPLEMENETD
	}

	@Override
	public boolean isSongLiked(String musicBrainzTrackId) {
		// NOT IMPLEMENETD
		return false;
	}

	@Override
	public void updateAlbumArtURI(UpdateAlbumArtUriRequest updateRequest) {
		if (StringUtils.isBlank(updateRequest.newAlbumArtUri)) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, "no album art URL was given", null);
		}
		UpdateObjectInput inp = new UpdateObjectInput();
		inp.ObjectID = updateRequest.musicItemIdDto.objectID;
		// the tag value is an XML fragment : an unescaped & in an URL makes the server drop the whole update.
		inp.CurrentTagValue = albumArtUriTag(updateRequest.previousAlbumArtUri);
		inp.NewTagValue = albumArtUriTag(updateRequest.newAlbumArtUri);
		try {
			getContentDirectoryService().updateObject(inp);
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	/**
	 * An empty entry stands for "no current value", which is how an album art is added to an item
	 * that had none.
	 */
	private String albumArtUriTag(String uri) {
		if (StringUtils.isBlank(uri)) {
			return "";
		}
		return String.format("<upnp:albumArtURI>%s</upnp:albumArtURI>", StringEscapeUtils.escapeXml10(uri));
	}

	@Override
	public void rateSong(UpdateStarRatingRequest updateRequest) {
		UpdateObjectInput inp = new UpdateObjectInput();
		inp.ObjectID = updateRequest.musicItemIdDto.objectID;
		inp.CurrentTagValue = updateRequest.previousRating != null ?
			String.format("<upnp:rating>%d</upnp:rating>", updateRequest.previousRating) :
			null;
		inp.NewTagValue = updateRequest.newRating != null ? String.format("<upnp:rating>%d</upnp:rating>", updateRequest.newRating) : null;
		try {
			getContentDirectoryService().updateObject(inp);
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	@Override
	public void backupRatings() {
		umsServices.backupRatings();
	}

	@Override
	public void restoreRatings() {
		umsServices.restoreRatings();
	}

	@Override
	public String getWebStreamIcyOrder(String objectId) {
		GetWebStreamIcyOrderInput inp = new GetWebStreamIcyOrderInput();
		inp.ObjectID = objectId;
		GetWebStreamIcyOrderOutput out = umsServices.getWebStreamIcyOrder(inp);
		return out != null ? out.IcyOrder : null;
	}

	@Override
	public void setWebStreamIcyOrder(String objectId, String icyOrder) {
		SetWebStreamIcyOrderInput inp = new SetWebStreamIcyOrderInput();
		inp.ObjectID = objectId;
		inp.IcyOrder = icyOrder;
		umsServices.setWebStreamIcyOrder(inp);
	}

	private String browseChildrenSearchFolder(long start, String objectId, String foldername, int retryCount) {
		log.debug("search folder having id {} and title {} ...", objectId, foldername);
		BrowseInput inp = new BrowseInput();
		inp.ObjectID = objectId;
		inp.SortCriteria = "";
		inp.StartingIndex = start;
		inp.RequestedCount = BROWSE_PAGE_SIZE;
		inp.Filter = "*";
		try {
			ContainerItemDto resultContainer = browseChildren(inp);
			log.info("Reported total matches : {} ", resultContainer.totalMatches);
			log.info("result container size : {} ", resultContainer.containerDto.size());
			String folderId = findByTitle(resultContainer.containerDto, foldername);
			if (folderId == null) {
				// UMS can expose a filesystem folder as a music album.
				folderId = findByTitle(resultContainer.albumDto, foldername);
			}
			if (folderId != null) {
				log.debug("Found folder id : {}", folderId);
				return folderId;
			}
			if (resultContainer.totalMatches != null && resultContainer.totalMatches > (start + BROWSE_PAGE_SIZE)) {
				log.debug("extending search to items from {} to {}", start, start + BROWSE_PAGE_SIZE);
				return browseChildrenSearchFolder(start + BROWSE_PAGE_SIZE, objectId, foldername, 3);
			} else {
				log.warn("End of page reached. Page position {}. Total matches {}.", start + BROWSE_PAGE_SIZE, resultContainer.totalMatches);
				log.debug("folder not found : {}", foldername);
				return null;
			}
		} catch (Exception e) {
			log.error("browsing children failed from range {} to {} .", start, start + BROWSE_PAGE_SIZE, e);
			if (retryCount > 0) {
				log.info("retrying browseChildrenSearchFolder ... attempts left : {} ", retryCount);
				return browseChildrenSearchFolder(start + BROWSE_PAGE_SIZE, objectId, foldername, retryCount - 1);				
			}
			log.warn("couldn't fully browse the directory. Stopped at end item {}", start + BROWSE_PAGE_SIZE);
			toast.publishWarningMessage(null,"Create folder failed", "couldn't fully browse the directory. Stopped at end item " + (start + BROWSE_PAGE_SIZE));
			return null;
		}
	}

	@Override
	public String getOrCreateChildFolderId(String parentContainerId, String folderName) throws Exception {
		log.debug("getting or creating folder with name {} in parentfolder having id {} ...", folderName, parentContainerId);
		String childId = this.browseChildrenSearchFolder(0, parentContainerId, folderName, 3);
		if (childId == null) {
			Container c = createFolder(parentContainerId, folderName);
			if (c != null) {
				log.info("getOrCreateChildFolderId : found existing folder named {} with id : {}", folderName, c.getId());
				return c.getId();
			}
			log.error("Didn't get a folder ID from media server for created directory.");
			throw new RuntimeException("cannot create directory");
		} else {
			log.info("folder already exists with id : " + childId);
			return childId;
		}
	}

	@Override
	public Container createFolder(String parentContainerId, String folderName) throws Exception {
		log.debug("creating folder parentId : {} / folder name : {} ... ", parentContainerId, folderName);
		CreateObjectInput inp = new CreateObjectInput();
		inp.ContainerID = parentContainerId;
		StorageFolder storageFolder = new StorageFolder();
		storageFolder.setTitle(folderName);
		storageFolder.setParentID(parentContainerId);
		storageFolder.setId("");
		DIDLParser parser = new DIDLParser();
		DIDLContent content = new DIDLContent();
		content.addContainer(storageFolder);
		String xml = parser.generate(content);
		inp.Elements = xml;

		try {
			CreateObjectOutput out = getContentDirectoryService().createObject(inp);
			log.debug("created object {} ", out.Result);
			content = parser.parse(out.Result);
			Container newPL = content.getFirstContainer();
			log.info("new folder created with object id : " + newPL.getId());
			return newPL;
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	@Override
	public Container createPlaylist(String parentContainerId, String playlistName) throws Exception {
		log.info("adding playlist with name {} to folder with id {} ...", playlistName, parentContainerId);
		CreateObjectInput inp = new CreateObjectInput();
		inp.ContainerID = parentContainerId;
		PlaylistItem pi = new PlaylistItem();
		pi.setTitle(playlistName);
		pi.setParentID(parentContainerId);
		pi.setId("");
		DIDLParser parser = new DIDLParser();
		DIDLContent content = new DIDLContent();
		content.addItem(pi);
		String xml = parser.generate(content);
		inp.Elements = xml;

		try {
			CreateObjectOutput out = getContentDirectoryService().createObject(inp);
			log.debug("playlist created with object id {} ", out.Result);
			content = parser.parse(out.Result);
			Container newPL = content.getFirstContainer();
			return newPL;
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	@Override
	public String addSongToPlaylist(String songObjectId, String playlistContainerId) {
		log.info("adding song {} to playlist {} ...", songObjectId, playlistContainerId);
		CreateReferenceInput inp = new CreateReferenceInput();
		inp.ContainerID = playlistContainerId;
		inp.ObjectID = songObjectId;
		try {
			CreateReferenceOutput out = getContentDirectoryService().createReference(inp);
			log.debug("song added. returned object id : {} ", out.NewID);
			return out.NewID;
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	public MediaServerDto getAsDto() {
		return new MediaServerDto(getBiggestIconUrl(), getUDN().getIdentifierString(), getFriendlyName(), true, getFeatures());
	}

	/** The extended service grows action by action while its UPnP version stays at 1, so ask per action. */
	@Override
	public List<String> getFeatures() {
		List<String> features = super.getFeatures();
		addFeature(features, ServerFeature.ALBUM_LIKES, "LikeAlbum", "DislikeAlbum", "IsAlbumLiked");
		addFeature(features, ServerFeature.RATING_TAG, "SetAudioUpdateRatingTag");
		addFeature(features, ServerFeature.RATING_BACKUP, "BackupRatings", "RestoreRatings");
		addFeature(features, ServerFeature.RADIO_BROWSER, "SearchRadioStations", "GetRadioFilterValues", "AddRadioStationToPlaylist");
		addFeature(features, ServerFeature.WEB_STREAM_NOW_PLAYING, "GetWebStreamNowPlaying");
		addFeature(features, ServerFeature.WEB_STREAM_ICY_ORDER, "GetWebStreamIcyOrder", "SetWebStreamIcyOrder");
		addFeature(features, ServerFeature.AUDIO_ADDICT, "SetAudioAddictUser", "SetAudioAddictPass");
		addFeature(features, ServerFeature.ARTIST_FOLDER, "GetAudioArtistDir", "SetAudioArtistDir");
		addFeature(features, ServerFeature.MEDIA_RESCAN, "RescanMediaStore", "RescanMediaStoreFolder");
		addFeature(features, ServerFeature.PLAYLIST_NOW_PLAYING, "GetPlaylistNowPlaying");
		return features;
	}

	/** A feature counts as available only when every action it is made of is there. */
	private void addFeature(List<String> features, String feature, String... actions) {
		if (umsServices == null) {
			return;
		}
		for (String action : actions) {
			if (!umsServices.hasAction(action)) {
				log.debug("media server {} has no action {}, so feature {} is off", getFriendlyName(), action, feature);
				return;
			}
		}
		features.add(feature);
	}

	@Override
	public void deleteObject(String objectId) {
		log.debug("deleting object with id {} ...", objectId);
		DestroyObjectInput inp = new DestroyObjectInput();
		inp.ObjectID = objectId;
		try {
			getContentDirectoryService().destroyObject(inp);
			log.debug("deleteObject : destroyed object with id {} ", objectId);
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	private String browseChildrenSearchItem(String objectId, String title) {
		log.debug("searching for items in folder id {} with title {} ...", objectId, title);
		BrowseInput inp = new BrowseInput();
		inp.ObjectID = objectId;
		inp.SortCriteria = "";
		inp.StartingIndex = 0L;
		inp.RequestedCount = 999L;
		inp.Filter = "*";
		ContainerItemDto resultContainer = browseChildren(inp);
		log.debug("container music-items count : " + resultContainer.items.size());
		log.debug("container countainer count : " + resultContainer.containerDto.size());
		for (ItemDto item : resultContainer.items) {
			log.debug("music item found named : {} ", item.title);
			if (title.equalsIgnoreCase(item.title)) {
				log.info("browseChildrenSearchItem : returning folderID {}", item.objectID);
				return item.objectID;
			}
		}
		log.info("no complete music item found in container {} for title {}", objectId, title);
		return null;
	}

	private String findByTitle(List<ContainerDto> candidates, String title) {
		if (candidates != null) {
			for (ContainerDto candidate : candidates) {
				if (candidate != null && title.equalsIgnoreCase(candidate.title)) {
					return candidate.id;
				}
			}
		}
		return null;
	}

	@Override
	public String getOrCreateItem(String parentContainerId, File file, boolean overwrite) throws Exception {
		String itemId = browseChildrenSearchItem(parentContainerId, file.getName());
		if (itemId != null) {
			BrowseInput input = new BrowseInput();
			input.ObjectID = itemId;
			input.BrowseFlag = "BrowseMetadata";
			input.Filter = "*";
			input.StartingIndex = 0L;
			input.RequestedCount = 0L;
			input.SortCriteria = "";
			BrowseOutput result = getContentDirectoryService().browse(input);
			DIDLContent content = new DIDLParser().parse(result.Result);
			if (isUploadPlaceholder(content)) {
				// UMS validates that the existing file is still its placeholder before returning it.
				Item item = createItem(parentContainerId, file);
				if (item == null) {
					throw new IllegalStateException("Could not reopen upload placeholder for " + file.getName());
				}
				return item.getId();
			}
			if (overwrite) {
				importFile(content, file);
			}
			return itemId;
		}
		Item item = createItem(parentContainerId, file);
		if (item == null) {
			throw new IllegalStateException("Could not create media server item for " + file.getName());
		}
		return item.getId();
	}

	static boolean isUploadPlaceholder(DIDLContent content) {
		if (content == null || content.getItems().isEmpty()) {
			return false;
		}
		return content.getItems().getFirst().getResources().stream().anyMatch(resource ->
			resource.getValue() != null && resource.getValue().contains("/variant/original/") &&
			Long.valueOf(17L).equals(resource.getSize()));
	}

	@Override
	public Item createItem(String parentContainerId, File file) throws Exception {
		CreateObjectInput inp = new CreateObjectInput();
		inp.ContainerID = parentContainerId;
		Item item = new Item();
		item.setClazz(new Class("object.item"));
		item.setTitle(file.getName());
		item.setParentID(parentContainerId);
		item.setId("");
		DIDLParser parser = new DIDLParser();
		DIDLContent content = new DIDLContent();
		content.addItem(item);
		String xml = parser.generate(content);
		inp.Elements = xml;

		try {
			log.debug("creating object.item with title {} in container {}", file.getName(), parentContainerId);
			CreateObjectOutput out = getContentDirectoryService().createObject(inp);
			log.debug("created object {} ", out.Result);
			content = parser.parse(out.Result);
			log.debug("content count : " + content.getCount());
			if (content.getItems().size() > 0) {
				importFile(content, file);
				return content.getItems().get(0);
			} else {
				log.error("couldn't create item");
				return null;
			}
		} catch (GenActionException e) {
			String errorText = FailureReason.of(e);
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, errorText, e);
		} catch (Exception e) {
			throw new BackendException(BackendException.DIDL_PARSE_ERROR, e.getMessage(), e);
		}
	}

	private void importFile(DIDLContent content, File file) throws Exception {
		if (content == null || content.getItems().isEmpty()) {
			throw new IllegalStateException("Media server returned no item for " + file.getName());
		}
		URI importUri = content.getItems().getFirst().getResources().stream()
			.map(Res::getImportUri)
			.filter(uri -> uri != null && !uri.toString().endsWith("null"))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("Media server did not provide an import URI for " + file.getName()));
		MultiPartRequestContent multiPart = new MultiPartRequestContent();
		multiPart.addPart(new MultiPart.ContentSourcePart("filename", file.getName(), HttpFields.EMPTY,
			new PathRequestContent(file.toPath())));
		multiPart.close();
		try {
			ContentResponse response = httpClient.POST(importUri).body(multiPart).timeout(5, TimeUnit.MINUTES).send();
			if (response.getStatus() < 200 || response.getStatus() >= 300) {
				throw new IllegalStateException("Media server upload failed with HTTP " + response.getStatus());
			}
			log.info("Uploaded {} to media server (HTTP {})", file.getName(), response.getStatus());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw e;
		}
	}

	/**
	 * @return the rating tag setting as reported by UMS, or null as long as UMS has not reported it.
	 */
	public Boolean getUpdateRatingInFile() {
		if (umsServiceEventListener == null) {
			return null;
		}
		return umsServiceEventListener.getStateVariable().AudioUpdateRating;
	}

	public ServerDeviceConfiguration getNewServerConfig() {
		ServerDeviceConfiguration c = super.getNewServerConfig();
		c.updateRatingInFile = getUpdateRatingInFile();
		return c;
	}

	public void updateCurrentConfigState(ServerDeviceConfiguration c) {
		Boolean updateRatingInFile = getUpdateRatingInFile();
		if (updateRatingInFile != null) {
			c.updateRatingInFile = updateRatingInFile;
		}
		super.updateCurrentConfigState(c);
	}

	@Override
	public void updateExtApiConfig(ServerDeviceConfiguration serverDeviceConfig) {
		if (serverDeviceConfig == null) {
			log.debug("[UmsServerDevice-{}] do not change config. No configuration.", getFriendlyName());
			return;
		}
		if (serverDeviceConfig.updateRatingInFile == null || umsServices.getUmsExtendedServicesService() == null) {
			log.debug("[UmsServerDevice-{}] do not change AudioUpdateRatingTag. No value set.", getFriendlyName());
			return;
		}
		log.info("[UmsServerDevice-{}] setting AudioUpdateRatingTag to {} ", getFriendlyName(), serverDeviceConfig.updateRatingInFile);
		SetAudioUpdateRatingTagInput inp = new SetAudioUpdateRatingTagInput();
		inp.AudioUpdateRating = serverDeviceConfig.updateRatingInFile;
		umsServices.setAudioUpdateRatingTag(inp);
	}

	@Override
	public void backupFilesStatus() {
		// TODO
	}

	@Override
	public void restoreFilesStatus() {
		// TODO Auto-generated method stub

	}
}
