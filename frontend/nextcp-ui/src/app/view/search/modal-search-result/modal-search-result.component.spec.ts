import { TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { SongOptionsServiceService } from 'src/app/mediaserver/popup/song-options/song-options-service.service';
import { DeviceService } from 'src/app/service/device.service';
import { RatingServiceService } from 'src/app/service/rating-service.service';
import { GlobalSearchService } from 'src/app/service/search/global-search.service';
import { DtoGeneratorService } from 'src/app/util/dto-generator.service';
import { ModalSearchResultComponent } from './modal-search-result.component';

describe('Global radio search results', () => {
  it('shows Radio Stations between Title and Album and opens the playback and full-list actions', () => {
    const play = vi.fn();
    const showAll = vi.fn();
    const dtos = new DtoGeneratorService();
    const station = {
      ...dtos.emptyMusicItem(),
      objectID: 'station-1',
      objectClass: 'object.item.audioItem.audioBroadcast',
      title: 'Classic Vinyl HD',
    };
    TestBed.configureTestingModule({
      imports: [ModalSearchResultComponent],
      providers: [
        {
          provide: GlobalSearchService,
          useValue: {
            quickSearchResultList: () => dtos.generateEmptySearchResultDto(),
            quickRadioResult: () => ({ radioItems: [station], radioItemsTotal: 7 }),
            musicItemSelected: play,
            showAllType: showAll,
          },
        },
        ...[SongOptionsServiceService, MatDialog, DeviceService, RatingServiceService].map(
          (service) => ({ provide: service, useValue: {} }),
        ),
      ],
    });
    const fixture = TestBed.createComponent(ModalSearchResultComponent);
    fixture.detectChanges();

    const root: HTMLElement = fixture.nativeElement;
    const headings = Array.from(root.querySelectorAll('.search-title'), (heading) => heading.textContent.trim());
    expect(headings.slice(0, 3)).toEqual(['Title', 'Radio Stations', 'Album']);
    const section = root.querySelectorAll('.section-box')[1];
    const row = section.querySelector<HTMLButtonElement>('.search-row.flex');
    expect(row?.textContent.trim()).toBe('Classic Vinyl HD');
    row?.click();
    expect(play).toHaveBeenCalledWith(station);

    const showAllButton = section.querySelector<HTMLButtonElement>('.search-show-all');
    expect(showAllButton?.textContent.trim()).toBe('show all (7)');
    showAllButton?.click();
    expect(showAll).toHaveBeenCalledWith('radio');
  });
});
