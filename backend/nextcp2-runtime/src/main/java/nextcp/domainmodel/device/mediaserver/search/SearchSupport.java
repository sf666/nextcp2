package nextcp.domainmodel.device.mediaserver.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.jupnp.support.model.DIDLContent;
import org.jupnp.support.model.container.Container;
import org.jupnp.support.model.item.AudioBroadcast;
import org.jupnp.support.model.item.Item;
import org.jupnp.support.model.item.MusicTrack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import nextcp.dto.ContainerDto;
import nextcp.dto.ItemDto;
import nextcp.dto.SearchRequestDto;
import nextcp.dto.SearchResultDto;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.mediaserver.MediaServerDevice;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.ContentDirectoryService;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.SearchInput;
import nextcp.upnp.modelGen.schemasupnporg.contentDirectory1.actions.SearchOutput;
import nextcp.util.DidlContent;

/**
 * Content Directory Service - Search Support Class
 */
public class SearchSupport
{
    private static final Logger log = LoggerFactory.getLogger(SearchSupport.class.getName());

    /** A like is five stars, a dislike is zero, unrated is a third state. */
    private static final int RATING_LIKED = 5;

    private static final String UPNP_RATING = "upnp:rating";
    private static final String AUDIO_BROADCAST_CLASS = AudioBroadcast.CLASS.getValue();
    public static final String ALBUM_CLASS = "object.container.album";
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^\\p{L}\\p{N}]+");

    private ContentDirectoryService contentDirectoryService = null;
    private DidlContent didlContent = new DidlContent();
    private MediaServerDevice mediaServerDevice = null;
    private String searchCaps = "";

    public SearchSupport(ContentDirectoryService contentDirectoryService, MediaServerDevice mediaServerDevice)
    {
        this.contentDirectoryService = contentDirectoryService;
        this.mediaServerDevice = mediaServerDevice;

        try
        {
            searchCaps = contentDirectoryService.getSearchCapabilities().SearchCaps;
        }
        catch (GenActionException e)
        {
            log.warn(String.format("%s -> %s", "No search capability for device", e.description));
        }
        catch (Exception e)
        {
            log.info("no search capability available ... ", e);
        }
    }

    public String getSearchCaps()
    {
        return searchCaps;
    }

    /** Whether this media server accepts the user rating as a search criterion. */
    public boolean supportsRatingSearch()
    {
        return searchCaps != null && searchCaps.toLowerCase().contains(UPNP_RATING);
    }

    /** Finds playable broadcasts, ordered by user rating and then by title match. */
    public List<ItemDto> findRadioBroadcasts(String stationName)
    {
        return findRadioBroadcasts(stationName, "0");
    }

    private List<ItemDto> findRadioBroadcasts(String stationName, String containerId)
    {
        String title = StringUtils.normalizeSpace(stationName);
        if (StringUtils.isBlank(title))
        {
            return List.of();
        }

        Set<String> words = stationWords(title);
        List<ItemDto> matches = searchRadioBroadcasts(title, containerId);
        matches.removeIf(item -> !StringUtils.containsIgnoreCase(item.title, title));
        if (matches.isEmpty() && words.size() > 1)
        {
            // A spoken name can have the right words in a different order from the catalog.
            String keyword = words.stream().max(Comparator.comparingInt(String::length)
                .thenComparing(Comparator.naturalOrder())).orElseThrow();
            matches = searchRadioBroadcasts(keyword, containerId);
            matches.removeIf(item -> !stationWords(item.title).containsAll(words));
        }

        matches.sort(Comparator.<ItemDto>comparingInt(item -> item.rating == null ? -1 : item.rating).reversed()
            .thenComparing(item -> !title.equalsIgnoreCase(item.title))
            .thenComparing(item -> !words.equals(stationWords(item.title)))
            .thenComparing(item -> item.title, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(item -> item.objectID, Comparator.nullsLast(Comparator.naturalOrder())));
        Set<String> seenUrls = new HashSet<>();
        return matches.stream().filter(item -> seenUrls.add(item.streamingURL)).toList();
    }

    private static Set<String> stationWords(String title)
    {
        return WORD_SEPARATOR.splitAsStream(title.toLowerCase(Locale.ROOT))
            .filter(word -> !word.isEmpty()).collect(Collectors.toSet());
    }

    private List<ItemDto> searchRadioBroadcasts(String title, String containerId)
    {
        SearchInput input = new SearchInput();
        input.ContainerID = containerId;
        input.SearchCriteria = "upnp:class = \"%s\" and dc:title contains \"%s\""
            .formatted(AUDIO_BROADCAST_CLASS, title.replace("\"", "\"\""));
        input.Filter = "*";
        input.StartingIndex = 0L;
        input.RequestedCount = 0L;
        input.SortCriteria = "";

        SearchOutput output = contentDirectoryService.search(input);
        DIDLContent didl;
        try
        {
            didl = didlContent.generateDidlContent(output == null ? null : output.Result);
        }
        catch (Exception e)
        {
            throw new IllegalStateException("The media server returned an invalid radio search result.", e);
        }
        if (didl == null)
        {
            throw new IllegalStateException("The media server returned an invalid radio search result.");
        }

        List<ItemDto> matches = new ArrayList<>();
        for (Item result : didl.getItems())
        {
            if (result.getClazz() == null || StringUtils.isBlank(result.getTitle()))
            {
                continue;
            }
            String objectClass = result.getClazz().getValue();
            if (!AUDIO_BROADCAST_CLASS.equals(objectClass) && !StringUtils.startsWith(objectClass, AUDIO_BROADCAST_CLASS + "."))
            {
                continue;
            }
            ItemDto item = mediaServerDevice.getDtoBuilder().buildItemDto(result, mediaServerDevice.getUdnAsString());
            if (StringUtils.isNotBlank(item.streamingURL))
            {
                matches.add(item);
            }
        }
        return matches;
    }

    /**
     * All liked playlists, wherever they live on the server. Empty if the server cannot search on the rating.
     */
    public List<ContainerDto> searchLikedPlaylists(long requestCount)
    {
        List<ContainerDto> container = new ArrayList<>();
        if (!supportsRatingSearch())
        {
            log.warn("media server does not offer {} as a search criterion, so it has no liked playlists. SearchCaps : {}", UPNP_RATING, searchCaps);
            return container;
        }
        // No SortCriteria : dc:title resolves to the full file path there. The caller sorts by display name.
        String searchCriteria = String.format("( upnp:class derivedfrom \"object.container.playlistContainer\" and %s = \"%d\" )", UPNP_RATING, RATING_LIKED);
        searchContainer(searchCriteria, "", container, requestCount, null);
        return container;
    }

    /**
     * Quick Search delivers first elements of Songs, Albums, Artists and Playlists. Sorting is optimized to deliver liked or better rated music
     * 
     * @param searchRequest
     * @return
     */
    public SearchResultDto quickSearch(SearchRequestDto searchRequest)
    {
        String quickSearch = searchRequest.searchRequest;
        long requestCount = adjustRequestCount(searchRequest.requestCount);

        SearchResultDto container = initEmptySearchResultContainer();

        searchAndAddMusicItems(quickSearch, searchRequest.sortCriteria, container, requestCount, searchRequest.parentObjectID);
        searchAndAddArtistContainer(quickSearch, searchRequest.sortCriteria, container, requestCount, searchRequest.parentObjectID);
        searchAndAddAlbumContainer(quickSearch, searchRequest.sortCriteria, container, requestCount, searchRequest.parentObjectID);
        searchAndAddPlaylistContainer(quickSearch, searchRequest.sortCriteria, container, requestCount, searchRequest.parentObjectID);

        return container;
    }

    private long adjustRequestCount(Long givenRequestCount)
    {
        if (givenRequestCount == null)
        {
            return 3;
        }

        givenRequestCount = Math.min(999, givenRequestCount);
        givenRequestCount = Math.max(2, givenRequestCount);
        return givenRequestCount;

    }

    private void searchAndAddPlaylistContainer(String quickSearch, String sortCriteria, SearchResultDto container, long requestCount, String parentObjectID)
    {
    	container.playlistItemsTotal = searchAndAddContainer(quickSearch, sortCriteria, container.playlistItems, "object.container.playlistContainer", requestCount, parentObjectID);
    }

    private void searchAndAddAlbumContainer(String quickSearch, String sortCriteria, SearchResultDto container, long requestCount, String objectId)
    {
        container.albumItemsTotal = searchAndAddContainer(quickSearch, sortCriteria, container.albumItems, ALBUM_CLASS, requestCount, objectId);
    }

    private void searchAndAddArtistContainer(String quickSearch, String sortCriteria, SearchResultDto container, long requestCount, String objectId)
    {
    	container.artistItemsTotal = searchAndAddContainer(quickSearch, sortCriteria, container.artistItems, "object.container.person", requestCount, objectId);
    }

    private int searchAndAddContainer(String quickSearch, String sortCriteria, List<ContainerDto> container, String upnpClass, long requestCount, String parentObjectID)
    {
        return searchContainer(containerCriteria(quickSearch, upnpClass), sortCriteria, container, requestCount, parentObjectID);
    }

    private String containerCriteria(String title, String upnpClass)
    {
        if (StringUtils.isNotBlank(title)) {
            return "( upnp:class derivedfrom \"%s\" and dc:title contains \"%s\")".formatted(upnpClass, title);
        }
        return "( upnp:class derivedfrom \"%s\"  )".formatted(upnpClass);
    }

    /** Container search with a ready made criteria string. Returns the server's total match count. */
    private int searchContainer(String searchCriteria, String sortCriteria, List<ContainerDto> container, long requestCount, String parentObjectID)
    {
        SearchOutput out = search(searchCriteria, sortCriteria, requestCount, parentObjectID);

        DIDLContent didl;
        try
        {
            didl = didlContent.generateDidlContent(out.Result);
            if (didl != null) 
            {
                addContainerObjects(container, didl);
            }
        }
        catch (Exception e)
        {
            log.warn("search error", e);
        }
        return out.TotalMatches.intValue();
    }

    private void searchAndAddMusicItems(String quickSearch, String sortCriteria, SearchResultDto container, Long requestCount, String parentObjectID)
    {
        DIDLContent didl;
        try
        {
            SearchOutput out = search(songCriteria(quickSearch), sortCriteria, requestCount, parentObjectID);
            container.musicItemsTotal = out.TotalMatches.intValue();
            didl = didlContent.generateDidlContent(out.Result);
            if (didl != null) 
            {
                addItemObjects(container.musicItems, didl);
            }
        }
        catch (Exception e)
        {
            log.warn("search error", e);
        }
    }

    private String songCriteria(String title)
    {
        return "( upnp:class = \"%s\" and dc:title contains \"%s\")".formatted(MusicTrack.CLASS.getValue(), title);
    }

    private SearchOutput search(String criteria, String sortCriteria, long count, String parentObjectID)
    {
        SearchInput input = new SearchInput();
        input.ContainerID = getContainerId(parentObjectID);
        input.SearchCriteria = criteria;
        input.StartingIndex = 0L;
        input.Filter = "*";
        input.RequestedCount = count;
        input.SortCriteria = sortCriteria;
        return contentDirectoryService.search(input);
    }

    /** Searches by a literal title and surfaces server errors to the MCP caller. */
    public SearchResultDto searchMusicByTitle(String title, boolean album, long count)
    {
        SearchResultDto result = initEmptySearchResultContainer();
        String escaped = title.replace("\"", "\"\"");
        String criteria = album ? containerCriteria(escaped, ALBUM_CLASS) : songCriteria(escaped);
        SearchOutput output = search(criteria, "", count, null);
        if (Long.valueOf(0).equals(output.NumberReturned) && StringUtils.isBlank(output.Result))
        {
            return result;
        }
        DIDLContent didl;
        try
        {
            didl = didlContent.generateDidlContent(output.Result);
        }
        catch (Exception e)
        {
            throw new IllegalStateException("The media server returned an invalid music search result.", e);
        }
        if (didl == null)
        {
            throw new IllegalStateException("The media server returned an invalid music search result.");
        }
        if (album)
        {
            addContainerObjects(result.albumItems, didl);
            result.albumItemsTotal = output.TotalMatches == null ? result.albumItems.size() : output.TotalMatches.intValue();
        }
        else
        {
            addItemObjects(result.musicItems, didl);
            result.musicItemsTotal = output.TotalMatches == null ? result.musicItems.size() : output.TotalMatches.intValue();
        }
        return result;
    }

	private String getContainerId(String parentObjectID) {
		if (StringUtils.isAllBlank(parentObjectID)) {
			return "0";
		}
		return parentObjectID;
	}

    private SearchResultDto initEmptySearchResultContainer()
    {
        SearchResultDto dto = new SearchResultDto();
        dto.albumItems = new ArrayList<ContainerDto>();
        dto.artistItems = new ArrayList<ContainerDto>();
        dto.musicItems = new ArrayList<>();
        dto.radioItems = List.of();
        dto.playlistItems = new ArrayList<>();
        dto.albumItemsTotal = 0;
        dto.artistItemsTotal = 0;
        dto.musicItemsTotal = 0;
        dto.radioItemsTotal = 0;
        dto.playlistItemsTotal = 0;
        return dto;
    }

    private void addContainerObjects(List<ContainerDto> container, DIDLContent didl)
    {
        for (Container didlObject : didl.getContainers())
        {
            ContainerDto containerDto = mediaServerDevice.getDtoBuilder().buildContainerDto(didlObject);
            containerDto.mediaServerUDN = mediaServerDevice.getUdnAsString();
            container.add(containerDto);
        }
    }

    private void addItemObjects(List<ItemDto> result, DIDLContent didl)
    {
        for (Item item : didl.getItems())
        {
            ItemDto itemDto = mediaServerDevice.getDtoBuilder().buildItemDto(item, mediaServerDevice.getUdnAsString());
            result.add(itemDto);
        }
    }

    //
    // search all from one type
    //

    public SearchResultDto searchAllItems(SearchRequestDto searchRequest)
    {
        SearchResultDto container = initEmptySearchResultContainer();

        searchAndAddMusicItems(searchRequest.searchRequest, searchRequest.sortCriteria, container, adjustRequestCount(searchRequest.requestCount), searchRequest.parentObjectID);

        return container;
    }

    public SearchResultDto searchAllRadio(SearchRequestDto request)
    {
        SearchResultDto result = initEmptySearchResultContainer();
        if (!contentDirectoryService.hasAction("Search"))
        {
            return result;
        }

        List<ItemDto> matches = findRadioBroadcasts(request.searchRequest, getContainerId(request.parentObjectID));
        int start = (int) Math.clamp(request.startElement == null ? 0L : request.startElement, 0, matches.size());
        int count = (int) Math.min(adjustRequestCount(request.requestCount), matches.size() - start);
        result.radioItems = matches.subList(start, start + count);
        result.radioItemsTotal = matches.size();
        return result;
    }

    public SearchResultDto searchAllArtists(SearchRequestDto searchRequest)
    {
        SearchResultDto container = initEmptySearchResultContainer();

        searchAndAddArtistContainer(searchRequest.searchRequest, searchRequest.sortCriteria, container, adjustRequestCount(searchRequest.requestCount), searchRequest.parentObjectID);

        return container;
    }

    public SearchResultDto searchAllAlbum(SearchRequestDto searchRequest)
    {
        SearchResultDto container = initEmptySearchResultContainer();

        searchAndAddAlbumContainer(searchRequest.searchRequest, searchRequest.sortCriteria, container, adjustRequestCount(searchRequest.requestCount), searchRequest.parentObjectID);

        return container;
    }

    public SearchResultDto searchAllPlaylist(SearchRequestDto searchRequest)
    {
        SearchResultDto container = initEmptySearchResultContainer();

        searchAndAddPlaylistContainer(searchRequest.searchRequest, searchRequest.sortCriteria, container, adjustRequestCount(searchRequest.requestCount), searchRequest.parentObjectID);

        return container;
    }

	public List<ContainerDto> searchPlaylistItems(SearchRequestDto searchRequest, String parentObjectID) {
		List<ContainerDto> container = new ArrayList<>();

        SearchInput searchInput = new SearchInput();
        searchInput.ContainerID = getContainerId(parentObjectID);
        searchInput.SearchCriteria = String.format("( upnp:class derivedfrom \"%s\" and dc:title contains \"%s\")", "object.container.storageFolder", searchRequest.searchRequest);
        searchInput.StartingIndex = 0L;
        searchInput.Filter = "*";
        searchInput.RequestedCount = searchRequest.requestCount;
        searchInput.SortCriteria = searchRequest.sortCriteria;

        SearchOutput out = contentDirectoryService.search(searchInput);

        DIDLContent didl;
        try
        {
            didl = didlContent.generateDidlContent(out.Result);
            if (didl != null) 
            {
                addContainerObjects(container, didl);
            }
        }
        catch (Exception e)
        {
            log.warn("search error", e);
        }
        return container;
	}

}
