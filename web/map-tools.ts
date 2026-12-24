// The assistant's map tools: Orbit's own (`createMapTools`), which the app
// offers the AI a person connects. The app runs a call on the map on screen
// with the page's `tool` command (bridge.ts), where each change animates and
// is saved as any edit is, and on another map's text with the spare page's
// `mapTool` job (`toolOnText`), which answers with the text as Orbit writes
// it: only what the call changed is written again. Either answers with what
// the call did, for the AI (Orbit's own result) and for the conversation:
// the ideas it added, changed or showed, which a tap flies to, and the names
// and the number its step says. A map that can't be changed now still
// answers reads, and refuses changes with why, in words the AI can act on.
//
// What a call did is told by the nodes themselves: Orbit's edits change a
// map's nodes in place, on screen and in a document alike, so a node is the
// same object before and after a call, with a new id when new text gave it
// one.
//
// Orbit fetches nothing from elsewhere for a call that the conversation
// didn't bring. What a change would fetch is worked out from the map it
// leaves, carried out first on a fresh copy of the map (`tryCall`), or on
// the map's text before it's written: every address-like token the ideas
// gain, in any field anything could be fetched from (`fetchedFrom`), read
// over rather than under, that isn't `allowed` (the ones the AI saw in the
// conversation, exactly as written) refuses the call before anything changes
// on the map on screen or in a file, naming them (`needs`), which the app
// checks and sends again. So text the AI read can't make the map send what
// it holds to a site.

import { createMapTools, parseOrbit, serializeOrbitMarkdown } from '@restless-dreams/orbit';
import type { OrbitDocument, OrbitMapTools, OrbitNode } from '@restless-dreams/orbit';
import { readingOf } from './reading';
import { LOCKED, refusal } from './refusals';
import type { Renamed } from './renaming';

// Why a change is refused, as the AI is told: in a module of their own, which the protocol's examples read without Orbit.
export { LOCKED, PRESENTED, refusal, VERSION_ON_SHOW } from './refusals';

/** What a step of a call that was carried out shows when it names nothing. */
const NO_STEP: Step = { nodes: [], names: [], count: null, detail: null, removed: [] };

/** A call of one of Orbit's map tools, as the app sends it: the tool's name, and its input as the AI gave it. */
export interface ToolCall {
  name: string;
  input: Record<string, unknown>;
}

/** What a call did (`MapToolAnswer` in the app's page/). */
export interface ToolAnswer {
  /** False when the call couldn't be carried out: nothing changed, and `text` says why and what to send instead. */
  ok: boolean;

  /** Orbit's result, for the AI, with the ids to use next. */
  text: string;

  /** Whether the map changed. */
  changed: boolean;

  /** The ideas the call added, changed or showed, by their ids now: a tap on its step flies there. */
  nodes: string[];

  /** The titles its step names: the idea read, changed, moved, removed or shown, where it went, or the words looked for. */
  names: string[];

  /** How many ideas it added, found, reordered or removed, for its step; for a move that kept the idea's parent, its place there now (0 for first). */
  count: number | null;

  /**
   * What its step says more closely than its tool does: `icon`, an
   * update_node that changed only the idea's icon (`names` are its title,
   * then the icon, empty once it's taken off); `status`, `priority` and
   * `due`, one that changed only that (`names` are its title, then the
   * value it has now, then the one it had, each empty for none: "Marked
   * “Swim” done"); `placed`, a move_node that kept the idea under its
   * parent, in another place among its siblings (`names` are its title,
   * then the parent's). Null for the rest.
   */
  detail: 'icon' | Marked | 'placed' | null;

  /** The ids every idea a remove_node took had, the ones under it included: the conversation counts an idea the turn added, then removed, as none. Empty for any other call. */
  removed: string[];

  /** The ideas the call gave new ids, as a new title does, from the old to the new: the app follows them, and the conversation counts each idea once across them. */
  renamed: Renamed[];

