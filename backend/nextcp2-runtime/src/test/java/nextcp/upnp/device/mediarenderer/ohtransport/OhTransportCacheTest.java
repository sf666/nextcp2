package nextcp.upnp.device.mediarenderer.ohtransport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.DeviceDetails;
import nextcp.dto.TransportServiceStateDto;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.modelGen.avopenhomeorg.transport1.TransportService;

class OhTransportCacheTest {
    @Test
    void eventStateAnswersRepeatedRequestsWithoutActionsAndUpdatesIncrementally() {
        MediaRendererDevice device = mock(MediaRendererDevice.class);
        when(device.getUdnAsString()).thenReturn("renderer");
        TransportService service = mock(TransportService.class);
        OhTransportEventListener listener = new OhTransportEventListener(device);
        OhTransportBridge bridge = new OhTransportBridge(device, service, listener, null);
        listener.canPauseChange(true);
        listener.canSeekChange(false);
        listener.canRepeatChange(false);
        listener.canShuffleChange(false);
        listener.canSkipNextChange(false);
        listener.canSkipPreviousChange(false);
        listener.repeatChange("false");
        listener.shuffleChange(false);
        listener.transportStateChange("Playing");
        listener.canPauseChange(true);
        listener.eventProcessed();
        TransportServiceStateDto first = bridge.getCurrentTransportServiceState();
        assertEquals("Playing", first.transportState);
        assertTrue(first.canPause);
        first.canPause = false;
        assertTrue(bridge.getCurrentTransportServiceState().canPause);
        listener.transportStateChange("Paused");
        listener.eventProcessed();
        assertEquals("Paused", bridge.getCurrentTransportServiceState().transportState);
        verifyNoInteractions(service);
    }

    @Test
    void failedSubscriptionInvalidatesCachedState() {
        MediaRendererDevice device = mock(MediaRendererDevice.class);
        RemoteDevice remote = mock(RemoteDevice.class);
        DeviceDetails details = mock(DeviceDetails.class);
        when(device.getDevice()).thenReturn(remote);
        when(remote.getDetails()).thenReturn(details);
        when(details.getFriendlyName()).thenReturn("renderer");
        OhTransportEventListener listener = new OhTransportEventListener(device);
        listener.canPauseChange(true);
        listener.canSeekChange(false);
        listener.canRepeatChange(false);
        listener.canShuffleChange(false);
        listener.canSkipNextChange(false);
        listener.canSkipPreviousChange(false);
        listener.repeatChange("false");
        listener.shuffleChange(false);
        listener.transportStateChange("Playing");
        listener.eventProcessed();
        assertNotNull(listener.getCachedState());
        listener.failed(null);
        assertNull(listener.getCachedState());
    }
}
