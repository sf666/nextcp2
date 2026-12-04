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

    public McpConfig()
    {
    }

    public McpConfig(String selectedRendererUdn, String selectedServerUdn)
    {
        this.selectedRendererUdn = selectedRendererUdn;
        this.selectedServerUdn = selectedServerUdn;
    }
    
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("McpConfig [");
        sb.append("selectedRendererUdn=").append(this.selectedRendererUdn).append(", ");
        sb.append("selectedServerUdn=").append(this.selectedServerUdn).append(", ");
        sb.append("]");
        return sb.toString();
    }

}