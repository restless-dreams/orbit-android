import { afterAll, describe, expect, spyOn, test } from 'bun:test';
import type { Command, Message } from './bridge';

// The map's page as the app drives it for links between maps: opening at a link's idea, writing a link's id and
// anchor on the map on screen, keeping anchors as earlier text comes back, and ideas arriving without taken anchors.

const posted: Message[] = [];
const listeners: ((event: MessageEvent<string>) => void)[] = [];

window.orbitNative = {
  postMessage: (message) => {
    posted.push(JSON.parse(message) as Message);
  },
  addEventListener: (_type, listener) => {
    listeners.push(listener);
  },
};

// happy-dom lays nothing out, and a map with no size draws nothing: this one is a phone's.
const measuring = spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(() => new DOMRect(0, 0, 412, 700));
document.body.appendChild(document.createElement('div')).id = 'map';
await import('./bridge');

afterAll(() => {
  send({ type: 'unload' });
  measuring.mockRestore();
});

const send = (command: Command): void => {
  for (const listener of listeners) {
    listener(new MessageEvent('message', { data: JSON.stringify(command) }));
  }
};

/** What the page posted of `type` after the first `from` messages. */
const postedOf = <Type extends Message['type']>(type: Type, from: number): Extract<Message, { type: Type }>[] => {
  return posted.slice(from).filter((message): message is Extract<Message, { type: Type }> => message.type === type);
};

const load = (markdown: string, fragment: string | null = null, place: { path: number[]; name: string } | null = null): void => {
  send({ type: 'load', markdown, theme: { dark: false, tokens: {} }, settings: { haptics: false, snap: false, longPressDelay: 400 }, mapId: 'trip', revision: 1, fragment, place });
};

/** The answer to job `job`, posted after the first `from` messages. */
const answerTo = (job: number, from: number): Extract<Message, { type: 'result' }> | undefined => postedOf('result', from).find((result) => result.job === job);

const TRIP = '---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n\n## Hotels\n';

describe("a link's fragment", () => {
  test('opens the map at the idea with that anchor, and the page says which it found', () => {
    const from = posted.length;
    load(TRIP, 'x3f9k2');

    expect(postedOf('ready', from)[0]?.fragment).toEqual({ fragment: 'x3f9k2', id: 'flights' });
  });

  test('finds an idea by its Orbit id when no idea has that anchor, and says when the map has none', () => {
    let from = posted.length;
    load(TRIP, 'hotels');
    expect(postedOf('ready', from)[0]?.fragment).toEqual({ fragment: 'hotels', id: 'hotels' });

    from = posted.length;
    load(TRIP, 'gone');
    expect(postedOf('ready', from)[0]?.fragment).toEqual({ fragment: 'gone', id: null });
  });

  test('says nothing of one when the map opens without a link', () => {
    const from = posted.length;
    load(TRIP);

    expect(postedOf('ready', from)[0]).not.toHaveProperty('fragment');
  });

  test('is found on the map on screen too, for a link to an idea of the same map', () => {
    load(TRIP);
    const from = posted.length;
    send({ type: 'find', job: 41, fragment: 'x3f9k2' });
    send({ type: 'find', job: 42, fragment: 'nowhere' });

    expect(answerTo(41, from)?.value).toEqual({ id: 'flights' });
    expect(answerTo(42, from)?.value).toEqual({ id: null });
  });
});

describe('a link followed back to the idea that holds it', () => {
  test('opens the map at the idea at that place, while it has that name, and the page says which it found', () => {
    let from = posted.length;
    load(TRIP, null, { path: [1], name: 'Hotels' });
    expect(postedOf('ready', from)[0]?.place).toEqual({ id: 'hotels' });

    from = posted.length;
    load(TRIP, null, { path: [1], name: 'Flights' });
    expect(postedOf('ready', from)[0]?.place).toEqual({ id: null });

    from = posted.length;
    load(TRIP, null, { path: [4, 2], name: 'Hotels' });
    expect(postedOf('ready', from)[0]?.place).toEqual({ id: null });
  });
});

