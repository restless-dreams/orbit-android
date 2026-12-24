import { afterAll, afterEach, describe, expect, spyOn, test } from 'bun:test';
import type { AudienceCommand } from './audience';
import { showPage } from './page-for-tests';

// What plays on the audience's screen, as the presenter's phone says: a live photo's motion muted, every time, and a
// video only while the presenter's plays, whatever the screen says of playing it with its sound.

// happy-dom lays nothing out, and a map with no size draws nothing: this one is a TV's.
const measuring = spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(() => new DOMRect(0, 0, 1280, 720));
showPage('audience.html', { '<!-- waiting -->': 'Waiting' });
const { receive } = await import('./audience');

afterEach(() => {
  receive({ type: 'end' });
});

afterAll(() => {
  measuring.mockRestore();
});

const livePhoto: AudienceCommand = {
  type: 'show',
  markdown: '# Talk\n\n## Lake\n<!-- orbit\nimage:\n  src: data:image/png;base64,iVBORw0KGgo=\n  motion: { src: https://example.com/lake.mp4, still: 0.8 }\n-->\n',
  theme: { dark: false, tokens: {} },
  focus: 'lake',
};

const video: AudienceCommand = {
  type: 'show',
  markdown: '# Talk\n\n## Clip\n[![Clip](data:image/png;base64,iVBORw0KGgo=)](media/clip.mp4)\n',
  theme: { dark: false, tokens: {} },
  baseUrl: 'http://localhost/314159/',
  focus: 'clip',
};

const motion = (): HTMLVideoElement | null => document.querySelector<HTMLVideoElement>('.orbit-viewer__motion');

/** Lets the promises settled so far run what waits on them. */
const promises = async (): Promise<void> => {
  for (let turn = 0; turn < 5; turn += 1) {
    await Promise.resolve();
  }
};

/**
 * Starts the clip playing, as the presenter does, on a screen that takes
 * its time to refuse to play it with its sound, as a browser does without a
 * press. `refuse` refuses it; `muted` says, for each time the video was
 * played, whether it was muted then.
 */
const playClip = (): { refuse: () => void; muted: boolean[]; restore: () => void } => {
  let refuse: () => void = () => undefined;

  const refusal = new Promise<void>((_resolve, reject) => {
    refuse = () => reject(Object.assign(new Error('Sound needs a press'), { name: 'NotAllowedError' }));
  });

  const muted: boolean[] = [];

  const play = spyOn(HTMLMediaElement.prototype, 'play').mockImplementation(function (this: HTMLMediaElement): Promise<void> {
    muted.push(this.muted);
    return muted.length === 1 ? refusal : Promise.resolve();
  });

  receive(video);
  receive({ type: 'media', id: 'clip', kind: 'video', playing: true, at: 0 });
  expect(muted).toEqual([false]);
  return { refuse, muted, restore: () => play.mockRestore() };
};

/** A screen whose system would rather nothing moved by itself: a live photo doesn't play as its picture shows. */
const reduceMotion = (): { mockRestore: () => void } => spyOn(window, 'matchMedia').mockImplementation((query: string) => ({ matches: query.includes('reduce'), media: query, addEventListener: () => undefined, removeEventListener: () => undefined }) as unknown as MediaQueryList);

/**
 * Plays videos as a screen does that plays those `allows`, and refuses the
 * rest their sound; `played` says, for each time a video was played,
 * whether it was muted then.
 */
const playing = (allows: (video: HTMLMediaElement) => boolean): { played: boolean[]; restore: () => void } => {
  const played: boolean[] = [];

  const play = spyOn(HTMLMediaElement.prototype, 'play').mockImplementation(function (this: HTMLMediaElement): Promise<void> {
    played.push(this.muted);

    if (!allows(this)) {
      return Promise.reject(Object.assign(new Error('Sound needs a press'), { name: 'NotAllowedError' }));
    }

    // happy-dom's videos never play: this one says it does.
    Object.defineProperty(this, 'paused', { value: false, configurable: true });
    return Promise.resolve();
  });

  return { played, restore: () => play.mockRestore() };
};

/** Shows the live photo, whose motion, on a screen with reduced motion, isn't made until it's played. */
const showWithoutMotion = (): void => {
  receive(livePhoto);
  receive({ type: 'media', id: 'lake', kind: 'image', playing: false, at: 0 });
  expect(motion()).toBeNull();
};

describe('a live photo', () => {
  test('played again on the audience\'s screen stays muted, as it played when it showed', () => {
    const play = spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue();
    receive(livePhoto);
    receive({ type: 'media', id: 'lake', kind: 'image', playing: false, at: 0 });
    expect(motion()?.muted).toBe(true);

    receive({ type: 'playback', playing: true });
    expect(motion()?.muted).toBe(true);
    expect(play.mock.contexts.every((context) => (context as HTMLMediaElement).muted)).toBe(true);

    receive({ type: 'playback', playing: true });
    expect(motion()?.muted).toBe(true);
    play.mockRestore();
  });

  test('played for the first time by the presenter, on a screen that would rather it didn\'t play as it showed, plays muted', () => {
    const reduced = reduceMotion();
    const muted = playing((video) => video.muted || true);
    showWithoutMotion();
    receive({ type: 'playback', playing: true });
    expect(motion()?.muted).toBe(true);
    expect(motion()?.paused).toBe(false);
    expect(muted.played).toEqual([false]);
    muted.restore();
    reduced.mockRestore();
  });

  test('played for the first time by the presenter, on a screen that won\'t play it with its sound, still plays, muted', async () => {
    const reduced = reduceMotion();
    const muted = playing((video) => video.muted);
    showWithoutMotion();
    receive({ type: 'playback', playing: true });
    await promises();
    expect(motion()?.muted).toBe(true);
    expect(motion()?.paused).toBe(false);
    expect(muted.played).toEqual([false, true]);
    muted.restore();
    reduced.mockRestore();
  });
});

describe('a video a screen refuses to play with its sound', () => {
  test('starts muted while the presenter\'s plays', async () => {
    const clip = playClip();
    clip.refuse();
    await promises();
    expect(clip.muted).toEqual([false, true]);
    clip.restore();
  });

  test('doesn\'t start once the presenter has paused it', async () => {
    const clip = playClip();
    receive({ type: 'playback', playing: false });
    clip.refuse();
    await promises();
    expect(clip.muted).toEqual([false]);
    clip.restore();
  });

  test('doesn\'t start once the presenter has closed it', async () => {
    const clip = playClip();
    receive({ type: 'closeMedia' });
    clip.refuse();
    await promises();
    expect(clip.muted).toEqual([false]);
    clip.restore();
  });

  test('doesn\'t start once the presentation has ended', async () => {
    const clip = playClip();
    receive({ type: 'end' });
    clip.refuse();
    await promises();
    expect(clip.muted).toEqual([false]);
    clip.restore();
  });

  test('plays again when the presenter plays it after a pause', async () => {
    const clip = playClip();
    receive({ type: 'playback', playing: false });
    clip.refuse();
    await promises();
    receive({ type: 'playback', playing: true });
    expect(clip.muted).toEqual([false, true]);
    clip.restore();
  });
});
