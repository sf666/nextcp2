package nextcp.upnp.device.mediarenderer.playlist;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import nextcp.domainmodel.device.services.IPlaylistService;
import nextcp.dto.ContainerItemDto;
import nextcp.dto.ItemDto;
import nextcp.dto.PlaylistState;
import nextcp.dto.RendererPlaylist;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.mediarenderer.MediaRendererDevice;
import nextcp.upnp.device.mediarenderer.avtransport.AvTransportState;
import nextcp.upnp.device.mediarenderer.avtransport.BaseAvTransportChangeEventImpl;
import nextcp.upnp.device.mediarenderer.avtransport.Upnp_AVTransportBridge;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.actions.InsertInput;

/**
 * Manages the queue for renderers that only provide AVTransport.
 */
public class CpPlaylistService extends BaseAvTransportChangeEventImpl implements IPlaylistService {

	private enum TransportState {
		Stopped, Playing, Paused
	}

	private static final Logger log = LoggerFactory.getLogger(CpPlaylistService.class);
	private static final long MAX_TRACKS = 16384L;
	private static final long START_GRACE_NANOS = TimeUnit.SECONDS.toNanos(2);

	private final MediaRendererDevice device;
	private final List<ItemDto> playlistItems = new ArrayList<>();
	private final List<ItemDto> playbackOrder = new ArrayList<>();

	// The prefix before nextIndex is consumed in this cycle. A manual selection can
	// change the current track without moving this boundary past any other entry.
	private int nextIndex;
	private ItemDto currentTrack;
	private ItemDto preparedNext;
	private long lastStart;
	private boolean playbackObserved;
	private boolean repeat;
	private boolean shuffle;
	private TransportState transportState = TransportState.Stopped;

	public CpPlaylistService(MediaRendererDevice device) {
		this.device = device;
		log.info("Starting internal playlist for {}", device.getFriendlyName());
	}

	public synchronized boolean isPlaylistPlaying() {
		return transportState == TransportState.Playing;
	}

	private boolean isActive() {
		return transportState != TransportState.Stopped;
	}

	private Upnp_AVTransportBridge transport() {
		return device.getAvTransportBridge();
	}

	@Override
	public synchronized void processingFinished(AvTransportState state) {
		if (!isActive()) {
			return;
		}

		// A manual URI change can emit delayed events for the previous track. Use
		// events as a prompt to read the renderer rather than as commands to advance.
		String uri = StringUtils.defaultIfBlank(state.CurrentTrackURI, state.AVTransportURI);
		if (isStopped(state.TransportState)
			|| "PAUSED_PLAYBACK".equalsIgnoreCase(state.TransportState)
			|| !playbackObserved || !currentTrack.streamingURL.equals(uri)
			|| !isPlaylistPlaying()) {
			refreshPlayback();
		}
	}

	/** Also called by the renderer watchdog when a subscription misses a track change or stop. */
	public synchronized void refreshPlayback() {
		if (!isActive()) {
			return;
		}
		try {
			String status = transport().readTransportState();
			boolean stopped = isStopped(status);
			if (!"PLAYING".equalsIgnoreCase(status) && !"PAUSED_PLAYBACK".equalsIgnoreCase(status)
				&& !stopped) {
				return;
			}

			String uri = transport().readCurrentUri();
			if (stopped) {
				boolean expectedUri = isUnreportedUri(uri) || currentTrack.streamingURL.equals(uri)
					|| preparedNext != null && preparedNext.streamingURL.equals(uri);
				if (isPlaylistPlaying() && expectedUri && (playbackObserved || startGraceElapsed())
					&& (preparedNext == null || isStopped(transport().readTransportState()))) {
					advance();
				}
				return;
			}

			TransportState state = "PAUSED_PLAYBACK".equalsIgnoreCase(status) ? TransportState.Paused : TransportState.Playing;
			if (preparedNext != null && preparedNext.streamingURL.equals(uri)) {
				selectNext(preparedNext);
				playbackObserved = true;
				setTransportState(state);
				prepareNext();
			} else if (currentTrack.streamingURL.equals(uri) || isUnreportedUri(uri)) {
				playbackObserved = true;
				if (state != transportState) {
					setTransportState(state);
				}
			} else if (playbackObserved || startGraceElapsed()) {
				log.debug("{} switched to a URI outside the queue", device.getFriendlyName());
				preparedNext = null;
				currentTrack = null;
				setTransportState(TransportState.Stopped);
			}
		} catch (GenActionException e) {
			log.debug("{}: could not update queue playback", device.getFriendlyName(), e);
		}
	}

