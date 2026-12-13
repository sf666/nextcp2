package nextcp.rest;

import java.net.MalformedURLException;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import java.net.URL;

import org.jupnp.model.meta.Action;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.ManufacturerDetails;
import org.jupnp.model.meta.ModelDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.meta.StateVariable;
import org.jupnp.support.contentdirectory.DIDLParser;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.DIDLObject;
import org.jupnp.support.model.DIDLObject.Property;
import org.jupnp.support.model.DIDLAttribute;
import org.jupnp.support.model.DescMeta;
import org.jupnp.support.model.PersonWithRole;
import org.jupnp.support.model.Protocol;
import org.jupnp.support.model.ProtocolInfo;
import org.jupnp.support.model.Res;
import org.jupnp.support.model.container.MusicAlbum;
import org.jupnp.support.model.container.MusicArtist;
import org.jupnp.support.model.dlna.DLNAAttribute;
import org.jupnp.support.model.dlna.DLNAConversionIndicator;
import org.jupnp.support.model.dlna.DLNAProtocolInfo;
import org.jupnp.support.model.item.AudioItem;
import org.jupnp.support.model.item.Item;
import org.jupnp.support.model.item.MusicTrack;
import org.jupnp.util.MimeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.w3c.dom.Node;
import nextcp.dto.AudioFormat;
import nextcp.dto.ContainerDto;
import nextcp.dto.DiscogsId;
import nextcp.dto.MediaRendererDto;
import nextcp.dto.MediaServerDto;
import nextcp.dto.MusicBrainzId;
import nextcp.dto.DeviceDetailsDto;
import nextcp.dto.DeviceServiceDto;
import nextcp.dto.ItemDto;
import nextcp.dto.VideoItemDto;
import nextcp.dto.MusicItemIdDto;
import nextcp.dto.UpnpAvTransportState;
import nextcp.spotify.SpotifyArtistService;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.device.mediarenderer.avtransport.AvTransportState;
import nextcp.upnp.device.BaseDevice;
import nextcp.upnp.device.mediaserver.MediaServerDevice;

@Service
public class DtoBuilder
{
    private static final Logger log = LoggerFactory.getLogger(DtoBuilder.class.getName());

    public static final String ASSET_FOLDER = "assets";

    /** Both spellings of the HLS playlist media type carry it: application/x-mpegURL, application/vnd.apple.mpegURL. */
    private static final String HLS_CONTENT_FORMAT_MARKER = "mpegurl";

    private static final Pattern UMS_AUTO_RESOURCE = Pattern.compile("/ums/media/[^/]+/[^/]+/variant/auto/[^/]+$");
    private static final Pattern UMS_ORIGINAL_RESOURCE = Pattern.compile("/ums/media/[^/]+/[^/]+/variant/original/[^/]+$");
    private static final String AUDIO_BROADCAST_CLASS = "object.item.audioItem.audioBroadcast";

    private SimpleDateFormat dispParse = new SimpleDateFormat("HH:mm:ss.SSS Z");

    @Autowired
    private SpotifyArtistService spotifyArtistService = null;

    /**
     * Generates XML MEtadata
     */
    private DIDLParser didlParser = new DIDLParser();

    public UpnpAvTransportState buildAvTransportStateDto(AvTransportState stateVariable, MediaRendererDevice rendererDevice)
    {
        UpnpAvTransportState stateDto = new UpnpAvTransportState();

        stateDto.mediaRenderer = rendererDevice.getAsDto();
        stateDto.AbsoluteTimePosition = stateVariable.AbsoluteTimePosition;
        stateDto.CurrentTrackURI = stateVariable.CurrentTrackURI;
        stateDto.RelativeCounterPosition = stateVariable.RelativeCounterPosition;
        stateDto.TransportStatus = stateVariable.TransportStatus;
        stateDto.TransportState = stateVariable.TransportState;
        stateDto.CurrentTrack = stateVariable.CurrentTrack;
        stateDto.PlaybackStorageMedium = stateVariable.PlaybackStorageMedium;
        stateDto.PossibleRecordQualityModes = stateVariable.PossibleRecordQualityModes;
        stateDto.NextAVTransportURIMetaData = stateVariable.NextAVTransportURIMetaData;
        stateDto.NumberOfTracks = stateVariable.NumberOfTracks;
        stateDto.CurrentMediaDuration = stateVariable.CurrentMediaDuration;
        stateDto.NextAVTransportURI = stateVariable.NextAVTransportURI;
        stateDto.RecordStorageMedium = stateVariable.RecordStorageMedium;
        stateDto.AVTransportURI = stateVariable.AVTransportURI;
        stateDto.TransportPlaySpeed = stateVariable.TransportPlaySpeed;
        stateDto.AbsoluteCounterPosition = stateVariable.AbsoluteCounterPosition;
        stateDto.RelativeTimePosition = stateVariable.RelativeTimePosition;
        stateDto.CurrentPlayMode = stateVariable.CurrentPlayMode;
        stateDto.CurrentTrackDuration = stateVariable.CurrentTrackDuration;
        stateDto.PossiblePlaybackStorageMedia = stateVariable.PossiblePlaybackStorageMedia;
        stateDto.CurrentRecordQualityMode = stateVariable.CurrentRecordQualityMode;
        stateDto.RecordMediumWriteStatus = stateVariable.RecordMediumWriteStatus;
        stateDto.CurrentTransportActions = stateVariable.CurrentTransportActions;
        stateDto.PossibleRecordStorageMedia = stateVariable.PossibleRecordStorageMedia;
        stateDto.CurrentTrackMetaData = extractXmlAsMusicItem(stateVariable.CurrentTrackMetaData);
        stateDto.AVTransportURIMetaData = extractXmlAsMusicItem(stateVariable.AVTransportURIMetaData);

        return stateDto;
    }

