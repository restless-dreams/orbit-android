import { describe, expect, test } from 'bun:test';
import { parseOrbit, serializeOrbitMarkdown } from '@restless-dreams/orbit';
import type { OrbitNode } from '@restless-dreams/orbit';
import { anchorOf } from './map-links';
import { splitOf } from './split';
import type { Split, SplitRequest } from './split';

const TRIP = `---
title: Trip to Oaxaca
theme: night
tags: [travel]
progressRings: false
orbitId: k7q2m9x4fd
---

# 🌮 Trip to Oaxaca

## ✈️ Flights <!-- orbit anchor: x3f9k2 -->
Book early. See [the hotels](#hotels), and \`[not this](#hotels)\`.
![Gate](media/gate.jpg)
<!-- orbit status: done -->

### Outbound <!-- orbit anchor: b5n2k8 -->
<!-- orbit link: "#budget" -->

### Return
See [the outbound flight](#outbound) and [the flights](#flights).

## Hotels
Near [the return](#return).

## Budget
<!-- orbit link: "#outbound" -->
`;

const REQUEST: SplitRequest = { id: 'flights', orbitId: 'n4w8m2q7cz', sourceId: 'k7q2m9x4fd', replacing: 'k7q2m9x4fd' };

/** A map's text as the page has it, as orbit-md: a YAML map's as Orbit writes it. */
const asWritten = (text: string): string => (text.trimStart().startsWith('#') || text.startsWith('---') ? text : serializeOrbitMarkdown(parseOrbit(text)));

const split = (text: string, request: SplitRequest = REQUEST): Split => {
  const result = splitOf(parseOrbit(asWritten(text)), request, asWritten(text));

  if ('refused' in result) {
    throw new Error(`Refused: ${result.refused}`);
  }

  return result;
};

/** The idea of `root` at its names' path, as Orbit reads them. */
const at = (root: OrbitNode, ...texts: string[]): OrbitNode => {
  let node = root;

  for (const text of texts) {
    const next = node.children.find((child) => child.text === text);

    if (!next) {
      throw new Error(`No ${text} under ${node.text}`);
    }

    node = next;
  }

  return node;
};

const changeOf = (made: Split, id: string): Record<string, unknown> | undefined => made.changes.find((change) => change.id === id)?.changes as Record<string, unknown> | undefined;

