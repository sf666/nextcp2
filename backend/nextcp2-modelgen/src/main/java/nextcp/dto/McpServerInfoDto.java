package nextcp.dto;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ATTENTION: DO NOT MODIFY THIS CLASS. CLASS IS GENERATED AND WILL BE OVERWRITTEN
 *
 * Template: javadataclass.ftl
 *   
 */
public class McpServerInfoDto
{

    public boolean enabled;
    public String endpoint;
    public String resourceUrl;
    public String issuer;

    public McpServerInfoDto()
    {
    }

    public McpServerInfoDto(boolean enabled, String endpoint, String resourceUrl, String issuer)
    {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.resourceUrl = resourceUrl;
        this.issuer = issuer;
    }
    
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("McpServerInfoDto [");
        sb.append("enabled=").append(this.enabled).append(", ");
        sb.append("endpoint=").append(this.endpoint).append(", ");
        sb.append("resourceUrl=").append(this.resourceUrl).append(", ");
        sb.append("issuer=").append(this.issuer).append(", ");
        sb.append("]");
        return sb.toString();
    }

}