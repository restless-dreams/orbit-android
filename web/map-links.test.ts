import { describe, expect, test } from 'bun:test';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { exportOPML, parseOrbit, renderPrintLayout, serializeOrbitMarkdown } from '@restless-dreams/orbit';
import type { OrbitNode } from '@restless-dreams/orbit';
import { aboutAppSettings } from './look';
import { anchorOf, findFragment, idText, keptLinks, linkedDocument, linkedId, linkTarget, named, newAnchor, withoutTakenAnchors } from './map-links';
import { orbitPath } from './orbit-build';

/** A case of map-links.json: a map's text, and what Orbit reads in it, which the app's light reading reads too (MapTextLinksTest). */
interface LinksCase {
  why: string;
  text: string;
  orbitId: string | null;
  anchors: { anchor: string; path: number[] }[];
  links: { url: string; path: number[]; inNote: boolean }[];
}

const CASES = JSON.parse(readFileSync(join(import.meta.dir, '../app/src/test/resources/map-links.json'), 'utf8')) as LinksCase[];

/** How Orbit finds a node's `#id` links (its own, then its note's, never in code, comments or a plain note), at ORBIT_PATH. */
const { nodeLinksOf } = (await import(join(orbitPath, 'src/core/node-links.ts'))) as { nodeLinksOf: (node: OrbitNode) => string[] };

/** A mark that makes an `orbit:` link one Orbit finds as it finds `#id` links. */
const MARK = '#orbit-link-';

/** What Orbit reads in `text`: the map's link id, the anchors, and the links to maps, each with where its idea is. */
const readByOrbit = (text: string): Omit<LinksCase, 'why' | 'text'> => {
  const document = parseOrbit(text);
  const anchors: LinksCase['anchors'] = [];
  const links: LinksCase['links'] = [];

  const visit = (node: OrbitNode, path: number[]): void => {
    const anchor = anchorOf(node);

    if (anchor !== null) {
      anchors.push({ anchor, path });
    }

    // Orbit's own finding of links in a node, with its orbit: links marked as #id ones: where Orbit sees links, and only there.
    const own = node.link?.startsWith('orbit:') ?? false;
    const marked = { ...node, link: own ? MARK + node.link : undefined, note: node.note?.replaceAll('](orbit:', `](${MARK}orbit:`) };
    nodeLinksOf(marked)
      .filter((href) => href.startsWith(MARK))
      .forEach((href, index) => links.push({ url: href.slice(MARK.length), path, inNote: !(own && index === 0) }));

    node.children.forEach((child, index) => visit(child, [...path, index]));
  };

  visit(document.root, []);
  return { orbitId: idText(document.extra?.orbitId), anchors, links };
};

describe("the app's light reading of links", () => {
  test('finds what Orbit finds in each case the app reads too: ids, anchors and links, where the ideas are', () => {
    for (const { why, text, ...expected } of CASES) {
      expect({ why, ...readByOrbit(text) }).toEqual({ why, ...expected });
    }
  });
});

describe("a link's fragment", () => {
  const MAP = parseOrbit('# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n\n## Hotels\n\n## Copy <!-- orbit anchor: x3f9k2 -->\n').root;

  test('finds the idea with that anchor, the first in reading order, else the one with that Orbit id', () => {
    expect(findFragment(MAP, 'x3f9k2')?.text).toBe('Flights');
    expect(findFragment(MAP, 'hotels')?.text).toBe('Hotels');
    expect(findFragment(MAP, 'Hotels')?.text).toBe('Hotels');
    expect(findFragment(MAP, 'nowhere')).toBeNull();
    expect(findFragment(MAP, '')).toBeNull();
  });
});

