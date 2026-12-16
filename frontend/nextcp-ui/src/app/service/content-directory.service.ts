import { ConfigurationService } from './configuration.service';
import { DeviceService } from './device.service';
import { ToastService } from './toast/toast.service';
import {
  PlaylistStructureChange,
  ServerPlaylistService,
} from './server-playlist.service';
import {
  auditTime,
  catchError,
  concatMap,
  map,
  mergeMap,
  Observable,
  of,
  range,
  shareReplay,
  Subject,
  take,
  takeUntil,
  toArray,
} from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { DtoGeneratorService } from './../util/dto-generator.service';
import { BrowseThrottleService } from './browse-throttle.service';
import {
  CdsUpdateService,
  ContainerChange,
  RatingChange,
} from './cds-update.service';
import { HttpService } from './http.service';
import {
  ContainerItemDto,
  BrowseRequestDto,
  ContainerDto,
  SearchRequestDto,
  SearchResultDto,
  ItemDto,
  MusicAlbumIds,
} from './dto.d';
import {
  computed,
  DestroyRef,
  inject,
  Injectable,
  signal,
} from '@angular/core';
import { isAssigned } from '../global';
import {
  carryOverArtUrls,
  deepEquals,
  mergeKeyedList,
} from '../util/list-merge';

/** One clickable step of the browse path shown in the nav bar. */
export interface BrowseCrumb {
  id: string;
  title: string;
}

/**
 * How far up the tree the breadcrumb will chase parent ids before giving up.
 * A guard against a cyclic or absurdly deep tree, not a real depth limit —
 * shares are rarely nested this far.
 */
const ANCESTOR_LOOKUP_LIMIT = 12;

// Keep the first page responsive and respect custom page sizes. With the default
// configuration UMS can serve larger background blocks without repeated browse metadata.
const DEFAULT_UMS_PAGE_SIZE = 100;
const UMS_BACKGROUND_PAGE_SIZE = 400;
const UMS_BACKGROUND_MIN_ITEMS = DEFAULT_UMS_PAGE_SIZE + 2 * UMS_BACKGROUND_PAGE_SIZE;

/**
 * Object id of the synthetic container that holds search hits. It exists only in
 * the browser, so it must never be handed back to the media server as a browse
 * target.
 */
export const SEARCH_RESULT_CONTAINER_ID = 'search_result';

/**
 * Container classes that get a section of their own. Everything else in
 * containerDto is shown as a folder.
 */
const PLAYLIST_CONTAINER_CLASS = 'object.container.playlistContainer';
const ARTIST_CONTAINER_CLASS = 'object.container.person.musicArtist';

/** What identifies a browse entry across two reads of the same listing. */
const CONTAINER_KEY = (container: ContainerDto): string => container.id;
const ITEM_KEY = (item: ItemDto): string => item.objectID;

/** The artwork URLs of an entry, i.e. the fields keepShownArt carries over. */
const CONTAINER_ART_FIELDS: (keyof ContainerDto)[] = [
  'albumartUri',
  'albumartUriMedium',
];
const ITEM_ART_FIELDS: (keyof ItemDto)[] = [
  'albumArtUrl',
  'albumArtUrlMedium',
  'albumArtUrlLarge',
];

/**
 * What the view is showing when it shows search hits instead of a folder.
 *
 * Search results are not a place in the media server's tree, so the breadcrumb
 * cannot describe them and cannot lead out of them either. This carries the one
 * thing needed for a way back — the folder that was on screen when the search
 * started — next to what the result actually is.
 */
export interface SearchContext {
  /** What the user searched for. */
  query: string;
  /** Which quick-search section the hits came from. */
  type: ShowAllType;
  /** Object id of the folder to return to. */
  returnObjectId: string;
  /** Title of that folder, empty when it was never browsed in this view. */
  returnTitle: string;
  /**
   * Folder the search was limited to, empty when it covered the whole library.
   * The header names it, so "in Elektro-Klassiker" versus "in Music Library" is
   * visible rather than something the user has to remember toggling.
   */
  scopeTitle: string;
}

/**
 * Which quick-search section a "show all" came from.
 *
 * Declared here rather than next to the search service: that service already
 * imports this one, so the reverse direction would be a circular import.
 */
export type ShowAllType = 'items' | 'radio' | 'album' | 'artists' | 'playlists';

/** Backend endpoint per search type. */
const SEARCH_URI: Record<ShowAllType, string> = {
  items: '/searchAllItems',
  radio: '/searchAllRadio',
  album: '/searchAllAlbum',
  artists: '/searchAllArtists',
  playlists: '/searchAllPlaylist',
};

/**
 * What the hits are called, for "42 albums" / "1 album". Exported because the
 * header names the result set and this is the only place the wording lives.
 */
export const SEARCH_TYPE_LABEL: Record<
  ShowAllType,
  { one: string; many: string }
> = {
  items: { one: 'track', many: 'tracks' },
  radio: { one: 'radio station', many: 'radio stations' },
  album: { one: 'album', many: 'albums' },
  artists: { one: 'artist', many: 'artists' },
  playlists: { one: 'playlist', many: 'playlists' },
};

@Injectable()
export class ContentDirectoryService {
  configService = inject(ConfigurationService);
  private httpService = inject(HttpService);
  private browseThrottle = inject(BrowseThrottleService);
  private dtoGeneratorService = inject(DtoGeneratorService);
  private deviceService = inject(DeviceService);
  private toastService = inject(ToastService);
  private serverPlaylistService = inject(ServerPlaylistService);
  private cdsUpdateService = inject(CdsUpdateService);

  baseUri = '/ContentDirectoryService';

  //
  // signals
  // ==========================================================

  public currentContainerList = signal<ContainerItemDto>(
    this.dtoGeneratorService.generateEmptyContainerItemDto(),
  );

  /**
   * Set while this view shows search hits, undefined while it shows a folder.
   * This is the *intent*, set the moment the request goes out — the view needs
   * to know not to browse long before the server answers.
   */
  public searchContext = signal<SearchContext | undefined>(undefined);

  /**
   * Whether what is actually rendered are search hits. This is the *fact*, so
   * unlike searchContext it does not flip while the previous folder is still on
   * screen — which is what anything describing the current content needs.
   */
  public isSearchResultDisplayed = computed(
    () =>
      this.currentContainerList().currentContainer?.id ===
      SEARCH_RESULT_CONTAINER_ID,
  );

  isCurrentContainerRoot = computed(() => {
    return (
      (isAssigned(this.currentContainerList().currentContainer) &&
        this.currentContainerList().currentContainer?.id === '0') ||
      this.currentContainerList().currentContainer?.parentID === '-1' ||
      this.currentContainerList().currentContainer?.id.length == 0
    );
  });