    /**
     * 
     * @param xml
     * @return Empty ItemDto if xml is not supplied, otherwise DIDL Object is parsed and mapped.
     */
    public ItemDto extractXmlAsMusicItem(String xml)
    {
        if (StringUtils.isBlank(xml) || "NOT_IMPLEMENTED".equalsIgnoreCase(xml))
        {
            return new ItemDto();
        }

        if (xml.startsWith("&lt;"))
        {
            xml = StringEscapeUtils.unescapeXml(xml);
        }
        try
        {
            if (!xml.contains("<upnp:class"))
            {
                log.debug("fixing missing upnp:class element in DIDL object ...");
                xml = xml.replace("<item>", "<item>\n<upnp:class>" + "object.item.audioItem.musicTrack" + "</upnp:class>");
            }
            DIDLContent didlMeta = generateDidlContent(xml);
            ItemDto itemDto = buildItemDto(didlMeta.getItems().get(0), "");   
            return itemDto;
        }
        catch (Exception e)
        {
            log.info(String.format("cannot create didl item with content '%s'. ErrorMessage : %s", xml, e.getMessage()), e);
        }

        return null;
    }

    private ContainerDto addMusicAlbum(MusicAlbum container, ContainerDto dto)
    {
        dto.creator = container.getCreator();
        try
        {
            if (container.getAlbumArtURIs().length > 0)
            {
                dto.albumartUri = container.getAlbumArtURIs()[0].toURL().toString();
            }
            if (container.getArtists().length > 0)
            {
                dto.artist = container.getFirstArtist().getName();
            }
            if (container.getDate() != null)
            {
                dto.media_date = container.getDate();
                if (log.isDebugEnabled() && StringUtils.isEmpty(container.getDate()))
                {
                    log.debug("dc:date is empty for title : " + container.getTitle());
                }
            }
            if (container.getGenres().length > 0)
            {
                dto.genre = container.getFirstGenre();
            }

        }
        catch (MalformedURLException e)
        {
            log.warn("album art uri error", e);
        }
        return dto;
    }

    public ContainerDto buildContainerDto(DIDLObject container)
    {
        ContainerDto dto = new ContainerDto();
        dto.title = container.getTitle();
        dto.id = container.getId();
        dto.parentID = container.getParentID();
        dto.objectClass = container.getClazz().getValue();

        // Add album art in any case if possible
        Optional<Property<?>> uri = extractProperty("albumArtURI", container.getProperties());
        if (uri.isPresent())
        {
            dto.albumartUri = uri.get().toString();
        }
        dto.albumartUriMedium = selectMediumAlbumArtUri(container);

        // The user rating is supported by any kind of resource, containers as well as items.
        Optional<Property<?>> rating = extractProperty("rating", container.getProperties());
        if (rating.isPresent())
        {
            addRating(dto, rating.get().getValue().toString());
        }

        // Add music album infos
        if (container instanceof MusicAlbum)
        {
            addMusicAlbum((MusicAlbum) container, dto);
        }

        // Read artists image from Spotify. This is an optional enrichment and must never break
        // the search result, so any failure (e.g. Spotify not configured) is swallowed here.
        if (container instanceof MusicArtist)
        {
            try
            {
                String url = spotifyArtistService.getArtistImageUrlByName(container.getTitle());
                if (!StringUtils.isBlank(url))
                {
                    dto.albumartUri = url;
                }
            }
            catch (Exception e)
            {
                log.warn("Could not resolve artist image for '{}': {}", container.getTitle(), e.getMessage());
            }
        }

        // apply some defaults
        if (dto.albumartUri == null)
        {
            dto.albumartUri = ASSET_FOLDER + "/images/directory-icon.png";
        }
        return dto;
    }

    public Optional<Property<?>> extractProperty(String name, List<Property<?>> list)
    {
        return list.stream().filter(p -> p.getDescriptorName().equalsIgnoreCase(name)).findFirst();
    }

    public ItemDto buildItemDto(Item item, String mediaServerUdn)
    {
        ItemDto itemDto = new ItemDto();
        itemDto.musicBrainzId = new MusicBrainzId();
        itemDto.title = item.getTitle();
        itemDto.parentId = item.getParentID();
        itemDto.objectClass = item.getClazz().getValue();
        itemDto.objectID = item.getId();
        itemDto.refId = item.getRefID();
        itemDto.mediaServerUDN = mediaServerUdn;
        	
        extractKnownProperties(itemDto, item);
        extractAudioFormat(item, itemDto);

        if (item instanceof AudioItem)
        {
            itemDto.songId = new MusicItemIdDto();
            itemDto.songId.objectID = item.getId();
            addAudioItem((AudioItem) item, itemDto);
            extractDescMetadata(itemDto, item);
        }

        if (item instanceof MusicTrack)
        {
            addMusicTrack((MusicTrack) item, itemDto);
        }
        if (StringUtils.isAllBlank(itemDto.albumArtUrl)) {
        	log.debug("no track selected. Giving default img src-path");
        	itemDto.albumArtUrl = "/assets/images/folder-bg.png";
        }
        
        return itemDto;
    }