describe('making a link', () => {
  test('anchors the idea at its place, merged into its attributes, and gives the map its id', () => {
    const document = parseOrbit('---\ntitle: Trip\n---\n\n# Trip\n\n## Flights <!-- orbit owner: Ana -->\n');
    const { document: linked, linked: result } = linkedDocument(document, { orbitId: 'k7q2m9x4fd', path: [0], name: 'Flights', anchor: 'x3f9k2' });
    const written = serializeOrbitMarkdown(linked);

    expect(result).toEqual({ orbitId: 'k7q2m9x4fd', anchor: 'x3f9k2', refused: null });
    expect(written).toContain('orbitId: k7q2m9x4fd');
    expect(written).toContain('## Flights <!-- orbit owner: Ana, anchor: x3f9k2 -->');
  });

  test('keeps the anchor an idea has, and gives a new one when another idea has the one asked for', () => {
    const anchored = parseOrbit('# Trip\n\n## Flights <!-- orbit anchor: a1a1a1 -->\n\n## Hotels\n');

    expect(linkedDocument(anchored, { orbitId: null, path: [0], name: null, anchor: 'b2b2b2' }).linked).toEqual({ orbitId: null, anchor: 'a1a1a1', refused: null });

    const { linked } = linkedDocument(anchored, { orbitId: null, path: [1], name: 'Hotels', anchor: 'a1a1a1' });
    expect(linked.anchor).not.toBe('a1a1a1');
    expect(linked.anchor).toMatch(/^[a-z][a-z0-9]{5}$/);
  });

  test('refuses an idea that moved or was renamed since the app read it, by its name with its icon or without', () => {
    const document = parseOrbit('# Trip\n\n## ✈️ Flights\n');

    expect(linkedDocument(document, { orbitId: null, path: [0], name: 'Hotels', anchor: 'x3f9k2' }).linked).toEqual({ orbitId: null, anchor: null, refused: 'idea' });
    expect(linkedDocument(document, { orbitId: null, path: [3], name: null, anchor: 'x3f9k2' }).linked).toEqual({ orbitId: null, anchor: null, refused: 'idea' });
    expect(named(document.root.children[0], '✈️ Flights')).toBe(true);
    expect(named(document.root.children[0], 'Flights')).toBe(true);
  });

  test('gives the map the id asked for only over none, or over the one the app read it with', () => {
    expect(linkedId(undefined, { orbitId: 'b000000000', replacing: null })).toBe('b000000000');
    expect(linkedId('a000000000', { orbitId: 'b000000000', replacing: 'a000000000' })).toBe('b000000000');
    // Another id came meanwhile (a link just made, or another device's): it stays.
    expect(linkedId('c000000000', { orbitId: 'b000000000', replacing: null })).toBe('c000000000');
    expect(linkedId('c000000000', { orbitId: 'b000000000', replacing: 'a000000000' })).toBe('c000000000');
    expect(linkedId(123, { orbitId: 'b000000000', replacing: null })).toBe('b000000000');
    expect(linkedId('a000000000', { orbitId: null })).toBe('a000000000');
  });

  test('finds the idea by its Orbit id before its place', () => {
    const root = parseOrbit('# Trip\n\n## Hotels\n\n## Flights\n').root;

    expect(linkTarget(root, { path: [0], id: 'flights' })?.text).toBe('Flights');
    expect(linkTarget(root, { path: [0], id: 'gone' })?.text).toBe('Hotels');
  });

  test('makes anchors that start with a letter, unlike those taken', () => {
    const taken = new Set(['a00000']);

    for (let made = 0; made < 500; made += 1) {
      const anchor = newAnchor(taken);
      expect(anchor).toMatch(/^[a-z][a-z0-9]{5}$/);
      expect(taken.has(anchor)).toBe(false);
    }
  });
});

