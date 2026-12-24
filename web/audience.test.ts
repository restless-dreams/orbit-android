import { afterAll, describe, expect, spyOn, test } from 'bun:test';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { OrbitSVGRenderer } from '@restless-dreams/orbit';
import type { AudienceCommand } from './audience';

// The audience's page as the presenter's phone drives it: its commands go in, and the map and its caption show where
// the presenter is.

// happy-dom lays nothing out, and a map with no size draws nothing: this one is a TV's.
const measuring = spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(() => new DOMRect(0, 0, 1280, 720));

// Where the map flies, and the map that flies there.
const flyTo = OrbitSVGRenderer.prototype.flyTo;
const flights: string[] = [];
let drawn: OrbitSVGRenderer | null = null;

const flying = spyOn(OrbitSVGRenderer.prototype, 'flyTo').mockImplementation(function (this: OrbitSVGRenderer, id: string): boolean {
  drawn = this;
  flights.push(id);
  return flyTo.call(this, id);
});

// The page's own elements, from its HTML, ahead of anything other tests left in the page.
const html = readFileSync(join(import.meta.dir, 'audience.html'), 'utf8');
const body = /<body[^>]*>([\s\S]*)<\/body>/.exec(html)?.[1] ?? '';
const holder = document.createElement('div');
holder.innerHTML = body;
const elements = [...holder.children];
document.body.prepend(...elements);
const { receive } = await import('./audience');

/** The map arrives where it flew: each caption on its way comes in, in the order the steps sent them. */
const settle = (): void => {
  captionsOnTheirWay.splice(0).forEach((swap) => swap());
};

afterAll(() => {
  receive({ type: 'end' });
  timing.mockRestore();
  elements.forEach((element) => element.remove());
  flying.mockRestore();
  measuring.mockRestore();
});

// The captions on their way as the map flies, held until the test says the map arrived: the page swaps a step's caption
// in a moment after it (CAPTION_SWAP in audience.ts), with a timer of that length.
const CAPTION_SWAP = 180;
const captionsOnTheirWay: (() => void)[] = [];
const setTimer = window.setTimeout;

const timing = spyOn(window, 'setTimeout').mockImplementation(((handler: TimerHandler, delay?: number, ...rest: unknown[]) => {
  if (delay === CAPTION_SWAP && typeof handler === 'function') {
    captionsOnTheirWay.push(handler as () => void);
    return 0;
  }

  return setTimer(handler, delay, ...rest);
}) as typeof window.setTimeout);

const caption = (): string => document.querySelector('.audience__title')?.textContent ?? '';

const show: AudienceCommand = {
  type: 'show',
  markdown: '# Talk\n\n## Alpha\n\nWhere it starts.\n\n## Beta\n\nWhere it goes.\n',
  theme: { dark: false, tokens: {} },
  focus: 'talk',
  captions: true,
};

describe('stepping', () => {
  test('quick steps there and back leave the map and its caption where the presenter is', () => {
    receive(show);
    receive({ type: 'step', id: 'alpha', index: 1, total: 3 });
    settle();
    expect(caption()).toBe('Alpha');

    // On to Beta and straight back to Alpha, quicker than Beta's caption comes in.
    receive({ type: 'step', id: 'beta', index: 2, total: 3 });
    receive({ type: 'step', id: 'alpha', index: 1, total: 3 });
    settle();

    expect(flights.at(-1)).toBe('alpha');
    expect(drawn?.getFocusedNode()?.id).toBe('alpha');
    expect(caption()).toBe('Alpha');
  });

  test('a step to where the map already is stays put', () => {
    receive(show);
    settle();
    const before = flights.length;
    receive({ type: 'step', id: 'talk', index: 0, total: 3 });
    settle();

    expect(flights.length).toBe(before);
    expect(caption()).toBe('Talk');

    receive({ type: 'step', id: 'beta', index: 2, total: 3 });
    receive({ type: 'step', id: 'beta', index: 2, total: 3 });
    settle();
    expect(flights.slice(before)).toEqual(['beta']);
    expect(caption()).toBe('Beta');
  });
});