describe("an idea's branch made a map of its own", () => {
  const SPLIT = '---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\nSee [hotels](#hotels).\n\n### Outbound\n\n### Return\n\n## Hotels\n<!-- orbit link: "#return" -->\n';
  const request = { id: 'flights', orbitId: 'n4w8m2q7cz', sourceId: 'k7q2m9x4fd', replacing: 'k7q2m9x4fd' };

  test('is worked out without changing the map, then made as one save, a step to undo, before its answer', () => {
    load(SPLIT);
    const from = posted.length;
    send({ type: 'planSplit', job: 91, ...request });
    const planned = answerTo(91, from)?.value as { markdown: string; count: number; refused: null };

    expect(planned.count).toBe(2);
    expect(planned.markdown).toContain('orbitId: n4w8m2q7cz');
    expect(planned.markdown).toMatch(/^# Flights\nSee \[hotels\]\(orbit:k7q2m9x4fd#[a-z][a-z0-9]{5}\)\./m);
    expect(postedOf('saved', from)).toEqual([]);

    send({ type: 'split', job: 92 });
    const saved = postedOf('saved', from);

    expect(answerTo(92, from)?.value).toEqual({ refused: null });
    expect(saved.map((save) => save.kind)).toEqual(['split']);
    expect(posted.indexOf(saved[0])).toBeLessThan(posted.indexOf(answerTo(92, from)!));
    expect(saved[0].markdown).toMatch(/^## \[Flights\]\(orbit:n4w8m2q7cz\) <!-- orbit anchor: x3f9k2 -->$/m);
    expect(saved[0].markdown).not.toContain('Outbound');
    // The stub's note went to the new map's center.
    expect(saved[0].markdown).not.toContain('See [hotels]');
    expect(saved[0].markdown).toMatch(/link: "orbit:n4w8m2q7cz#[a-z][a-z0-9]{5}"|\[Hotels\]\(orbit:n4w8m2q7cz#/);
    expect(saved[0].markdown).toMatch(/## \[?Hotels.*anchor: [a-z][a-z0-9]{5}/);
  });

  test('is left undone on a map that changed since it was worked out, and made only once', () => {
    load(SPLIT);
    let from = posted.length;
    send({ type: 'planSplit', job: 93, ...request });
    send({ type: 'add', parentId: 'hotels', node: { text: 'Late' } });
    send({ type: 'split', job: 94 });

    expect(answerTo(94, from)?.value).toEqual({ refused: 'changed' });
    expect(postedOf('saved', from).map((save) => save.kind)).toEqual(['add']);

    from = posted.length;
    send({ type: 'split', job: 95 });
    expect(answerTo(95, from)?.value).toEqual({ refused: 'changed' });
  });

  test("keeps every comment the branch has, in the new map, and the rest of the map's where they were", () => {
    const map = '# Trip\n\n## Flights\n\n### Outbound\n<!-- seat 14A, window -->\n\n- Taxi\n  <!-- 6:00, not later -->\n\n## Hotels\n<!-- by the zócalo -->\n';
    load(map);
    const from = posted.length;
    send({ type: 'planSplit', job: 101, ...request });
    send({ type: 'split', job: 102 });
    const planned = answerTo(101, from)?.value as { markdown: string };
    const saved = postedOf('saved', from)[0]?.markdown ?? '';

    expect(planned.markdown).toContain('## Outbound\n<!-- seat 14A, window -->\n\n- Taxi\n  <!-- 6:00, not later -->\n');
    expect(saved).toContain('## Hotels\n<!-- by the zócalo -->');
    expect(saved).not.toContain('seat 14A');
  });

  test('asked to forget a split, never makes it, and says whether the last one was made', () => {
    load(SPLIT);
    let from = posted.length;
    send({ type: 'planSplit', job: 103, ...request });
    send({ type: 'split', job: 104, forget: true });
    send({ type: 'split', job: 105 });

    expect(answerTo(104, from)?.value).toEqual({ refused: 'changed' });
    expect(answerTo(105, from)?.value).toEqual({ refused: 'changed' });
    expect(postedOf('saved', from)).toEqual([]);

    from = posted.length;
    send({ type: 'planSplit', job: 106, ...request });
    send({ type: 'split', job: 107 });
    send({ type: 'split', job: 108, forget: true });

    expect(answerTo(107, from)?.value).toEqual({ refused: null });
    expect(answerTo(108, from)?.value).toEqual({ refused: null });
  });

  test("is refused for the center, an idea with nothing under it, and on a map that can't be changed", () => {
    load(SPLIT);
    const from = posted.length;
    send({ type: 'planSplit', job: 96, ...request, id: 'trip' });
    send({ type: 'planSplit', job: 97, ...request, id: 'hotels' });
    send({ type: 'lock', reason: 'deleted' });
    send({ type: 'planSplit', job: 98, ...request });

    expect(answerTo(96, from)?.value).toEqual({ markdown: null, count: 0, refused: 'center' });
    expect(answerTo(97, from)?.value).toEqual({ markdown: null, count: 0, refused: 'leaf' });
    expect(answerTo(98, from)?.value).toEqual({ markdown: null, count: 0, refused: 'locked' });
    send({ type: 'lock', reason: null });
  });
});

describe('a link to the map on screen', () => {
  test("gives the map its id and the idea an anchor in one save that isn't a step to undo", () => {
    load('# Trip\n\n## Flights <!-- orbit owner: Ana -->\n\n## Hotels\n');
    const from = posted.length;
    send({ type: 'link', job: 51, orbitId: 'k7q2m9x4fd', path: [1], id: null, name: 'Hotels', anchor: 'h7q2p1' });
    const saved = postedOf('saved', from);

    expect(answerTo(51, from)?.value).toEqual({ orbitId: 'k7q2m9x4fd', anchor: 'h7q2p1', refused: null });
    expect(saved.map((save) => save.kind)).toEqual(['link']);
    expect(saved[0].markdown).toBe('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit owner: Ana -->\n\n## Hotels <!-- orbit anchor: h7q2p1 -->\n');
    // The save comes before the answer, so the app has the text when it hears the link is made.
    expect(posted.indexOf(saved[0])).toBeLessThan(posted.indexOf(answerTo(51, from)!));
  });

  test('made twice in a row gives the map one id: the second keeps the one the first gave it', () => {
    load('# Trip\n\n## Flights\n\n## Hotels\n');
    const from = posted.length;
    // The app read the map without an id both times, as its save of the first was still on its way.
    send({ type: 'link', job: 55, orbitId: 'a000000000', replacing: null, path: [0], id: null, name: 'Flights', anchor: 'f1f1f1' });
    send({ type: 'link', job: 56, orbitId: 'b000000000', replacing: null, path: [1], id: null, name: 'Hotels', anchor: 'h1h1h1' });

    expect(answerTo(55, from)?.value).toEqual({ orbitId: 'a000000000', anchor: 'f1f1f1', refused: null });
    expect(answerTo(56, from)?.value).toEqual({ orbitId: 'a000000000', anchor: 'h1h1h1', refused: null });
    expect(postedOf('saved', from).at(-1)?.markdown).toContain('orbitId: a000000000');
  });

  test('by its Orbit id keeps the anchor an idea has, and saves nothing when nothing changed', () => {
    load(TRIP);
    const from = posted.length;
    send({ type: 'link', job: 52, orbitId: 'k7q2m9x4fd', path: null, id: 'flights', name: null, anchor: 'b2b2b2' });

    expect(answerTo(52, from)?.value).toEqual({ orbitId: 'k7q2m9x4fd', anchor: 'x3f9k2', refused: null });
    expect(postedOf('saved', from)).toEqual([]);
  });

  test("is refused for an idea named otherwise now, and on a map that can't be changed", () => {
    load(TRIP);
    let from = posted.length;
    send({ type: 'link', job: 53, orbitId: null, path: [1], id: null, name: 'Flights', anchor: 'c3c3c3' });

    expect(answerTo(53, from)?.value).toEqual({ orbitId: null, anchor: null, refused: 'idea' });
    expect(postedOf('saved', from)).toEqual([]);

    send({ type: 'lock', reason: 'deleted' });
    from = posted.length;
    send({ type: 'link', job: 54, orbitId: null, path: [1], id: null, name: 'Hotels', anchor: 'c3c3c3' });
    expect(answerTo(54, from)?.error).toBeDefined();
    expect(postedOf('saved', from)).toEqual([]);
  });
});

describe('earlier text coming back', () => {
  test('keeps the id and the anchors of ideas still there, in a save that says which restore it kept them for', () => {
    load(TRIP);
    const from = posted.length;
    send({ type: 'restore', markdown: '# Trip\n\n## Flights\n', revision: 1, keep: { from: [TRIP], step: 3 } });
    const saved = postedOf('saved', from);

    expect(saved.map(({ kind, kept }) => ({ kind, kept }))).toEqual([{ kind: 'kept', kept: 3 }]);
    expect(saved[0].markdown).toBe('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n');
  });

  test('a YAML map coming back keeps them too, written as orbit-md as any save of the page is', () => {
    load(TRIP);
    const from = posted.length;
    send({ type: 'restore', markdown: 'title: Trip\nnodes:\n  - text: Trip\n    children:\n      - text: Flights\n', revision: 1, keep: { from: [TRIP], step: 6 } });

    expect(postedOf('saved', from)[0]?.markdown).toContain('## Flights <!-- orbit anchor: x3f9k2 -->');
  });

  test('says so when nothing was lost, and is never saved then, nor when the app keeps nothing', () => {
    load(TRIP);
    const from = posted.length;
    send({ type: 'restore', markdown: TRIP, revision: 1, keep: { from: [TRIP], step: 4 } });
    send({ type: 'restore', markdown: '# Trip\n\n## Flights\n', revision: 1 });

    expect(postedOf('saved', from)).toEqual([]);
    expect(postedOf('kept', from).map(({ step }) => step)).toEqual([4]);
  });

  test("is answered on a map that can't be changed, which nothing is saved over", () => {
    load(TRIP);
    send({ type: 'lock', reason: 'deleted' });
    const from = posted.length;
    send({ type: 'restore', markdown: '# Trip\n\n## Flights\n', revision: 1, keep: { from: [TRIP], step: 7 } });

    expect(postedOf('saved', from)).toEqual([]);
    expect(postedOf('kept', from).map(({ step }) => step)).toEqual([7]);
    send({ type: 'lock', reason: null });
  });

  test("of a map no screen shows is kept as a job's, and Orbit writes it", () => {
    const from = posted.length;
    send({ type: 'keepLinks', job: 71, markdown: '# Trip\n\n## Flights\n', from: [TRIP] });
    send({ type: 'keepLinks', job: 72, markdown: TRIP, from: [TRIP] });

    expect(answerTo(71, from)?.value).toEqual({ markdown: '---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n' });
    expect(answerTo(72, from)?.value).toEqual({ markdown: null });
  });
});

describe('ideas arriving in a map', () => {
  test('a duplicate leaves its anchor to the idea it copies, the ideas under it too', () => {
    load('# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n- Outbound <!-- orbit anchor: o1o1o1, owner: Ana -->\n');
    const from = posted.length;
    send({ type: 'duplicate', id: 'flights' });
    const markdown = postedOf('saved', from)[0]?.markdown ?? '';

    expect(markdown.match(/anchor: x3f9k2/g)).toHaveLength(1);
    expect(markdown.match(/anchor: o1o1o1/g)).toHaveLength(1);
    expect(markdown.match(/owner: Ana/g)).toHaveLength(2);
  });

  test('caught on the go, never takes an anchor the map has', () => {
    const from = posted.length;
    send({ type: 'addIdeas', job: 81, markdown: TRIP, text: '# Flights <!-- orbit anchor: x3f9k2 -->\n\n## Again <!-- orbit anchor: a9a9a9 -->\n', parentId: null });
    const markdown = String(answerTo(81, from)?.value ?? '');

    expect(markdown.match(/anchor: x3f9k2/g)).toHaveLength(1);
    expect(markdown).toContain('anchor: a9a9a9');
  });

  test("pasted, keeps its anchor only when no idea of the map has it, so a cut and paste keeps it", () => {
    load(TRIP);
    const from = posted.length;
    send({ type: 'paste', job: 61, parentId: 'trip', text: '# Flights <!-- orbit anchor: x3f9k2 -->\n\n## Moved <!-- orbit anchor: m0m0m0 -->\n' });
    const markdown = postedOf('saved', from)[0]?.markdown ?? '';

    expect(markdown.match(/anchor: x3f9k2/g)).toHaveLength(1);
    expect(markdown).toContain('anchor: m0m0m0');
  });
});
