// Links between maps on the page: an idea's anchor, which a link to it names
// (`orbit:k7q2m9x4fd#x3f9k2`), and the map's link id, `orbitId` among its
// frontmatter keys. Both are random, so neither says anything of the map or
// the idea. The app reads them in each map's text without a page; the page
// finds the idea a link names as its map opens, writes the id and anchor a
// new link needs, keeps anchors as earlier text comes back (an undo, a
// version restored), and keeps an idea that arrives from taking an anchor
// another idea of the map has.

import { findNodeById } from '@restless-dreams/orbit';
import type { OrbitDocument, OrbitNewNode, OrbitNode } from '@restless-dreams/orbit';
import { ORBIT_ID_KEY } from './look';

/** The frontmatter key a map's link id is kept under, which only Orbit writes: `orbitId: k7q2m9x4fd`. */
export const ORBIT_ID = ORBIT_ID_KEY;

/** The attribute an idea's anchor is kept in: `## Flights <!-- orbit anchor: x3f9k2 -->`. */
export const ANCHOR = 'anchor';

/** What an id or anchor read from a file may hold, as the app reads them: letters, digits, `-` and `_`, at most 64. */
const ID_TEXT = /^[A-Za-z0-9_-]{1,64}$/;

const LETTERS = 'abcdefghijklmnopqrstuvwxyz';
const LETTERS_AND_DIGITS = `${LETTERS}0123456789`;

/** How long a new anchor is: a letter, then 5 letters or digits. */
const ANCHOR_LENGTH = 6;

/** What the app asks of a link's target: its id, and its idea's anchor. Null leaves each as it is. */
export interface LinkEdit {
  /** The map's link id to give it, unless it has that one, or another than `replacing` (see `linkedId`). */
  orbitId: string | null;

  /** The id the app read the map with, which `orbitId` may take the place of: null when it read none. */
  replacing?: string | null;

  /** The idea to anchor, by its place among its parent's ideas at each level from the center's. */
  path: number[] | null;

  /** Or by its Orbit id, on the map on screen, which comes before its place when the map has such an idea. */
  id?: string | null;

  /** Its name as the app read it, which it still has to have: an idea changed since is someone else's pick. */
  name: string | null;

  /** The anchor to give it, unless it has one, or another idea of the map has that one: then a new one. */
  anchor: string | null;
}

/**
 * What came of a link edit: the map's link id and the idea's anchor now, or
 * why it wasn't made (`idea`: no such idea now, or it's named otherwise).
 */
export type Linked = { orbitId: string | null; anchor: string | null; refused: null } | { orbitId: null; anchor: null; refused: 'idea' };

/** A map's link id or an idea's anchor as Orbit read it: text the app reads as one, else none. */
export const idText = (value: unknown): string | null => (typeof value === 'string' && ID_TEXT.test(value) ? value : null);

/** The idea's anchor, when it has one. */
export const anchorOf = (node: Pick<OrbitNode, 'attrs'>): string | null => idText(node.attrs?.[ANCHOR]);

/** Every idea under `root` and itself, in reading order: each before the ideas under it. */
const inOrder = (root: OrbitNode): OrbitNode[] => {
  const nodes: OrbitNode[] = [];

  const visit = (node: OrbitNode): void => {
    nodes.push(node);
    node.children.forEach(visit);
  };

  visit(root);
  return nodes;
};

/** The anchors the ideas of the map rooted at `root` have. */
export const anchorsIn = (root: OrbitNode): Set<string> => new Set(inOrder(root).map(anchorOf).filter((anchor): anchor is string => anchor !== null));

/**
 * The idea a link's fragment names in the map rooted at `root`: the one
 * with that anchor (the first in reading order, when ideas copied by hand
 * share one), else the one with that Orbit id, as a `#id` link written by
 * hand names it, its capitals aside. Null when none has.
 */
export const findFragment = (root: OrbitNode, fragment: string): OrbitNode | null => {
  if (fragment === '') {
    return null;
  }

  return inOrder(root).find((node) => anchorOf(node) === fragment) ?? findNodeById(root, fragment) ?? findNodeById(root, fragment.toLowerCase());
};

/** The idea at `path` under `root`: its place among its parent's ideas at each level. */
export const ideaAt = (root: OrbitNode, path: number[]): OrbitNode | null => {
  let node: OrbitNode | undefined = root;

  for (const index of path) {
    node = node?.children[index];
  }

  return node ?? null;
};

/** A name by its letters and figures alone, in lowercase: the app's light reading and Orbit may keep other marks of it. */
const plain = (name: string): string => Array.from(name).filter((character) => /[\p{L}\p{N}]/u.test(character)).join('').toLowerCase();