describe('waiting for the presenter', () => {
  test('is out of a screen reader\'s way while a map shows, faded out as it is, and back once the map goes', async () => {
    const idle = document.querySelector<HTMLElement>('.audience__idle')!;
    receive({ type: 'end' });
    expect(idle.getAttribute('aria-hidden')).toBeNull();

    receive(show);
    await settle();
    expect(document.body.classList.contains('audience--showing')).toBe(true);
    expect(idle.getAttribute('aria-hidden')).toBe('true');

    receive({ type: 'end' });
    expect(idle.getAttribute('aria-hidden')).toBeNull();
  });
});

describe('a new map', () => {
  test('a caption on its way for the map before never shows on the new one', () => {
    receive(show);
    receive({ type: 'step', id: 'alpha', index: 1, total: 3 });
    // Another map, before Alpha's caption came in.
    receive({ type: 'show', markdown: '# Trip\n\n## Lisbon\n\nBy the river.\n', theme: { dark: false, tokens: {} }, focus: 'lisbon', captions: true });
    settle();

    expect(caption()).toBe('Lisbon');
    expect(document.querySelector('.audience__caption')?.classList.contains('audience__caption--empty')).toBe(false);
    expect(document.querySelector('.audience__caption')?.classList.contains('audience__caption--swapping')).toBe(false);
  });

  test('a command to show a map that can\'t be followed leaves the map on screen as it was', () => {
    receive(show);
    receive({ type: 'step', id: 'beta', index: 2, total: 3 });
    settle();
    const errors = spyOn(console, 'error').mockImplementation(() => undefined);

    // From anyone on a TV's network, say: a map that isn't text, and one without the app's colors.
    receive({ type: 'show', markdown: 42, theme: null } as unknown as AudienceCommand);
    receive({ type: 'show', markdown: '# Someone else\'s' } as unknown as AudienceCommand);
    const reported = errors.mock.calls.length;
    errors.mockRestore();

    expect(reported).toBe(2);
    expect(document.body.classList.contains('audience--showing')).toBe(true);
    expect(document.querySelector('#map svg')).not.toBeNull();
    expect(drawn?.getFocusedNode()?.id).toBe('beta');
    expect(caption()).toBe('Beta');
  });
});

describe('in a browser in the room', () => {
  test('people can pinch to zoom, which fights nothing: the map on the page takes no touch of its own', () => {
    const viewport = /<meta name="viewport" content="([^"]*)"/.exec(html)?.[1] ?? '';
    expect(viewport).toContain('width=device-width');
    expect(viewport).not.toMatch(/user-scalable\s*=\s*(no|0)|maximum-scale/);

    // Orbit's still map leaves touches to the browser (touch-action: auto in its styles), its zoom included.
    receive(show);
    settle();
    expect(document.querySelector('#map .orbit--static')).not.toBeNull();
  });
});

describe('a link to another map', () => {
  test('shows as its words, never a link that goes nowhere: on a TV, a browser in the room and a web page alike', () => {
    receive({
      ...show,
      markdown: '---\norbitId: k7q2m9x4fd\n---\n\n# Talk\n\n## [Flights](orbit:a000000000#x3f9k2)\n\nSee [the budget](orbit:a000000000) and [the web](https://example.com).\n',
      focus: 'flights',
    });
    settle();
    const note = document.querySelector('.audience__note');

    expect(caption()).toBe('Flights');
    expect(note?.textContent).toContain('See the budget and the web.');
    expect([...(note?.querySelectorAll('a') ?? [])].map((link) => link.getAttribute('href'))).toEqual(['https://example.com']);
    expect(document.body.innerHTML).not.toContain('orbit:a000000000');
  });
});