describe('earlier text coming back', () => {
  const NOW = parseOrbit('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Flights there <!-- orbit anchor: x3f9k2 -->\n\n## Hotels <!-- orbit anchor: h7q2p1 -->\n');

  test('keeps the anchors of ideas still there, by their names under the same ideas, a rename the screen knows, and the link id', () => {
    // Hotels is there by its name; Flights was renamed since, which undo knows.
    const kept = keptLinks(parseOrbit('# Trip\n\n## Flights\n\n## Hotels\n'), [NOW], { 'flights-there': 'flights' });
    const written = kept ? serializeOrbitMarkdown(kept) : '';

    expect(written).toContain('orbitId: k7q2m9x4fd');
    expect(written).toContain('## Flights <!-- orbit anchor: x3f9k2 -->');
    expect(written).toContain('## Hotels <!-- orbit anchor: h7q2p1 -->');
  });

  test('leaves an idea with an anchor of its own, an anchor another idea has, and ideas gone', () => {
    // Hotels keeps its own, x3f9k2, so h7q2p1 has no idea to go back on, and Flights is gone: nothing to put back.
    expect(keptLinks(parseOrbit('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Hotels <!-- orbit anchor: x3f9k2 -->\n'), [NOW])).toBeNull();
  });

  test("never moves a removed idea's anchor onto the idea that took its place, however far apart the texts are", () => {
    // Redoing the removal of Flights: Hotels is at its place now.
    expect(keptLinks(parseOrbit('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Hotels <!-- orbit anchor: h7q2p1 -->\n'), [NOW])).toBeNull();
    // A change from elsewhere removed Flights and added Car in its place: Car is another idea.
    expect(keptLinks(parseOrbit('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## Car\n\n## Hotels <!-- orbit anchor: h7q2p1 -->\n'), [NOW])).toBeNull();
  });

  test('never gives an anchor to another idea of the same name: the one under the same ideas has it', () => {
    // Day 1's Notes, removed, then Day 2's linked to (it was `notes` then): undoing the removal brings Day 1's back as `notes`.
    const linked = parseOrbit('# Trip\n\n## Day 1\n\n## Day 2\n\n### Notes <!-- orbit anchor: n2n2n2 -->\n\nMuseum tickets.\n');
    const kept = keptLinks(parseOrbit('# Trip\n\n## Day 1\n\n### Notes\n\nPacking list.\n\n## Day 2\n\n### Notes\n\nMuseum tickets.\n'), [linked]);
    const read = kept ? kept.root.children.map((day) => day.children.map((notes) => notes.attrs?.anchor ?? null)) : null;

    expect(read).toEqual([[null], ['n2n2n2']]);
  });

  test('gives an anchor to none of several ideas whose names, and their ancestors\', are the same', () => {
    // Trip › Week › Notes twice: the first Week removed, then the other's Notes linked to, then the removal undone.
    const linked = parseOrbit('# Trip\n\n## Week\n\n### Notes <!-- orbit anchor: x3f9k2 -->\n\nMuseum tickets.\n');
    const kept = keptLinks(parseOrbit('# Trip\n\n## Week\n\n### Notes\n\nPacking list.\n\n## Week\n\n### Notes\n\nMuseum tickets.\n'), [linked]);

    expect(kept).toBeNull();
  });

  test('finds an idea under an ancestor that was renamed, by the rename the screen knows', () => {
    const now = parseOrbit('# Trip\n\n## Week one\n\n### Notes <!-- orbit anchor: x3f9k2 -->\n');
    const kept = keptLinks(parseOrbit('# Trip\n\n## Week\n\n### Notes\n'), [now], { 'week-one': 'week' });

    expect(kept?.root.children[0].children[0].attrs?.anchor).toBe('x3f9k2');
  });

  test('keeps the anchors of every text since the last restore kept, the latest first', () => {
    // Two quick undos: the text between them had Y's anchor, the latest only X's.
    const between = parseOrbit('# Map\n\n## X\n\n## Y <!-- orbit anchor: y1y1y1 -->\n');
    const latest = parseOrbit('# Map\n\n## X <!-- orbit anchor: x1x1x1 -->\n');
    const kept = keptLinks(parseOrbit('# Map\n\n## X\n\n## Y\n'), [latest, between]);

    expect(kept?.root.children.map((idea) => idea.attrs?.anchor)).toEqual(['x1x1x1', 'y1y1y1']);
  });

  test("gives an idea back the anchor it had since, in place of one an earlier idea has too, which was never its own", () => {
    // A split gave Hotels an anchor of its own, and a link was made to it: undoing the split brings back the text where it shared Outbound's.
    const split = parseOrbit('# Trip\n\n## [Flights](orbit:n4w8m2q7cz)\n\n## Hotels <!-- orbit anchor: j58tjb -->\n');
    const kept = keptLinks(parseOrbit('# Trip\n\n## Flights\n\n### Outbound <!-- orbit anchor: same1 -->\n\n## Hotels <!-- orbit anchor: same1 -->\n'), [split]);

    expect(kept?.root.children[0].children[0].attrs?.anchor).toBe('same1');
    expect(kept?.root.children[1].attrs?.anchor).toBe('j58tjb');
    // The first with an anchor keeps it: links by it land there.
    const first = keptLinks(parseOrbit('# Trip\n\n## Hotels <!-- orbit anchor: same1 -->\n\n## Flights\n\n### Outbound <!-- orbit anchor: same1 -->\n'), [split]);
    expect(first).toBeNull();
  });

  test('changes nothing when nothing was lost', () => {
    expect(keptLinks(parseOrbit(serializeOrbitMarkdown(NOW)), [NOW])).toBeNull();
    expect(keptLinks(parseOrbit('# Other\n'), [parseOrbit('# Trip\n')])).toBeNull();
  });
});

