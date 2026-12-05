package nextcp.upnp.device.mediarenderer.playlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import nextcp.dto.ContainerItemDto;
import nextcp.dto.ItemDto;
import nextcp.rest.DtoBuilder;
import nextcp.rest.RestTransportService;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.device.mediarenderer.avtransport.AvTransportState;
import nextcp.upnp.device.mediarenderer.avtransport.Upnp_AVTransportBridge;
import nextcp.upnp.modelGen.schemasupnporg.aVTransport1.AVTransportService;
import nextcp.upnp.modelGen.schemasupnporg.aVTransport1.actions.StopInput;

class CpPlaylistServiceTest {

	private final MediaRendererDevice renderer = mock(MediaRendererDevice.class);
	private final Upnp_AVTransportBridge transport = mock(Upnp_AVTransportBridge.class);
	private final DtoBuilder builder = mock(DtoBuilder.class);
	private final List<String> starts = new ArrayList<>();
	private final ItemDto first = track(1);
	private final ItemDto second = track(2);
	private final ItemDto third = track(3);
	private final ItemDto fourth = track(4);
	private final ItemDto outside = track(5);

	private CpPlaylistService playlist;
	private String uri;
	private String nextUri;
	private String transportState;

	@BeforeEach
	void setUp() {
		when(renderer.getUdnAsString()).thenReturn("renderer");
		when(renderer.getFriendlyName()).thenReturn("AVTransport test renderer");
		when(renderer.getAvTransportBridge()).thenReturn(transport);
		when(renderer.getTransportServiceBridge()).thenReturn(transport);
		when(renderer.getDtoBuilder()).thenReturn(builder);
		when(renderer.getEventPublisher()).thenReturn(mock(ApplicationEventPublisher.class));
		when(transport.readTransportState()).thenAnswer(call -> transportState);
		when(transport.readCurrentUri()).thenAnswer(call -> uri);
		doAnswer(call -> {
			uri = call.getArgument(0);
			return null;
		}).when(transport).setUrl(anyString(), anyString());
		doAnswer(call -> {
			transportState = "PLAYING";
			starts.add(uri);
			return null;
		}).when(transport).play();
		doAnswer(call -> {
			nextUri = call.getArgument(0);
			return null;
		}).when(transport).setNextUrl(anyString(), anyString());

		playlist = new CpPlaylistService(renderer);
		when(renderer.getPlaylist()).thenReturn(playlist);
		doCallRealMethod().when(renderer).playTrack(any());
	}

	@Test
	void clickingAnAlbumTrackViaRestConsumesOnlyThatTrackInShuffle() throws Exception {
		startAlbum(true);
		String originallyPlaying = uri;
		ItemDto selected = List.of(first, second, third, fourth).stream()
			.filter(track -> !track.streamingURL.equals(originallyPlaying)).findFirst().orElseThrow();

		selectViaRest(selected);
		assertEquals(selected.streamingURL, uri);
		assertEquals(Long.valueOf(selected.objectID), playlist.getState().Id);
		// A delayed STOPPED event for the replaced track must not advance playback.
		sendEvent("STOPPED", originallyPlaying);
		assertEquals(2, starts.size());

		for (int i = 0; i < 3; i++) {
			finishTrack();
		}

		assertEquals(4, starts.size());
		assertEquals(4, starts.stream().distinct().count());
		assertEquals(4, playlist.getPlaylistItems().size());
		assertFalse(playlist.isPlaylistPlaying());
	}

	@Test
	void playsAnOutsideTrackThenReturnsToThePreparedQueueEntry() throws Exception {
		when(transport.supportsNextUrl()).thenReturn(true);
		startAlbum(false);
		assertEquals(second.streamingURL, nextUri);

		selectViaRest(outside);
		assertEquals(outside.streamingURL, uri);
		assertEquals(second.streamingURL, nextUri);
		assertEquals(4, playlist.getPlaylistItems().size());
		assertEquals(0L, playlist.getState().Id);

		// The device advances on its own. The watchdog must work even without a URI event.
		uri = nextUri;
		playlist.refreshPlayback();
		assertEquals(2L, playlist.getState().Id);
		assertEquals(third.streamingURL, nextUri);
		assertIterableEquals(List.of(first.streamingURL, outside.streamingURL), starts);
	}

	@Test
	void aRendererStartingItsPreparedTrackDuringAStopReadDoesNotRestartIt() {
		when(transport.supportsNextUrl()).thenReturn(true);
		startAlbum(false);
		playlist.refreshPlayback();

		uri = nextUri;
		when(transport.readTransportState()).thenReturn("STOPPED", "PLAYING");
		sendEvent("STOPPED", first.streamingURL);
		playlist.refreshPlayback();

		assertEquals(2L, playlist.getState().Id);
		assertIterableEquals(List.of(first.streamingURL), starts);
	}

