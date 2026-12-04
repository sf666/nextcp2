package nextcp.dto;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ATTENTION: DO NOT MODIFY THIS CLASS. CLASS IS GENERATED AND WILL BE OVERWRITTEN
 *
 * Template: javadataclass.ftl
 *   
 */
public class McpOAuthSettingsRequest
{

    public String oauthIssuer;
    public String oauthResource;
    public String oauthCallback;
    public String oauthUsername;
    public String currentPassword;
    public String password;
    public String clientSecret;

    public McpOAuthSettingsRequest()
    {
    }

    public McpOAuthSettingsRequest(String oauthIssuer, String oauthResource, String oauthCallback, String oauthUsername, String currentPassword, String password, String clientSecret)
    {
        this.oauthIssuer = oauthIssuer;
        this.oauthResource = oauthResource;
        this.oauthCallback = oauthCallback;
        this.oauthUsername = oauthUsername;
        this.currentPassword = currentPassword;
        this.password = password;
        this.clientSecret = clientSecret;
    }
    
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("McpOAuthSettingsRequest [");
        sb.append("oauthIssuer=").append(this.oauthIssuer).append(", ");
        sb.append("oauthResource=").append(this.oauthResource).append(", ");
        sb.append("oauthCallback=").append(this.oauthCallback).append(", ");
        sb.append("oauthUsername=").append(this.oauthUsername).append(", ");
        sb.append("currentPassword=").append(this.currentPassword).append(", ");
        sb.append("password=").append(this.password).append(", ");
        sb.append("clientSecret=").append(this.clientSecret).append(", ");
        sb.append("]");
        return sb.toString();
    }

}