  //
  // Breadcrumb path
  // ==========================================================
  // The ancestors of the current container, root excluded (the home crumb is
  // always rendered). A browse response only ever describes the container it
  // returns plus its parent's title, so the chain is accumulated here as the
  // user navigates rather than fetched.

  public browsePath = signal<BrowseCrumb[]>([]);

  /** The immediate parent is known even while the rest of the path is loading. */
  public browseParent = computed<BrowseCrumb | undefined>(() => {
    const path = this.browsePath();
    const { currentContainer, parentFolderTitle } = this.currentContainerList();
    const parentId = currentContainer?.parentID;
    if (path.length === 0 || !parentId || parentId === '-1' || parentId === currentContainer.id) {
      return undefined;
    }

    return path.at(-2)?.id === parentId
      ? path.at(-2)
      : { id: parentId, title: parentFolderTitle ?? '' };
  });

  /**
   * The container this view treats as its top level. Each sidebar entry is its
   * own tree — Radio Networks starts at the AudioAddict node, My Albums at the
   * MyMusic node — so "root" cannot be hard-coded to object id 0. Views that
   * start elsewhere register their root via SETBROWSEROOT.
   */
  private browseRootId = '0';

  /**
   * Container whose ancestors are currently being looked up, so a second browse
   * of the same target does not start the walk again.
   */
  private ancestorLookupFor = '';

  /**
   * Bumped by every direct write to the path. An ancestor lookup carries the
   * value it started with and discards its result if it no longer matches, so a
   * slow walk can never overwrite a newer, better-informed path — most notably
   * the one SETBROWSEROOT writes once a view reports its own top level.
   */
  private pathGeneration = 0;

  /** Single point of truth for writing the path, so nothing can race it. */
  private setPath(crumbs: BrowseCrumb[], truncated: boolean): void {
    this.pathGeneration++;
    this.browsePath.set(crumbs);
    this.browsePathTruncated.set(truncated);
  }

  /**
   * True when we could not reconstruct the whole chain — after a reload, a
   * search hit or any other jump into the middle of the tree. The nav bar shows
   * an ellipsis so the path does not claim to start at the root.
   */
  public browsePathTruncated = signal<boolean>(false);

  /**
   * Declares which container is this view's top level.
   *
   * Views resolve their root asynchronously (the id behind a `$DBID$…` alias is
   * only known once the server answers), so this may arrive after the root page
   * has already been folded into the path — hence it also corrects what is
   * currently on screen instead of only affecting later browses.
   */
  public setBrowseRoot(id: string | undefined): void {
    if (!id) {
      return;
    }
    // Deliberately no early exit when the id is unchanged: a view re-announces
    // its root on every (re)load, and the path it needs to correct is a fresh
    // one each time.
    this.browseRootId = id;
    // Any ancestor walk started before we knew the root would climb past it —
    // into the media server's own tree — and report a parent this view should
    // never show. Invalidate it.
    this.ancestorLookupFor = '';

    const current = this.currentContainerList().currentContainer;
    if (!current?.id) {
      // Nothing on screen yet; still void any walk in flight.
      this.pathGeneration++;
      return;
    }

    if (current.id === id) {
      this.setPath([], false);
      return;
    }

    const at = this.browsePath().findIndex((crumb) => crumb.id === id);
    if (at >= 0) {
      this.setPath(this.browsePath().slice(at + 1), false);
      return;
    }

    // The root is neither where we are nor on the path: the path was built
    // without knowing it, so anything above the current container is suspect.
    // Start over from here and, if needed, walk again — this time the walk
    // knows where to stop.
    const parentIsRoot = !current.parentID || current.parentID === id;
    this.setPath([{ id: current.id, title: current.title }], !parentIsRoot);
    if (!parentIsRoot) {
      this.resolveAncestors(current);
    }
  }

  private isBrowseRoot(container: ContainerDto): boolean {
    return (
      container.id === this.browseRootId ||
      container.id === '0' ||
      container.parentID === '-1'
    );
  }

  /**
   * Folds a freshly browsed container into the path.
   *
   * Four cases: the root resets it, a container already on the path truncates
   * back to it (stepping out), a child of the last crumb extends it, and
   * anything else is a jump we cannot place — then we keep what the response
   * tells us (parent title + current) and mark the path truncated.
   */
  private reconcileBrowsePath(data: ContainerItemDto): void {
    const current = data?.currentContainer;
    if (!current?.id) {
      return;
    }
    // Search hits live in a synthetic container that exists only in the browser.
    // It is not a place in the tree, so it has no ancestors to show — and left
    // to the jump branch below, resolveAncestors would fire a dozen browse
    // requests building a chain above a container the server never heard of.
    // Resetting the path also bumps pathGeneration, voiding any walk in flight.
    if (current.id === SEARCH_RESULT_CONTAINER_ID) {
      this.setPath([], false);
      return;
    }
    if (this.isBrowseRoot(current)) {
      this.setPath([], false);
      return;
    }

    const path = this.browsePath();
    const known = path.findIndex((crumb) => crumb.id === current.id);
    if (known >= 0) {
      if (known < path.length - 1) {
        this.setPath(path.slice(0, known + 1), this.browsePathTruncated());
      }
      return;
    }

    const last = path[path.length - 1];
    if (last && last.id === current.parentID) {
      this.setPath(
        [...path, { id: current.id, title: current.title }],
        this.browsePathTruncated(),
      );
      return;
    }

    // A jump we cannot place — a reload, a restored deep link, or coming back to
    // a view that was rebuilt. The response carries no ancestor titles, so show
    // where we are now and fetch the chain above it.
    const parentId = current.parentID;
    const parentIsRoot =
      !parentId ||
      parentId === '0' ||
      parentId === '-1' ||
      parentId === this.browseRootId;
    this.setPath([{ id: current.id, title: current.title }], !parentIsRoot);
    if (!parentIsRoot) {
      this.resolveAncestors(current);
    }
  }

