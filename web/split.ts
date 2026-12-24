// "Make it a map of its own": an idea's branch moves into a new map, and the
// idea stays where it was, without the ideas under it, as a stub that links
// to the new map. The new map's center is the idea, with its note, pictures,
// files and link; the stub keeps its text, icon, color and anchor. Everything
// under it moves with its anchors, so links from other maps still land (the
// app looks a fragment up one step further, through the stub), and `#id`
// links that cross between the branch and the rest of the map become links
// between the two maps, their targets anchored, in the same step.
//
// The page works the split out without changing the map (`splitOf`): the
// app writes the new map first, then asks the page to make the change here.
// The new map is written from the branch's own lines, as the map has them,
// so everything they hold comes with them, HTML comments Orbit doesn't read
// included; only what the split changes is written again.

import { findNodeById, parseOrbit, serializeOrbitMarkdown } from '@restless-dreams/orbit';
import type { OrbitDocument, OrbitDocumentOptions, OrbitNode, OrbitNodeInput } from '@restless-dreams/orbit';
import { PROGRESS_RINGS } from './look';
import { ANCHOR, anchorOf, anchorsIn, linkedId, newAnchor, ORBIT_ID } from './map-links';

/** What the app asks of a split: the idea, the new map's link id, and the one links back into this map name it by. */
export interface SplitRequest {
  /** The idea whose branch becomes a map of its own, by its Orbit id. */
  id: string;

  /** The new map's link id, which the stub's link names. */
  orbitId: string;

  /** The link id this map takes for links from the new map back into it, unless it has one (see `linkedId`). */
  sourceId: string;

  /** The id the app read this map with, which `sourceId` may take the place of: null when it read none. */
  replacing: string | null;
}

/** An idea of the map on screen to change, by its Orbit id, as `updateNode` takes the change. */
export interface IdeaChange {
  id: string;
  changes: OrbitNodeInput;
}

/**
 * A split worked out: the new map's text, how many ideas move with the idea,
 * and the change the map on screen takes, in order: its ideas changed (the
 * stub, links that now lead to the new map, anchors for links back), then
 * the ideas under the idea removed, then the map's link id when links back
 * name one it didn't have.
 */
export interface Split {
  markdown: string;
  count: number;
  changes: IdeaChange[];
  removed: string[];
  orbitId: string | null;
}

/**
 * Why a split can't be made: no such idea now, the map's center, or an idea
 * with nothing under it; or (`written`) its ideas are written in a way Orbit
 * can't carry to a map of their own exactly as they are, which would lose
 * some of what they hold.
 */
export type SplitRefusal = 'idea' | 'center' | 'leaf' | 'written';

/** A note's code and comments, which hold no links, as Orbit finds `#id` links (its `nodeLinksOf`). */
const CODE_OR_COMMENT = /(```[\s\S]*?```|~~~[\s\S]*?~~~|`[^`\n]*`)|<!--[\s\S]*?-->/g;

/** An idea's attributes that are what it holds, rather than what it is: they move to the new map's center, and the stub lets go of them. */
const HELD: readonly (keyof OrbitNodeInput)[] = [
  'status', 'priority', 'due', 'tags', 'collapsed', 'type', 'typeVersion', 'note', 'noteFormat', 'image', 'video', 'audio', 'embed', 'files',
];

/** Every idea under `root` and itself, in reading order. */
const inOrder = (root: OrbitNode): OrbitNode[] => {
  const nodes: OrbitNode[] = [];

  const visit = (node: OrbitNode): void => {
    nodes.push(node);
    node.children.forEach(visit);
  };

  visit(root);
  return nodes;
};

/** Text without accents on Latin, Greek and Cyrillic letters, and compatibility forms folded, as Orbit folds it for ids. */
const foldAccents = (value: string): string =>
  value.normalize('NFKD').replace(/([\p{Script=Latin}\p{Script=Greek}\p{Script=Cyrillic}])\p{M}+/gu, '$1').normalize('NFC');

/** The id Orbit gives text: `#Música` finds `musica` (Orbit's `nodeSlug`), the dashes around it trimmed as a link's words are looked up. */
const slug = (text: string): string => {
  const id = Array.from(foldAccents(text).toLowerCase().replace(/[^\p{L}\p{N}\s_-]/gu, '').trim().replace(/\s+/g, '-')).slice(0, 64).join('') || 'node';
  return id.replace(/^-+|-+$/g, '');
};