/** Whether `node` is the idea the app read as `name`: its text, with its icon or without. */
export const named = (node: Pick<OrbitNode, 'text' | 'icon'>, name: string): boolean => {
  const wanted = plain(name);
  return plain(node.text) === wanted || plain(`${node.icon ?? ''}${node.text}`) === wanted;
};

/** A new anchor none of `taken` is: a letter, then 5 letters or digits, random. */
export const newAnchor = (taken: ReadonlySet<string>): string => {
  const random = new Uint32Array(ANCHOR_LENGTH);

  for (;;) {
    crypto.getRandomValues(random);
    const anchor = Array.from(random, (value, index) => (index === 0 ? LETTERS[value % LETTERS.length] : LETTERS_AND_DIGITS[value % LETTERS_AND_DIGITS.length])).join('');

    if (!taken.has(anchor)) {
      return anchor;
    }
  }
};

/** The idea a link edit is for: by its Orbit id when the map has it, else at its path. */
export const linkTarget = (root: OrbitNode, edit: Pick<LinkEdit, 'path' | 'id'>): OrbitNode | null => {
  const byId = edit.id ? findNodeById(root, edit.id) : null;
  return byId ?? (edit.path ? ideaAt(root, edit.path) : null);
};

/**
 * The link id the map has once a link edit is made, `current` being the one
 * it has: the one asked for when the map has none, or has the one the app
 * read it with (`replacing`), as when a copy sharing another map's id gets
 * one of its own; else the one it has. So two links made one right after the
 * other never give the map two ids, and an id that came from elsewhere
 * meanwhile stays.
 */
export const linkedId = (current: unknown, edit: Pick<LinkEdit, 'orbitId' | 'replacing'>): string | null => {
  const id = idText(current);

  if (edit.orbitId === null || id === edit.orbitId) {
    return id;
  }

  return id === null || id === (edit.replacing ?? null) ? edit.orbitId : id;
};

/**
 * The anchor the idea a link edit is for should have: the one it has, when
 * it's the first idea with it; else the one the app chose, unless another
 * idea has that too; else a new one.
 */
export const anchorFor = (root: OrbitNode, node: OrbitNode, wanted: string | null): { anchor: string; isNew: boolean } => {
  const own = anchorOf(node);
  const first = own === null ? null : inOrder(root).find((idea) => anchorOf(idea) === own);

  if (own !== null && first === node) {
    return { anchor: own, isNew: false };
  }

  const taken = anchorsIn(root);
  return { anchor: wanted !== null && idText(wanted) !== null && !taken.has(wanted) ? wanted : newAnchor(taken), isNew: true };
};

/**
 * `document` with a link edit made on it (its id, and its idea's anchor
 * merged into its attributes, never replacing them), for the spare page:
 * the document's ideas are changed in place. An idea that isn't where the
 * app read it, or is named otherwise now, is refused.
 */
export const linkedDocument = (document: OrbitDocument, edit: LinkEdit): { document: OrbitDocument; linked: Linked } => {
  let anchor: string | null = null;

  if (edit.path !== null || edit.id) {
    const node = linkTarget(document.root, edit);

    if (!node || (edit.name !== null && !named(node, edit.name))) {
      return { document, linked: { orbitId: null, anchor: null, refused: 'idea' } };
    }

    const chosen = anchorFor(document.root, node, edit.anchor);
    anchor = chosen.anchor;

    if (chosen.isNew) {
      node.attrs = { ...node.attrs, [ANCHOR]: anchor };
    }
  }

  const orbitId = linkedId(document.extra?.[ORBIT_ID], edit);
  const edited = orbitId !== null && document.extra?.[ORBIT_ID] !== orbitId ? { ...document, extra: { ...document.extra, [ORBIT_ID]: orbitId } } : document;
  return { document: edited, linked: { orbitId, anchor, refused: null } };
};

/** An idea's name, its icon included, as two texts of one map are compared by. */
const nameOf = (node: OrbitNode): string => `${node.icon ?? ''} ${node.text}`.trim();

/** An idea's place by names: its ancestors' from the center's down, then its own, each as `named` names it. */
const namePath = (node: OrbitNode, named: (idea: OrbitNode) => string): string => {
  const names = [nameOf(node)];

  for (let parent = node.parent; parent; parent = parent.parent) {
    names.unshift(named(parent));
  }

  return names.join('\u0000');
};

/** How many of `ideas` have each place by names. */
const countPaths = (ideas: OrbitNode[], named: (idea: OrbitNode) => string): Map<string, number> => {
  const counts = new Map<string, number>();

  for (const idea of ideas) {
    const path = namePath(idea, named);
    counts.set(path, (counts.get(path) ?? 0) + 1);
  }

  return counts;
};