  /**
   * Walks parentID upwards and fills in the crumbs we could not derive.
   *
   * Without this the breadcrumb would show a lone "…" that opens an empty menu:
   * the path looks navigable but nothing is clickable. One request per level,
   * only after a jump, and capped so a cyclic or pathologically deep tree
   * cannot spin.
   */
  private resolveAncestors(from: ContainerDto): void {
    const anchorId = from.id;
    if (this.ancestorLookupFor === anchorId) {
      return;
    }
    this.ancestorLookupFor = anchorId;
    const generation = this.pathGeneration;

    const udn =
      from.mediaServerUDN || this.deviceService.selectedMediaServerDevice().udn;
    const chain: BrowseCrumb[] = [];
    const seen = new Set<string>([anchorId]);

    let finished = false;
    const stale = () =>
      // Someone wrote the path while we were fetching. That writer knew more
      // than we did when we started — a view declaring its own root, or the
      // user navigating on — so our result is obsolete either way.
      finished ||
      this.pathGeneration !== generation ||
      this.ancestorLookupFor !== anchorId ||
      this.currentContainerList().currentContainer?.id !== anchorId;

    const done = (truncated: boolean) => {
      if (stale()) {
        return;
      }
      finished = true;
      this.setPath([...chain, { id: from.id, title: from.title }], truncated);
    };

    const step = (parentId: string, depth: number): void => {
      if (stale()) {
        return;
      }
      if (depth >= ANCESTOR_LOOKUP_LIMIT || seen.has(parentId)) {
        done(true);
        return;
      }
      seen.add(parentId);

      this.browseContainerMeta(parentId, udn).subscribe({
        next: (data) => {
          const container = data?.currentContainer;
          if (!container?.id) {
            done(true);
            return;
          }
          chain.unshift({ id: container.id, title: container.title });
          const next = container.parentID;
          if (
            !next ||
            next === '0' ||
            next === '-1' ||
            next === this.browseRootId ||
            this.isBrowseRoot(container)
          ) {
            done(false);
            return;
          }
          step(next, depth + 1);
        },
        error: () => done(true),
      });
    };

    step(from.parentID, 0);
  }

  /**
   * Fetches just enough of a container to name it in the breadcrumb. Asks for a
   * single child so a folder with thousands of entries stays cheap; the answer
   * is never routed through UPDATECONTAINER, so it cannot disturb the view.
   */
  private browseContainerMeta(
    objectID: string,
    mediaServerUdn: string,
  ): Observable<ContainerItemDto> {
    const request = this.createBrowseRequest(objectID, '', mediaServerUdn);
    return this.browseThrottle.schedule(
      () =>
        this.httpService.post<ContainerItemDto>(this.baseUri, '/browseChildren', {
          ...request,
          start: 0,
          count: 1,
        }),
      'reading folder info',
    );
  }

  // result container split by types
  albumList_ = signal<ContainerDto[]>([]);
  containerList_ = signal<ContainerDto[]>([]);
  playlistList_ = signal<ContainerDto[]>([]);
  artistList_ = signal<ContainerDto[]>([]);

  // item treatment
  musicTracks_ = signal<ItemDto[]>([]);
  // Raw (unfiltered) non-audio items of the current browse result, accumulated across pages.
  private rawOtherItems_ = signal<ItemDto[]>([]);
  // Displayed non-audio items. Reactive: re-filters instantly when the browse result changes OR
  // the "show image items" setting is toggled - no re-browsing needed. Image items are hidden
  // unless the user enabled them (default off).
  otherItems_ = computed(() => {
    const showImages = this.configService.showImageItems();
    return this.rawOtherItems_().filter(
      (item) =>
        showImages ||
        item.objectClass?.lastIndexOf('object.item.imageItem', 0) !== 0,
    );
  });

  // notify other about content change
  browseFinished$: Subject<ContainerItemDto> = new Subject();

  /**
   * Emitted when the listing on screen is about to be browsed again in place - a
   * rating was set, a cover replaced, the media server bumped its update id. The
   * user did not navigate anywhere, so the view has to keep the position it is at;
   * it records it on this signal, before the result replaces the list.
   */
  inPlaceRefreshStarted$: Subject<void> = new Subject();

  // Whether the browse currently running replaces the listing in place.
  private inPlaceRefresh = false;

  // to which page was browsed

  private TURN_PAGE_AFTER = 60;
  private MAX_REQUEST_ITEMS = 200;
  private PAGE_REQUEST_CONCURRENCY = 4;
  private readonly UMS_BACKGROUND_CONCURRENCY = 2;
  private turn_page_id: string | undefined;
  private browseRequestAbort$ = new Subject<void>();
  private searchRequestAbort$ = new Subject<void>();

  private id = 'id_' + Math.random().toString(16).slice(2);
  private destroyRef = inject(DestroyRef);