describe('ideas arriving in a map', () => {
  test("don't take an anchor an idea of the map has, nor one an idea before them took", () => {
    const map = parseOrbit('# Trip\n\n## Flights <!-- orbit anchor: x3f9k2 -->\n').root;
    const arriving = withoutTakenAnchors(
      [
        { text: 'Flights', attrs: { anchor: 'x3f9k2', owner: 'Ana' } },
        { text: 'New', attrs: { anchor: 'n1n1n1' }, children: [{ text: 'Twin', attrs: { anchor: 'n1n1n1' } }] },
      ],
      map,
    );

    expect(arriving.map((idea) => idea.attrs)).toEqual([{ owner: 'Ana' }, { anchor: 'n1n1n1' }]);
    expect(arriving[1].children?.[0].attrs).toBeUndefined();
  });
});

describe("the map's id", () => {
  test("isn't something Orbit needs to say it doesn't read, in markdown or YAML", () => {
    const markdown = parseOrbit('---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n');
    const yaml = parseOrbit('title: Trip\norbitId: k7q2m9x4fd\nnodes:\n  - text: Trip\n');

    expect((markdown.diagnostics ?? []).filter((note) => !aboutAppSettings(note))).toEqual([]);
    expect((yaml.diagnostics ?? []).filter((note) => !aboutAppSettings(note))).toEqual([]);
    expect(markdown.warnings.filter((message) => !aboutAppSettings({ message }))).toEqual([]);
  });
});

describe('a map with links to maps, going out', () => {
  const TEXT = '---\norbitId: k7q2m9x4fd\n---\n\n# Trip\n\n## [Flights](orbit:a000000000#x3f9k2) <!-- orbit anchor: h7q2p1 -->\n\nSee [the budget](orbit:a000000000).\n';

  test('as OPML, loses an idea\'s link to a map, which nothing there could follow, and keeps its note as written', () => {
    const opml = exportOPML(parseOrbit(TEXT));

    expect(opml).toContain('<outline text="Flights" _note="See [the budget](orbit:a000000000)." _noteFormat="markdown"/>');
    expect(opml).not.toContain('orbit:a000000000#x3f9k2');
  });

  test('printed, or laid out for paper, shows no address of one', () => {
    const page = renderPrintLayout(document.createElement('div'), parseOrbit(TEXT)).outerHTML;

    expect(page).toContain('Flights');
    expect(page).toContain('the budget');
    expect(page).not.toContain('orbit:');
  });
});
