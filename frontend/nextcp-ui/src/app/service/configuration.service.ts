
import { DtoGeneratorService } from 'src/app/util/dto-generator.service';
import { UuidService } from './../util/uuid.service';
import { HttpService } from './http.service';
import { Subject } from 'rxjs';
import { SseService } from './sse/sse.service';
import {
  RendererConfigDto,
  Config,
  RendererDeviceConfiguration,
  DeviceDriverCapability,
  ServerDeviceConfiguration,
  ServerConfigDto,
  ApplicationConfig,
  MusicbrainzSupport,
  MediaPlayerConfigDto,
  AudioAddictConfig,
  McpOAuthSettingsRequest,
  McpServerInfoDto,
} from './dto.d';
import { GenericResultService } from './generic-result.service';
import { HttpHeaders, HttpClient } from '@angular/common/http';
import { Injectable, signal, inject } from '@angular/core';
import { isAssigned } from '../global';

@Injectable({
  providedIn: 'root',
})
export class ConfigurationService {
  private http = inject(HttpClient);
  private genericResultService = inject(GenericResultService);
  dtoGeneratorService = inject(DtoGeneratorService);
  private httpService = inject(HttpService);
  private uuidService = inject(UuidService);

  // Observer
  // ===============================================================================
  public rendererConfigChanged$: Subject<RendererDeviceConfiguration[]> =
    new Subject();
  public applicationConfigChanged$: Subject<ApplicationConfig> = new Subject();

  public serverConfigurationChanged$: Subject<ServerDeviceConfiguration> =
    new Subject();

  // Configs
  // ===============================================================================

  // global server side configuration file (server state) (read only)
  public serverConfig!: Config;
  public rendererConfig = signal<RendererConfigDto>(
    this.dtoGeneratorService.emptyRendererConfigDto(),
  ); // renderer configurations
  public serverConfigDto = signal<ServerConfigDto>(
    this.dtoGeneratorService.emptyServerConfigDto(),
  ); // List of server devices
  public availableBindInterfaces = signal<string[]>([]); // List of available network interfaces for UPnP bind interface configuration

  public mediaPlayerConfigDto = signal<MediaPlayerConfigDto>({
    overwrite: false,
    playType: 'Album',
    script: '',
    workdir: '',
    addToFolderId: { id: '', title: '' },
    addToPlaylist: false,
    mediaServerUdn: '',
    addToPlaylistId: { id: '', title: '' },
  });

  public audioAddictConfig = signal<AudioAddictConfig>(
    this.dtoGeneratorService.emptyAudioAddictDto(),
  );

  applicationConfig: ApplicationConfig = {
    // This is a DTO copy and can be used to update server configuration
    databaseFilename: '',
    embeddedServerPort: 0,
    embeddedServerSslPort: 0,
    embeddedServerSslP12Keystore: '',
    embeddedServerSslP12KeystorePassword: '',
    generateUpnpCode: false,
    generateUpnpCodePath: '',
    globalSearchDelay: 0,
    libraryPath: '',
    loggingConfigFile: '',
    sseEmitterTimeout: 0,
    itemsPerPage: 100,
    nextPageAfter: 60,
    pathToRestartScript: '',
    upnpBindInterface: '',
    behindReverseProxy: false,
    sseHeartbeatSeconds: 30,
    localPlayerPreTranscodeEnabled: true,
    mediaPlayerEnabled: true,
    localPlayerCacheDir: '',
    localPlayerCacheMaxMb: 2048,
    localPlayerCacheTtlHours: 24,
    localPlayerFormatMode: 'auto',
    showImageItems: false,
  };

  // Signal mirror of applicationConfig.showImageItems so the browse view reacts to toggling it
  // without re-browsing. Kept in sync on config load and via setShowImageItems().
  public showImageItems = signal<boolean>(false);

  musicBrainzConfig: MusicbrainzSupport = {
    // MusicBrainz username/password
    password: '',
    username: '',
  };

  httpOptions = {
    headers: new HttpHeaders({
      'Content-Type': 'application/json',
    }),
  };

  public deviceDriverList: DeviceDriverCapability[] = [];

  baseUri = '/ConfigurationService';