    private void extractKnownProperties(ItemDto itemDto, Item item)
    {
        itemDto.streamingURL = readStreamingUrl(item);
        itemDto.video = readVideo(item);
        // The bigger variants are separate fields: browse grids show hundreds of tiles and keep using
        // the small albumArtUrl (the medium one only on high density displays), while the now playing
        // view asks for the big cover.
        itemDto.albumArtUrlLarge = selectLargeAlbumArtUri(item);
        itemDto.albumArtUrlMedium = selectMediumAlbumArtUri(item);

        for (Property<?> property : item.getProperties())
        {
            switch (property.getDescriptorName())
            {
                case "artist":
                    if (property.getValue() instanceof PersonWithRole r)
                    {
                        if ("composer".equalsIgnoreCase(r.getRole()))
                        {
                            itemDto.composer = r.getName();
                        }
                        else if ("conductor".equalsIgnoreCase(r.getRole()))
                        {
                            itemDto.conductor = r.getName();
                        }
                        else
                        {
                            itemDto.artistName = r.getName();
                        }
                    }
                    else
                    {
                        log.debug("author not handled properly ! " + property.getDescriptorName() + " : " + property.getValue());
                    }
                    break;
                case "album":
                    itemDto.album = property.getValue().toString();
                    break;
                case "albumArtURI":
                    itemDto.albumArtUrl = property.getValue().toString();
                    break;
                case "originalTrackNumber":
                    itemDto.originalTrackNumber = property.getValue().toString();
                    break;
                case "genre":
                    itemDto.genre = property.getValue().toString();
                    break;
                case "date":
                    itemDto.date = property.getValue().toString();
                    break;
                case "rating":
                    addRating(itemDto, property.getValue().toString());
                    break;
                case "author":
                    if (property.getValue() instanceof PersonWithRole r)
                    {
                        if ("composer".equalsIgnoreCase(r.getRole()))
                        {
                            itemDto.composer = r.getName();
                        }
                        else if ("conductor".equalsIgnoreCase(r.getRole()))
                        {
                            itemDto.conductor = r.getName();
                        }
                    }
                    else
                    {
                        log.debug("author not handled properly ! " + property.getDescriptorName() + " : " + property.getValue());
                    }
                    break;
                default:
                    log.debug("unprocessed property : " + property.getDescriptorName() + " : " + property.getValue());
            }
        }
    }

    // itemDto.musicBrainzId
    private void extractDescMetadata(ItemDto itemDto, Item item)
    {
        extractMusicBrainzId(itemDto, item);
    }

    private void extractMusicBrainzId(ItemDto itemDto, Item item)
    {
        //
        // Support for Mediaplayer Tags (https://petemanchester.github.io/MediaPlayer/)
        //
        MusicBrainzId mb = new MusicBrainzId();
        itemDto.musicBrainzId = mb;
        DiscogsId discogsId = new DiscogsId();
        itemDto.discogsId = discogsId;

        
        // 
        // tags given by MPD server
        // 
        Optional<DescMeta<?>> descMetadata = item.getDescMetadata().stream().filter(n -> n.getType() != null && n.getType().equalsIgnoreCase("mpd-tags")).findFirst();
        if (descMetadata.isPresent())
        {
            Node metaChildNodes = ((Node) descMetadata.get().getMetadata()).getFirstChild();
            for (int i = 0; i < metaChildNodes.getChildNodes().getLength(); i++)
            {
                Node n = metaChildNodes.getChildNodes().item(i);
                switch (n.getNodeName().toLowerCase())
                {
                    case "musicbrainzidalbumid":
                        mb.AlbumId = n.getTextContent();
                        break;
                    case "musicbrainzidartistid":
                        mb.ArtistId = n.getTextContent();
                        break;
                    case "musicbrainzidalbumartistid":
                        mb.AlbumArtistId = n.getTextContent();
                        break;
                    case "musicbrainzidreleasetrackid":
                        mb.ReleaseTrackId = n.getTextContent();
                        break;
                    case "musicbrainzidworkid":
                        mb.WorkId = n.getTextContent();
                        break;
                    case "musicbrainzidtrackid":
                    	itemDto.songId.musicBrainzIdTrackId = n.getTextContent();
                        break;
                    default:
                        log.warn("unknown mpd-tags attribute : " + n.getNodeName());
                        break;
                }
            }
        }

        //
        // Support for UniversalMediaServer Tags (https://www.universalmediaserver.com/)
        //
        descMetadata = item.getDescMetadata().stream().filter(n -> n.getType() != null && n.getType().equalsIgnoreCase("ums-tags")).findFirst();
        if (descMetadata.isPresent())
        {
            Node metaChildNodes = ((Node) descMetadata.get().getMetadata()).getFirstChild();
            for (int i = 0; i < metaChildNodes.getChildNodes().getLength(); i++)
            {
                Node n = metaChildNodes.getChildNodes().item(i);
                String nodeName = n.getNodeName().toLowerCase();
                switch (nodeName)
                {
                    case "resourceid":
                        itemDto.resourceId = getTextAndCheckForNull(n);
                        log.debug("resourceId : " + itemDto.resourceId);
                        break;
                    case "musicbrainztrackid":
                        itemDto.songId.musicBrainzIdTrackId = getTextAndCheckForNull(n);
                        log.debug("musicbrainztrackid : " + itemDto.songId.musicBrainzIdTrackId);
                        break;
                    case "musicbrainzreleaseid":
                        mb.ReleaseTrackId = getTextAndCheckForNull(n);
                        log.debug("musicbrainzreleaseid : " + mb.ReleaseTrackId);
                        break;
                    case "discogsreleaseid":
                    	try {
                    		itemDto.discogsId.ReleaseId = Long.parseLong(getTextAndCheckForNull(n));
                    		log.debug("discogsreleaseid : " + mb.ReleaseTrackId);
                    	} catch (Exception e) {
                    		log.warn("cannot parse discogs release id : {}", getTextAndCheckForNull(n), e);
                    	}
                        break;
                    case "numberofthisdisc":
                        itemDto.numberOfThisDisc = getTextAndCheckForNull(n);
                        log.debug("numberofthisdisc : " + itemDto.numberOfThisDisc);
                        break;
                    case "date":
                        itemDto.date = n.getTextContent();
                        log.debug("date : " + itemDto.date);
                        break;
                    case "genre":
                        itemDto.genre = n.getTextContent();
                        log.debug("genre : " + itemDto.genre);
                        break;
                    case "audiotrackid":
                        log.debug("ignoring audiotrackid");
                        break;
                    case "audioaddictchannelid":
                        try
                        {
                            String channelId = getTextAndCheckForNull(n);
                            if (channelId != null)
                            {
                                itemDto.audioAddictChannelId = Integer.valueOf(channelId);
                                log.debug("audioaddictchannelid : {}", itemDto.audioAddictChannelId);
                            }
                        }
                        catch (NumberFormatException e)
                        {
                            log.warn("cannot parse audioaddictchannelid : {}", getTextAndCheckForNull(n));
                        }
                        break;
                    case "audioaddictnetwork":
                        itemDto.audioAddictNetwork = getTextAndCheckForNull(n);
                        log.debug("audioaddictnetwork : {}", itemDto.audioAddictNetwork);
                        break;
                    case "audioaddictplaylistid":
                        try
                        {
                            String playlistId = getTextAndCheckForNull(n);
                            if (playlistId != null)
                            {
                                itemDto.audioAddictPlaylistId = Integer.valueOf(playlistId);
                                log.debug("audioaddictplaylistid : {}", itemDto.audioAddictPlaylistId);
                            }
                        }
                        catch (NumberFormatException e)
                        {
                            log.warn("cannot parse audioaddictplaylistid : {}", getTextAndCheckForNull(n));
                        }
                        break;
                    case "rating":
                        try
                        {
                            String strRating = n.getTextContent();
                            addRating(itemDto, strRating);
                        }
                        catch (Exception e)
                        {
                            log.debug("parsing rating information failed", e);
                        }
                        break;
                    default:
                        log.warn("unknown ums-tags attribute : " + n.getNodeName());
                        break;
                }
            }
        }
    }

