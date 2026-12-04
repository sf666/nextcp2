package nextcp.domainmodel.device.services;

import java.util.List;

import nextcp.dto.ItemDto;

public interface IRadioService
{

    List<ItemDto> getRadioStations();

    void play(ItemDto radioStation);

    /**
     * Plays an arbitrary stream URL (not a renderer preset) via the Radio service, using
     * SetChannel(Uri, Metadata) so the renderer shows the supplied DIDL metadata and consumes any
     * ICY in-band metadata of the stream.
     * @return whether a playback command was accepted
     */
    boolean playStream(String uri, String metadata);

    void pause();

    void stop();
}