/** A heading's title line: `## Flights`. */
const HEADING = /^( {0,3})(#{1,6})(?=[ \t]|$)/;

/** A list item's title line, to the start of its text: `- `, `  1. `. */
const ITEM = /^([ \t]*)([-*+]|\d{1,9}[.)])([ \t]+|$)/;

/** The line under a setext heading's title: `===` for the first level, `---` for the second. */
const UNDERLINE = /^ {0,3}(=+|-+)[ \t]*$/;

/** An HTML comment that isn't Orbit's own attributes: text Orbit keeps without reading. */
const UNREAD_COMMENT = /<!--(?!\s*orbit\b)[\s\S]*?-->/g;

/** The fields of an idea Orbit reads and writes, which the new map's ideas take from the split's own. */
const FIELDS = [
  'text', 'icon', 'color', 'paletteColor', 'status', 'priority', 'due', 'tags', 'collapsed', 'type', 'typeVersion', 'link', 'note', 'noteFormat', 'image', 'video', 'audio', 'embed',
  'files', 'attrs',
] as const;

/** The last idea under `node`, in reading order: itself when it has none. */
const lastUnder = (node: OrbitNode): OrbitNode => (node.children.length === 0 ? node : lastUnder(node.children[node.children.length - 1]));

/** `line` with up to `columns` of its indentation taken off, a tab counting to the next column of four. */
const dedented = (line: string, columns: number): string => {
  let column = 0;
  let index = 0;

  while (index < line.length && column < columns && (line[index] === ' ' || line[index] === '\t')) {
    column = line[index] === '\t' ? column + 4 - (column % 4) : column + 1;
    index += 1;
  }

  // A tab that went past the columns taken leaves the rest of its width.
  return ' '.repeat(Math.max(0, column - columns)) + line.slice(index);
};

/**
 * The lines of idea `id` and everything under it, as `markdown` (the map's
 * text) has them, made into a map's text with the idea as its center (`# x`,
 * a title its fields take the place of), its ideas a level up; and the
 * comments Orbit doesn't read in them, which that text has to keep. The map's
 * other ideas, and its ancestors' notes, are taken out through Orbit, which
 * writes back every line of the branch as it was. Null when the branch's
 * lines can't be told apart.
 */
const branchText = (markdown: string, id: string): { text: string; comments: string[] } | null => {
  const read = parseOrbit(markdown);
  const idea = findNodeById(read.root, id);

  if (!idea?.source || idea === read.root) {
    return null;
  }

  const all = inOrder(read.root);
  const next = all[all.indexOf(lastUnder(idea)) + 1];
  const lines = markdown.replace(/^\uFEFF/, '').split(/\r?\n/);
  const start = idea.source.line - 1;
  const end = next?.source ? next.source.line - 1 : lines.length;
  // The comments after the idea's title line, which the stub keeps, but those of an ancestor's note that comes after the branch.
  const ancestors: string[] = [];

  for (let node = idea.parent; node; node = node.parent) {
    ancestors.push(node.note ?? '');
  }

  const comments = (lines.slice(start + 1, end).join('\n').match(UNREAD_COMMENT) ?? []).filter((comment) => !ancestors.some((note) => note.includes(comment)));

  // Only the way down to the idea, without its ancestors' notes, which may come after their ideas.
  for (let node: OrbitNode = idea; node.parent; node = node.parent) {
    node.parent.children = [node];
    delete node.parent.note;
  }

  const kept = serializeOrbitMarkdown(read);
  const keptRead = parseOrbit(kept);
  const keptIdea = findNodeById(keptRead.root, id);

  if (!keptIdea?.source) {
    return null;
  }

  const keptLines = kept.split(/\r?\n/);
  const at = keptIdea.source.line - 1;
  const title = keptLines[at];
  const underline = at + 1 < keptLines.length && !HEADING.test(title) && !ITEM.test(title) && UNDERLINE.test(keptLines[at + 1]);
  const first = underline ? at + 2 : at + 1;
  let rest = keptLines.slice(first);
  const heading = HEADING.exec(title);
  const item = ITEM.exec(title);

  if (heading || underline) {
    // A heading's ideas: each heading under it a level up, by as many as the idea is below the first.
    const shift = heading ? heading[2].length - 1 : UNDERLINE.exec(keptLines[at + 1])![1].startsWith('=') ? 0 : 1;

    for (const node of inOrder(keptIdea).slice(1)) {
      const index = (node.source?.line ?? 0) - 1 - first;
      const line = rest[index];
      const own = line === undefined ? null : HEADING.exec(line);

      if (own) {
        rest[index] = own[1] + '#'.repeat(own[2].length - shift) + line.slice(own[0].length);
      } else if (line !== undefined && !ITEM.test(line) && index + 1 < rest.length && UNDERLINE.test(rest[index + 1])) {
        const level = UNDERLINE.exec(rest[index + 1])![1].startsWith('=') ? 1 : 2;

        if (level - shift < 1) {
          return null;
        }

        rest[index + 1] = rest[index + 1].replace(/[=-]+/, (marks) => (level - shift === 1 ? '='.repeat(marks.length) : marks));
      }
    }
  } else if (item) {
    // A list item's ideas and note stand at its text's column: there, they're the center's.
    const content = item[3].length > 4 ? item[1].length + item[2].length + 1 : item[0].length;
    rest = rest.map((line) => dedented(line, content));
  } else {
    return null;
  }

  while (rest.length > 0 && rest[rest.length - 1].trim() === '') {
    rest.pop();
  }

  return { text: ['# x', ...rest, ''].join('\n'), comments };
};