  /**
   * Why the call wasn't carried out before Orbit had it, for the app to act
   * on: `map`, the page shows another map than the one the call is for, and
   * `addresses`, it would fetch from addresses the app hasn't allowed
   * (`needs`). Null when Orbit answered.
   */
  refused: 'map' | 'addresses' | null;

  /** The addresses from elsewhere a call refused as `addresses` would fetch. */
  needs: string[];

  /** Those of `needs` written only in markdown text (notes), which may end in what markdown closes them with (`inMarkdown`). */
  inText: string[];
}

/** What a call on a map's text did (`mapTool`): the text as Orbit writes it once the call changed it. */
export interface ToolOnText extends ToolAnswer {
  markdown: string | null;
}

/** A call carried out, with what it did to the map's nodes. */
export interface Carried {
  answer: ToolAnswer;
  renamed: Renamed[];
}

/** What a call is carried out under: why the map can't change now, if it can't; and the addresses it may fetch. */
export interface Carrying {
  unchangeable: string | null;
  allowed: string[];
}

/** An answer that isn't Orbit's: the call wasn't carried out, and nothing changed. */
const notCarried = (text: string, refused: ToolAnswer['refused'] = null, needs: string[] = [], inText: string[] = []): ToolAnswer => {
  return { ok: false, text, changed: false, nodes: [], names: [], count: null, detail: null, removed: [], renamed: [], refused, needs, inText };
};

/** The answer to a call for a map the page doesn't show (`map`): the app runs it on that map's text. */
export const ANOTHER_MAP: ToolAnswer = notCarried('', 'map');

/** The answer to a change that would fetch from addresses elsewhere the app hasn't allowed (`addresses`), naming them. */
export const needing = ({ needs, inText }: Needs): ToolAnswer => notCarried('', 'addresses', needs, inText);

/** A note for what's read on the map on screen while an earlier version of it is on show: that version is what's drawn. */
export const READ_FROM_VERSION = 'Note: The person is looking at an earlier version of this map, which is what you read: the map as it is now may differ.';

/**
 * Where anything that could be an address starts: a special scheme (`http:`,
 * `https:`, `ws:`, `wss:`, `ftp:`, in any case) and its colon, whatever
 * follows it, since a browser reads `https:evil.example` as
 * `https://evil.example`; or any two of `/` and `\` in a row, in any order,
 * since it reads a backslash as a slash (`\\evil.example`, `/\evil.example`),
 * which also covers any other scheme that names a server. Any other
 * `word:` (`Status:done`, `Q1:Goals`) names no server without them. And how
 * far it runs, read as permissively as it can be, to the next ASCII space or
 * control character (U+0000 to U+0020, U+007F), and nothing else
 * (`addressesIn` reads further still where markdown or HTML lets an address
 * hold a space).
 */
const ADDRESS = /(?:https?|wss?|ftp):[^\u0000-\u0020\u007f]+|[\\/]{2}[^\u0000-\u0020\u007f]+/gi;

/** What closes an address that `<` or a quote opens: a markdown destination in angle brackets, an HTML attribute's value. */
const CLOSERS: Record<string, string> = { '<': '>', '"': '"', '\'': '\'' };

/**
 * The addresses written in `value`, each as far as anything could read it:
 * to the next ASCII space or control character. Quotes, `<`, `>`, brackets
 * and parentheses stay inside, as they do in a markdown picture's
 * destination, and so do Unicode's own spaces (a no-break space, a byte
 * order mark), which the app's markdown parser keeps inside a destination
 * too: never JavaScript's `\s`, which would end it there. Where an address
 * comes right after a `<`, it runs to the next `>` on its line, spaces
 * included, or the line's end when there's none, as markdown reads a
 * destination in angle brackets (`![](<address with spaces>)`, `[r]: <…>`);
 * right after a quote, to the same quote on its line, as HTML reads `src="…"`.
 * So nothing markdown or HTML wraps around an address, or glues onto it, is
 * ever cut off: what's read may be more than what's fetched, never less.
 */
