import { DtoGeneratorService } from 'src/app/util/dto-generator.service';
import { RendererService } from './../../service/renderer.service';
import { ToastService } from './../../service/toast/toast.service';
import { MyMusicService } from './../../service/my-music.service';
import { SystemService } from './../../service/system.service';
import { DeviceService } from './../../service/device.service';
import { ServerFeature } from './../../service/server-feature';
import { DeviceInfoComponent } from './../../popup/device-info/device-info.component';
import { FeatureHintComponent } from './../../util/comp/feature-hint/feature-hint.component';
import { ContentDirectoryService } from './../../service/content-directory.service';
import { RatingServiceService } from './../../service/rating-service.service';
import {
  MediaServerDto,
  RendererDeviceConfiguration,
  MediaRendererDto,
  ServerDeviceConfiguration,
} from './../../service/dto.d';
import { ConfigurationService } from './../../service/configuration.service';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  OnInit,
  resource,
  signal,
  inject,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { catchError, of } from 'rxjs';
import { form, FormField, maxLength, required } from '@angular/forms/signals';
import { LayoutService } from 'src/app/service/layout.service';
import { LocalPlayerService } from 'src/app/service/local-player.service';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatOptionModule } from '@angular/material/core';
import { FormsModule, ReactiveFormsModule } from '@angular/forms';
import { MatSelectModule } from '@angular/material/select';
import { MatFormFieldModule } from '@angular/material/form-field';
import { AlertComponent } from 'src/app/comp/alert/alert.component';
import { AppVisibilityService } from 'src/app/service/app-visibility/app-visibility-service.service';
import { MatDialog } from '@angular/material/dialog';
import {
  DeviceDriverConfigComponent,
  DeviceDriverConfigData,
} from 'src/app/popup/device-driver-config/device-driver-config.component';

interface SettingsFormModel {
  spotifyCode: string;
  showOnlyActiveServer: boolean;
  showOnlyActiveRenderer: boolean;
}

@Component({
  selector: 'settings',
  templateUrl: './settings.component.html',
  styleUrls: ['./settings.component.scss'],
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  providers: [
    { provide: ContentDirectoryService, useClass: ContentDirectoryService },
  ], // non singleton injections
  imports: [
    MatFormFieldModule,
    MatSelectModule,
    FormsModule,
    MatOptionModule,
    MatIconModule,
    MatInputModule,
    MatButtonModule,
    MatSlideToggleModule,
    ReactiveFormsModule,
    AlertComponent,
    FormField,
    FeatureHintComponent,
  ],
})
export class SettingsComponent implements OnInit {
  ratingServiceService = inject(RatingServiceService);
  contentDirectoryService = inject(ContentDirectoryService);
  private rendererService = inject(RendererService);
  deviceService = inject(DeviceService);
  toastService = inject(ToastService);
  systemService = inject(SystemService);
  myMusicService = inject(MyMusicService);
  private layoutService = inject(LayoutService);
  private appVisibilityService = inject(AppVisibilityService);
  configService = inject(ConfigurationService);
  dtoGeneratorService = inject(DtoGeneratorService);
  localPlayerService = inject(LocalPlayerService);
  private dialog = inject(MatDialog);
  /** The template names the capability it explains. */
  protected readonly ServerFeature = ServerFeature;

  amplifierInfoRendererUdn: string | null = null;

  // Renderers whose driver settings were changed in the dialog but not saved to the server yet.
  // A signal, because the dialog answers asynchronously and OnPush would not notice a plain field.
  private pendingDriverSave = signal<ReadonlySet<string>>(new Set<string>());

  protected readonly mcpServer = toSignal(
    this.configService.getMcpServerInfo().pipe(catchError(() => of(null))),
  );

  private readonly oauthCredentialEndpoint = computed(() => {
    const issuer = this.mcpServer()?.issuer;
    if (!issuer) {
      return undefined;
    }
    try {
      const url = new URL(issuer);
      const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
      if (url.protocol !== 'https:' && !(url.protocol === 'http:' && loopback)) {
        return undefined;
      }
      url.pathname = url.pathname.replace(/\/$/, '') + '/admin/credentials';
      url.search = '';
      url.hash = '';
      return url.href;
    } catch {
      return undefined;
    }
  });

  protected readonly oauthAccount = resource<{ username: string }, string | undefined>({
    params: () => this.oauthCredentialEndpoint(),
    loader: async ({ params, abortSignal }) => {
      const response = await fetch(params, {
        credentials: 'omit',
        redirect: 'error',
        signal: abortSignal,
      });
      if (!response.ok) {
        throw new Error('OAuth credential settings are unavailable.');
      }
      return response.json();
    },
  });

  private readonly oauthCredentialValues = signal({
    currentPassword: '',
    username: '',
    password: '',
    clientSecret: '',
  });
  protected readonly oauthCredentialForm = form(this.oauthCredentialValues, (fields) => {
    required(fields.currentPassword);
    maxLength(fields.currentPassword, 1024);
    maxLength(fields.username, 128);
    maxLength(fields.password, 1024);
    maxLength(fields.clientSecret, 1024);
  });
  protected readonly savingOAuthCredentials = signal(false);
  protected readonly oauthFeedback = signal<{ text: string; error: boolean } | null>(null);