  constructor() {
    const sseService = inject(SseService);

    this.getClientConfigFromServer();
    this.getDeviceDriverFromServer();
    this.getMediaRendererConfig();
    this.getMediaServerConfig();
    this.getMediaPlayerConfig();
    this.getCurrentMediaPlayerConfig();
    this.getAvailableBindInterfaces();
    sseService.configChanged$.subscribe((serverConfig) =>
      this.applyServerConfigurationFile(serverConfig),
    );
    sseService.rendererConfigChanged$.subscribe((data) =>
      this.applyRendererServerRendererList(data),
    );
    sseService.serverDevicesConfigChanged$.subscribe((data) =>
      this.applyMediaServerList(data),
    );
    console.log('ConfigurationService constructor call');
  }

  public restart(): void {
    const uri = '/restart';

    this.httpService.get(this.baseUri, uri).subscribe();
  }

  private getCurrentMediaPlayerConfig(): void {
    this.getMediaPlayerConfig().subscribe((data) => {
      this.mediaPlayerConfigDto.set(data);
    });
  }

  private getAvailableBindInterfaces() {
    const uri = '/availableBindInterfaces';

    this.httpService.get<string[]>(this.baseUri, uri).subscribe((data) => {
      if (data != undefined && data.length > 0) {
        this.availableBindInterfaces.set(['', ...data]);
      }
    });
  }

  private getDeviceDriverFromServer() {
    const uri = '/availableDeviceDriver';

    this.httpService
      .get<DeviceDriverCapability[]>(this.baseUri, uri)
      .subscribe((data) => {
        this.deviceDriverList = data;
      });
  }

  public findServerConfig(udn: string): ServerDeviceConfiguration | undefined {
    return this.serverConfigDto().serverDevices.find(
      (d) => d.mediaServer.udn === udn,
    );
  }

  public findRendererConfig(
    udn: string,
  ): RendererDeviceConfiguration | undefined {
    return this.rendererConfig().rendererDevices.find(
      (d) => d.mediaRenderer.udn === udn,
    );
  }

  public getSelectedServerConfig(
    udn: string,
  ): ServerDeviceConfiguration | undefined {
    return this.serverConfigDto().serverDevices.find(
      (d) => d.mediaServer.udn === udn,
    );
  }

  public getServerConfig() {
    return this.serverConfigDto();
  }

  private getMediaPlayerConfig(): Subject<MediaPlayerConfigDto> {
    const uri = '/getMediaPlayerConfig';
    return this.httpService.get<MediaPlayerConfigDto>(this.baseUri, uri);
  }

  public setAlbumArtistFolder(udn: string, objectId: string) {
    const base = '/ContentDirectoryService';
    const uri = `/updateUmsAlbumArtistDirectory/${udn}`;
    this.httpService.post(base, uri, objectId).subscribe();
  }

