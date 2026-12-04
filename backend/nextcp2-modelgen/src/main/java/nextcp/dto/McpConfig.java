package nextcp.dto;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ATTENTION: DO NOT MODIFY THIS CLASS. CLASS IS GENERATED AND WILL BE OVERWRITTEN
 *
 * Template: javadataclass.ftl
 *   
 */
public class McpConfig
{

    @nextcp.handcoded.Nullable
    public String selectedRendererUdn;
    @nextcp.handcoded.Nullable
    public String selectedServerUdn;
    @nextcp.handcoded.Nullable
    public String oauthIssuer;
    @nextcp.handcoded.Nullable
    public String oauthResource;
    @nextcp.handcoded.Nullable
    public String oauthCallback;

    public McpConfig()
    {
    }

    public McpConfig(String selectedRendererUdn, String selectedServerUdn, String oauthIssuer, String oauthResource, String oauthCallback)
    {
        this.selectedRendererUdn = selectedRendererUdn;
        this.selectedServerUdn = selectedServerUdn;
        this.oauthIssuer = oauthIssuer;
        this.oauthResource = oauthResource;
        this.oauthCallback = oauthCallback;
    }
    
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("McpConfig [");
        sb.append("selectedRendererUdn=").append(this.selectedRendererUdn).append(", ");
        sb.append("selectedServerUdn=").append(this.selectedServerUdn).append(", ");
        sb.append("oauthIssuer=").append(this.oauthIssuer).append(", ");
        sb.append("oauthResource=").append(this.oauthResource).append(", ");
        sb.append("oauthCallback=").append(this.oauthCallback).append(", ");
        sb.append("]");
        return sb.toString();
    }

}