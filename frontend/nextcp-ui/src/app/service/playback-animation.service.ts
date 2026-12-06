import { Injectable, signal } from '@angular/core';

const STORAGE_KEY = 'nextcp.playbackAnimations';
const DISABLED_CLASS = 'playback-animations-disabled';

/** A browser-local preference for decorative, continuously running playback indicators. */
@Injectable({ providedIn: 'root' })
export class PlaybackAnimationService {
  private readonly enabledState = signal(this.readPreference());
  readonly enabled = this.enabledState.asReadonly();

  constructor() {
    this.apply(this.enabledState());
    window.addEventListener('storage', (event: StorageEvent) => {
      if (event.key === STORAGE_KEY || event.key === null) {
        this.apply(this.readPreference());
      }
    });
  }

  setEnabled(enabled: boolean): void {
    this.apply(enabled);
    try {
      localStorage.setItem(STORAGE_KEY, String(enabled));
    } catch {
      // Continue applying the preference for this tab if storage is unavailable.
    }
  }

  private readPreference(): boolean {
    try {
      return localStorage.getItem(STORAGE_KEY) !== 'false';
    } catch {
      return true;
    }
  }

  private apply(enabled: boolean): void {
    this.enabledState.set(enabled);
    document.documentElement.classList.toggle(DISABLED_CLASS, !enabled);
  }
}