    private void addRating(ItemDto itemDto, String strRating)
    {
        if (NumberUtils.isParsable(strRating))
        {
            itemDto.rating = Integer.parseInt(strRating);
            log.debug("rating : " + strRating);
        }
    }

    private void addRating(ContainerDto containerDto, String strRating)
    {
        if (NumberUtils.isParsable(strRating))
        {
            containerDto.rating = Integer.parseInt(strRating);
            log.debug("container rating : " + strRating);
        }
    }

    /** Preferred DLNA image profiles for the big cover of the now playing view. */
    private static final List<String> LARGE_ART_PROFILES = List.of("JPEG_LRG", "JPEG_MED", "JPEG_SM", "JPEG_TN");

    /**
     * Preferred DLNA image profiles for a grid tile on a high density display. A tile is only ~130-250
     * CSS px wide, so the mid sized profiles fit it best; a large one is still preferable to a 160x160
     * thumbnail, which such a display would visibly upscale.
     */
    private static final List<String> MEDIUM_ART_PROFILES = List.of("JPEG_MED", "JPEG_SM", "JPEG_LRG", "JPEG_TN");

    /**
     * Matches the DLNA image profile inside a UMS thumbnail URL, e.g.
     * {@code http://host:5001/get/0$1$5/thumbnail0000JPEG_TN_cover.jpg}. UMS embeds the requested
     * profile in the path and renders that size on demand, so asking for a bigger one just works.
     */
    private static final Pattern UMS_THUMBNAIL_PROFILE = Pattern.compile("(/thumbnail0000)JPEG_(?:TN|SM|MED|LRG)_");

    /**
     * Album art URI in the largest size available, or {@code null} when the object carries none. A media
     * server offers the same cover in several sizes, each as its own {@code upnp:albumArtURI} with a
     * {@code dlna:profileID}; the small one leaves the now playing view scaling up a 160x160 JPEG_TN
     * thumbnail. Only used for the single cover the now playing view shows - browse grids keep the small
     * {@code albumArtUrl}, which is what makes a listing of a thousand tiles cheap.
     */
    String selectLargeAlbumArtUri(DIDLObject didlObject)
    {
        return selectAlbumArtUri(didlObject, LARGE_ART_PROFILES, "JPEG_LRG");
    }

    /**
     * Album art URI in a mid size, for grid tiles on displays with a device pixel ratio of 2 or more.
     * Same selection as {@link #selectLargeAlbumArtUri(DIDLObject)}, only aiming at a smaller profile:
     * a wall of a thousand tiles must not pull full size covers.
     */
    String selectMediumAlbumArtUri(DIDLObject didlObject)
    {
        return selectAlbumArtUri(didlObject, MEDIUM_ART_PROFILES, "JPEG_MED");
    }

    private String selectAlbumArtUri(DIDLObject didlObject, List<String> preference, String umsProfile)
    {
        String bestUri = null;
        int bestRank = Integer.MAX_VALUE;
        for (Property<?> property : didlObject.getProperties())
        {
            if (!"albumArtURI".equals(property.getDescriptorName()) || property.getValue() == null)
            {
                continue;
            }
            String uri = property.getValue().toString();
            if (StringUtils.isBlank(uri))
            {
                continue;
            }
            String profile = albumArtProfileOf(property);
            // An URI without a (known) profile ranks last, but is still used when it is all we get.
            // Note List.of() throws on indexOf(null), and a server may well omit the profile.
            int rank = profile != null ? preference.indexOf(profile) : -1;
            rank = rank < 0 ? preference.size() : rank;
            if (bestUri == null || rank < bestRank)
            {
                bestUri = uri;
                bestRank = rank;
            }
            log.trace("album art candidate: profile={}, uri={}", profile, uri);
        }
        return withUmsThumbnailProfile(bestUri, umsProfile);
    }