	private boolean startGraceElapsed() {
		return System.nanoTime() - lastStart >= START_GRACE_NANOS;
	}

	private static boolean isStopped(String status) {
		return "STOPPED".equalsIgnoreCase(status) || "NO_MEDIA_PRESENT".equalsIgnoreCase(status);
	}

	private static boolean isUnreportedUri(String uri) {
		return StringUtils.isBlank(uri) || "NOT_IMPLEMENTED".equalsIgnoreCase(uri);
	}

	private ItemDto peekNext() {
		if (nextIndex < playbackOrder.size()) {
			return playbackOrder.get(nextIndex);
		}
		return repeat && !playbackOrder.isEmpty() ? playbackOrder.getFirst() : null;
	}

	private void consume(ItemDto song) {
		int offset = playbackOrder.subList(nextIndex, playbackOrder.size()).indexOf(song);
		if (offset == 0) {
			nextIndex++;
		} else if (offset > 0) {
			playbackOrder.remove(nextIndex + offset);
			playbackOrder.add(nextIndex++, song);
		}
	}

	private void selectNext(ItemDto song) {
		if (nextIndex == playbackOrder.size()) {
			nextIndex = 0;
		}
		consume(song);
		currentTrack = song;
	}

	private void advance() {
		ItemDto next = peekNext();
		if (next == null) {
			cancelPlayback();
			return;
		}
		startNext(next);
	}

	private void startNext(ItemDto song) {
		startOnRenderer(song);
		selectNext(song);
		setTransportState(TransportState.Playing);
		prepareNext();
	}

	private void startOnRenderer(ItemDto song) {
		transport().setUrl(song.streamingURL, song.currentTrackMetadata);
		transport().play();
		lastStart = System.nanoTime();
		playbackObserved = false;
	}

	private void startSelected(ItemDto song) {
		startOnRenderer(song);
		consume(song);
		currentTrack = song;
		setTransportState(TransportState.Playing);
		prepareNext();
	}

	private void prepareNext() {
		ItemDto next = peekNext();
		// An equal URI cannot signal a track change. Start it explicitly after STOPPED.
		if (next != null && next.streamingURL.equals(currentTrack.streamingURL)) {
			next = null;
		}
		programNext(next);
	}

	private void programNext(ItemDto next) {
		if (!transport().supportsNextUrl()) {
			preparedNext = null;
			return;
		}
		try {
			if (next != null) {
				transport().setNextUrl(next.streamingURL, next.currentTrackMetadata);
			} else {
				transport().setNextUrl("", "");
			}
			preparedNext = next;
		} catch (GenActionException e) {
			preparedNext = null;
			log.debug("{}: could not prepare the next URI, will advance when stopped", device.getFriendlyName(), e);
		}
	}

	/** Plays a library selection while preserving the remaining queue if it is active. */
	public synchronized void playResource(String uri, String metadata) {
		if (!isActive()) {
			playStandalone(uri, metadata);
			return;
		}

		ItemDto song = findByUri(uri);
		if (song == null) {
			ItemDto selected = itemFor(uri, metadata);
			song = findMatchingEntry(item -> sameReferencedTrack(item, selected));
			if (song == null) {
				song = selected;
			}
		}
		startSelected(song);
	}

	/** Starts a separate source such as radio without advancing the library queue. */
	public synchronized void playStandalone(String uri, String metadata) {
		transport().setUrl(uri, metadata);
		cancelPlayback();
		transport().play();
	}

	private ItemDto findByUri(String uri) {
		return findMatchingEntry(item -> item.streamingURL.equals(uri));
	}