const addressesIn = (value: string): string[] => {
  return [...value.matchAll(ADDRESS)].map((match) => {
    const start = match.index ?? 0;
    const closer = CLOSERS[value[start - 1] ?? ''];

    if (closer === undefined) {
      return match[0];
    }

    const rest = value.slice(start);
    const lineEnd = rest.search(/[\r\n]/);
    const line = lineEnd < 0 ? rest : rest.slice(0, lineEnd);
    const closing = line.indexOf(closer);
    return closing < 0 ? line : line.slice(0, closing);
  });
};

/**
 * The fields of an idea that are only its id and its place in the tree:
 * nothing is read from them. Every other field a change writes is read for
 * addresses, its title and its link included: a title is given back to the
 * AI as plain text, so an address written in one with escapes would come
 * back as one the conversation brought.
 */
const STRUCTURE = new Set(['id', 'children', 'level', 'source', 'paletteColor']);

/** The fields whose values are where something is fetched from, whole: an idea's picture, video, sound, page and files. */
const MEDIA = new Set(['image', 'video', 'audio', 'embed', 'files']);

/** The fields of those that are text, not addresses: read as any text is. */
const TEXT_IN_MEDIA = new Set(['alt', 'caption', 'name']);

/**
 * Whether `value`, where something is fetched from, is one of the map's own
 * files, as the map's own media are written: a path with no scheme or colon,
 * no backslash, no character reference, not from the root, and never up a
 * folder. Anything else has to be an address the conversation brought.
 */
const ownFile = (value: string): boolean => {
  let path = value;

  // As a browser reads it too: `%2e%2e` is `..` to its URL parser.
  try {
    path = decodeURIComponent(value);
  } catch {
    return false;
  }

  return [value, path].every((each) => !/[:\\&]/.test(each) && !each.startsWith('/') && !each.includes('..'));
};