  public saveMediaPlayerConfig(mediaPlayerConfig: MediaPlayerConfigDto): void {
    const uri = '/saveMediaPlayerConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        mediaPlayerConfig,
        'Save media player config',
        'success',
      )
      .subscribe(() => {
        this.getCurrentMediaPlayerConfig();
      });
  }

  public saveAudioAddictConfig(): void {
    const uri = '/saveAudioAddictConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        this.audioAddictConfig(),
        'Save audio addict config',
        'success',
      )
      .subscribe();
  }

  public saveMusicBrainzConfig(): void {
    const uri = '/saveMusicBrainzConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        this.musicBrainzConfig,
        'Save MusicBrainz config',
        'success',
      )
      .subscribe();
  }

  /**
   * Updates the "show image items while browsing" setting. Writes both the persisted config field
   * and the reactive signal so the current browse view updates immediately.
   */
  public setShowImageItems(value: boolean): void {
    this.applicationConfig.showImageItems = value;
    this.showImageItems.set(value);
  }

  public saveApplicationConfig(): void {
    const uri = '/saveApplicationConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        this.applicationConfig,
        'Save application config',
        'success',
      )
      .subscribe(() => {
        this.applicationConfigChanged$.next(this.applicationConfig);
      });
  }

  public getMcpServerInfo() {
    return this.http.get<McpServerInfoDto>(this.baseUri + '/mcpServer');
  }

  public saveMcpOAuthSettings(settings: McpOAuthSettingsRequest) {
    return this.http.post<McpServerInfoDto>(this.baseUri + '/mcpServer', settings);
  }

  public saveMediaRendererConfig(
    mediaRendererConfig: RendererDeviceConfiguration,
  ): void {
    const uri = '/saveMediaRendererConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        mediaRendererConfig,
        'Save mediarenderer config',
        'success',
      )
      .subscribe();
  }

  public deleteMediaRendererConfig(
    mediaRendererConfig: RendererDeviceConfiguration,
  ): void {
    const uri = '/deleteMediaRendererConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        mediaRendererConfig,
        'Delete mediarenderer config',
        'success',
      )
      .subscribe();
  }

  public saveMediaServerConfig(
    mediaServerConfig: ServerDeviceConfiguration,
  ): void {
    const uri = '/saveMediaServerConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        mediaServerConfig,
        'Save mediaserver config',
        'success',
      )
      .subscribe(() =>
        this.serverConfigurationChanged$.next(mediaServerConfig),
      );
  }

  public deleteMediaServerConfig(
    mediaServerConfig: ServerDeviceConfiguration,
  ): void {
    const uri = '/deleteMediaServerConfig';
    this.httpService
      .postWithSuccessMessage(
        this.baseUri,
        uri,
        mediaServerConfig,
        'Delete mediaserver config',
        'success',
      )
      .subscribe();
  }

  public getMediaRendererConfig(): void {
    const uri = '/getMediaRendererConfig';
    this.httpService
      .get<RendererConfigDto>(this.baseUri, uri)
      .subscribe((data) => {
        this.rendererConfig.set(data);
      });
  }

  public getMediaServerConfig(): void {
    const uri = '/getMediaServerConfig';
    this.httpService
      .get<ServerConfigDto>(this.baseUri, uri)
      .subscribe((data) => {
        console.log('Received server config: ' + JSON.stringify(data));
        if (data != undefined) {
          this.serverConfigDto.set(data);
        }
      });
  }

  private getClientConfigFromServer() {
    const uri = '/configuration';
    this.http.get<Config>(this.baseUri + uri).subscribe(
      (data) => {
        this.applyServerConfigurationFile(data);
      },
      (err) => {
        this.genericResultService.displayHttpError(
          err,
          'cannot read configuration',
        );
      },
    );
  }

  private applyMediaServerList(data: ServerConfigDto) {
    console.log('Applying server config: ' + JSON.stringify(data));
    if (isAssigned(data)) {
      this.serverConfigDto.set(data);
    }

    this.serverConfigDto().serverDevices =
      this.serverConfigDto().serverDevices.sort((n1, n2) => {
        return n1.displayString.localeCompare(n2.displayString);
      });
  }

  private applyRendererServerRendererList(data: RendererConfigDto) {
    console.log('Applying renderer config: ' + JSON.stringify(data));
    if (isAssigned(data)) {
      this.rendererConfig.set(data);
    }

    this.rendererConfig().rendererDevices =
      this.rendererConfig().rendererDevices.sort((n1, n2) => {
        return n1.displayString.localeCompare(n2.displayString);
      });
  }

  private applyServerConfigurationFile(serverConfig: Config) {
    this.serverConfig = serverConfig;
    this.applicationConfig = Object.assign({}, serverConfig.applicationConfig);
    this.showImageItems.set(serverConfig.applicationConfig?.showImageItems ?? false);
    this.musicBrainzConfig = Object.assign({}, serverConfig.musicbrainzSupport);
    this.audioAddictConfig.set(serverConfig.audioAddictConfig);
  }

  public getRendererDevicesConfig(): RendererDeviceConfiguration[] {
    return this.rendererConfig().rendererDevices;
  }

  public isRenderDeviceUdnActive(deviceUdn: string): boolean {
    const configEntry = this.rendererConfig().rendererDevices.filter(
      (conf) => conf.mediaRenderer.udn == deviceUdn,
    );
    if (!configEntry || configEntry.length == 0) {
      return false;
    }
    return configEntry[0].active;
  }

  public spotifyAccountConnected(): boolean {
    return this.serverConfig?.spotifyConfig?.accountConnected ? true : false;
  }
}