  constructor() {
    const configService = this.configService;

    console.log('[ContentDirectoryService-' + this.id + '] : constructor call');
    // Initialize empty result object
    if (configService.applicationConfig.nextPageAfter) {
      this.TURN_PAGE_AFTER = configService.applicationConfig.nextPageAfter;
    }
    if (configService.applicationConfig.itemsPerPage) {
      this.MAX_REQUEST_ITEMS = configService.applicationConfig.itemsPerPage;
    }

    this.serverPlaylistService.playlistStructureChanged$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((change) => this.afterPlaylistStructureChanged(change));

    this.cdsUpdateService.containerContentChanged$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((change) => this.afterContainerContentChanged(change));

    // One browse for the whole burst: a tagger works through a folder and the media server reports
    // every entry in it, each one of them a reason to read the same listing again.
    this.listedEntryChanged$
      .pipe(
        auditTime(ContentDirectoryService.LISTED_ENTRY_AUDIT_MS),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe(() => {
        // A refresh that ran in the meantime has already fetched them - bustChangedArt takes every
        // entry it handled out of the map. Browsing again would cost a second pass over a listing
        // that is already up to date, and a long one loses the scroll position over it.
        if (this.changedEntries.size > 0) {
          this.refreshCurrentContainer();
        }
      });

    this.cdsUpdateService.itemRatingChanged$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((change) => this.applyRating(change));
  }

  /**
   * Writes a new rating into the listing on screen instead of browsing again.
   *
   * The rating is the only thing that changed, and both the rating filter and the sort run over the
   * arrays already loaded, so patching the entry is all they need to follow. Re-reading the whole
   * container for it replaced the list under the user and cost the scroll position - the flicker
   * this replaces. Keyed on the object id, like deleteMusicTrack.
   *
   * Every view has its own instance of this service, so most of them hold nothing that matches. The
   * arrays are therefore returned unchanged unless the entry is actually in them: an untouched
   * reference leaves the signal quiet and those views do not re-render at all.
   */
  private applyRating(change: RatingChange): void {
    if (!change?.objectID) {
      return;
    }
    const rating = change.rating as number;
    const patchItems = (items: ItemDto[]): ItemDto[] =>
      items?.some((item) => item.objectID === change.objectID)
        ? items.map((item) =>
            item.objectID === change.objectID ? { ...item, rating } : item,
          )
        : items;
    const patchContainers = (containers: ContainerDto[]): ContainerDto[] =>
      containers?.some((container) => container.id === change.objectID)
        ? containers.map((container) =>
            container.id === change.objectID
              ? { ...container, rating }
              : container,
          )
        : containers;

    this.musicTracks_.update(patchItems);
    this.rawOtherItems_.update(patchItems);
    this.albumList_.update(patchContainers);
    this.containerList_.update(patchContainers);
    this.playlistList_.update(patchContainers);
    this.artistList_.update(patchContainers);
  }

  /** An entry of the listing on screen changed; collapses a burst of them into one browse. */
  private listedEntryChanged$ = new Subject<void>();

  /** How long changed entries are collected before the listing is read again. */
  private static readonly LISTED_ENTRY_AUDIT_MS = 1000;

  /** Re-read the listing if it shows the changed object. */
  private afterContainerContentChanged({
    containerId,
    kind,
  }: ContainerChange): void {
    const current = this.currentContainerID;
    if (!current || current === SEARCH_RESULT_CONTAINER_ID) {
      return;
    }
    const isCurrent = containerId === current;
    if (!isCurrent && !this.listsEntry(containerId)) {
      return;
    }

    // A playlist's update ID also changes when stations arrive. Preserve its cover unless it was
    // explicitly edited. For other objects keep handling same-URL cover edits from external taggers.
    const isPlaylist = isCurrent
      ? this.currentContainerList().currentContainer.objectClass.startsWith(
          PLAYLIST_CONTAINER_CLASS,
        )
      : this.playlistList_().some((playlist) => playlist.id === containerId);
    const refreshArtwork = kind === 'artwork' || (kind === 'server' && !isPlaylist);
    this.changedEntries.set(
      containerId,
      refreshArtwork || this.changedEntries.get(containerId) === true,
    );
    if (isCurrent) {
      this.refreshCurrentContainer();
    } else {
      this.listedEntryChanged$.next();
    }
  }

  /**
   * Changed entries waiting for a browse. True means their artwork must be fetched even if the
   * media server still reports the same URL.
   */
  private readonly changedEntries = new Map<string, boolean>();

  /**
   * The incoming listing, with every entry that is already on screen keeping the artwork URL it was
   * drawn with.
   *
   * UMS versions its artwork URLs (".../cover.jpg?update=144320") and bumps that counter whenever it
   * touches the resource - browsing a folder is enough to make it do so for the folder and for every
   * entry in it. The picture behind the URL is the same one, but the changed URL made the entry
   * compare as changed, so mergeKeyedList handed on a new object, every <img> got a new src and the
   * browser reloaded every thumbnail on screen: the flicker about a second after entering a folder,
   * for a listing where nothing had actually changed. Whether a cover really was replaced is not
   * something the URL can say - that is announced through changedEntries, and bustChangedArt below
   * forces those reloads deliberately, which is why this runs first.
   */
  private keepShownArt(data: ContainerItemDto): void {
    if (!data) {
      return;
    }
    const shownContainer = this.currentContainerList().currentContainer;
    if (
      data.currentContainer &&
      shownContainer?.id === data.currentContainer.id
    ) {
      carryOverArtUrls(
        shownContainer,
        data.currentContainer,
        CONTAINER_ART_FIELDS,
      );
    }

    const shownContainers = new Map<string, ContainerDto>();
    for (const list of [
      this.albumList_(),
      this.containerList_(),
      this.playlistList_(),
      this.artistList_(),
    ]) {
      for (const container of list) {
        shownContainers.set(CONTAINER_KEY(container), container);
      }
    }
    for (const list of [data.albumDto, data.containerDto]) {
      for (const container of list ?? []) {
        carryOverArtUrls(
          shownContainers.get(CONTAINER_KEY(container)),
          container,
          CONTAINER_ART_FIELDS,
        );
      }
    }

    const shownItems = new Map<string, ItemDto>();
    for (const list of [this.musicTracks_(), this.rawOtherItems_()]) {
      for (const item of list) {
        shownItems.set(ITEM_KEY(item), item);
      }
    }
    for (const item of data.items ?? []) {
      carryOverArtUrls(shownItems.get(ITEM_KEY(item)), item, ITEM_ART_FIELDS);
    }
  }

  /** The incoming listing, with the art of every entry reported as changed asked for afresh. */
  private bustChangedArt(data: ContainerItemDto): void {
    if (this.changedEntries.size === 0 || !data) {
      return;
    }
    const version = Date.now();
    const bust = (url: string | undefined): string | undefined =>
      url ? url + (url.includes('?') ? '&' : '?') + 'nextcpArt=' + version : url;
    const takeArtworkChange = (id: string): boolean => {
      const refresh = this.changedEntries.get(id) === true;
      this.changedEntries.delete(id);
      return refresh;
    };
    const shown = data.currentContainer;
    if (shown && takeArtworkChange(CONTAINER_KEY(shown))) {
      shown.albumartUri = bust(shown.albumartUri) as string;
      shown.albumartUriMedium = bust(shown.albumartUriMedium);
    }
    for (const list of [data.albumDto, data.containerDto]) {
      for (const container of list ?? []) {
        if (takeArtworkChange(CONTAINER_KEY(container))) {
          container.albumartUri = bust(container.albumartUri) as string;
          container.albumartUriMedium = bust(container.albumartUriMedium);
        }
      }
    }
    for (const item of data.items ?? []) {
      if (takeArtworkChange(ITEM_KEY(item))) {
        item.albumArtUrl = bust(item.albumArtUrl) as string;
        item.albumArtUrlMedium = bust(item.albumArtUrlMedium);
        item.albumArtUrlLarge = bust(item.albumArtUrlLarge);
      }
    }
  }

  /** Whether the listing on screen shows this object - as a container of its own or as an item. */
  private listsEntry(objectId: string): boolean {
    const inContainers = (containers: ContainerDto[]): boolean =>
      containers.some((container) => CONTAINER_KEY(container) === objectId);
    return (
      inContainers(this.albumList_()) ||
      inContainers(this.containerList_()) ||
      inContainers(this.playlistList_()) ||
      inContainers(this.artistList_()) ||
      this.musicTracks_().some((item) => ITEM_KEY(item) === objectId) ||
      this.rawOtherItems_().some((item) => ITEM_KEY(item) === objectId)
    );
  }

  /**
   * Creating or deleting a playlist happens outside any browse view — from the
   * sidebar, from a song's context menu — so the list on screen still shows the
   * state of the last browse. Browse again, but only in the view that is
   * actually affected: every view has its own instance of this service, and a
   * search result panel must not have its hits replaced by a browse.
   */
  private afterPlaylistStructureChanged(change: PlaylistStructureChange): void {
    const current = this.currentContainerID;
    // Nothing shown yet, or what is shown are search hits — a container the
    // media server does not know, so it cannot be browsed again.
    if (!current || current === SEARCH_RESULT_CONTAINER_ID ||
        (change.mediaServerUdn && change.mediaServerUdn !== this.currentContainerList().currentContainer.mediaServerUDN)) {
      return;
    }

    // What is on screen is the playlist that was just deleted. Browsing it again
    // would ask the server for an object it no longer has, so step out to the
    // folder it was in — the only place left to show.
    if (change.removedObjectId === current) {
      this.browseToParent('');
      return;
    }

    // Something was removed and it was not the container on screen. Deliberately not asking whether
    // the row is still displayed: the tile drops it optimistically, so that lookup would fail
    // exactly when a refresh is needed and the screen would keep whatever it happened to have left.
    // One browse per deletion is the price for the screen always matching the server.
    if (change.removedObjectId) {
      this.refreshCurrentContainer();
      return;
    }

    // A playlist is created in the container that is on screen, so that is the only one to refresh.
    if (change.containerId === current) {
      this.refreshCurrentContainer();
    }
  }

  //
  // Container and item lists of current media folder
  // --------------------------------------------------------------------------------------------
  //

  public minimTagsList(): ContainerDto[] {
    return this.currentContainerList().minimServerSupportTags;
  }

  public browseToParent(
    sortCriteria: string,
    mediaServerUdn?: string,
  ): Observable<ContainerItemDto> {
    if (!this.isCurrentContainerRoot()) {
      return this.browseChildren(
        this.currentContainerList().currentContainer.parentID,
        sortCriteria,
        mediaServerUdn,
      );
    }
    return new Subject<ContainerItemDto>();
  }

  /**
   *
   * @param objectID
   * @param sortCriteria
   * @param mediaServerUdn
   */
  public browseChildren(
    objectID: string,
    sortCriteria: string,
    mediaServerUdn?: string,
  ): Observable<ContainerItemDto> {
    if (!mediaServerUdn) {
      if (!this.deviceService.selectedMediaServerDevice().udn) {
        this.toastService.error('select media server', 'MediaLibrary');
        return new Subject<ContainerItemDto>();
      } else {
        mediaServerUdn = this.deviceService.selectedMediaServerDevice().udn;
      }
    }
    let browseRequestDto = this.createBrowseRequest(
      objectID,
      sortCriteria,
      mediaServerUdn,
    );
    return this.browseChildrenByRequest(browseRequestDto);
  }

  /**
   * Asks the media server only for the number of children of a container.
   *
   * A count is cheap to ask for but not cheap to answer: a server has to know its children to count
   * them, which for a playlist means reading it and resolving every track. So this is called where
   * the number is actually shown, never to build a list.
   *
   * @param objectID container to count
   * @param mediaServerUdn media server to ask, defaults to the selected one
   */
  public browseChildCount(
    objectID: string,
    mediaServerUdn?: string,
  ): Observable<number> {
    if (!mediaServerUdn) {
      mediaServerUdn = this.deviceService.selectedMediaServerDevice().udn;
    }
    const browseRequestDto = this.createBrowseRequest(objectID, '', mediaServerUdn);
    return this.browseThrottle
      .schedule(
        () =>
          this.httpService.post<ContainerItemDto>(this.baseUri, '/browseChildren', {
            ...browseRequestDto,
            start: 0,
            count: 0,
          }),
        'counting entries',
      )
      .pipe(map((res) => res.totalMatches));
  }

  /**
   * Browse a container WITHOUT updating the displayed content signals.
   *
   * Use this to inspect a container (e.g. resolve the real root object id or
   * check service availability) when the result must NOT be rendered to the
   * user. The returned data is delivered only to the caller's subscription.
   *
   * @param objectID
   * @param sortCriteria
   * @param mediaServerUdn
   */
  public browseChildrenMetadataOnly(
    objectID: string,
    sortCriteria: string,
    mediaServerUdn?: string,
    count = this.MAX_REQUEST_ITEMS,
  ): Observable<ContainerItemDto> {
    if (!mediaServerUdn) {
      mediaServerUdn = this.deviceService.selectedMediaServerDevice().udn;
    }
    if (!mediaServerUdn || mediaServerUdn.length < 1) {
      console.log(this.id + ' UDN not set. Stop metadata browse.');
      return new Subject<ContainerItemDto>();
    }
    const browseRequestDto = this.createBrowseRequest(
      objectID,
      sortCriteria,
      mediaServerUdn,
    );
    return this.browseThrottle.schedule(
      () =>
        this.httpService.post<ContainerItemDto>(this.baseUri, '/browseChildren', {
          ...browseRequestDto,
          start: 0,
          count,
        }),
      'loading folder',
    );
  }

  public browseChildrenByContainer(
    containerDto: ContainerDto,
    sortCriteria?: string,
  ): Observable<ContainerItemDto> {
    return this.browseChildrenByOID(
      containerDto.id,
      containerDto.mediaServerUDN,
      sortCriteria,
    );
  }

  public browseChildrenByOID(
    oid: string,
    udn: string,
    sortCriteria?: string,
  ): Observable<ContainerItemDto> {
    if (!oid) {
      oid = '0';
    }
    let browseRequestDto = this.createBrowseRequest(oid, sortCriteria, udn);
    return this.browseChildrenByRequest(browseRequestDto);
  }

  public searchCurrentContainer(searchStr: string): Observable<ContainerItemDto> {
    // At this time, we filter the content by posting a browse request and afterwards a manual filter (backend)
    return this.browseChildrenByRequest(
      this.createBrowseRequest(
        this.currentContainerList().currentContainer.id,
        '',
        this.currentContainerList().currentContainer.mediaServerUDN,
        searchStr,
      ),
    );
  }

  /**
   * @param inPlace true when this browse re-reads the container already on screen,
   *                so the view restores its scroll offset instead of the entry it
   *                navigated from.
   */
  private browseChildrenByRequest(
    browseRequestDto: BrowseRequestDto,
    inPlace = false,
  ): Observable<ContainerItemDto> {
    if (browseRequestDto.mediaServerUDN?.length < 1) {
      console.log(this.id + ' UDN not set. Stop browsing.');
      return new Subject<ContainerItemDto>();
    }

    // Set before the request goes out: a navigation started while a refresh was
    // still running has to win, and it clears the flag by coming through here.
    this.inPlaceRefresh = inPlace;
    if (inPlace) {
      this.inPlaceRefreshStarted$.next();
    } else {
      // Another listing is being read; what was noted for this one is not in it.
      this.changedEntries.clear();
    }

    // Abort stale paging streams when a new browse request starts.
    this.browseRequestAbort$.next();
    // A real browse replaces whatever hits were shown, so there is nothing left
    // to go back from. Done here — the single funnel for every browse that
    // renders — and at request time rather than on the response, so the view
    // never sees a stale search context while a browse is already on its way.
    this.searchRequestAbort$.next();
    this.searchContext.set(undefined);
    const browseStartedAt = performance.now();
    const pageSize = this.MAX_REQUEST_ITEMS;
    const server = this.deviceService.selectedMediaServerDevice();
    const canBatchUmsBrowse = pageSize === DEFAULT_UMS_PAGE_SIZE &&
      server.udn === browseRequestDto.mediaServerUDN && server.extendedApi;
    const readPage = (start: number, count: number, label: string) =>
      this.browseThrottle.schedule(
        () => this.httpService.post<ContainerItemDto>(this.baseUri, '/browseChildren', {
          ...browseRequestDto,
          start,
          count,
        }),
        label,
      );

    // Shared, because this method both subscribes below (to render the result and drive paging)
    // and hands the same stream to its caller. Cold, every caller that subscribed sent the
    // identical request a second time.
    const firstPage$ = readPage(0, pageSize, 'loading folder')
      .pipe(shareReplay({ bufferSize: 1, refCount: false }));

    firstPage$
      .pipe(
        take(1),
        takeUntil(this.browseRequestAbort$),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (firstPage) => {
          // A refresh re-reads a listing the user is looking at. Applying it page by page would cut
          // the list down to the first page and grow it again, and everything below the fold moves
          // twice while that happens - the jump. So its pages are collected and swapped in as one
          // listing, where the entries that did not change keep their identity and their DOM.
          const collected: ContainerItemDto[] = [];
          const applyPage = (data: ContainerItemDto, first: boolean): void => {
            if (inPlace) {
              collected.push(data);
              return;
            }
            if (first) {
              this.updateContainer(data);
            } else {
              this.addContainer(data);
            }
          };
          // Nothing to hand over before the last page has arrived; a browse that is abandoned
          // half way - the user navigates on, a page fails - leaves the listing as it stands.
          const applyCollected = (): void => {
            if (inPlace && collected.length > 0) {
              this.updateContainer(this.joinPages(collected));
            }
          };

          applyPage(firstPage, true);

          const firstPageDuration = Math.round(
            performance.now() - browseStartedAt,
          );
          console.log(
            this.id + ' : first page loaded in ' + firstPageDuration + ' ms',
          );

          const totalItems = firstPage.totalMatches;
          const batchUmsBrowse = canBatchUmsBrowse && totalItems >= UMS_BACKGROUND_MIN_ITEMS;
          const backgroundPageSize = batchUmsBrowse ? UMS_BACKGROUND_PAGE_SIZE : pageSize;
          const remainingItems = Math.max(0, totalItems - pageSize);
          const totalPages = 1 + Math.ceil(remainingItems / backgroundPageSize);
          console.log(
            'total items: ' + totalItems + ', total pages: ' + totalPages,
          );
          if (totalPages <= 1) {
            applyCollected();
            console.log(
              this.id +
                ' : browse finished in ' +
                firstPageDuration +
                ' ms (single page)',
            );
            return;
          }

          console.log(
            this.id + ' : loading ' + (totalPages - 1) + ' remaining pages',
          );

          const bufferedPages = new Map<number, ContainerItemDto[]>();
          let nextPageToApply = 1;
          let largeBlocksSupported = batchUmsBrowse;

          const readBackgroundPage = (page: number): Observable<ContainerItemDto[]> => {
            const start = pageSize + (page - 1) * backgroundPageSize;
            const count = Math.min(backgroundPageSize, totalItems - start);
            const label = 'loading page ' + (page + 1);
            if (count <= pageSize) {
              return readPage(start, pageSize, label).pipe(take(1), map((result) => [result]));
            }
            const readStandardPages = () => range(0, Math.ceil(count / pageSize)).pipe(
              concatMap((part) => readPage(start + part * pageSize, pageSize, label).pipe(take(1))),
              toArray(),
            );
            if (!largeBlocksSupported) {
              return readStandardPages();
            }
            return readPage(start, count, label).pipe(
              take(1),
              catchError(() => of(null)),
              concatMap((result) => {
                if (result?.totalMatches === totalItems && this.getPageItemCount(result) === count) {
                  return of([result]);
                }
                // Some server versions may cap a browse response. Read the same range
                // at the standard page size before applying any of its entries.
                largeBlocksSupported = false;
                return readStandardPages();
              }),
            );
          };

          range(1, totalPages - 1)
            .pipe(
              mergeMap(
                (page) => readBackgroundPage(page).pipe(map((result) => ({ page, result }))),
                batchUmsBrowse ? this.UMS_BACKGROUND_CONCURRENCY : this.PAGE_REQUEST_CONCURRENCY,
              ),
              takeUntil(this.browseRequestAbort$),
              takeUntilDestroyed(this.destroyRef),
            )
            .subscribe({
              next: ({ page, result }) => {
                bufferedPages.set(page, result);
                while (bufferedPages.has(nextPageToApply)) {
                  for (const data of bufferedPages.get(nextPageToApply)!) {
                    applyPage(data, false);
                  }
                  bufferedPages.delete(nextPageToApply);
                  nextPageToApply++;
                }

                if (nextPageToApply >= totalPages) {
                  applyCollected();
                  const totalDuration = Math.round(
                    performance.now() - browseStartedAt,
                  );
                  console.log(
                    this.id +
                      ' : browse finished in ' +
                      totalDuration +
                      ' ms (' +
                      totalPages +
                      ' pages)',
                  );
                }
              },
              error: (err) =>
                console.error(this.id + ' : browse page error', err),
            });
        },
        error: (err) => console.error(this.id + ' : browse error', err),
      });

    return firstPage$;
  }