	@Test
	void selectingAnAlreadyPlayedTrackDoesNotRewindTheRemainingQueue() {
		startAlbum(false);
		finishTrack();
		assertEquals(second.streamingURL, uri);

		playlist.playResource(first.streamingURL, first.currentTrackMetadata);
		finishTrack();

		assertIterableEquals(List.of(first.streamingURL, second.streamingURL, first.streamingURL, third.streamingURL), starts);
	}

	@Test
	void recognizesAPlaylistReferenceToTheSameTrack() throws Exception {
		second.refId = "20";
		ItemDto selected = track(20);
		when(builder.extractXmlAsMusicItem(selected.currentTrackMetadata)).thenReturn(selected);
		startAlbum(false);

		selectViaRest(selected);
		assertEquals(second.streamingURL, uri);
		finishTrack();
		assertEquals(third.streamingURL, uri);
	}

	@Test
	void aFailedSelectionStaysPendingAndMissingNextUriFallsBackToStop() {
		when(transport.supportsNextUrl()).thenReturn(true);
		doThrow(new GenActionException(5002, "Next URI rejected")).when(transport).setNextUrl(anyString(), anyString());
		startAlbum(false);
		doThrow(new GenActionException(5002, "URI rejected")).doNothing()
			.when(transport).setUrl(second.streamingURL, second.currentTrackMetadata);

		assertThrows(GenActionException.class, () -> playlist.playResource(second.streamingURL, second.currentTrackMetadata));
		finishTrack();
		assertEquals(2L, playlist.getState().Id);
	}

	@Test
	void pauseAndTransitionEventsDoNotConsumeTheNextTrack() {
		startAlbum(false);
		transportState = "TRANSITIONING";
		sendEvent("TRANSITIONING", uri);
		transportState = "PAUSED_PLAYBACK";
		sendEvent("PAUSED_PLAYBACK", uri);
		assertEquals("Paused", playlist.getState().TransportState);
		assertEquals(1, starts.size());

		playlist.play();
		finishTrack();
		assertEquals(second.streamingURL, uri);
	}

	@Test
	void aSingleTrackRepeatsEvenWhenTheRendererCannotSignalIdenticalNextUris() {
		when(transport.supportsNextUrl()).thenReturn(true);
		playlist.setRepeat(true);
		var album = new ContainerItemDto();
		album.items = List.of(first);
		playlist.insertAndPlayContainer(album);
		assertEquals("", nextUri);

		finishTrack();

		assertIterableEquals(List.of(first.streamingURL, first.streamingURL), starts);
	}

	@Test
	void stoppingAnActiveQueueSendsOneStopAction() {
		startAlbum(false);
		var service = mock(AVTransportService.class);
		var bridge = new Upnp_AVTransportBridge(service, renderer);
		when(renderer.getAvTransportBridge()).thenReturn(bridge);

		playlist.stop();

		verify(service, times(1)).stop(any(StopInput.class));
		assertFalse(playlist.isPlaylistPlaying());
	}

	private void startAlbum(boolean shuffle) {
		var album = new ContainerItemDto();
		album.items = List.of(first, second, third, fourth);
		playlist.insertAndPlayContainer(album, shuffle);
	}

	private void selectViaRest(ItemDto item) throws Exception {
		var rest = new RestTransportService() {
			@Override
			protected MediaRendererDevice getMediaRendererByUdn(String udn) {
				return renderer;
			}
		};
		MockMvcBuilders.standaloneSetup(rest).build()
			.perform(post("/TransportService/playResource").contentType(MediaType.APPLICATION_JSON).content("""
				{"mediaRendererDto":{"udn":"renderer"},"streamUrl":"%s","streamMetadata":"%s"}
				""".formatted(item.streamingURL, item.currentTrackMetadata)))
			.andExpect(status().isOk());
	}

	private void finishTrack() {
		playlist.refreshPlayback();
		transportState = "STOPPED";
		sendEvent("STOPPED", uri);
	}

	private void sendEvent(String status, String eventUri) {
		var event = new AvTransportState();
		event.TransportState = status;
		event.CurrentTrackURI = eventUri;
		playlist.processingFinished(event);
	}

	private static ItemDto track(int id) {
		var track = new ItemDto();
		track.objectID = Integer.toString(id);
		track.streamingURL = "http://media.example/" + id;
		track.currentTrackMetadata = "track-" + id;
		return track;
	}
}