    /** Value of the {@code dlna:profileID} attribute of an albumArtURI property, or {@code null}. */
    private String albumArtProfileOf(Property<?> albumArtUri)
    {
        Property<DIDLAttribute> profile = albumArtUri.getAttribute("profileID");
        return profile != null && profile.getValue() != null ? profile.getValue().getValue() : null;
    }

    /**
     * Rewrites a UMS thumbnail URL to the given DLNA image profile. UMS advertises the cover in one
     * profile only, depending on which renderer profile matches, but it renders whatever profile the
     * URL names - so asking for JPEG_LRG yields the full size cover instead of an upscaled thumbnail,
     * and JPEG_MED a tile sized one. URLs of other servers do not match the pattern and are returned
     * untouched.
     */
    String withUmsThumbnailProfile(String albumArtUri, String profile)
    {
        if (albumArtUri == null)
        {
            return null;
        }
        Matcher matcher = UMS_THUMBNAIL_PROFILE.matcher(albumArtUri);
        if (!matcher.find())
        {
            return albumArtUri;
        }
        String rewritten = matcher.replaceFirst("$1" + profile + "_");
        if (!rewritten.equals(albumArtUri))
        {
            log.debug("album art rewritten to profile {}: {} -> {}", profile, albumArtUri, rewritten);
        }
        return rewritten;
    }

    private String getTextAndCheckForNull(Node n)
    {
        return n.getTextContent().equals("null") ? null : n.getTextContent();
    }

    private void addAudioItem(AudioItem item, ItemDto itemDto)
    {
        itemDto.creator = item.getCreator();
        itemDto.currentTrackMetadata = generateMetadataFromItem(item);
        if (StringUtils.isBlank(itemDto.albumArtUrl))
        {
            itemDto.albumArtUrl = ASSET_FOLDER + "/images/music-icon.png";
        }
    }

    private void extractAudioFormat(Item item, ItemDto itemDto)
    {
        selectStreamingResource(item).ifPresent(res -> {
            AudioFormat format = extractAudioFormatFromResourceField(res);
            if (format != null)
            {
                itemDto.audioFormat = format;
            }
        });
        markLiveBroadcast(itemDto);
    }

    private void markLiveBroadcast(ItemDto itemDto)
    {
        if (!StringUtils.startsWith(itemDto.objectClass, AUDIO_BROADCAST_CLASS))
        {
            return;
        }
        if (itemDto.audioFormat == null)
        {
            itemDto.audioFormat = new AudioFormat();
        }
        if (itemDto.audioFormat.isStreaming == null)
        {
            itemDto.audioFormat.isStreaming = true;
        }
    }

    public String readStreamingUrl(Item item)
    {
        Optional<Res> selected = selectStreamingResource(item);
        if (selected.isPresent())
        {
            Res resource = selected.get();
            if (!isAudioResource(resource) && !isUmsAutoResource(resource))
            {
                log.debug("No audio resource declared for item '{}'; using content format {}",
                        item.getTitle(), contentFormatOf(resource));
            }
            return resource.getValue();
        }
        log.debug("Empty URL for item: {}", item.getTitle());
        return "";
    }

    /**
     * Use one resource for the URL, displayed format and playback metadata.
     */
    private Optional<Res> selectStreamingResource(Item item)
    {
        List<Res> resources = item.getResources().stream()
                .filter(res -> StringUtils.isNotBlank(res.getValue()))
                .toList();
        Optional<Res> automatic = resources.stream().filter(this::isUmsAutoResource).findFirst();
        Optional<Res> original = resources.stream().filter(this::isUmsOriginalResource).findFirst();
        if (automatic.isPresent() && item.getClazz() != null &&
                StringUtils.startsWith(item.getClazz().getValue(), AUDIO_BROADCAST_CLASS))
        {
            return findOriginalAudioResource(resources).or(() -> original).or(() -> automatic);
        }
        if (original.isPresent() || automatic.isPresent())
        {
            return original.or(() -> automatic);
        }
        Optional<Res> preferred = resources.stream().filter(this::isAudioResource).findFirst()
                .or(() -> resources.stream().findFirst());
        return preferred.flatMap(first -> selectFixedResource(resources.stream()
                .filter(candidate -> hasSamePlaybackFormat(first, candidate)).toList()));
    }

    private boolean hasSamePlaybackFormat(Res preferred, Res candidate)
    {
        if (preferred == candidate)
        {
            return true;
        }
        String contentFormat = contentFormatOf(preferred);
        if (!(StringUtils.startsWith(contentFormat, "audio/") || StringUtils.startsWith(contentFormat, "video/") ||
                isHlsResource(preferred)) || !contentFormat.equalsIgnoreCase(contentFormatOf(candidate)))
        {
            return false;
        }
        return preferred.getProtocolInfo().getProtocol() == candidate.getProtocolInfo().getProtocol() &&
                Objects.equals(preferred.getProtocolInfo().getNetwork(), candidate.getProtocolInfo().getNetwork());
    }

    private Optional<Res> selectFixedResource(List<Res> candidates)
    {
        Res unmarked = null;
        for (Res candidate : candidates)
        {
            DLNAConversionIndicator conversion = conversionIndicatorOf(candidate);
            if (conversion == DLNAConversionIndicator.NONE)
            {
                return Optional.of(candidate);
            }
            if (conversion == null && unmarked == null)
            {
                unmarked = candidate;
            }
        }
        // DLNA treats an omitted indicator as unconverted. Preserve the server's order within each group.
        return Optional.ofNullable(unmarked).or(() -> candidates.stream().findFirst());
    }