  /**
   * The pages of one browse as a single listing: the entries of all of them, and everything the
   * answer says about the container itself from the first - the pages only differ in their entries.
   */
  private joinPages(pages: ContainerItemDto[]): ContainerItemDto {
    if (pages.length === 1) {
      return pages[0];
    }
    return {
      ...pages[0],
      albumDto: pages.flatMap((page) => page.albumDto ?? []),
      containerDto: pages.flatMap((page) => page.containerDto ?? []),
      items: pages.flatMap((page) => page.items ?? []),
    };
  }

  private getPageItemCount(data: ContainerItemDto): number {
    return (
      (data.albumDto?.length ?? 0) +
      (data.containerDto?.length ?? 0) +
      (data.items?.length ?? 0)
    );
  }

  // Pagination is handled automatically in browseChildrenByRequest.
  public browseToNextPage(): Observable<ContainerItemDto> {
    return new Subject<ContainerItemDto>();
  }

  public refreshCurrentContainer(): void {
    const browseRequestDto = this.createBrowseRequest(
      this.currentContainerID,
      '',
      this.deviceService.selectedMediaServerDevice().udn,
    );
    this.browseChildrenByRequest(browseRequestDto, true);
  }

  /** True while the browse that is running re-reads the container already on screen. */
  public isInPlaceRefresh(): boolean {
    return this.inPlaceRefresh;
  }

