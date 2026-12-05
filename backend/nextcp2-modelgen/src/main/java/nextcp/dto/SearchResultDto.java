package nextcp.dto;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ATTENTION: DO NOT MODIFY THIS CLASS. CLASS IS GENERATED AND WILL BE OVERWRITTEN
 *
 * Template: javadataclass.ftl
 *   
 */
public class SearchResultDto
{

    public String parentID;
    public List<ItemDto> musicItems;
    public List<ItemDto> radioItems;
    public List<ContainerDto> albumItems;
    public List<ContainerDto> artistItems;
    public List<ContainerDto> playlistItems;
    public Integer musicItemsTotal;
    public Integer radioItemsTotal;
    public Integer albumItemsTotal;
    public Integer artistItemsTotal;
    public Integer playlistItemsTotal;

    public SearchResultDto()
    {
    }

    public SearchResultDto(String parentID, List<ItemDto> musicItems, List<ItemDto> radioItems, List<ContainerDto> albumItems, List<ContainerDto> artistItems, List<ContainerDto> playlistItems, Integer musicItemsTotal, Integer radioItemsTotal, Integer albumItemsTotal, Integer artistItemsTotal, Integer playlistItemsTotal)
    {
        this.parentID = parentID;
        this.musicItems = musicItems;
        this.radioItems = radioItems;
        this.albumItems = albumItems;
        this.artistItems = artistItems;
        this.playlistItems = playlistItems;
        this.musicItemsTotal = musicItemsTotal;
        this.radioItemsTotal = radioItemsTotal;
        this.albumItemsTotal = albumItemsTotal;
        this.artistItemsTotal = artistItemsTotal;
        this.playlistItemsTotal = playlistItemsTotal;
    }
    
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("SearchResultDto [");
        sb.append("parentID=").append(this.parentID).append(", ");
        sb.append("musicItems=").append(this.musicItems).append(", ");
        sb.append("radioItems=").append(this.radioItems).append(", ");
        sb.append("albumItems=").append(this.albumItems).append(", ");
        sb.append("artistItems=").append(this.artistItems).append(", ");
        sb.append("playlistItems=").append(this.playlistItems).append(", ");
        sb.append("musicItemsTotal=").append(this.musicItemsTotal).append(", ");
        sb.append("radioItemsTotal=").append(this.radioItemsTotal).append(", ");
        sb.append("albumItemsTotal=").append(this.albumItemsTotal).append(", ");
        sb.append("artistItemsTotal=").append(this.artistItemsTotal).append(", ");
        sb.append("playlistItemsTotal=").append(this.playlistItemsTotal).append(", ");
        sb.append("]");
        return sb.toString();
    }

}