  // Signal Forms Setup
  settingsModel = signal<SettingsFormModel>({
    spotifyCode: '',
    showOnlyActiveServer: true,
    showOnlyActiveRenderer: true,
  });

  settingsForm = form(this.settingsModel);

  none_serverdevice: MediaServerDto = {
    img: '',
    udn: '',
    friendlyName: '',
    extendedApi: false,
    features: [],
  };

  none_renderdevice: MediaRendererDto = {
    img: '',
    udn: '',
    friendlyName: '',
    services: [],
    allSources: [],
    currentSource: this.dtoGeneratorService.emptyInputSourceDto(),
  };

  constructor() {
    var currentLocation = window.location;
    if (this.protocolHandlerAvailable()) {
      const url = `http://${currentLocation.hostname}:${currentLocation.port}/SystemService/spotifyCallbackOAuth/%s`;
      console.log('register protocolHandler : ' + url);
      navigator.registerProtocolHandler('web+nextcp', url);
    } else {
      console.log("browser doesn't support registration of protocolHandler");
    }
  }

  ngOnInit(): void {
    this.layoutService.setFramedViewWithoutNavbar();
  }

  protected async saveOAuthCredentials(): Promise<void> {
    const endpoint = this.oauthCredentialEndpoint();
    if (!endpoint || this.savingOAuthCredentials()) {
      return;
    }
    const values = this.oauthCredentialValues();
    if (!values.currentPassword || ![values.username, values.password, values.clientSecret].some((value) => value.trim())) {
      this.oauthFeedback.set({ text: 'Enter the current password and at least one new value.', error: true });
      return;
    }
    if (this.oauthCredentialForm().invalid()) {
      this.oauthFeedback.set({ text: 'Check the values you entered.', error: true });
      return;
    }
    this.oauthFeedback.set(null);
    this.savingOAuthCredentials.set(true);
    try {
      const response = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(values),
        credentials: 'omit',
        redirect: 'error',
      });
      if (response.ok) {
        this.oauthAccount.set(await response.json());
        this.oauthCredentialValues.set({ currentPassword: '', username: '', password: '', clientSecret: '' });
        this.oauthFeedback.set({
          text: values.clientSecret.trim()
            ? 'Saved. Update the client secret in ChatGPT or any other connected MCP client.'
            : 'OAuth credentials saved.',
          error: false,
        });
        return;
      }
      const messages: Record<number, string> = {
        400: 'Check the values you entered.',
        401: 'The current password is incorrect.',
        409: 'The credentials were updated elsewhere. Check the current values and try again.',
      };
      this.oauthFeedback.set({ text: messages[response.status] ?? 'Could not save OAuth credentials.', error: true });
      if (response.status === 409) {
        this.oauthAccount.reload();
      }
    } catch {
      this.oauthFeedback.set({ text: 'Could not reach the OAuth credential service.', error: true });
    } finally {
      this.savingOAuthCredentials.set(false);
    }
  }

  showAdvancedRendererSettings(
    rendererConfig: RendererDeviceConfiguration,
  ): boolean {
    if (rendererConfig.deviceDriverType) {
      return true;
    } else {
      return false;
    }
  }

  /**
   * A driver without a connection string cannot reach the amplifier, so the card says so instead of
   * letting the setting look complete.
   */
  driverNeedsConfiguration(
    rendererConfig: RendererDeviceConfiguration,
  ): boolean {
    return (
      this.showAdvancedRendererSettings(rendererConfig) &&
      !rendererConfig.connectionString?.trim()
    );
  }

  /** True once the dialog was applied and the card still has to be saved. */
  driverSavePending(rendererConfig: RendererDeviceConfiguration): boolean {
    return this.pendingDriverSave().has(rendererConfig.mediaRenderer.udn);
  }

  openDriverConfig(rendererConfig: RendererDeviceConfiguration): void {
    const dialogRef = this.dialog.open(DeviceDriverConfigComponent, {
      width: '520px',
      maxWidth: '92vw',
      panelClass: ['popup-glass'],
      data: rendererConfig,
    });
    dialogRef.afterClosed().subscribe((result: DeviceDriverConfigData) => {
      if (!result) {
        return;
      }
      rendererConfig.connectionString = result.connectionString;
      rendererConfig.powerOnVolPercent = result.powerOnVolPercent;
      rendererConfig.powerOnBalance = result.powerOnBalance;
      rendererConfig.setCoveredUpnpDeviceToMaxVolume =
        result.setCoveredUpnpDeviceToMaxVolume;
      this.pendingDriverSave.update(
        (pending) =>
          new Set<string>([...pending, rendererConfig.mediaRenderer.udn]),
      );
    });
  }

  toggleAmplifierInfo(rendererUdn: string): void {
    this.amplifierInfoRendererUdn =
      this.amplifierInfoRendererUdn === rendererUdn ? null : rendererUdn;
  }

  isAmplifierInfoOpen(rendererUdn: string): boolean {
    return this.amplifierInfoRendererUdn === rendererUdn;
  }

  public getMediaRenderer(): RendererDeviceConfiguration[] {
    if (this.settingsForm.showOnlyActiveRenderer().value()) {
      return this.configService
        .getRendererDevicesConfig()
        .filter((renderer) => this.isRendererConfigActive(renderer));
    } else {
      return this.configService.getRendererDevicesConfig();
    }
  }

  public getMediaServerConfig(): ServerDeviceConfiguration[] {
    if (this.configService?.getServerConfig()?.serverDevices) {
      if (this.settingsForm.showOnlyActiveServer().value()) {
        return this.configService
          .getServerConfig()
          .serverDevices.filter((server) => this.isServerConfigActive(server));
      } else {
        return this.configService.getServerConfig().serverDevices;
      }
    } else {
      return [];
    }
  }

  protocolHandlerAvailable(): boolean {
    const protocolHandler =
      window.isSecureContext &&
      typeof (navigator as Navigator & { registerProtocolHandler?: unknown })
        .registerProtocolHandler === 'function';
    return protocolHandler;
  }

  isRendererConfigActive(deviceConfig: RendererDeviceConfiguration): boolean {
    return this.deviceService.isRenderOnline(deviceConfig.mediaRenderer);
  }

  isServerConfigActive(deviceConfig: ServerDeviceConfiguration): boolean {
    return this.deviceService.isServerOnline(deviceConfig.mediaServer);
  }

  get buildNumber(): string {
    return this.systemService.build.buildNumber;
  }

  get buildName(): string {
    return this.systemService.build.name;
  }
  get buildTime(): string {
    return this.systemService.build.time;
  }

  get desktopMode(): boolean {
    return this.systemService.desktopMode();
  }

  shutdownApp(): void {
    if (window.confirm('Shut down nextCP/2? The application will stop and this page will no longer respond.')) {
      this.systemService.shutdown();
    }
  }

  activateLastFM(): void {
    this.systemService.registerNextcp2AtLastFM();
  }

  generateSession(): void {
    this.systemService.getLastFmSession();
  }

  sendSpotifyCode(): void {
    this.systemService.setSpotifyCode(this.settingsForm.spotifyCode().value());
  }

  registerAppAtSpotify(): void {
    this.systemService.registerNextcp2AtSpotify();
  }

  saveGeneralConfig(): void {
    this.configService.saveApplicationConfig();
  }

  get reloadOnFocusEnabled(): boolean {
    return this.appVisibilityService.reloadOnFocusEnabled();
  }

  setReloadOnFocusEnabled(enabled: boolean): void {
    this.appVisibilityService.setReloadOnFocusEnabled(enabled);
  }

  saveMusicBrainzConfig(): void {
    this.configService.saveMusicBrainzConfig();
  }

  saveAudioAddict() {
    this.configService.saveAudioAddictConfig();
  }

  saveRendererConfig(rendererConfig: RendererDeviceConfiguration): void {
    this.configService.saveMediaRendererConfig(rendererConfig);
    this.pendingDriverSave.update((pending) => {
      const next = new Set<string>(pending);
      next.delete(rendererConfig.mediaRenderer.udn);
      return next;
    });
  }

  deleteRendererConfig(rendererConfig: RendererDeviceConfiguration): void {
    this.configService.deleteMediaRendererConfig(rendererConfig);
  }


  saveServerConfig(rendererConfig: ServerDeviceConfiguration): void {
    this.configService.saveMediaServerConfig(rendererConfig);
  }

  deleteServerConfig(rendererConfig: ServerDeviceConfiguration): void {
    this.configService.deleteMediaServerConfig(rendererConfig);
  }

  restart(): void {
    this.configService.restart();
  }

  rescan(): void {
    this.contentDirectoryService.rescanContent(
      this.deviceService.selectedMediaServerDevice().udn,
    );
  }

  /** Everything the device says about itself: services, actions and, for a server, its features. */
  showDeviceInfo(udn: string, friendlyName: string): void {
    this.dialog.open(DeviceInfoComponent, {
      width: '620px',
      maxWidth: '92vw',
      height: '640px',
      maxHeight: '90vh',
      panelClass: ['popup-glass'],
      data: { udn: udn, friendlyName: friendlyName },
    });
  }

  /** Backing up ratings is an action of the server, not something every UMS build has. */
  ratingBackupAvailable(): boolean {
    return this.deviceService.hasFeature(ServerFeature.RATING_BACKUP);
  }

  extendedApiNotAvailable(): boolean {
    if (this.deviceService?.selectedMediaServerDevice().udn) {
      return !this.deviceService?.selectedMediaServerDevice().extendedApi;
    }
    return true;
  }
  // Client Profile configuration

  compareUdn(o1: any, o2: any): boolean {
    return o1.udn === o2.udn;
  }

  compareProfile(o1: any, o2: any): boolean {
    return o1.uuid === o2.uuid;
  }

  public get currentMediaServer(): MediaServerDto {
    return this.deviceService.selectedMediaServerDevice();
  }
}