  /**
   * @param data Gets called after a browse request returns ...
   */
  public updateContainer(data: ContainerItemDto): void {
    //    console.log("CDS " + this.id + " : updating container with " + data.items.length + " items.");
    if (data) {
      this.keepShownArt(data);
      this.bustChangedArt(data);
      console.log(
        'Album ids MBID / discogs : ' +
          data.allTracksSameAlbumIds?.musicBrainzAlbumId +
          ' / ' +
          data.allTracksSameAlbumIds?.discogsReleaseId,
      );
      // Only a refresh of the listing on screen can find the whole thing unchanged, and comparing
      // the container costs a walk over everything in it - so a navigation does not even try.
      this.currentContainerList.update((current) =>
        this.inPlaceRefresh && deepEquals(current, data) ? current : data,
      );
      this.reconcileBrowsePath(data);
      this.updatePageTurnId(data);
      // update() rather than set(): the lists still hold what was on screen, which is what the
      // answer is compared against. Where it matches, the reference is kept and the signal never
      // notifies - see mergeKeyedList.
      this.albumList_.update((current) =>
        mergeKeyedList(current, data.albumDto, CONTAINER_KEY),
      );
      // Folders are what is left over once the classes with their own section
      // have been taken out, so a new section only has to be added here and to
      // addContainer below.
      this.containerList_.update((current) =>
        mergeKeyedList(
          current,
          data.containerDto?.filter(
            (item) =>
              item.objectClass !== PLAYLIST_CONTAINER_CLASS &&
              item.objectClass !== ARTIST_CONTAINER_CLASS,
          ),
          CONTAINER_KEY,
        ),
      );
      this.playlistList_.update((current) =>
        mergeKeyedList(
          current,
          data.containerDto?.filter(
            (item) => item.objectClass === PLAYLIST_CONTAINER_CLASS,
          ),
          CONTAINER_KEY,
        ),
      );
      this.artistList_.update((current) =>
        mergeKeyedList(
          current,
          data.containerDto?.filter(
            (item) => item.objectClass === ARTIST_CONTAINER_CLASS,
          ),
          CONTAINER_KEY,
        ),
      );
      this.musicTracks_.update((current) =>
        mergeKeyedList(
          current,
          data.items?.filter(
            (item) =>
              item.objectClass.lastIndexOf('object.item.audioItem', 0) === 0,
          ),
          ITEM_KEY,
        ),
      );
      this.rawOtherItems_.update((current) =>
        mergeKeyedList(
          current,
          data.items?.filter(
            (item) =>
              item.objectClass.lastIndexOf('object.item.audioItem', 0) !== 0,
          ),
          ITEM_KEY,
        ),
      );
      this.browseFinished$.next(data);
    } else {
      console.log('CDS ' + this.id + ' : no search result was provided.');
    }
  }