    private DLNAConversionIndicator conversionIndicatorOf(Res resource)
    {
        var protocolInfo = resource.getProtocolInfo();
        if (protocolInfo == null || !StringUtils.contains(protocolInfo.getAdditionalInfo(), "DLNA.ORG_CI="))
        {
            return null;
        }
        var indicator = new DLNAProtocolInfo(protocolInfo).getAttribute(DLNAAttribute.Type.DLNA_ORG_CI);
        return indicator != null && indicator.getValue() instanceof DLNAConversionIndicator value ? value : null;
    }

    /**
     * Auto has no fixed output MIME type; only the explicit UMS media route identifies it.
     */
    private boolean isUmsAutoResource(Res resource)
    {
        return "*".equals(contentFormatOf(resource)) && matchesUmsResourcePath(resource, UMS_AUTO_RESOURCE);
    }

    private boolean isUmsOriginalResource(Res resource)
    {
        String contentFormat = contentFormatOf(resource);
        return StringUtils.isNotBlank(contentFormat) && !contentFormat.contains("*") &&
                matchesUmsResourcePath(resource, UMS_ORIGINAL_RESOURCE) &&
                conversionIndicatorOf(resource) != DLNAConversionIndicator.TRANSCODED;
    }

    private Optional<Res> findOriginalAudioResource(List<Res> resources)
    {
        Res legacyOriginal = null;
        for (Res resource : resources)
        {
            String contentFormat = contentFormatOf(resource);
            if (!StringUtils.startsWith(contentFormat, "audio/") || contentFormat.startsWith("audio/*") ||
                    resource.getProtocolInfo().getProtocol() != Protocol.HTTP_GET)
            {
                continue;
            }
            DLNAConversionIndicator conversion = conversionIndicatorOf(resource);
            if (conversion == DLNAConversionIndicator.NONE)
            {
                return Optional.of(resource);
            }
            if (conversion == null && legacyOriginal == null && matchesUmsResourcePath(resource, UMS_ORIGINAL_RESOURCE))
            {
                legacyOriginal = resource;
            }
        }
        return Optional.ofNullable(legacyOriginal);
    }

