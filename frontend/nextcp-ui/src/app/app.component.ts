import { SpinnerService } from './service/spinner.service';
import { LayoutService } from './service/layout.service';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { FooterComponent } from './mediarenderer/footer/footer.component';
import { LocalVideoPlayerComponent } from './mediaserver/local-video-player/local-video-player.component';
import { SidebarComponent } from './view/sidebar/sidebar.component';
import { MatProgressSpinner } from '@angular/material/progress-spinner';
import { RouterOutlet } from '@angular/router';
import { AppVisibilityService } from './service/app-visibility/app-visibility-service.service';
import { LocalVideoPlayerService } from './service/local-video-player.service';
import { PlaybackAnimationService } from './service/playback-animation.service';
import { supportsBackdropFilter } from './util/browser-capabilities';

@Component({
  selector: 'app-root',
  templateUrl: './app.component.html',
  styleUrls: ['./app.component.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    RouterOutlet,
    NgTemplateOutlet,
    MatProgressSpinner,
    SidebarComponent,
    FooterComponent,
    LocalVideoPlayerComponent,
  ],
})
export class AppComponent {
  private readonly playbackAnimations = inject(PlaybackAnimationService);
  layoutService = inject(LayoutService);
  spinnerService = inject(SpinnerService);
  protected readonly videoPlayer = inject(LocalVideoPlayerService);

  title = 'nextCP/2';
  // AppVisibilityService instance is injected to track app visibility and trigger route reloads when the app becomes visible again
  readonly visibilityService = inject(AppVisibilityService);

  public showBlur(): boolean {
    return supportsBackdropFilter;
  }

  get headerVisibleClass(): string {
    if (this.layoutService.headerVisible()) {
      return 'navVisible';
    } else {
      return 'navHidden';
    }
  }
}