  /**
   *
   * @param data Adding new data to existing array.
   */
  public addContainer(data: ContainerItemDto): void {
    if (data) {
      this.bustChangedArt(data);
      this.currentContainerList.set(data);
      this.updatePageTurnId(data);
      // Only a browse that navigates somewhere appends: it arrives at an empty listing and fills
      // it up. A refresh of the listing on screen hands all of its pages to updateContainer at
      // once instead, so there is nothing here to keep the identity of.

      this.albumList_.update((v) => {
        // concat already returns a new array — the extra spread copied the whole
        // listing a second time on every page of a paged browse.
        return v.concat(data.albumDto ?? []);
      });

      this.containerList_.update((v) => {
        return v.concat(
          data.containerDto.filter(
            (item) =>
              item.objectClass !== PLAYLIST_CONTAINER_CLASS &&
              item.objectClass !== ARTIST_CONTAINER_CLASS,
          ),
        );
      });

      this.playlistList_.update((v) => {
        return v.concat(
          data.containerDto.filter(
            (item) => item.objectClass === PLAYLIST_CONTAINER_CLASS,
          ),
        );
      });

      this.artistList_.update((v) => {
        return v.concat(
          data.containerDto.filter(
            (item) => item.objectClass === ARTIST_CONTAINER_CLASS,
          ),
        );
      });

      this.musicTracks_.update((v) => {
        return v.concat(
          data.items.filter(
            (item) =>
              item.objectClass.lastIndexOf('object.item.audioItem', 0) === 0,
          ),
        );
      });

      this.rawOtherItems_.update((v) => {
        return v.concat(
          data.items.filter(
            (item) =>
              item.objectClass.lastIndexOf('object.item.audioItem', 0) !== 0,
          ),
        );
      });

      this.browseFinished$.next(data);
    }
  }

  public getPageTurnId(): string {
    return this.turn_page_id ?? '';
  }

  private updatePageTurnId(data: ContainerItemDto): string | undefined {
    let idxObj: number;
    let dataArrayLen: number;
    if (data.albumDto?.length) {
      dataArrayLen = data.albumDto.length;
    } else {
      dataArrayLen = 0;
    }

    idxObj = this.TURN_PAGE_AFTER - dataArrayLen;
    if (idxObj <= 0) {
      this.turn_page_id = data.albumDto[dataArrayLen + idxObj - 1].id;
      return;
    }

    idxObj = idxObj - data.containerDto?.length;
    if (idxObj <= 0) {
      this.turn_page_id =
        data.containerDto[data.containerDto.length + idxObj - 1].id;
      return;
    }

    idxObj = idxObj - data.items?.length;
    if (idxObj <= 0) {
      this.turn_page_id =
        data.items[data.items.length + idxObj - 1].objectID;
      return;
    }

    this.turn_page_id = undefined;
  }

  private createBrowseRequest(
    objectID: string,
    sortCriteria?: string,
    mediaServerUdn?: string,
    searchInOID?: string,
  ): BrowseRequestDto {
    const br: BrowseRequestDto = {
      mediaServerUDN: mediaServerUdn ?? '',
      objectID: objectID,
      sortCriteria: sortCriteria ?? '',
      start: 0,
      filter: '*',
      count: 999,
      searchInOID: '',
    };
    return br;
  }

  get currentContainerID(): string {
    return this.currentContainerList().currentContainer.id;
  }
  //
  // Search Section
  // =====================================================================================
  //
  public quickSearch(
    searchQuery: string,
    sortCriteria: string,
    mediaServerUdn: string,
    objectID: string,
  ): Subject<SearchResultDto> {
    return this.quickSearchByDto(
      this.dtoGeneratorService.generateQuickSearchDto(
        searchQuery,
        mediaServerUdn,
        sortCriteria,
        objectID,
      ),
    );
  }

  public quickSearchByDto(
    quickSearchDto: SearchRequestDto,
  ): Subject<SearchResultDto> {
    const uri = '/quickSearch';
    console.log(this.id + ' : do quick search');
    return this.httpService.post<SearchResultDto>(
      this.baseUri,
      uri,
      quickSearchDto,
    );
  }