	private ItemDto findMatchingEntry(Predicate<ItemDto> matches) {
		for (int i = nextIndex; i < playbackOrder.size(); i++) {
			ItemDto item = playbackOrder.get(i);
			if (matches.test(item)) {
				return item;
			}
		}
		return playlistItems.stream().filter(matches).findFirst().orElse(null);
	}

	private static boolean sameReferencedTrack(ItemDto queued, ItemDto selected) {
		String queuedId = StringUtils.defaultIfBlank(queued.refId, queued.objectID);
		String selectedId = StringUtils.defaultIfBlank(selected.refId, selected.objectID);
		if (StringUtils.isBlank(queuedId) || !queuedId.equals(selectedId)) {
			return false;
		}
		try {
			URI queuedUri = URI.create(queued.streamingURL);
			URI selectedUri = URI.create(selected.streamingURL);
			return queuedUri.getAuthority() != null && queuedUri.getAuthority().equalsIgnoreCase(selectedUri.getAuthority())
				&& StringUtils.equalsIgnoreCase(queuedUri.getScheme(), selectedUri.getScheme());
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	private ItemDto itemFor(String uri, String metadata) {
		ItemDto item = device.getDtoBuilder().extractXmlAsMusicItem(metadata);
		if (item == null) {
			item = new ItemDto();
		}
		item.streamingURL = uri;
		item.currentTrackMetadata = metadata;
		return item;
	}

	@Override
	public synchronized void play() {
		if (isActive()) {
			transport().play();
			lastStart = System.nanoTime();
			playbackObserved = false;
			setTransportState(TransportState.Playing);
		} else if (nextIndex == playbackOrder.size() && !playbackOrder.isEmpty()) {
			startNext(playbackOrder.getFirst());
		} else {
			advance();
		}
	}

	@Override
	public synchronized void next() {
		if (peekNext() == null) {
			if (isActive()) {
				stop();
			}
		} else {
			advance();
		}
	}

	public synchronized boolean skipWhileActive() {
		if (!isActive()) {
			return false;
		}
		next();
		return true;
	}

	@Override
	public synchronized void pause() {
		transport().pause();
		if (isActive()) {
			setTransportState(TransportState.Paused);
		}
	}

	@Override
	public synchronized void stop() {
		transport().stopRenderer();
		cancelPlayback();
	}

	private void cancelPlayback() {
		if (isActive()) {
			currentTrack = null;
			setTransportState(TransportState.Stopped);
		}
		if (preparedNext != null) {
			programNext(null);
		}
	}

	@Override
	public synchronized void deleteAll() {
		cancelPlayback();
		playlistItems.clear();
		playbackOrder.clear();
		nextIndex = 0;
		publishItems();
	}

	@Override
	public synchronized void deleteId(long id) {
		ItemDto item = findById(id);
		if (item == null) {
			return;
		}
		playlistItems.remove(item);
		int index = playbackOrder.indexOf(item);
		playbackOrder.remove(index);
		if (index < nextIndex) {
			nextIndex--;
		}
		if (isActive()) {
			prepareNext();
		}
		publishItems();
		publishState();
	}

	private ItemDto findById(long id) {
		String objectId = Long.toString(id);
		return playlistItems.stream().filter(item -> objectId.equals(item.objectID)).findFirst().orElse(null);
	}

	@Override
	public synchronized void seekId(long id) {
		ItemDto song = findById(id);
		if (song != null) {
			startSelected(song);
		}
	}

	@Override
	public synchronized boolean seekId(String streamUrl) {
		ItemDto song = findByUri(streamUrl);
		if (song == null) {
			return false;
		}
		startSelected(song);
		return true;
	}

	@Override
	public synchronized void insertAndPlayContainer(ContainerItemDto items) {
		insertAndPlayContainer(items, null);
	}

	public synchronized void insertAndPlayContainer(ContainerItemDto items, Boolean shuffleMode) {
		List<ItemDto> songs = new ArrayList<>();
		for (ItemDto song : items.items) {
			if (isPlayable(song)) {
				songs.add(song);
			}
		}
		if (songs.isEmpty()) {
			return;
		}

		boolean useShuffle = shuffleMode == null ? shuffle : shuffleMode;
		List<ItemDto> order = new ArrayList<>(songs);
		if (useShuffle) {
			Collections.shuffle(order);
		}
		ItemDto first = order.getFirst();
		startOnRenderer(first);

		shuffle = useShuffle;
		playlistItems.clear();
		playlistItems.addAll(songs);
		playbackOrder.clear();
		playbackOrder.addAll(order);
		nextIndex = 0;
		consume(first);
		currentTrack = first;
		publishItems();
		setTransportState(TransportState.Playing);
		prepareNext();
	}

	@Override
	public synchronized void insertContainer(ContainerItemDto items) {
		for (ItemDto song : items.items) {
			if (isPlayable(song) && !playlistItems.contains(song)) {
				playlistItems.add(song);
				playbackOrder.add(song);
			}
		}
		refreshAfterInsert();
		publishItems();
	}

	@Override
	public synchronized long insertLast(InsertInput input) {
		ItemDto song = itemFor(input.Uri, input.Metadata);
		if (!isPlayable(song)) {
			throw new IllegalArgumentException("A queue entry requires a playback URI");
		}
		playlistItems.add(song);
		playbackOrder.add(song);
		refreshAfterInsert();
		publishItems();
		return 0;
	}

	@Override
	public synchronized void insertNext(InsertInput input) {
		ItemDto song = itemFor(input.Uri, input.Metadata);
		if (!isPlayable(song)) {
			throw new IllegalArgumentException("A queue entry requires a playback URI");
		}
		playlistItems.add(song);
		playbackOrder.add(nextIndex, song);
		if (isActive()) {
			prepareNext();
		}
		publishItems();
	}

	private static boolean isPlayable(ItemDto song) {
		return song != null && StringUtils.isNotBlank(song.streamingURL);
	}

	private void refreshAfterInsert() {
		if (shuffle) {
			Collections.shuffle(playbackOrder.subList(nextIndex, playbackOrder.size()));
		}
		if (isActive()) {
			prepareNext();
		}
	}

	@Override
	public synchronized void setShuffle(boolean value) {
		if (shuffle != value) {
			shuffle = value;
			if (!shuffle) {
				List<ItemDto> pending = playbackOrder.subList(nextIndex, playbackOrder.size());
				var remaining = new HashSet<>(pending);
				pending.clear();
				playlistItems.stream().filter(remaining::contains).forEach(pending::add);
			}
			refreshAfterInsert();
			publishState();
		}
	}

	@Override
	public synchronized boolean getShuffle() {
		return shuffle;
	}

	@Override
	public synchronized void setRepeat(boolean value) {
		repeat = value;
		if (isActive()) {
			prepareNext();
		}
		publishState();
	}

	@Override
	public synchronized boolean getRepeat() {
		return repeat;
	}

	@Override
	public long getTracksMax() {
		return MAX_TRACKS;
	}

	@Override
	public synchronized PlaylistState getState() {
		Long id = 0L;
		if (currentTrack != null && playlistItems.contains(currentTrack)) {
			try {
				id = Long.parseLong(currentTrack.objectID);
			} catch (NumberFormatException e) {
				// AVTransport does not assign numeric queue IDs to library items.
			}
		}
		return new PlaylistState(device.getUdnAsString(), MAX_TRACKS, shuffle, repeat, transportState.name(), "", id);
	}

	@Override
	public synchronized List<ItemDto> getPlaylistItems() {
		return List.copyOf(playlistItems);
	}

	private void setTransportState(TransportState state) {
		transportState = state;
		publishState();
	}

	private void publishState() {
		device.getEventPublisher().publishEvent(getState());
	}

	private void publishItems() {
		device.getEventPublisher().publishEvent(new PlaylistChangedEvent(
			new RendererPlaylist(device.getUdnAsString(), getPlaylistItems())));
	}

	@Override
	public void previous() {
		log.debug("Previous is not implemented for the internal playlist");
	}

	@Override
	public void seekSecondRelative(int seconds) {
		log.debug("Relative seek is not implemented for the internal playlist");
	}

	@Override
	public void seekSecondAbsolute(long seconds) {
		log.debug("Absolute seek is not implemented for the internal playlist");
	}
}