/**
 * The idea of `into` that `node`, an idea of earlier text `from` of the same
 * map, is, by what's sound across any number of changes: the one with the
 * same names, its own and its ancestors' (an ancestor the screen knows was
 * renamed by its name in `into`), when no other idea of either text has
 * them; else the one the screen's own renames say (`renames`, from its Orbit
 * id then to the one in `into`, as an undo of a rename knows it); else none.
 * Never by Orbit id, which Orbit numbers by name in reading order (`notes`,
 * `notes-2`), nor by place: either may be another idea after a removal.
 */
const sameIdea = (node: OrbitNode, from: OrbitDocument, into: OrbitNode[], renames: Readonly<Record<string, string>>): OrbitNode | null => {
  const renamed = (id: string): OrbitNode | null => {
    const to = renames[id];
    return to === undefined ? null : into.find((idea) => idea.id === to) ?? null;
  };

  const earlierName = (idea: OrbitNode): string => nameOf(renamed(idea.id) ?? idea);
  const path = namePath(node, earlierName);
  const there = into.filter((idea) => namePath(idea, nameOf) === path);

  if (there.length === 1 && countPaths(inOrder(from.root), earlierName).get(path) === 1) {
    return there[0];
  }

  return renamed(node.id);
};

/**
 * `into`, earlier text of a map coming back (an undo, a redo, a version
 * restored, a change from elsewhere, text typed by hand), with the anchors
 * `from` gave ideas still there: `from` is the map as it was, and as it was
 * before restores still waiting to be kept, the latest first. Each anchor
 * goes back on the same idea of `into` (see `sameIdea`), unless that idea
 * has one of its own, or another idea has it already: an anchor an earlier
 * idea of `into` has too isn't its own, since links by it land on the first
 * (as a split leaves one, giving it a new anchor). And the latest link id, when
 * `into` has none. So undoing past a link's making never breaks it. Null when
 * nothing needs putting back; the ideas of `into` are changed in place.
 */
export const keptLinks = (into: OrbitDocument, from: OrbitDocument[], renames: Readonly<Record<string, string>> = {}): OrbitDocument | null => {
  const taken = anchorsIn(into.root);
  const ideas = inOrder(into.root);
  // The idea each anchor of `into` names: the first with it, where links by it land.
  const landsOn = new Map<string, OrbitNode>();

  for (const idea of ideas) {
    const anchor = anchorOf(idea);

    if (anchor !== null && !landsOn.has(anchor)) {
      landsOn.set(anchor, idea);
    }
  }

  let changed = false;

  for (const earlier of from) {
    for (const node of inOrder(earlier.root)) {
      const anchor = anchorOf(node);

      if (anchor === null || taken.has(anchor)) {
        continue;
      }

      const target = sameIdea(node, earlier, ideas, renames);

      const own = target ? anchorOf(target) : null;

      if (target && (own === null || landsOn.get(own) !== target)) {
        target.attrs = { ...target.attrs, [ANCHOR]: anchor };
        taken.add(anchor);
        landsOn.set(anchor, target);
        changed = true;
      }
    }
  }

  const id = from.map((earlier) => idText(earlier.extra?.[ORBIT_ID])).find((found) => found !== null) ?? null;
  const keepsId = id !== null && into.extra?.[ORBIT_ID] === undefined;

  if (!changed && !keepsId) {
    return null;
  }

  return keepsId ? { ...into, extra: { ...into.extra, [ORBIT_ID]: id } } : into;
};

/**
 * Ideas arriving in a map (duplicated, pasted, caught), without the anchors
 * an idea of the map rooted at `root` has already, or that one of them took
 * before: an anchor names one idea of its map. A cut idea pasted back is
 * gone from the map as it arrives, so it keeps its own.
 */
export const withoutTakenAnchors = <Node extends OrbitNewNode>(nodes: Node[], root: OrbitNode | null): Node[] => {
  const taken = root ? anchorsIn(root) : new Set<string>();

  const arriving = (node: Node): Node => {
    const anchor = anchorOf(node);
    let attrs = node.attrs;

    if (anchor !== null && taken.has(anchor)) {
      const { [ANCHOR]: _taken, ...rest } = node.attrs ?? {};
      attrs = Object.keys(rest).length > 0 ? rest : undefined;
    } else if (anchor !== null) {
      taken.add(anchor);
    }

    const children = node.children?.map((child) => arriving(child as Node));
    return { ...node, attrs, ...(children ? { children } : {}) };
  };

  return nodes.map(arriving);
};