/** Whether `read`'s ideas are `wanted`'s, by their names, in their places: the center's own name aside, unless `named`. */
const sameIdeas = (read: OrbitNode, wanted: OrbitNode, named = false): boolean =>
  (!named || (read.text === wanted.text && (read.icon ?? null) === (wanted.icon ?? null)))
  && read.children.length === wanted.children.length
  && read.children.every((child, index) => sameIdeas(child, wanted.children[index], true));

/** `read`'s ideas given `wanted`'s ids and fields, wherever they differ: only those are written again. */
const adopt = (read: OrbitNode, wanted: OrbitNode): void => {
  read.id = wanted.id;
  const target = read as unknown as Record<string, unknown>;
  const source = wanted as unknown as Record<string, unknown>;

  for (const key of FIELDS) {
    if (JSON.stringify(target[key]) !== JSON.stringify(source[key])) {
      if (source[key] === undefined) {
        delete target[key];
      } else {
        target[key] = source[key];
      }
    }
  }

  read.children.forEach((child, index) => adopt(child, wanted.children[index]));
};

/** Every idea's id under `root` and its own, in reading order. */
const idsUnder = (root: OrbitNode): string[] => inOrder(root).map((node) => node.id);

/**
 * The new map's text: the branch's own lines from `markdown`, with the
 * changes the split makes (`center`'s fields), and `options` and `extra` as
 * its frontmatter. Null when that text wouldn't read as `center`, or would
 * lose a comment the branch has.
 */
const writtenBranch = (markdown: string, center: OrbitNode, options: OrbitDocumentOptions, extra: Record<string, unknown>): string | null => {
  const branch = branchText(markdown, center.id);

  if (branch === null) {
    return null;
  }

  const read = parseOrbit(branch.text);

  if (!sameIdeas(read.root, center)) {
    return null;
  }

  adopt(read.root, center);
  const text = serializeOrbitMarkdown({ ...read, options, extra });
  const back = parseOrbit(text).root;
  const same = sameIdeas(back, center, true) && JSON.stringify(idsUnder(back)) === JSON.stringify(idsUnder(center));
  return same && branch.comments.every((comment) => text.includes(comment)) ? text : null;
};

/** Spaces and tabs, and at most one line ending among them, from `index` of `text`: where what follows starts, as CommonMark skips them in a link. */
const pastSpace = (text: string, index: number): number => {
  let at = index;
  let lineEndings = 0;

  while (at < text.length) {
    if (text[at] === ' ' || text[at] === '\t') {
      at += 1;
    } else if ((text[at] === '\n' || text[at] === '\r') && lineEndings === 0) {
      at += text.startsWith('\r\n', at) ? 2 : 1;
      lineEndings += 1;
    } else {
      break;
    }
  }

  return at;
};