describe("an idea's branch made a map of its own", () => {
  test('the new map is the idea with everything under it: its note, picture, status and link, and the ideas with their anchors', () => {
    const made = split(TRIP);
    const map = parseOrbit(made.markdown);

    expect(map.root.text).toBe('Flights');
    expect(map.root.icon).toBe('✈️');
    expect(map.root.status).toBe('done');
    expect(map.root.image?.src).toBe('media/gate.jpg');
    expect(map.root.note).toContain('Book early.');
    expect(map.root.children.map((child) => child.text)).toEqual(['Outbound', 'Return']);
    expect(anchorOf(at(map.root, 'Outbound'))).toBe('b5n2k8');
    expect(made.count).toBe(2);
  });

  test("the stub keeps its anchor, and the new map's center doesn't take it", () => {
    const made = split(TRIP);

    expect(anchorOf(parseOrbit(made.markdown).root)).toBeNull();
    expect(changeOf(made, 'flights')?.attrs).toEqual({ anchor: 'x3f9k2' });
  });

  test('the stub leads to the new map, and lets go of what went there, keeping its text, icon and color', () => {
    const stub = changeOf(split(TRIP), 'flights');

    expect(stub?.link).toBe('orbit:n4w8m2q7cz');
    expect(Object.keys(stub ?? {})).toEqual(expect.arrayContaining(['note', 'image', 'status', 'files', 'collapsed']));
    expect(stub?.note).toBeUndefined();
    expect(stub?.image).toBeUndefined();
    expect(stub).not.toHaveProperty('text');
    expect(stub).not.toHaveProperty('icon');
    expect(stub).not.toHaveProperty('color');
  });

  test('the ideas under the idea go from this map, the idea stays', () => {
    expect(split(TRIP).removed).toEqual(['outbound', 'return']);
  });

  test("takes this map's style and its own link id, never its title, tags or its own id", () => {
    const map = parseOrbit(split(TRIP).markdown);

    expect(map.options.theme).toBe('night');
    expect(map.options.title).toBeUndefined();
    expect(map.extra?.orbitId).toBe('n4w8m2q7cz');
    expect(map.extra?.progressRings).toBe(false);
    expect(map.extra?.tags).toBeUndefined();
  });

  test("a link from the rest of the map into the branch leads to the new map's idea, anchored there", () => {
    const made = split(TRIP);
    const outbound = at(parseOrbit(made.markdown).root, 'Outbound');
    const hotels = changeOf(made, 'hotels');
    const returning = anchorOf(at(parseOrbit(made.markdown).root, 'Return'));

    // Budget's link: Outbound has its anchor already. (Budget gets one too: Outbound links back to it.)
    expect(changeOf(made, 'budget')?.link).toBe('orbit:n4w8m2q7cz#b5n2k8');
    expect(anchorOf(outbound)).toBe('b5n2k8');
    // Hotels' note: Return gets an anchor of its own in the new map.
    expect(returning).toMatch(/^[a-z][a-z0-9]{5}$/);
    expect(hotels?.note).toBe(`Near [the return](orbit:n4w8m2q7cz#${returning}).`);
  });

  test("a link from the branch to the rest of the map leads back here, its target anchored here, and the center's link to the whole map", () => {
    const made = split(TRIP.replace('See [the outbound flight]', 'See [the trip](#trip-to-oaxaca), [the outbound flight]'));
    const map = parseOrbit(made.markdown);
    const hotels = changeOf(made, 'hotels')?.attrs as { anchor: string };
    const budget = changeOf(made, 'budget');

    expect(map.root.note).toContain(`See [the hotels](orbit:k7q2m9x4fd#${hotels.anchor}), and \`[not this](#hotels)\`.`);
    expect(at(map.root, 'Outbound').link).toBe(`orbit:k7q2m9x4fd#${(budget?.attrs as { anchor: string }).anchor}`);
    expect(at(map.root, 'Return').note).toBe('See [the trip](orbit:k7q2m9x4fd), [the outbound flight](#outbound) and [the flights](#flights).');
  });

  test('links within the branch, and to the stub from the rest, stay as they are', () => {
    const made = split(TRIP.replace('## Hotels\nNear [the return](#return).', '## Hotels\nNear [the flights](#flights).'));

    expect(at(parseOrbit(made.markdown).root, 'Return').note).toContain('[the outbound flight](#outbound) and [the flights](#flights)');
    expect(changeOf(made, 'hotels')).toEqual({ attrs: { anchor: expect.any(String) } });
  });

  test("this map keeps its link id; one without gets the one it's given, only once a link leads back into it", () => {
    expect(split(TRIP).orbitId).toBeNull();

    const unnamed = TRIP.replace('orbitId: k7q2m9x4fd\n', '');
    expect(split(unnamed, { ...REQUEST, replacing: null }).orbitId).toBe('k7q2m9x4fd');

    const apart = `# Trip\n\n## Flights\n\n### Outbound\n\n## Hotels\n`;
    expect(split(apart, { ...REQUEST, replacing: null }).orbitId).toBeNull();
  });

  test('a link with a title, or written in angle brackets, crosses as any link does, both ways, its title kept', () => {
    const text = '# Trip\n\n## Flights\n\n### Outbound\nBack to [the hotels](<#hotels> \'Hotels\').\n\n## Hotels\nSee [the outbound flight](#outbound "Outbound"),\n[it](\n  #outbound\n  (Outbound)\n) and [not this](#outbound "unclosed.\n';
    const made = split(text);
    const outbound = anchorOf(at(parseOrbit(made.markdown).root, 'Outbound'));
    const hotels = (changeOf(made, 'hotels')?.attrs as { anchor: string }).anchor;

    expect(changeOf(made, 'hotels')?.note).toBe(
      `See [the outbound flight](orbit:n4w8m2q7cz#${outbound} "Outbound"),\n[it](\n  orbit:n4w8m2q7cz#${outbound}\n  (Outbound)\n) and [not this](#outbound "unclosed.`,
    );
    expect(at(parseOrbit(made.markdown).root, 'Outbound').note).toBe(`Back to [the hotels](<orbit:k7q2m9x4fd#${hotels}> 'Hotels').`);
  });

  test("a link's title stays as written, a link in it too, and a title with a blank line in it makes no link", () => {
    const titled = '# Trip\n\n## Flights\n\n### Outbound\n\n## Hotels\nSee [x](#hotels "see ](#outbound)").\n';
    const blank = '# Trip\n\n## Flights\n\n### Outbound\n\n## Hotels\nSee [x](#outbound "one\n\ntwo").\n';

    expect(changeOf(split(titled), 'hotels')).toBeUndefined();
    expect(changeOf(split(blank), 'hotels')).toBeUndefined();
  });

  test('ideas that share an anchor: links by it still land on the first, through the stub once it moves, and on the same one after', () => {
    // Outbound is the first with it, so links land there: Hotels takes one of its own, and those links find Outbound through the stub.
    const moving = split('# Trip\n\n## Flights\n\n### Outbound <!-- orbit anchor: same1 -->\n\n## Hotels <!-- orbit anchor: same1 -->\n');
    const hotels = (changeOf(moving, 'hotels')?.attrs as { anchor: string }).anchor;

    expect(anchorOf(at(parseOrbit(moving.markdown).root, 'Outbound'))).toBe('same1');
    expect(hotels).toMatch(/^[a-z][a-z0-9]{5}$/);
    expect(hotels).not.toBe('same1');

    // Hotels is the first: it keeps it, and the links by it land there as before.
    const staying = split('# Trip\n\n## Hotels <!-- orbit anchor: same1 -->\n\n## Flights\n\n### Outbound <!-- orbit anchor: same1 -->\n');
    expect(changeOf(staying, 'hotels')).toBeUndefined();

    // The stub is the first: it keeps it, before Hotels, as before.
    const stub = split('# Trip\n\n## Flights <!-- orbit anchor: same1 -->\n\n### Outbound\n\n## Hotels <!-- orbit anchor: same1 -->\n');
    expect(changeOf(stub, 'hotels')).toBeUndefined();
    expect((changeOf(stub, 'flights')?.attrs as { anchor: string }).anchor).toBe('same1');
  });

  test('a plain note, code and comments hold no links to change', () => {
    const text = '# Trip\n\n## Flights\n\n### Outbound\n\n## Hotels\n```\n[x](#outbound)\n```\n<!-- [y](#outbound) -->\n';
    const plain = '# Trip\n\n## Flights\n\n### Outbound\n\n## Hotels\n<!-- orbit noteFormat: plain -->\nSee [x](#outbound)\n';

    expect(changeOf(split(text), 'hotels')).toBeUndefined();
    expect(changeOf(split(plain), 'hotels')).toBeUndefined();
  });

  test('an idea whose id repeats another keeps it as the new center, so links to it still find it', () => {
    const made = split('# Trip\n\n## Notes\n\n## Plans\n\n### Notes\nSee [these](#notes-2).\n\n#### Call\n', { ...REQUEST, id: 'notes-2' });
    const map = parseOrbit(made.markdown);

    expect(map.root.id).toBe('notes-2');
    expect(map.root.note).toBe('See [these](#notes-2).');
  });

  test("a YAML map's branch makes a map of its own too", () => {
    const yaml = 'title: Trip\norbitId: k7q2m9x4fd\nnodes:\n  - text: Trip\n    children:\n      - text: Flights\n        anchor: x3f9k2\n        note: See [hotels](#hotels)\n        children:\n          - text: Outbound\n      - text: Hotels\n';
    const made = split(yaml);
    const map = parseOrbit(made.markdown);

    expect(map.root.text).toBe('Flights');
    expect(map.root.children.map((child) => child.text)).toEqual(['Outbound']);
    expect(map.root.note).toMatch(/^See \[hotels\]\(orbit:k7q2m9x4fd#[a-z][a-z0-9]{5}\)$/);
    expect(changeOf(made, 'flights')?.attrs).toEqual({ anchor: 'x3f9k2' });
  });

  test("carries the branch's lines as written: comments Orbit doesn't read go with their ideas, under headings and list items", () => {
    const map = `# Trip

## Flights
<!-- Ask Ana which airline she used -->
Book early.

### Outbound
<!-- seat 14A, window -->

- Taxi to the airport
  <!-- 6:00, not later -->
  - Call the cab

## Hotels
<!-- the one by the zócalo -->
`;
    const made = split(map, { ...REQUEST, id: 'flights' });

    for (const comment of ['<!-- Ask Ana which airline she used -->', '<!-- seat 14A, window -->', '<!-- 6:00, not later -->']) {
      expect(made.markdown).toContain(comment);
    }

    expect(made.markdown).not.toContain('zócalo');
    expect(made.markdown).toContain('\n## Outbound\n<!-- seat 14A, window -->\n\n- Taxi to the airport\n  <!-- 6:00, not later -->\n  - Call the cab\n');

    const item = split(map, { ...REQUEST, id: 'taxi-to-the-airport' });
    expect(item.markdown).toContain('# Taxi to the airport\n<!-- 6:00, not later -->\n- Call the cab\n');
    expect(parseOrbit(item.markdown).root.children.map((child) => child.text)).toEqual(['Call the cab']);
  });

  test('refuses a branch whose lines would read otherwise as a map of their own, rather than lose any of it', () => {
    const map = '# Trip\n\n## Packing\n\n- Bag\n  ## Small things\n  - Socks\n\n## Hotels\n';
    const document = parseOrbit(map);

    expect(splitOf(document, { ...REQUEST, id: 'bag' }, map)).toEqual({ refused: 'written' });
  });

  test("splits an idea with a comment on its own title line, which its stub keeps, and leaves an ancestor's note after the branch to it", () => {
    const titled = split('# Trip\n\n## Flights <!-- todo -->\n### Outbound\n- taxi\n\n## Hotels\n', { ...REQUEST, id: 'flights' });
    expect(titled.markdown).toContain('# Flights\n');

    const late = '# Trip\n\n## Flights\n- Outbound\n  - Taxi\n    - Cab\n\n  More about the way out. <!-- late -->\n- Return\n';
    const made = split(late, { ...REQUEST, id: 'taxi' });
    expect(parseOrbit(made.markdown).root.children.map((child) => child.text)).toEqual(['Cab']);
  });

  test("finds a hand-written link's idea as Orbit does, its accents and capitals aside", () => {
    const made = split('# Boda\n\n## Fiesta\n### Música\n\n## Invitados\nPregunta por [la música](#Música).\n', { ...REQUEST, id: 'fiesta' });
    const anchor = (parseOrbit(made.markdown).root.children[0].attrs as { anchor: string }).anchor;

    expect(changeOf(made, 'invitados')?.note).toBe(`Pregunta por [la música](orbit:n4w8m2q7cz#${anchor}).`);
  });

  test('refuses the center, an idea with nothing under it, and one the map no longer has', () => {
    const document = parseOrbit(TRIP);

    expect(splitOf(document, { ...REQUEST, id: 'trip-to-oaxaca' }, TRIP)).toEqual({ refused: 'center' });
    expect(splitOf(document, { ...REQUEST, id: 'hotels' }, TRIP)).toEqual({ refused: 'leaf' });
    expect(splitOf(document, { ...REQUEST, id: 'gone' }, TRIP)).toEqual({ refused: 'idea' });
  });

  test('leaves the map it works on as it is', () => {
    const document = parseOrbit(TRIP);
    split(TRIP);
    splitOf(document, REQUEST, TRIP);

    expect(at(document.root, 'Flights').children).toHaveLength(2);
    expect(at(document.root, 'Hotels').note).toBe('Near [the return](#return).');
    expect(anchorOf(at(document.root, 'Flights', 'Return'))).toBeNull();
  });
});