    private boolean matchesUmsResourcePath(Res resource, Pattern pattern)
    {
        if (resource.getProtocolInfo() == null || resource.getProtocolInfo().getProtocol() != Protocol.HTTP_GET ||
                StringUtils.isBlank(resource.getValue()))
        {
            return false;
        }
        try
        {
            URI uri = URI.create(resource.getValue());
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) &&
                    uri.getRawPath() != null && pattern.matcher(uri.getRawPath()).find();
        }
        catch (IllegalArgumentException e)
        {
            return false;
        }
    }

    /**
     * What a video item carries beyond the generic fields, or null when the server announces nothing.
     *
     * A browser can only seek in a stream the server transcodes on the fly when it arrives as HLS,
     * and which URL that is belongs to the server, not to a guess of ours.
     */
    public VideoItemDto readVideo(Item item)
    {
        List<Res> candidates = item.getResources().stream().filter(this::isHlsResource)
                .filter(res -> StringUtils.isNotBlank(res.getValue())).toList();
        return selectFixedResource(candidates).map(res -> new VideoItemDto(res.getValue())).orElse(null);
    }

    private boolean isHlsResource(Res resource)
    {
        return StringUtils.containsIgnoreCase(contentFormatOf(resource), HLS_CONTENT_FORMAT_MARKER);
    }

    private boolean isAudioResource(Res res)
    {
        String contentFormat = contentFormatOf(res);
        if (contentFormat == null)
        {
            return false;
        }
        if (contentFormat.startsWith("audio"))
        {
            return true;
        }
        if (contentFormat.startsWith("MIMETYPE_AUTO"))
        {
            return true; // UMS unknown renderer ... maybe it should be fixed in UMS ?
        }

        return false;
    }

    /** Content format of a resource, or {@code null} when the server did not announce one. */
    private String contentFormatOf(Res res)
    {
        return res.getProtocolInfo() != null ? res.getProtocolInfo().getContentFormat() : null;
    }

    public void addMusicTrack(MusicTrack item, ItemDto itemDto)
    {
        itemDto.album = item.getAlbum();
        if (item.getFirstArtist() != null)
        {
            itemDto.artistName = item.getFirstArtist().getName();
        }
        itemDto.originalTrackNumber = "" + item.getOriginalTrackNumber();

    }

    public String generateMetadataFromItem(AudioItem item)
    {
        if (StringUtils.isBlank(item.getId()))
        {
            return "";
        }
        DIDLContent c = new DIDLContent();
        Item metadataItem = item;
        Optional<Res> selected = selectStreamingResource(item);
        if (selected.isPresent() && isUmsAutoResource(selected.get()))
        {
            // Keep the cached browse item intact. A renderer must receive only the chosen output.
            metadataItem = new AudioItem(item);
            metadataItem.setResources(new ArrayList<>(List.of(selected.get())));
        }
        else if (selected.isPresent() && (isUmsOriginalResource(selected.get()) ||
                item.getResources().stream().anyMatch(this::isUmsAutoResource) ||
                item.getResources().stream().filter(this::isAudioResource)
                        .findFirst().filter(first -> first != selected.get()).isPresent()))
        {
            // Keep the fixed alternatives for the renderer's format check at playback time.
            List<Res> playbackResources = new ArrayList<>(List.of(selected.get()));
            item.getResources().stream().filter(resource -> resource != selected.get() && !isUmsAutoResource(resource))
                    .forEach(playbackResources::add);
            metadataItem = new AudioItem(item);
            metadataItem.setResources(playbackResources);
        }
        c.addItem(metadataItem);
        try
        {
            return didlParser.generate(c, false);
        }
        catch (Exception e)
        {
            log.warn("couldn't create metadata.", e);
            return "";
        }
    }

    public record PlaybackResource(String url, String metadata, AudioFormat audioFormat) {}

    public Optional<PlaybackResource> selectUmsPlayback(String url, String metadata, Supplier<String> sinkProtocolInfo)
    {
        if (!StringUtils.contains(url, "/variant/original/") || StringUtils.isBlank(metadata))
        {
            return Optional.empty();
        }
        try
        {
            DIDLContent content = generateDidlContent(metadata);
            if (content.getItems().size() != 1)
            {
                return Optional.empty();
            }
            Item item = content.getItems().getFirst();
            Optional<Res> original = item.getResources().stream()
                    .filter(resource -> url.equals(resource.getValue()) && isUmsOriginalResource(resource)).findFirst();
            if (original.isEmpty())
            {
                return Optional.empty();
            }

            String prefix = StringUtils.substringBeforeLast(url, "/variant/original/") + "/variant/";
            List<Res> alternatives = item.getResources().stream()
                    .filter(resource -> !url.equals(resource.getValue()) && StringUtils.startsWith(resource.getValue(), prefix))
                    .filter(resource -> isFixedAlternative(original.get(), resource))
                    .toList();
            if (alternatives.isEmpty())
            {
                return Optional.empty();
            }

            List<ProtocolInfo> sink = new ArrayList<>();
            for (String value : StringUtils.split(StringUtils.defaultString(sinkProtocolInfo.get()), ','))
            {
                try
                {
                    sink.add(new ProtocolInfo(value));
                }
                catch (RuntimeException e)
                {
                    log.debug("Ignoring invalid sink protocolInfo entry {}", value);
                }
            }
            Res selected = original.get();
            ProtocolInfo selectedProtocol = compatibleProtocol(sink, selected.getProtocolInfo());
            if (selectedProtocol == null)
            {
                for (Res alternative : alternatives)
                {
                    ProtocolInfo compatible = compatibleProtocol(sink, alternative.getProtocolInfo());
                    if (compatible != null)
                    {
                        selected = alternative;
                        selectedProtocol = compatible;
                        break;
                    }
                }
            }
            if (selectedProtocol != null)
                selected.setProtocolInfo(selectedProtocol);
            item.setResources(new ArrayList<>(List.of(selected)));
            return Optional.of(new PlaybackResource(selected.getValue(), didlParser.generate(content, false),
                    extractAudioFormatFromResourceField(selected)));
        }
        catch (Exception e)
        {
            log.debug("Could not select the UMS playback resource", e);
            return Optional.empty();
        }
    }

    private ProtocolInfo compatibleProtocol(List<ProtocolInfo> sink, ProtocolInfo source)
    {
        if (sink.stream().anyMatch(entry -> acceptsProtocol(entry, source)))
            return source;

        String format = source.getContentFormat();
        String base = StringUtils.substringBefore(format, ";");
        String alias;
        if ("audio/flac".equalsIgnoreCase(base))
            alias = "audio/x-flac";
        else if ("audio/x-flac".equalsIgnoreCase(base))
            alias = "audio/flac";
        else
            return null;

        String parameters = format.substring(base.length());
        ProtocolInfo adapted = new ProtocolInfo(source.getProtocol(), source.getNetwork(), alias + parameters,
                source.getAdditionalInfo());
        return sink.stream().anyMatch(entry -> acceptsProtocol(entry, adapted)) ? adapted : null;
    }

    private boolean isFixedAlternative(Res original, Res alternative)
    {
        String mime = contentFormatOf(alternative);
        if (mime == null || mime.contains("*") || alternative.getProtocolInfo().getProtocol() != Protocol.HTTP_GET)
        {
            return false;
        }
        String originalMime = contentFormatOf(original);
        return StringUtils.startsWith(mime, StringUtils.substringBefore(originalMime, "/") + "/") ||
                StringUtils.startsWith(originalMime, "video/") && isHlsResource(alternative);
    }

    private boolean acceptsProtocol(ProtocolInfo sink, ProtocolInfo source)
    {
        if ((sink.getProtocol() != Protocol.ALL && sink.getProtocol() != source.getProtocol()) ||
                !matchesProtocolField(sink.getNetwork(), source.getNetwork()))
        {
            return false;
        }
        try
        {
            MimeType sinkMime = sink.getContentFormatMimeType();
            MimeType sourceMime = source.getContentFormatMimeType();
            if (!sinkMime.isCompatible(sourceMime) || !sinkMime.getParameters().entrySet().stream()
                    .allMatch(parameter -> parameter.getValue().equalsIgnoreCase(sourceMime.getParameters().get(parameter.getKey()))))
            {
                return false;
            }
            String sinkProfile = StringUtils.substringBetween(";" + sink.getAdditionalInfo() + ";", ";DLNA.ORG_PN=", ";");
            String sourceProfile = StringUtils.substringBetween(";" + source.getAdditionalInfo() + ";", ";DLNA.ORG_PN=", ";");
            return sinkProfile == null || sinkProfile.equalsIgnoreCase(sourceProfile);
        }
        catch (IllegalArgumentException e)
        {
            return false;
        }
    }

    private boolean matchesProtocolField(String sink, String source)
    {
        return "*".equals(sink) || "*".equals(source) || StringUtils.equalsIgnoreCase(sink, source);
    }

    AudioFormat extractAudioFormatFromResourceField(Res res)
    {
        AudioFormat af = null;
        if (res.getProtocolInfo() != null &&
                (StringUtils.startsWith(contentFormatOf(res), "audio") || isUmsAutoResource(res)))
        {
            af = new AudioFormat();
            af.bitrate = res.getBitrate();
            af.bitsPerSample = res.getBitsPerSample();
            af.nrAudioChannels = res.getNrAudioChannels();
            af.sampleFrequency = res.getSampleFrequency();
            af.durationDisp = res.getDuration();
            af.size = res.getSize();
            if (af.size != null)
            {
                if (af.size <= 1 || af.size > Integer.MAX_VALUE)
                {
                    af.isStreaming = true;
                }
                else
                {
                    af.isStreaming = false;
                }
            }
            af.contentFormat = isUmsAutoResource(res) ? "Auto" : res.getProtocolInfo().getContentFormat();
            try
            {
                if (!StringUtils.isBlank(af.durationDisp))
                {
                    String duration = normalizeDuration(res.getDuration());
                    af.durationInSeconds = dispParse.parse(duration).getTime() / 1000;
                }
            }
            catch (Exception e)
            {
                log.warn("cannot parse duration : " + e.getMessage());
            }
        }
        return af;
    }

    private String normalizeDuration(String duration)
    {
        if (StringUtils.isBlank(duration))
        {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        if (StringUtils.countMatches(duration, ":") == 1)
        {
            sb.append("00:");
        }
        sb.append(duration);
        int idx = duration.indexOf('.');
        if (idx == -1)
        {
            sb.append(".000");
        }
        sb.append(" UTC");
        return sb.toString();
    }

    protected DIDLContent generateDidlContent(String didlContent) throws Exception
    {
        if (StringUtils.isBlank(didlContent))
        {
            log.debug("[generateDidlContent] didlContent is empty.");
            return null;
        }
        DIDLParser didlParser = new DIDLParser();
        DIDLContent didl = didlParser.parse(didlContent);
        return didl;
    }

    public List<MediaRendererDto> getMediaRendererAsDto(Collection<MediaRendererDevice> mediaRendererDevices)
    {
        List<MediaRendererDto> mediaRenderer = new ArrayList<>();
        for (MediaRendererDevice device : mediaRendererDevices)
        {
            mediaRenderer.add(device.getAsDto());
        }
        return mediaRenderer;
    }

    /**
     * Everything the device info dialog shows: what the device says about itself, plus every service
     * it announces with the actions of its service description.
     */
    public DeviceDetailsDto buildDeviceDetails(BaseDevice device, boolean isMediaServer, List<String> features, String searchCaps)
    {
        RemoteDevice remoteDevice = device.getDevice();
        DeviceDetails details = remoteDevice.getDetails();
        ManufacturerDetails manufacturer = details != null ? details.getManufacturerDetails() : null;
        ModelDetails model = details != null ? details.getModelDetails() : null;
        URL descriptorUrl = remoteDevice.getIdentity().getDescriptorURL();

        DeviceDetailsDto dto = new DeviceDetailsDto();
        dto.udn = device.getUdnAsString();
        dto.friendlyName = device.getFriendlyName();
        dto.deviceType = remoteDevice.getType() != null ? remoteDevice.getType().toString() : "";
        dto.manufacturer = manufacturer != null ? manufacturer.getManufacturer() : null;
        dto.manufacturerUrl = manufacturer != null && manufacturer.getManufacturerURI() != null
                ? manufacturer.getManufacturerURI().toString()
                : null;
        dto.modelName = model != null ? model.getModelName() : null;
        dto.modelNumber = model != null ? model.getModelNumber() : null;
        dto.modelDescription = model != null ? model.getModelDescription() : null;
        dto.serialNumber = details != null ? details.getSerialNumber() : null;
        dto.presentationUrl = details != null && details.getPresentationURI() != null ? details.getPresentationURI().toString() : null;
        dto.descriptorUrl = descriptorUrl != null ? descriptorUrl.toString() : null;
        dto.ipAddress = descriptorUrl != null ? descriptorUrl.getHost() : null;
        dto.mediaServer = isMediaServer;
        dto.features = features != null ? features : new ArrayList<>();
        dto.searchCaps = searchCaps;
        dto.services = buildDeviceServices(remoteDevice);
        return dto;
    }

    private List<DeviceServiceDto> buildDeviceServices(RemoteDevice remoteDevice)
    {
        List<DeviceServiceDto> services = new ArrayList<>();
        for (RemoteService service : remoteDevice.findServices())
        {
            DeviceServiceDto dto = new DeviceServiceDto();
            dto.serviceType = service.getServiceType().toFriendlyString();
            dto.serviceId = service.getServiceId() != null ? service.getServiceId().toString() : "";
            dto.version = service.getServiceType().getVersion();
            // An action list stays empty when the service description was never read - the device was
            // discovered, its SCPD was not reachable. Better an empty list than a wrong one.
            dto.actions = Arrays.stream(service.getActions()).map(Action::getName).sorted().toList();
            dto.eventedVariables = Arrays.stream(service.getStateVariables())
                    .filter(variable -> variable.getEventDetails() != null && variable.getEventDetails().isSendEvents())
                    .map(StateVariable::getName)
                    .sorted()
                    .toList();
            services.add(dto);
        }
        services.sort(Comparator.comparing(service -> service.serviceType));
        return services;
    }

    public List<MediaServerDto> getMediaServerAsDto(Collection<MediaServerDevice> mediaServerDevices)
    {
        List<MediaServerDto> mediaServer = new ArrayList<>();
        for (MediaServerDevice device : mediaServerDevices)
        {
            mediaServer.add(device.getAsDto());
        }
        return mediaServer;
    }
}
