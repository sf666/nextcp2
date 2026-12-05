package nextcp.upnp.device.mediaserver;

import java.io.File;
import org.jupnp.support.model.container.Container;
import org.jupnp.support.model.item.Item;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import java.util.List;
import nextcp.dto.RadioBrowserFilterRequest;
import nextcp.dto.RadioBrowserFilterValueDto;
import nextcp.dto.RadioBrowserSearchRequest;
import nextcp.dto.RadioBrowserStationDto;
import nextcp.dto.MusicAlbumIds;
import nextcp.dto.ServerDeviceConfiguration;
import nextcp.dto.ServerPlaylists;
import nextcp.dto.UpdateAlbumArtUriRequest;
import nextcp.dto.UpdateStarRatingRequest;

/**
 * Devices with extended API support
 */
public interface ExtendedApiMediaDevice
{
    // Like Services
    
    public boolean isAlbumLiked(MusicAlbumIds musicBrainzReleaseId);

    public void likeAlbum(MusicAlbumIds musicBrainzReleaseId);

    public void dislikeAlbum(MusicAlbumIds musicBrainzReleaseId);

    public void likeSong(String musicBrainzTrackId);

    public void dislikeSong(String musicBrainzTrackId);
    
    public boolean isSongLiked(String musicBrainzTrackId);
    
    public void rateSong(UpdateStarRatingRequest updateRequest);

    public void updateAlbumArtURI(UpdateAlbumArtUriRequest updateRequest);
    
    // Backup Services
    
    public void backupRatings();

    public void restoreRatings();

    // Web radio

    /**
     * Which half of an ICY stream title a station puts the artist in: "auto", "artist-first" or
     * "title-first".
     */
    public String getWebStreamIcyOrder(String objectId);

    public void setWebStreamIcyOrder(String objectId, String icyOrder);
    
    public void backupFilesStatus();

    public void restoreFilesStatus();
    
    // PlaylistServices
    
    public Container createPlaylist(String parentContainerId, String playlistName) throws Exception;
    
    public String addSongToPlaylist(String objectId, String playlistName);

    public void deleteObject(String objectId);
    
    public ServerPlaylists getServerPlaylists() throws JsonMappingException, JsonProcessingException;
    
    // Create Folder & Import Item
    
    public Container createFolder(String parentContainerId, String folderName) throws Exception;

	public Item createItem(String parentContainerId, File file) throws Exception;
	
	public String getOrCreateChildFolderId(String parentContainerId, String folderName) throws Exception;
	
	public String getOrCreateItem(String parentContainerId, File file, boolean overwrite) throws Exception;
	
	// Configuration Services
    
	public void updateExtApiConfig(ServerDeviceConfiguration serverDevice);
	
	public void setUmsAlbumDirectory(String objectId);

	public String getUmsAlbumDirectory();

	// AudioAddict playlist now-playing

	/**
	 * @return the track currently playing on the given AudioAddict curated playlist, or {@code null}
	 * when that playlist is not being streamed by this server right now.
	 */


	// radio-browser.info station picker

	/**
	 * Searches radio-browser.info for stations matching the request. All filters are optional.
	 */
	public List<RadioBrowserStationDto> searchRadioStations(RadioBrowserSearchRequest request);

	/**
	 * Values for one filter field. A genre search term is required for tags : the full tag list is
	 * far too long to offer at once.
	 */
	public List<RadioBrowserFilterValueDto> getRadioFilterValues(RadioBrowserFilterRequest request);

	/**
	 * @return the JSON payload describing the live ICY title of the given web radio, or an empty
	 * string when that stream is not being served right now.
	 */
	public String getWebStreamNowPlaying(String objectId);

	/**
	 * Adds a station to a playlist on the media server.
	 *
	 * @return the name of the station that was added
	 */
	public String addRadioStationToPlaylist(String playlistObjectId, String stationUuid, String title);
}