  public rescanContent(mediaServerUdn: string): void {
    const uri = '/rescanContent';
    this.httpService.post(this.baseUri, uri, mediaServerUdn).subscribe();
  }

  /**
   * Runs a "show all" search and makes its hits the displayed content.
   *
   * A search and a browse write the same signals, so they are made mutually
   * exclusive here: whichever starts last cancels the other. Without that, the
   * automatic browse of the last folder and a search started in the same tick
   * both ran and the slower server answer won.
   *
   * @param returnTo the folder to offer as the way back. The view has to supply
   *        it: this service is created per view and a freshly built one has not
   *        browsed anything yet, so it cannot know where the user came from.
   */
  public searchAll(
    type: ShowAllType,
    request: SearchRequestDto,
    returnTo: BrowseCrumb,
  ): void {
    this.browseRequestAbort$.next();
    this.searchRequestAbort$.next();

    // Set before the request goes out, not when it returns: the view reads this
    // to decide that it must not browse its last folder, and it decides that
    // now.
    const scoped = !!request.parentObjectID && request.parentObjectID !== '0';
    this.searchContext.set({
      query: request.searchRequest,
      type: type,
      returnObjectId: returnTo.id || '0',
      returnTitle: returnTo.title ?? '',
      scopeTitle: scoped ? (returnTo.title ?? '') : '',
    });

    console.log(
      'CDS ' +
        this.id +
        ' : searchAll ' +
        type +
        " for '" +
        request.searchRequest +
        "'",
    );

    this.httpService
      .post<SearchResultDto>(this.baseUri, SEARCH_URI[type], request)
      .pipe(
        take(1),
        takeUntil(this.searchRequestAbort$),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (data) => this.applySearchResult(type, data),
        error: (error: any) => {
          console.error(this.id + ' : searchAll ' + type + ' failed', error);
          // Nothing was found, so there is nothing to go back from either.
          this.searchContext.set(undefined);
          this.toastService.error('search failed', 'MediaLibrary');
        },
      });
  }

  /**
   * Fetches playlists WITHOUT touching the displayed content — the same split as
   * browseChildrenMetadataOnly versus browseChildren. Used by the "add to
   * playlist" dialog, which only wants the data.
   */
  public searchPlaylistsMetadataOnly(
    request: SearchRequestDto,
  ): Observable<SearchResultDto> {
    return this.httpService.post<SearchResultDto>(
      this.baseUri,
      SEARCH_URI.playlists,
      request,
    );
  }

  public searchRadioMetadataOnly(request: SearchRequestDto): Observable<SearchResultDto> {
    return this.httpService.postRequest<SearchResultDto>(this.baseUri, SEARCH_URI.radio, request);
  }

  private applySearchResult(type: ShowAllType, data: SearchResultDto): void {
    const ci = this.dtoGeneratorService.generateEmptyContainerItemDto();
    // Each kind of hit goes into the list the display container renders it with.
    // Albums in particular have to land in albumDto: everything in containerDto
    // is shown as a folder, which is why album hits used to appear under a
    // "Folders" heading and lost the album tiles and album sorting with it.
    let count = 0;
    switch (type) {
      case 'items':
        ci.items = data.musicItems ?? [];
        count = ci.items.length;
        break;
      case 'radio':
        ci.items = data.radioItems ?? [];
        count = ci.items.length;
        break;
      case 'album':
        ci.albumDto = data.albumItems ?? [];
        count = ci.albumDto.length;
        break;
      case 'artists':
        ci.containerDto = data.artistItems ?? [];
        count = ci.containerDto.length;
        break;
      case 'playlists':
        // Playlist containers carry object.container.playlistContainer, which
        // updateContainer picks out of containerDto into the playlist section.
        ci.containerDto = data.playlistItems ?? [];
        count = ci.containerDto.length;
        break;
    }
    ci.currentContainer.childCount = count;
    ci.totalMatches = count;
    this.describeSearchResult(ci);
    this.updateContainer(ci);
  }

  /** Dresses the synthetic container the hits are presented in. */
  private describeSearchResult(ci: ContainerItemDto): void {
    const context = this.searchContext();
    ci.currentContainer.id = SEARCH_RESULT_CONTAINER_ID;
    // Step-out target, so browseToParent lands where the user came from.
    ci.currentContainer.parentID = context?.returnObjectId ?? '0';
    // Just the query: it is the subject of the page, and the header sets the
    // type and the count around it. The old "album matching 'dark'" read as a
    // broken sentence and stayed singular for 42 hits.
    ci.currentContainer.title = context?.query ?? 'search result';
    // No artwork: the header draws a colour bloom from the hits instead of
    // standing a placeholder cover where an album cover would be.
    ci.currentContainer.albumartUri = '';
  }

  /**
   * Drops the track the user just deleted from the list on screen, before the browse that follows
   * confirms it - and exactly that one row.
   *
   * A playlist may list the same track twice, and the media server gives both entries the same
   * object id: filtering by the id took both rows off the screen while the server had removed one
   * of them, and the row came back with the next browse. The row acted on is the object itself, so
   * that is what is looked for first; the id finds it in a list that was replaced since.
   *
   * Not keyed on songId - that is a MusicItemIdDto, so comparing it compared object references, and
   * where its id fields were absent on both sides every row matched and the list emptied.
   */
  public deleteMusicTrack(item: ItemDto) {
    if (!item?.objectID) {
      return;
    }
    this.musicTracks_.update((v) => {
      const byReference = v.indexOf(item);
      const at =
        byReference >= 0
          ? byReference
          : v.findIndex((listitem) => listitem.objectID === item.objectID);
      if (at < 0) {
        return v;
      }
      return v.slice(0, at).concat(v.slice(at + 1));
    });
  }

  public getCurrentAlbumIds(): MusicAlbumIds | undefined {
    const albumIds = this.currentContainerList()?.allTracksSameAlbumIds;

    if (!isAssigned(albumIds)) {
      return undefined;
    }

    return albumIds;
  }

  albumIdExists = computed(() => {
    const albumIds = this.getCurrentAlbumIds();

    if (!albumIds) {
      console.log(
        'like not possible for container : ' +
          this.currentContainerList().currentContainer.title,
      );
      return false;
    }

    const exists =
      isAssigned(albumIds.discogsReleaseId) ||
      isAssigned(albumIds.musicBrainzAlbumId);

    if (exists) {
      console.log(
        'like possible for container : ' +
          this.currentContainerList().currentContainer.title,
      );
    } else {
      console.log(
        'like not possible for container : ' +
          this.currentContainerList().currentContainer.title,
      );
    }

    return exists;
  });
}