/** Whether a blank line starts at the line ending at `index` of `text`. */
const blankLineAt = (text: string, index: number): boolean => {
  const blank = /\r?\n[ \t]*(?:\r?\n|$)/y;
  blank.lastIndex = index;
  return blank.test(text);
};

/** A link's destination as written, without its backslash escapes: `#out\_bound` is `#out_bound`. */
const unescaped = (text: string): string => text.replace(/\\([!-/:-@[-`{-~])/g, '$1');

/**
 * The destination of the inline link whose `(` is at `open` in `text`, as
 * CommonMark reads one: `(#id)`, `(<#id>)`, `(#id "Title")`, `(#id 'Title')`
 * or `(#id (Title))`, spaces around them and a line ending among those
 * allowed. Where the destination is (`<` and `>` aside), what it says, and
 * where the link ends; null when what follows isn't a link's.
 */
const destinationAt = (text: string, open: number): { start: number; end: number; href: string; close: number } | null => {
  const start = pastSpace(text, open + 1);
  let at = start;
  let inside: { start: number; end: number };

  if (text[at] === '<') {
    // `<…>`: anything but a line ending or an unescaped `<` or `>`.
    at += 1;

    while (at < text.length && text[at] !== '>') {
      if (text[at] === '<' || text[at] === '\n' || text[at] === '\r') {
        return null;
      }

      at += text[at] === '\\' ? 2 : 1;
    }

    if (at >= text.length) {
      return null;
    }

    inside = { start: start + 1, end: at };
    at += 1;
  } else {
    // No spaces or control characters, its parentheses balanced, unless escaped.
    let depth = 0;

    while (at < text.length) {
      const character = text[at];

      if (character === '\\' && at + 1 < text.length) {
        at += 2;
        continue;
      }

      if (character.charCodeAt(0) <= 0x20 || character === '\u007f') {
        break;
      }

      if (character === '(') {
        depth += 1;
      } else if (character === ')') {
        if (depth === 0) {
          break;
        }

        depth -= 1;
      }

      at += 1;
    }

    if (depth !== 0 || at === start) {
      return null;
    }

    inside = { start, end: at };
  }

  // A title, after a space: in double or single quotes, or in parentheses.
  const titled = pastSpace(text, at);
  const closing = { '"': '"', "'": "'", '(': ')' }[text[titled]];
  let end = titled;

  if (closing !== undefined && titled > at) {
    let index = titled + 1;

    while (index < text.length && text[index] !== closing) {
      // A title holds no `(` in parentheses, and no blank line: either ends the link there.
      if ((closing === ')' && text[index] === '(') || blankLineAt(text, index)) {
        return null;
      }

      index += text[index] === '\\' ? 2 : 1;
    }

    if (index >= text.length) {
      return null;
    }

    end = pastSpace(text, index + 1);
  }

  if (text[end] !== ')') {
    return null;
  }

  return { ...inside, href: unescaped(text.slice(inside.start, inside.end)), close: end };
};

/**
 * `part` of a note, outside its code and comments, with each inline link's
 * destination that `rewrite` gives a new address pointing there, as
 * CommonMark reads links: a title and `<…>` stay as they were written.
 */
const rewrittenLinks = (part: string, rewrite: (href: string) => string | null): string => {
  let rewritten = '';
  let last = 0;
  let from = 0;

  for (let bracket = part.indexOf('](', from); bracket >= 0; bracket = part.indexOf('](', from)) {
    from = bracket + 2;
    // A `]` escaped with a backslash ends no link's text.
    const escapes = part.slice(0, bracket).match(/\\*$/)![0].length;
    const link = escapes % 2 === 0 ? destinationAt(part, bracket + 1) : null;

    if (link === null) {
      continue;
    }

    // Past the whole link, its title too, rewritten or not: what its title says is the person's.
    from = link.close + 1;
    const to = rewrite(link.href);

    if (to !== null) {
      rewritten += part.slice(last, link.start) + to;
      last = link.end;
    }
  }

  return rewritten + part.slice(last);
};

/**
 * `note` with each `#id` link in it that `rewrite` gives a new address
 * pointing there, outside code and comments, as Orbit finds them, a link
 * with a title too; a plain note holds no links.
 */
const rewrittenNote = (note: string, plain: boolean, rewrite: (href: string) => string | null): string => {
  if (plain) {
    return note;
  }

  const links = (part: string): string => rewrittenLinks(part, rewrite);

  let rewritten = '';
  let last = 0;

  for (const held of note.matchAll(CODE_OR_COMMENT)) {
    rewritten += links(note.slice(last, held.index)) + held[0];
    last = held.index + held[0].length;
  }

  return rewritten + links(note.slice(last));
};

/** The options a new map takes from this one: its style, never its title. */
const styleOf = (options: OrbitDocumentOptions): OrbitDocumentOptions => {
  const { title: _title, ...style } = options;
  return style;
};

/** An idea and the ideas under it, copied for the new map, `adjust` given each copy before its own ideas are copied. */
const copied = (node: OrbitNode, level: number, adjust: (copy: OrbitNode, original: OrbitNode) => void): OrbitNode => {
  const { children, source: _source, ...attributes } = node;
  const copy = { ...attributes, level, children: [] } as OrbitNode;
  adjust(copy, node);
  copy.children = children.map((child) => copied(child, level + 1, adjust));
  return copy;
};

/**
 * The split of idea `request.id`'s branch out of `document`, which stays as
 * it is: the new map's text, with the idea as its center, this map's style,
 * the new map's link id and its ideas' anchors, and what this map changes.
 * A link that crosses between the branch and the rest of the map becomes a
 * link between the two maps, to its target's anchor (a new one when it has
 * none): from the branch to this map's center, to the whole map. The idea
 * itself is the branch's center to the branch, and the stub to the rest.
 * `text` is the map's text as written (as orbit-md), whose lines for the
 * branch the new map is written from.
 */
export const splitOf = (document: OrbitDocument, request: SplitRequest, text: string): Split | { refused: SplitRefusal } => {
  const root = document.root;
  const idea = findNodeById(root, request.id);

  if (!idea) {
    return { refused: 'idea' };
  }

  if (idea === root) {
    return { refused: 'center' };
  }

  if (idea.children.length === 0) {
    return { refused: 'leaf' };
  }

  const all = inOrder(root);
  const branch = new Set(inOrder(idea));
  // When ids repeat, a link finds the first idea with its id, as Orbit finds it.
  const byId = new Map<string, OrbitNode>();

  for (const node of all) {
    if (!byId.has(node.id)) {
      byId.set(node.id, node);
    }
  }

  // An idea's anchor is the first one with it in reading order; another with it takes a new one.
  const taken = anchorsIn(root);
  const firstWith = new Map<string, OrbitNode>();

  for (const node of all) {
    const anchor = anchorOf(node);

    if (anchor !== null && !firstWith.has(anchor)) {
      firstWith.set(anchor, node);
    }
  }

  const given = new Map<OrbitNode, string>();

  const anchorFor = (node: OrbitNode): string => {
    const own = anchorOf(node);

    if (own !== null && firstWith.get(own) === node) {
      return own;
    }

    let anchor = given.get(node);

    if (anchor === undefined) {
      anchor = newAnchor(taken);
      taken.add(anchor);
      given.set(node, anchor);
    }

    return anchor;
  };

  const target = (href: string): OrbitNode | null => {
    if (!/^#\S/.test(href)) {
      return null;
    }

    let fragment = href.slice(1);

    try {
      fragment = decodeURIComponent(fragment);
    } catch {
      // A malformed escape: looked up as written.
    }

    return byId.get(fragment) ?? byId.get(fragment.toLowerCase()) ?? byId.get(slug(fragment)) ?? null;
  };

  // The id links back into this map name it by, once one does.
  const ownId = linkedId(document.extra?.[ORBIT_ID], { orbitId: request.sourceId, replacing: request.replacing }) ?? request.sourceId;
  let linksBack = false;

  /** A link held in the branch (`inBranch`) or the rest, as it is once they're apart: null when it stays as it is. */
  const crossing = (href: string, inBranch: boolean): string | null => {
    const to = target(href);

    if (to === null) {
      return null;
    }

    const toBranch = to === idea ? inBranch : branch.has(to);

    if (toBranch === inBranch) {
      return null;
    }

    if (inBranch) {
      linksBack = true;
      return to === root ? `orbit:${ownId}` : `orbit:${ownId}#${anchorFor(to)}`;
    }

    return `orbit:${request.orbitId}#${anchorFor(to)}`;
  };

  /** An idea's link and note as they are once the branch and the rest are apart: only what changes. */
  const crossings = (node: OrbitNode, inBranch: boolean): Partial<Pick<OrbitNode, 'link' | 'note'>> => {
    const changes: Partial<Pick<OrbitNode, 'link' | 'note'>> = {};
    const link = node.link === undefined ? null : crossing(node.link, inBranch);

    if (link !== null) {
      changes.link = link;
    }

    if (node.note) {
      const note = rewrittenNote(node.note, node.noteFormat === 'plain', (href) => crossing(href, inBranch));

      if (note !== node.note) {
        changes.note = note;
      }
    }

    return changes;
  };

  // An idea here with the anchor of one that moves, after it, was never where a link by that anchor lands (the first): it
  // takes one of its own, so such links, finding none here, go on through the stub to the one that moved.
  for (const node of all) {
    const anchor = anchorOf(node);
    const first = anchor === null ? undefined : firstWith.get(anchor);

    if (first !== undefined && first !== idea && branch.has(first) && !branch.has(node)) {
      anchorFor(node);
    }
  }

  // Links first, both ways, so every target has its anchor before either side is written.
  const rest = new Map<OrbitNode, Partial<Pick<OrbitNode, 'link' | 'note'>>>();
  all.filter((node) => !branch.has(node)).forEach((node) => rest.set(node, crossings(node, false)));
  const moved = new Map<OrbitNode, Partial<Pick<OrbitNode, 'link' | 'note'>>>();
  branch.forEach((node) => moved.set(node, crossings(node, true)));

  // The new map: the idea as its center, without the anchor the stub keeps, and its ideas with theirs.
  const center = copied(idea, 0, (copy, original) => {
    Object.assign(copy, moved.get(original));
    const anchor = given.get(original);

    if (original === idea) {
      const { [ANCHOR]: _stubs, ...attrs } = copy.attrs ?? {};
      copy.attrs = Object.keys(attrs).length > 0 ? attrs : undefined;
      delete copy.collapsed;
      delete copy.paletteColor;
    } else if (anchor !== undefined) {
      copy.attrs = { ...copy.attrs, [ANCHOR]: anchor };
    }
  });

  const extra: Record<string, unknown> = { [ORBIT_ID]: request.orbitId };

  if (document.extra?.[PROGRESS_RINGS] === false) {
    extra[PROGRESS_RINGS] = false;
  }

  // Written from the branch's own lines, so nothing it holds is lost; a branch Orbit can't carry so isn't split.
  const markdown = writtenBranch(text, center, styleOf(document.options), extra);

  if (markdown === null) {
    return { refused: 'written' };
  }

  // This map: its ideas whose links now lead to the new map, or that links back lead to, then the stub.
  const changes: IdeaChange[] = [];

  rest.forEach((change, node) => {
    const anchor = given.get(node);
    const input: OrbitNodeInput = { ...change };

    if (anchor !== undefined) {
      input.attrs = { ...node.attrs, [ANCHOR]: anchor };
    }

    if (Object.keys(input).length > 0) {
      changes.push({ id: node.id, changes: input });
    }
  });

  // The stub keeps its text, icon, color and anchor, and leads to the new map; everything else it held went there.
  const stub: Record<string, unknown> = Object.fromEntries(HELD.map((key) => [key, undefined]));
  const anchor = anchorOf(idea);
  stub.link = `orbit:${request.orbitId}`;
  stub.attrs = anchor === null ? undefined : { [ANCHOR]: anchor };
  changes.push({ id: idea.id, changes: stub as OrbitNodeInput });

  return {
    markdown,
    count: branch.size - 1,
    changes,
    removed: idea.children.map((child) => child.id),
    orbitId: linksBack && document.extra?.[ORBIT_ID] !== ownId ? ownId : null,
  };
};