/** A text with markdown's backslash escapes taken out, as markdown reads it: `https\://` is `https://`. */
const unescaped = (text: string): string => text.replace(/\\([!-/:-@[-`{-~])/g, '$1');

/** Where character references are decoded, as HTML decodes them: the full list of named ones, and numeric ones. */
let decoder: HTMLTextAreaElement | null = null;

/** A text with its character references decoded, as markdown and HTML decode them (`&#x2F;` is `/`); its tags left as they are. */
const decoded = (text: string): string => {
  if (typeof document === 'undefined') {
    return text;
  }

  decoder ??= document.createElement('textarea');
  // A textarea's content is text, its tags never elements: written as references, they come back as they were.
  decoder.innerHTML = text.replace(/</g, '&lt;');
  return decoder.value;
};

/**
 * `text` as anything rendering it might read it: as it is, without
 * markdown's backslash escapes, with its character references decoded, and
 * both, in either order. Each is read for addresses, so none written in a
 * form a renderer would turn into one goes unread.
 */
const readings = (text: string): string[] => {
  return [...new Set([text, unescaped(text), decoded(text), decoded(unescaped(text)), unescaped(decoded(text))])];
};

/**
 * What markdown may close an address with, after its destination has ended:
 * one `)`, then only the punctuation `.,;:!?`, at the very end. A markdown
 * renderer ends a link's or a picture's destination at that `)`, and what
 * comes after it is text, never fetched: so `[a](address)` and
 * `![a](address).` fetch only `address`. Never anything before the `)`,
 * which is the destination's own (`address.,;)` fetches `address.,;`), taken
 * off once, at the end only, and only for markdown text: a token that isn't
 * a seen address once it's off is refused, so addresses glued with `](`, or
 * with anything else after the `)`, still are.
 */
const CLOSED_IN_MARKDOWN = /\)[.,;:!?]*$/;

/** `token`, read in markdown text, without what markdown may close it with. */
export const inMarkdown = (token: string): string => token.replace(CLOSED_IN_MARKDOWN, '');

/** What could be fetched, as written: whole values and tokens outside markdown (`exact`), and tokens in markdown text (`inText`). */
export interface Fetched {
  exact: Set<string>;
  inText: Set<string>;
}

/** The addresses a change would fetch that aren't allowed, all of them (`needs`), and those of them only in markdown text (`inText`). */
export interface Needs {
  needs: string[];
  inText: string[];
}

/**
 * Everything in a map's ideas that Orbit, or the app's view of a note, could
 * fetch, or that the AI could later be given back as an address: every value
 * where something is fetched from (a picture's, video's, sound's, page's or
 * file's, at any depth) that isn't one of the map's own files, whole
 * (`exact`); and every address-like token in every other field but ids and
 * the tree's structure (titles, notes, links, tags, attributes, captions),
 * read as anything rendering it might read it (`readings`), raw, unescaped
 * and decoded (`inText`). Worked out from the map as a call left it, never
 * from the call, and over rather than under: a call is refused for more
 * than it would fetch, never let through for less. Each has to have come
 * from the conversation exactly as written; one in text, also once what
 * markdown closes it with is off (`inMarkdown`).
 */
export const fetchedFrom = (root: OrbitNode | null): Fetched => {
  const found: Fetched = { exact: new Set(), inText: new Set() };

  const read = (field: unknown, whole: boolean): void => {
    if (Array.isArray(field)) {
      field.forEach((each) => read(each, whole));
    } else if (field !== null && typeof field === 'object') {
      Object.entries(field).forEach(([key, value]) => read(value, whole && !TEXT_IN_MEDIA.has(key)));
    } else if (typeof field === 'string' && whole) {
      if (!ownFile(field)) {
        found.exact.add(field);
      }
    } else if (typeof field === 'string') {
      readings(field).flatMap(addressesIn).forEach((token) => found.inText.add(token));
    }
  };

  for (const node of root ? nodesOf(root).keys() : []) {
    for (const [key, field] of Object.entries(node).filter(([name]) => !STRUCTURE.has(name))) {
      read(field, MEDIA.has(key));
    }
  }

  return found;
};

/**
 * The addresses from elsewhere in `after` that weren't in `before` and
 * aren't `allowed`: one where something is fetched from has to be allowed
 * as it is, one in text as it is or without what markdown closes it with.
 * One found both ways is held to the stricter. What the map had counts only
 * in the same kind of field it was in: a token a note let through by the
 * trim never makes a picture's address one the map had.
 */
const newAddresses = (before: Fetched, after: Fetched, allowed: string[]): Needs => {
  const exact = [...after.exact].filter((address) => !before.exact.has(address) && !allowed.includes(address));

  const inText = [...after.inText]
    .filter((token) => !before.inText.has(token) && !after.exact.has(token) && !allowed.includes(token) && !allowed.includes(inMarkdown(token)));

  return { needs: [...exact, ...inText], inText };
};

/** The fields of Orbit's map tools that name ideas by their ids, in lowercase, as models give them; and `children`, for reorder_children only. */
const ID_FIELDS = new Set(['node_id', 'id', 'node', 'nodeid', 'parent_id', 'parent', 'parentid', 'under', 'to', 'order', 'ids', 'child_ids']);

/**
 * `call` with each id it gives from before a rename `renames` knows (the map
 * on screen's own calls made them, from the old id to the new) given as the
 * id it has now, when no idea of the map `root` has the old one any more: as
 * the map's own tools follow it, so a fresh copy finds what they'd find. An
 * old id another idea has now is left as it is, as the map's tools refuse it.
 */
export const withRenames = (call: ToolCall, renames: Map<string, string>, root: OrbitNode | null): ToolCall => {
  if (renames.size === 0 || !root) {
    return call;
  }

  const ids = new Set([...nodesOf(root).keys()].map((node) => node.id));

  const follow = (given: unknown): unknown => {
    if (Array.isArray(given)) {
      return given.map(follow);
    }

    if (typeof given !== 'string') {
      return given;
    }

    const id = given.trim().replace(/^#/, '');
    let now = id;
    const passed = new Set<string>();

    while (renames.has(now) && !passed.has(now)) {
      passed.add(now);
      now = renames.get(now)!;
    }

    return ids.has(id) || now === id || !ids.has(now) ? given : now;
  };

  const names = (key: string): boolean => ID_FIELDS.has(key.toLowerCase()) || (call.name === 'reorder_children' && key.toLowerCase() === 'children');
  return { ...call, input: Object.fromEntries(Object.entries(call.input ?? {}).map(([key, value]) => [key, names(key) ? follow(value) : value])) };
};

/** Whether `name` is one of `tools` that changes the map: one that isn't, or isn't offered, is answered by Orbit. */
export const changesMap = (tools: OrbitMapTools, name: string): boolean => {
  const definition = tools.definitions.find((each) => each.name === name);
  return definition !== undefined && !definition.annotations.readOnlyHint;
};

/** A node as it was before a call: its id, its title, its own fields as text, its parent and its children. */
interface Was {
  id: string;
  text: string;
  fields: string;
  parent: OrbitNode | null;
  children: OrbitNode[];
}

/**
 * A node's own fields, as text to compare: not its children, nor what Orbit
 * works out again as nodes around it change (its depth, its place in the
 * text, the palette color it keeps), nor its parent, which it keeps out of
 * sight.
 */
const fieldsOf = (node: OrbitNode): string => {
  return JSON.stringify({ ...node, children: undefined, level: undefined, source: undefined, paletteColor: undefined });
};

/** Every node of a tree, by itself, as it is now. */
export const nodesOf = (root: OrbitNode): Map<OrbitNode, Was> => {
  const nodes = new Map<OrbitNode, Was>();

  const visit = (node: OrbitNode, parent: OrbitNode | null): void => {
    nodes.set(node, { id: node.id, text: node.text, fields: fieldsOf(node), parent, children: [...node.children] });
    node.children.forEach((child) => visit(child, node));
  };

  visit(root, null);
  return nodes;
};

/** What a call did to a map's nodes, told by the nodes before it and the tree after it. */
interface Effect {
  /** The nodes before it, as they were. */
  before: Map<OrbitNode, Was>;

  /** The nodes now, with their parents. */
  now: Map<OrbitNode, Was>;

  /** New nodes, in reading order. */
  added: OrbitNode[];

  /** Nodes with fields of their own changed: a new title, note or attribute. */
  changed: OrbitNode[];

  /** Nodes under another parent now. */
  moved: OrbitNode[];

  /** Nodes whose children are in another order now. */
  reordered: OrbitNode[];

  /** The nodes taken out of the map, each with the ones under it: the topmost of them, as they were. */
  removed: OrbitNode[];

  /** How many nodes went, the ones under them included. */
  gone: number;

  /** The ids the nodes that went had, the ones under them included. */
  goneIds: string[];

  /** The nodes still there that removed nodes were under. */
  lost: OrbitNode[];

  renamed: Renamed[];
}

const effectOf = (before: Map<OrbitNode, Was>, root: OrbitNode | null): Effect => {
  const now = root ? nodesOf(root) : new Map<OrbitNode, Was>();
  const kept = [...now.entries()].filter(([node]) => before.has(node)).map(([node, is]) => ({ node, was: before.get(node)!, is }));
  const gone = [...before.keys()].filter((node) => !now.has(node));
  const removed = gone.filter((node) => !gone.includes(before.get(node)!.parent!));

  const reordered = kept.filter(({ was, is }) => {
    const still = was.children.filter((child) => is.children.includes(child));
    return is.children.filter((child) => still.includes(child)).some((child, place) => child !== still[place]);
  });

  return {
    before,
    now,
    added: [...now.keys()].filter((node) => !before.has(node)),
    changed: kept.filter(({ was, is }) => was.fields !== is.fields).map(({ node }) => node),
    moved: kept.filter(({ was, is }) => was.parent !== is.parent).map(({ node }) => node),
    reordered: reordered.map(({ node }) => node),
    removed,
    gone: gone.length,
    goneIds: gone.map((node) => before.get(node)!.id),
    lost: [...new Set(removed.map((node) => before.get(node)!.parent!).filter((parent) => now.has(parent)))],
    renamed: kept.filter(({ was, is }) => was.id !== is.id).map(({ was, is }) => ({ from: was.id, to: is.id })),
  };
};

/** Whether a call changed any of the map's nodes. */
const changedAny = (effect: Effect): boolean => {
  return effect.added.length + effect.changed.length + effect.moved.length + effect.reordered.length + effect.gone > 0;
};

/** The first of `names` that `input` has, in any case, as models give a field under several. */
const field = (input: Record<string, unknown>, ...names: string[]): unknown => {
  const keys = Object.keys(input);
  return names.map((name) => input[keys.find((key) => key.toLowerCase() === name) ?? name]).find((value) => value !== undefined && value !== null);
};

/**
 * The node `given` names, as a step names it: by its id, with or without its
 * #, or a title only one node has. Orbit's tools find more (an id from before
 * a rename this session made, say); a step that can't name it names nothing.
 */
const nodeNamed = (root: OrbitNode, given: unknown): OrbitNode | null => {
  if (typeof given !== 'string') {
    return null;
  }

  const id = given.trim().replace(/^#/, '');
  const all = [...nodesOf(root).keys()];
  const titled = all.filter((node) => node.text.trim().toLowerCase() === id.toLowerCase());
  return all.find((node) => node.id === id) ?? (titled.length === 1 ? titled[0] : null);
};

/** How many nodes find_nodes found, as Orbit's result says it. */
const foundIn = (text: string): number | null => {
  if (text.startsWith('No node matches')) {
    return 0;
  }

  const found = /^(\d+) nodes? match/.exec(text);
  return found ? Number(found[1]) : null;
};

/** The ids of `nodes`, each once, in order. */
const idsOf = (nodes: (OrbitNode | null | undefined)[]): string[] => {
  return [...new Set(nodes.filter((node): node is OrbitNode => !!node).map((node) => node.id))];
};

/** What the step of a call that was carried out shows: the ideas a tap flies to, the names it says, how many, what it did more closely, and the ideas a removal took. */
type Step = Pick<ToolAnswer, 'nodes' | 'names' | 'count' | 'detail' | 'removed'>;

/** The fields an update_node's step says when it changed only one of them: "Marked “Swim” done", "Took the date off “Swim”". */
const MARKED = ['status', 'priority', 'due'] as const;

/** One of [MARKED]. */
type Marked = (typeof MARKED)[number];

/** A node's icon, as `fields` hold it: empty when it has none. */
const iconIn = (fields: string): string => {
  const icon = (JSON.parse(fields) as { icon?: unknown }).icon;
  return typeof icon === 'string' ? icon : '';
};

/** A node's own fields as `fields` hold them, but its icon. */
const withoutIcon = (fields: string): string => {
  const rest = JSON.parse(fields) as Record<string, unknown>;
  delete rest.icon;
  return JSON.stringify(rest);
};

/** A field's value as a step names it: as written, and empty for none. */
const valueOf = (value: unknown): string => {
  return value === undefined || value === null ? '' : String(value);
};

/**
 * The one field of [MARKED] that changed from `was` to `now`, a node's own
 * fields as text, when nothing else did: with the value it has now, and
 * the one it had. Null when nothing, or more than that, changed.
 */
const markedIn = (was: string, now: string): { field: Marked; now: string; was: string } | null => {
  const before = JSON.parse(was) as Record<string, unknown>;
  const after = JSON.parse(now) as Record<string, unknown>;
  const changed = [...new Set([...Object.keys(before), ...Object.keys(after)])].filter((key) => JSON.stringify(before[key]) !== JSON.stringify(after[key]));
  const field = MARKED.find((each) => changed.length === 1 && changed[0] === each);
  return field === undefined ? null : { field, now: valueOf(after[field]), was: valueOf(before[field]) };
};

const stepOf = (name: string, input: Record<string, unknown>, text: string, root: OrbitNode | null, effect: Effect): Step => {
  const named = (given: unknown): OrbitNode | null => (root ? nodeNamed(root, given) : null);
  const parentOf = (node: OrbitNode | null | undefined): OrbitNode | null => (node ? effect.now.get(node)?.parent ?? null : null);
  const titles = (...nodes: (OrbitNode | null | undefined)[]): string[] => nodes.filter((node): node is OrbitNode => !!node).map((node) => node.text);
  const nodeId = field(input, 'node_id', 'id', 'node', 'nodeid');
  const parentId = field(input, 'parent_id', 'parent', 'parentid', 'under', 'node_id', 'id');

  switch (name) {
    case 'read_map':
      return { ...NO_STEP, names: titles(named(nodeId)) };
    case 'find_nodes': {
      const looked = field(input, 'query', 'text', 'search', 'words', 'status', 'tag', 'tags');
      return { ...NO_STEP, names: looked === undefined ? [] : [String(looked)], count: foundIn(text) };
    }

    case 'read_node':
      return { ...NO_STEP, names: titles(named(nodeId)) };
    case 'add_nodes': {
      const top = effect.added.find((node) => !effect.added.includes(parentOf(node)!));
      return { ...NO_STEP, nodes: idsOf(effect.added), names: titles(parentOf(top)), count: effect.added.length };
    }

    case 'update_node': {
      const node = effect.changed[0] ?? named(nodeId);
      const was = node ? effect.before.get(node) : undefined;

      // A new title names the one it had too, after it: "Renamed “Hotels” to “Stays”".
      if (node && was && was.text !== node.text) {
        return { ...NO_STEP, nodes: idsOf([node]), names: [node.text, was.text] };
      }

      // Its icon alone changed: the step names the icon ("Gave “Bus” the 🚌 icon"), or says it went.
      const fields = node ? fieldsOf(node) : null;

      if (node && was && fields && iconIn(fields) !== iconIn(was.fields) && withoutIcon(fields) === withoutIcon(was.fields)) {
        return { ...NO_STEP, nodes: idsOf([node]), names: [node.text, iconIn(fields)], detail: 'icon' };
      }

      // Its status, priority or date alone changed: the step says what it is now, and was ("Marked “Swim” done").
      const marked = node && was && fields ? markedIn(was.fields, fields) : null;

      if (node && marked) {
        return { ...NO_STEP, nodes: idsOf([node]), names: [node.text, marked.now, marked.was], detail: marked.field };
      }

      return { ...NO_STEP, nodes: idsOf([node]), names: titles(node) };
    }

    case 'move_node': {
      const node = effect.moved[0] ?? named(nodeId);
      const parent = parentOf(node);

      // Kept under its parent, in another place among its siblings: where it went ("Put “Visa” first under “Plans”").
      if (node && parent && effect.moved.length === 0) {
        return { ...NO_STEP, nodes: idsOf([node]), names: titles(node, parent), count: parent.children.indexOf(node), detail: 'placed' };
      }

      return { ...NO_STEP, nodes: idsOf([node]), names: titles(node, parent) };
    }

    case 'reorder_children': {
      const parent = effect.reordered[0] ?? named(parentId);
      return { ...NO_STEP, nodes: idsOf([parent]), names: titles(parent), count: parent ? parent.children.length : null };
    }

    case 'remove_node':
      return { ...NO_STEP, nodes: idsOf(effect.lost), names: titles(effect.removed[0]), count: effect.gone, removed: effect.goneIds };
    case 'show_node': {
      const node = named(nodeId);
      return { ...NO_STEP, nodes: idsOf([node]), names: titles(node) };
    }

    default:
      return NO_STEP;
  }
};

/** Why `call` isn't carried out, if it isn't: it changes the map, and the map can't be changed now (`unchangeable` saying why). */
export const refusedCall = (tools: OrbitMapTools, call: ToolCall, carrying: Carrying): ToolAnswer | null => {
  return changesMap(tools, call.name) && carrying.unchangeable !== null ? notCarried(refusal(carrying.unchangeable)) : null;
};

/** What a change came to, tried on a copy of the map: Orbit's answer when it failed, what it would fetch that isn't allowed, and whether it changes the map. */
export interface Tried {
  failed: ToolAnswer | null;
  needs: Needs;
  changes: boolean;
}

/**
 * `call` tried on `now`, a fresh copy of the map on screen read from its
 * text, with tools of its own: nothing carries over from one call to the
 * next. A call that fails there is refused with what Orbit said, even one
 * the map's own tools would carry out (by an id from before a rename they
 * follow): a refusal too many, never a change the trial didn't see.
 */
export const tryCall = (now: OrbitDocument, call: ToolCall, carrying: Carrying): Tried => {
  const tools = createMapTools(now);
  const before = fetchedFrom(tools.document?.root ?? null);
  const { answer } = carry(tools, call, () => tools.document?.root ?? null, carrying);

  if (!answer.ok) {
    return { failed: { ...answer, changed: false, ...NO_STEP, renamed: [] }, needs: { needs: [], inText: [] }, changes: false };
  }

  return { failed: null, needs: newAddresses(before, fetchedFrom(tools.document?.root ?? null), carrying.allowed), changes: answer.changed };
};

/** The answer to a change tried and found to go through (`trial`): whether it changes the map, nothing done yet. */
export const wouldCarry = (changes: boolean): ToolAnswer => {
  return { ok: true, text: '', changed: changes, ...NO_STEP, renamed: [], refused: null, needs: [], inText: [] };
};

/**
 * Carries out `call` with `tools` on the map whose tree `root` gives, unless
 * it's refused (`refusedCall`): Orbit answers, and what it did to the map's
 * nodes makes the step. A call Orbit fails on partway, as no call should,
 * says so: what it changed by then is the map's. The addresses a call would
 * fetch are checked before this, on a copy of the map (`tryCall`), or by
 * the caller from the map it leaves.
 */
export const carry = (tools: OrbitMapTools, call: ToolCall, root: () => OrbitNode | null, carrying: Carrying): Carried => {
  const refused = refusedCall(tools, call, carrying);

  if (refused !== null) {
    return { answer: refused, renamed: [] };
  }

  const tree = root();
  const before = tree ? nodesOf(tree) : new Map<OrbitNode, Was>();
  let result: { ok: boolean; text: string; changed: boolean };

  try {
    result = tools.run(call.name, call.input);
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    result = { ok: false, text: `Orbit couldn't carry out ${call.name}: ${message} Read the map again before you change it.`, changed: false };
  }

  const after = root();
  const effect = effectOf(before, after);
  const changed = result.changed || changedAny(effect);
  const step = result.ok ? stepOf(call.name, call.input, result.text, after, effect) : NO_STEP;
  return { answer: { ok: result.ok, text: result.text, changed, ...step, renamed: effect.renamed, refused: null, needs: [], inText: [] }, renamed: effect.renamed };
};

/**
 * Carries out `call` on a map's text, as the spare page does for a map no
 * screen shows: Orbit reads it, markdown or YAML, and writes it back as
 * orbit-md once the call changed it, the way it was written apart from what
 * changed. A map Orbit can only show (a newer Orbit wrote it, or it can't
 * read all of it) answers reads, and refuses changes. `untitled` names the
 * center Orbit makes up for a map that's just a list, in the app's language.
 */
export const toolOnText = (text: string, call: ToolCall, allowed: string[], untitled: string): ToolOnText => {
  const parsed = parseOrbit(text, { untitled });
  const { lock } = readingOf(parsed, text);
  const tools = createMapTools(parsed);
  const carrying = { unchangeable: lock === null ? null : LOCKED[lock], allowed };
  const before = fetchedFrom(tools.document?.root ?? null);
  const { answer, renamed } = carry(tools, call, () => tools.document?.root ?? null, carrying);
  const needs = answer.changed ? newAddresses(before, fetchedFrom(tools.document?.root ?? null), allowed) : { needs: [], inText: [] };

  // The text is the trial: one that would fetch from addresses not allowed is never written.
  if (needs.needs.length > 0) {
    return { ...needing(needs), markdown: null, renamed: [] };
  }

  const written = answer.changed && tools.document ? serializeOrbitMarkdown(tools.document) : null;
  const changed = written !== null && written !== text;
  return { ...answer, changed, markdown: changed ? written : null, renamed: changed ? renamed : [] };
};
