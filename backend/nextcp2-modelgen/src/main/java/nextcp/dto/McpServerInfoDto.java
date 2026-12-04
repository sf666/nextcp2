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
    public boolean oauthActive;
    public boolean oauthRestartRequired;
    public String oauthIssuer;
    public String oauthResource;
    public String oauthCallback;
    public String oauthUsername;
    public boolean oauthCredentialsConfigured;

    public McpServerInfoDto()
    {
    }

    public McpServerInfoDto(boolean enabled, String endpoint, boolean oauthActive, boolean oauthRestartRequired, String oauthIssuer, String oauthResource, String oauthCallback, String oauthUsername, boolean oauthCredentialsConfigured)
    {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.oauthActive = oauthActive;
        this.oauthRestartRequired = oauthRestartRequired;
        this.oauthIssuer = oauthIssuer;
        this.oauthResource = oauthResource;
        this.oauthCallback = oauthCallback;
        this.oauthUsername = oauthUsername;
        this.oauthCredentialsConfigured = oauthCredentialsConfigured;
    }
    
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("McpServerInfoDto [");
        sb.append("enabled=").append(this.enabled).append(", ");
        sb.append("endpoint=").append(this.endpoint).append(", ");
        sb.append("oauthActive=").append(this.oauthActive).append(", ");
        sb.append("oauthRestartRequired=").append(this.oauthRestartRequired).append(", ");
        sb.append("oauthIssuer=").append(this.oauthIssuer).append(", ");
        sb.append("oauthResource=").append(this.oauthResource).append(", ");
        sb.append("oauthCallback=").append(this.oauthCallback).append(", ");
        sb.append("oauthUsername=").append(this.oauthUsername).append(", ");
        sb.append("oauthCredentialsConfigured=").append(this.oauthCredentialsConfigured).append(", ");
        sb.append("]");
        return sb.toString();
    }

}