package nextcp.upnp.device.mediarenderer.ohtransport;

import org.jupnp.model.message.UpnpResponse;
import org.jupnp.model.gena.CancelReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import nextcp.dto.TransportServiceStateDto;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.modelGen.avopenhomeorg.transport1.TransportServiceEventListenerImpl;

public class OhTransportEventListener extends TransportServiceEventListenerImpl
{
    private static final Logger log = LoggerFactory.getLogger(OhTransportEventListener.class.getName());
    private MediaRendererDevice device = null;
    private boolean shouldPublishTransportServiceState = false;
    private volatile TransportServiceStateDto cachedState;

    public OhTransportEventListener(MediaRendererDevice device)
    {
    	super(device.getDevice());
        this.device = device;
    }

    @Override
    public void eventProcessed()
    {
        TransportServiceStateDto state = createState();
        var variables = getStateVariable();
        cachedState = variables.TransportState != null && variables.CanPause != null
                && variables.CanSeek != null && variables.CanRepeat != null && variables.CanShuffle != null
                && variables.CanSkipNext != null && variables.CanSkipPrevious != null
                && variables.Repeat != null && variables.Shuffle != null ? state : null;
        publishState(state);
    }

    private TransportServiceStateDto createState()
    {
        TransportServiceStateDto dto = new TransportServiceStateDto();

        dto.udn = device.getUdnAsString();
        dto.canPause = Boolean.TRUE.equals(getStateVariable().CanPause);
        dto.canRepeat = Boolean.TRUE.equals(getStateVariable().CanRepeat);
        dto.canSeek = Boolean.TRUE.equals(getStateVariable().CanSeek);
        dto.canShuffle = Boolean.TRUE.equals(getStateVariable().CanShuffle);
        dto.canSkipNext = Boolean.TRUE.equals(getStateVariable().CanSkipNext);
        dto.canSkipPrevious = Boolean.TRUE.equals(getStateVariable().CanSkipPrevious);
        dto.repeat = Boolean.valueOf(getStateVariable().Repeat);
        dto.shuffle = Boolean.TRUE.equals(getStateVariable().Shuffle);
        dto.transportState = getStateVariable().TransportState;

        return dto;
    }

    public TransportServiceStateDto getCachedState()
    {
        TransportServiceStateDto state = cachedState;
        if (state == null) return null;
        return new TransportServiceStateDto(state.udn, state.transportState, state.canSkipNext,
                state.canSkipPrevious, state.canRepeat, state.canShuffle, state.canSeek,
                state.canPause, state.repeat, state.shuffle);
    }

    private void publishState(TransportServiceStateDto dto)
    {
        if (!shouldPublishTransportServiceState) return;
        device.getEventPublisher().publishEvent(dto);
        if (log.isDebugEnabled())
        {
            log.debug(dto.toString());
        }
    }

    public boolean isShouldPublishTransportServiceState()
    {
        return shouldPublishTransportServiceState;
    }

    public void setShouldPublishTransportServiceState(boolean shouldPublishTransportServiceState)
    {
        this.shouldPublishTransportServiceState = shouldPublishTransportServiceState;
    }

    @Override
    public void failed(UpnpResponse responseStatus) {
        cachedState = null;
        super.failed(responseStatus);
    }

    @Override
    public void ended(CancelReason reason, UpnpResponse responseStatus) {
        cachedState = null;
        super.ended(reason, responseStatus);
    }

    @Override
    public void eventsMissed(int numberOfMissedEvents) {
        cachedState = null;
        super.eventsMissed(numberOfMissedEvents);
    }
}
