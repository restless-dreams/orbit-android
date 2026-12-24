// One of each message the app and its pages send each other, written the
// way the sender writes it: the app's commands with every field, nulls
// included, as kotlinx.serialization writes them, and the pages' messages
// as the pages post them. Each table has a key for every kind its type
// has, so a new kind needs an example before the pages type-check.
//
// build.ts writes them into the app's test resources
// (app/src/test/resources/page-protocol.json), where ProtocolTest checks
// that the app writes each command exactly so, and reads each message
// with all it says, and the answers to the jobs, each as it can come.

import type { createMapTools } from '@restless-dreams/orbit';
import type { AudienceCommand, MediaReport } from './audience';
import type { Command, JobAnswers, MapState, Message } from './bridge';
import type { ToolAnswer, ToolOnText } from './map-tools';
import { RECEIVER_PROTOCOL } from './receiver-protocol';
import { LOCKED, PRESENTED, refusal, VERSION_ON_SHOW } from './refusals';
import { LARGEST_WHOLE, SMALLEST_WHOLE } from './whole-numbers';
import { ENGLISH_WORDS } from './words';

/** An example of each kind of message in `Union`, by its `type`. */
type OneOfEach<Union extends { type: string }> = { [Type in Union['type']]: Extract<Union, { type: Type }> };

const THEME = { dark: false, tokens: { background: '#fff8f6', 'node-text-dark': '#201a19' }, seed: '#8f4c38' };

const STATE: MapState = {
  title: 'Trip to Japan',
  nodes: [
    {
      id: 'trip-to-japan',
      text: 'Trip to Japan',
      parentId: null,
      depth: 0,
      index: 0,
      childCount: 2,
      icon: null,
      color: null,
      drawnColor: 'var(--_orbit-color-0)',
      status: null,
      priority: null,
      due: null,
      tags: [],
      collapsed: false,
      type: null,
      typeVersion: null,
      link: null,
      note: null,
      noteFormat: null,
      image: null,
      video: null,
      embed: null,
      attrs: null,
      audio: null,
      files: [],
    },
    {
      id: 'tokyo',
      text: 'Tokyo',
      parentId: 'trip-to-japan',
      depth: 1,
      index: 0,
      childCount: 0,
      icon: '🗼',
      color: '#e91e63',
      drawnColor: '#e91e63',
      status: 'todo',
      priority: 2,
      due: '2027-04-02 09:30',
      tags: ['city'],
      collapsed: true,
      type: 'goal',
      typeVersion: null,
      link: 'https://example.com/tokyo',
      note: 'Book the **ryokan**',
      noteFormat: 'markdown',
      image: { src: 'media/tokyo.jpg', alt: 'The tower at night', caption: 'Tokyo Tower', provider: null, thumbnail: null, motion: { src: 'media/tokyo-motion.mp4', still: 1.2 } },
      video: { src: 'https://www.youtube.com/watch?v=abc', alt: null, caption: null, provider: 'youtube', thumbnail: 'https://i.ytimg.com/vi/abc/hqdefault.jpg', motion: null },
      embed: null,
      attrs: { target: 3000, current: 1250, unit: 'USD' },
      audio: { src: 'media/memo-mf2k1x.mp4', alt: null, caption: 'Where to stay', provider: null, thumbnail: null, motion: null },
      files: [
        { src: 'media/file-rail-pass.pdf', name: 'Rail pass.pdf', type: 'application/pdf', size: 48213 },
        { src: 'media/budget.xlsx', name: null, type: null, size: null },
      ],
    },
    {
      // Numbers past what the app holds, as the page sends them (whole-numbers.ts): `type: goal@99999999999`, `priority: -1e21`.
      id: 'someday',
      text: 'Someday',
      parentId: 'trip-to-japan',
      depth: 1,
      index: 1,
      childCount: 0,
      icon: null,
      color: null,
      drawnColor: 'var(--_orbit-color-1)',
      status: null,
      priority: SMALLEST_WHOLE,
      due: null,
      tags: [],
      collapsed: false,
      type: 'goal',
      typeVersion: LARGEST_WHOLE,
      link: null,
      note: null,
      noteFormat: null,
      image: null,
      video: null,
      embed: null,
      attrs: null,
      audio: null,
      files: [],
    },
  ],
  options: { theme: 'night', palette: ['#e91e63', '#3f51b5'], showRings: true, animation: false, speed: 1.5, maxDepth: 3, view: 'focus', progressRings: false, tags: ['travel'] },
  path: ['trip-to-japan', 'tokyo'],
  mode: 'focus',
  style: 'night',
  surface: '#0b1020',
  readOnly: 'newer',
  problem: 'This map is written for version 2 of the format, and this version of Orbit reads up to 1.',
};

/** The map with more levels to show than the app holds (`maxDepth: 1e12`), as the page sends it (whole-numbers.ts). */
const DEEPEST_STATE: MapState = { ...STATE, options: { ...STATE.options, maxDepth: LARGEST_WHOLE } };

/** What the app tells the map's page. */
export const MAP_COMMANDS: OneOfEach<Command> = {
  language: { type: 'language', words: ENGLISH_WORDS },
  load: {
    type: 'load',
    markdown: '# Trip to Japan\n- Tokyo\n',
    theme: THEME,
    settings: { haptics: true, snap: false, longPressDelay: 400 },
    insets: { top: 56, right: 0, bottom: 96.5, left: 0 },
    baseUrl: 'https://appassets.androidplatform.net/maps/trip/',
    focus: 'tokyo',
    view: 'all',
    mapId: 'trip',
    revision: 2,
    fragment: 'x3f9k2',
    place: { path: [0, 2], name: '🗼 Tokyo' },
  },
  insets: { type: 'insets', insets: { top: 0, right: 80, bottom: 0, left: 0 }, glide: true },
  unload: { type: 'unload' },
  theme: { type: 'theme', theme: { dark: true, tokens: {}, seed: null } },
  settings: { type: 'settings', settings: { haptics: false, snap: true, longPressDelay: 500 } },
  edit: { type: 'edit', id: 'tokyo' },
  editNew: { type: 'editNew', parentId: 'trip-to-japan', index: 1 },
  stopEditing: { type: 'stopEditing', save: true },
  add: { type: 'add', parentId: 'trip-to-japan', node: { text: 'Kyoto', status: 'todo' }, index: null },
  update: { type: 'update', id: 'tokyo', changes: { color: '#3f51b5', note: null, attrs: { current: 1300 } }, onto: { image: 'media/temple.jpg' }, job: 15 },
  addToGoal: { type: 'addToGoal', id: 'tokyo', amount: 25.5 },
  checkNote: { type: 'checkNote', id: 'tokyo', line: 2, checked: true },
  addFiles: { type: 'addFiles', id: 'tokyo', files: [{ src: 'media/file-hotel.pdf', name: 'Hotel: booking, final.pdf', type: 'application/pdf', size: 1250000 }], job: 16 },
  removeFile: { type: 'removeFile', id: 'tokyo', src: 'media/file-rail-pass.pdf' },
  remove: { type: 'remove', id: 'tokyo' },
  move: { type: 'move', id: 'tokyo', parentId: 'trip-to-japan', index: 0 },
  duplicate: { type: 'duplicate', id: 'tokyo' },
  focus: { type: 'focus', id: 'tokyo' },
  view: { type: 'view', mode: 'all' },
  zoom: { type: 'zoom', factor: 1.25 },
  fit: { type: 'fit' },
  restore: {
    type: 'restore',
    markdown: '# Trip to Japan\n- Tokio\n',
    revision: 2,
    keep: { from: ['---\norbitId: k7q2m9x4fd\n---\n\n# Trip to Japan\n- Tokyo <!-- orbit anchor: x3f9k2 -->\n'], step: 5, renames: { tokyo: 'tokio' } },
  },
  preview: { type: 'preview', markdown: '# Trip to Japan\n- Osaka\n', editable: false },
  source: { type: 'source', text: 'title: Trip\nnodes:\n  - text: Tokyo\n' },
  options: { type: 'options', options: { theme: 'cosmos', palette: null, progressRings: null, tags: ['travel', 'family'] } },
  present: { type: 'present', on: true },
  lock: { type: 'lock', reason: 'deleted' },
  snapshot: {
    type: 'snapshot',
    job: 3,
    format: 'png',
    markdown: null,
    width: 1600,
    height: 1100,
    scale: 2,
    theme: THEME,
    transparent: true,
    style: '',
    view: 'all',
    focus: null,
    baseUrl: 'https://appassets.androidplatform.net/maps/trip/',
  },
  convert: { type: 'convert', job: 4, text: '# Trip to Japan\n', to: 'opml' },
  check: { type: 'check', job: 5, text: 'nodes:\n  - text: Tokyo\n' },
  importFile: { type: 'importFile', job: 6, data: 'PG9wbWw+PC9vcG1sPg==', name: 'Trip.opml' },
  addIdeas: { type: 'addIdeas', job: 7, markdown: '# Trip to Japan\n', text: 'Call the hotel\nPack\n  - [ ] The adapter\n  - [x] Passports', parentId: null, baseUrl: 'https://appassets.androidplatform.net/maps/trip-to-japan/' },
  copy: { type: 'copy', job: 8, id: 'tokyo' },
  paste: { type: 'paste', job: 9, parentId: 'tokyo', text: '- Shibuya\n- Asakusa' },
  dropOver: { type: 'dropOver', x: 182.5, y: 410 },
  dropLeave: { type: 'dropLeave' },
  dropAt: { type: 'dropAt', job: 10, x: 182.5, y: 412.25 },
  addNodes: {
    type: 'addNodes',
    job: 11,
    parentId: 'tokyo',
    nodes: [
      { text: 'Shibuya crossing', image: { src: 'media/shibuya.jpg' } },
      { text: 'Night walk', video: { src: 'media/night-walk.mp4', provider: 'native', thumbnail: 'media/night-walk-poster.jpg' } },
    ],
  },
  mapFromText: { type: 'mapFromText', job: 12, text: 'Trip to Japan\n\tTokyo\n\t\tShibuya\n\tKyoto', subject: null },
  editMap: {
    type: 'editMap',
    job: 13,
    markdown: '# Trip to Japan\n- Tokyo\n',
    title: 'Japan in spring',
    tags: ['travel', 'Plans'],
    link: { orbitId: 'k7q2m9x4fd', replacing: null, path: [0], id: null, name: 'Tokyo', anchor: 'x3f9k2' },
  },
  link: { type: 'link', job: 17, orbitId: 'b000000000', replacing: 'k7q2m9x4fd', path: [0], id: 'tokyo', name: '🗼 Tokyo', anchor: 'x3f9k2' },
  find: { type: 'find', job: 18, fragment: 'x3f9k2' },
  planSplit: { type: 'planSplit', job: 20, id: 'tokyo', orbitId: 'n4w8m2q7cz', sourceId: 'k7q2m9x4fd', replacing: null },
  split: { type: 'split', job: 21, forget: false },
  keepLinks: { type: 'keepLinks', job: 19, markdown: '# Trip to Japan\n- Tokyo\n', from: ['---\norbitId: k7q2m9x4fd\n---\n\n# Trip to Japan\n- Tokyo <!-- orbit anchor: x3f9k2 -->\n'] },
  cancel: { type: 'cancel', job: 3 },
  hideChildren: { type: 'hideChildren', ids: ['trip-to-japan', 'tokyo'] },
  revealChildren: { type: 'revealChildren', ids: null },
  spotlight: { type: 'spotlight', id: 'tokyo', insets: { top: 64, right: 0, bottom: 112, left: 0 }, share: null },
  endSpotlight: { type: 'endSpotlight' },
  pictureShown: { type: 'pictureShown', job: 14, src: 'media/sketch-m4k2x9.svg' },
  tool: {
    type: 'tool',
    job: 22,
    mapId: 'trip-to-japan',
    name: 'add_nodes',
    input: { parent_id: 'tokyo', outline: '- Shibuya\n  - [ ] The crossing\n- Asakusa\n  ![](https://example.com/asakusa.jpg)', index: 0 },
    unchangeable: null,
    allowed: ['https://example.com/asakusa.jpg)'],
    trial: false,
  },
  mapTool: { type: 'mapTool', job: 23, markdown: '# Trip to Japan\n- Tokio\n', name: 'update_node', input: { node_id: 'tokio', text: 'Tokyo', tags: ['city'] }, allowed: [] },
};

/** The answers to the assistant's calls of Orbit's map tools, on the map on screen and on a map's text, as the page gives them. */
export const MAP_ANSWERS: { tool: ToolAnswer; toolIcon: ToolAnswer; toolMarked: ToolAnswer; toolPlaced: ToolAnswer; toolRemoved: ToolAnswer; toolRefused: ToolAnswer; mapTool: ToolOnText } = {
  tool: {
    ok: true,
    text: 'Added 3 nodes under "Tokyo" #tokyo, first, before "Kyoto" #kyoto:\n- Shibuya  #shibuya\n  - The crossing  #the-crossing  (status: todo)\n- Asakusa  #asakusa',
    changed: true,
    nodes: ['shibuya', 'the-crossing', 'asakusa'],
    names: ['Tokyo'],
    count: 3,
    detail: null,
    removed: [],
    renamed: [],
    refused: null,
    needs: [],
    inText: [],
  },
  toolIcon: {
    ok: true,
    text: 'Changed "Tokyo" #tokyo: set its icon.',
    changed: true,
    nodes: ['tokyo'],
    names: ['Tokyo', '🗼'],
    count: null,
    detail: 'icon',
    removed: [],
    renamed: [],
    refused: null,
    needs: [],
    inText: [],
  },
  toolMarked: {
    ok: true,
    text: 'Changed "Shibuya" #shibuya: set its status.',
    changed: true,
    nodes: ['shibuya'],
    names: ['Shibuya', 'done', 'todo'],
    count: null,
    detail: 'status',
    removed: [],
    renamed: [],
    refused: null,
    needs: [],
    inText: [],
  },
  toolPlaced: {
    ok: true,
    text: 'Moved "Kyoto" #kyoto to be the first under "Trip to Japan" #trip-to-japan.',
    changed: true,
    nodes: ['kyoto'],
    names: ['Kyoto', 'Trip to Japan'],
    count: 0,
    detail: 'placed',
    removed: [],
    renamed: [],
    refused: null,
    needs: [],
    inText: [],
  },
  toolRemoved: {
    ok: true,
    text: 'Removed "Shibuya" #shibuya and the 1 node under it.',
    changed: true,
    nodes: ['tokyo'],
    names: ['Shibuya'],
    count: 2,
    detail: null,
    removed: ['shibuya', 'the-crossing'],
    renamed: [],
    refused: null,
    needs: [],
    inText: [],
  },
  toolRefused: {
    ok: false,
    text: '',
    changed: false,
    nodes: [],
    names: [],
    count: null,
    detail: null,
    removed: [],
    renamed: [],
    refused: 'addresses',
    needs: ['https://example.com/tokyo.jpg', 'https://example.com/osaka.jpg).'],
    inText: ['https://example.com/osaka.jpg).'],
  },
  mapTool: {
    ok: true,
    text: 'Changed "Tokyo" #tokyo: set its title, tags. Its id is #tokyo now: it was #tokio.',
    changed: true,
    nodes: ['tokyo'],
    names: ['Tokyo'],
    count: null,
    detail: null,
    removed: [],
    refused: null,
    needs: [],
    inText: [],
    markdown: '# Trip to Japan\n- Tokyo #city\n',
    renamed: [{ from: 'tokio', to: 'tokyo' }],
  },
};

/**
 * The answers to the map page's other jobs, those more than text or a yes or
 * no, by the command they answer, as the page gives them: each way each comes.
 */
export const JOB_ANSWERS: { [Job in keyof JobAnswers]: JobAnswers[Job][] } = {
  check: [{ title: 'Trip to Japan', nodes: 3, diagnostics: [{ message: 'Unknown attribute "colour".', line: 3, severity: 'warning' }], markdown: '# Trip to Japan\n- Tokyo\n- Kyoto\n' }],
  importFile: [
    {
      format: 'xmind',
      maps: [
        {
          markdown: '# Trip to Japan\n- Tokyo\n  ![](media/picture-1.png)\n',
          media: { 'picture-1.png': 'iVBORw0KGgo=' },
          warnings: [{ code: 'relationships', count: 2, message: 'Lines between topics became links.' }],
        },
        { markdown: '# Budget\n- Flights\n', media: {}, warnings: [] },
      ],
    },
    { error: { code: 'password-protected', message: 'The file is protected with a password.' } },
  ],
  editMap: [
    { markdown: '# Japan in spring\n- Tokyo\n', refused: null, renamed: [{ from: 'trip-to-japan', to: 'japan-in-spring' }], anchor: 'x3f9k2', orbitId: 'k7q2m9x4fd' },
    { markdown: null, refused: 'newer', renamed: [] },
    { markdown: null, refused: 'unreadable', renamed: [] },
    { markdown: null, refused: 'idea', renamed: [], anchor: null, orbitId: null },
  ],
  keepLinks: [{ markdown: '---\norbitId: k7q2m9x4fd\n---\n\n# Trip to Japan\n- Tokyo <!-- orbit anchor: x3f9k2 -->\n' }, { markdown: null }],
  link: [{ orbitId: 'k7q2m9x4fd', anchor: 'x3f9k2', refused: null }, { orbitId: null, anchor: null, refused: 'idea' }],
  find: [{ id: 'tokyo' }, { id: null }],
  planSplit: [{ markdown: '---\norbitId: n4w8m2q7cz\n---\n\n# Tokyo\n- Shibuya\n', count: 2, refused: null }, { markdown: null, count: 0, refused: 'center' }],
  split: [{ refused: null }, { refused: 'changed' }],
  copy: [{ markdown: '# Tokyo\n- Shibuya\n', text: 'Tokyo\n- Shibuya' }],
  paste: [{ count: 3 }],
  addNodes: [{ count: 2 }],
  dropAt: [{ id: 'tokyo' }, { id: null }],
};

/** What the map's page tells the app. */
export const MAP_MESSAGES: OneOfEach<Message> = {
  hello: { type: 'hello' },
  ready: { type: 'ready', state: STATE, fragment: { fragment: 'x3f9k2', id: 'tokyo' }, place: { id: 'tokyo' } },
  kept: { type: 'kept', step: 5 },
  saved: { type: 'saved', kind: 'update', markdown: '# Trip to Japan\n- Tokyo\n', state: DEEPEST_STATE, added: null, renamed: { from: 'tokio', to: 'tokyo' }, removed: null, revision: 2, kept: 5 },
  state: { type: 'state', state: STATE },
  focus: { type: 'focus', path: ['trip-to-japan', 'tokyo'], mode: 'all' },
  context: { type: 'context', id: 'tokyo', x: 120.5, y: 340 },
  held: { type: 'held' },
  drag: { type: 'drag', phase: 'end', id: 'tokyo', parentId: 'trip-to-japan', index: 2 },
  details: { type: 'details', id: 'tokyo' },
  editorOpen: { type: 'editorOpen', id: null, parentId: 'trip-to-japan' },
  editorClose: { type: 'editorClose' },
  source: { type: 'source', diagnostics: [{ message: 'Unknown attribute "colour".', line: 3, severity: 'warning' }], drawn: true },
  open: { type: 'open', url: 'https://example.com/tokyo' },
  haptic: { type: 'haptic' },
  result: { type: 'result', job: 4, value: '<opml version="2.0"></opml>' },
  clipboard: { type: 'clipboard', action: 'paste', id: 'tokyo' },
  error: { type: 'error', message: 'Orbit couldn\'t draw this map.' },
  declined: { type: 'declined', change: 'update', message: 'A node\'s image is its address, or { src, alt, caption, motion }, like { image: \'summit.jpg\' }, but got 42.' },
  dropTarget: { type: 'dropTarget', id: 'tokyo' },
  dragOut: { type: 'dragOut', id: 'tokyo' },
  spotlight: { type: 'spotlight', id: 'tokyo', phase: 'rest', x: 180, y: 271.5, radius: 154.8, scrim: 'rgba(15, 23, 42, 0.45)' },
};

/** What the app tells an audience's page, on a second screen or a TV. */
export const AUDIENCE_COMMANDS: OneOfEach<AudienceCommand> = {
  language: { type: 'language', words: ENGLISH_WORDS },
  show: { type: 'show', markdown: '# Trip to Japan\n- Tokyo\n', theme: THEME, baseUrl: null, focus: 'tokyo', captions: false },
  step: { type: 'step', id: 'tokyo', index: 1, total: 4 },
  captions: { type: 'captions', on: true },
  media: { type: 'media', id: 'tokyo', kind: 'video', playing: true, at: 42.5 },
  playback: { type: 'playback', playing: false },
  seek: { type: 'seek', at: 90 },
  closeMedia: { type: 'closeMedia' },
  end: { type: 'end' },
};

/** What an audience's page on a second screen tells the app. */
export const AUDIENCE_MESSAGES: { hello: { type: 'hello' }; mediaState: MediaReport } = {
  hello: { type: 'hello' },
  mediaState: { type: 'mediaState', id: 'tokyo', playing: true, time: 42.5, duration: 190, ended: false, muted: true },
};

/**
 * A map for the calls below, whose ideas' titles start as Orbit's own
 * sentences do ("Mom needs a ride", "Dad takes kids"), so a reason read from
 * the start of one can't be the title's.
 */
const FAILING_MAP = '# Mom needs a ride\n\n## Dad takes kids\n- Swim\n- Swim\n- Kids\n  - Snacks\n\n## Plans\n';

/** A call of Orbit's map tools that fails, the calls before it on the same tools, and the reason the app says for it (`StepFailure` in the app). */
interface FailingCall {
  reason: string;
  name: string;
  input: unknown;
  before?: { name: string; input: unknown }[];

  /** The map, when it isn't `FAILING_MAP`: `newer`, one a newer Orbit wrote. */
  map?: 'newer';

  readOnly?: boolean;
}

/** The Orbit the pages are built with, as build.ts gives it: this module is built without Orbit's own. */
export interface Orbit {
  createMapTools: typeof createMapTools;
  SUPPORTED_SCHEMA_VERSION: number;
}

/** A call for each way Orbit's map tools fail, as the AI makes them. */
const FAILING_CALLS: FailingCall[] = [
  { reason: 'NoSuchIdea', name: 'add_nodes', input: { parent_id: 'welcome-to-orbit', outline: '- Fruit' } },
  { reason: 'NoSuchIdea', name: 'add_nodes', input: { parent_id: 'plans', outline: '- Fruit' }, before: [{ name: 'remove_node', input: { node_id: 'plans' } }] },
  { reason: 'NoSuchIdea', name: 'reorder_children', input: { parent_id: 'dad-takes-kids', order: ['tamales'] } },
  { reason: 'NoSuchIdea', name: 'update_node', input: { node_id: 'kids', link: '#tamale' } },
  { reason: 'UnclearIdea', name: 'update_node', input: { node_id: 'Swim', note: 'Bring towels.' } },
  {
    reason: 'UnclearIdea',
    name: 'update_node',
    input: { node_id: 'kids', note: 'Pick them up at 3.' },
    before: [{ name: 'update_node', input: { node_id: 'kids', text: 'Children' } }, { name: 'update_node', input: { node_id: 'snacks', text: 'Kids' } }],
  },
  { reason: 'LeftOut', name: 'add_nodes', input: { outline: '- Fruit' } },
  { reason: 'LeftOut', name: 'move_node', input: { node_id: 'kids' } },
  { reason: 'LeftOut', name: 'update_node', input: { node_id: 'kids' } },
  { reason: 'LeftOut', name: 'find_nodes', input: {} },
  { reason: 'LeftOut', name: 'reorder_children', input: { parent_id: 'dad-takes-kids', order: ['kids'] } },
  { reason: 'OutlineUnreadable', name: 'add_nodes', input: { parent_id: 'plans', outline: '- Apples\n  <!-- note: placeholder -->' } },
  { reason: 'OutlineUnreadable', name: 'add_nodes', input: { parent_id: 'plans', outline: '---\ntitle: Fruit\n---\n- Apples' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', stauts: 'done' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', text: 'Children', title: 'Kids' } },
  { reason: 'NotTaken', name: 'add_nodes', input: '{"parent_id": "plans", ' },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', priority: 'high' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', status: 'done', clear: ['status'] } },
  { reason: 'NotTaken', name: 'reorder_children', input: { parent_id: 'dad-takes-kids', order: ['kids', 'kids', 'swim', 'swim-2'] } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', due: '2026-02-30' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', color: '#zz9' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', icon: 'rocket' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', link: 'javascript:alert(1)' } },
  { reason: 'NotTaken', name: 'update_node', input: { node_id: 'kids', image: 'ftp://example.com/kids.png' } },
  { reason: 'CantArrange', name: 'move_node', input: { node_id: 'mom-needs-a-ride', parent_id: 'plans' } },
  { reason: 'CantArrange', name: 'remove_node', input: { node_id: 'mom-needs-a-ride' } },
  { reason: 'CantArrange', name: 'move_node', input: { node_id: 'dad-takes-kids', parent_id: 'dad-takes-kids' } },
  { reason: 'CantArrange', name: 'move_node', input: { node_id: 'dad-takes-kids', parent_id: 'snacks' } },
  { reason: 'CantArrange', name: 'reorder_children', input: { parent_id: 'plans', order: ['plans'] } },
  { reason: 'MapLocked', name: 'add_nodes', input: { parent_id: 'plans', outline: '- Fruit' }, readOnly: true },
  { reason: 'MapNotChanged', name: 'add_nodes', input: { parent_id: 'plan', outline: '- Fruit' }, map: 'newer' },
  { reason: 'NotOnScreen', name: 'show_node', input: { node_id: 'kids' } },
  { reason: 'NoSuchTool', name: 'add_node', input: { parent_id: 'plans', outline: '- Fruit' } },
];

/**
 * What Orbit's map tools tell the AI of each call above, as the library the
 * pages are built on words it, with the reason the app says for it, which
 * the app reads from those words alone; and the page's own refusals. A later
 * Orbit that words one otherwise fails the app's ProtocolTest.
 */
export const toolFailures = (orbit: Orbit): { reason: string; text: string }[] => {
  const newer = `---\nschemaVersion: ${orbit.SUPPORTED_SCHEMA_VERSION + 1}\n---\n# Plan\n- A\n`;

  const called = FAILING_CALLS.map(({ reason, name, input, before, map, readOnly }) => {
    const tools = orbit.createMapTools(map === 'newer' ? newer : FAILING_MAP, { readOnly: readOnly === true });
    before?.forEach((call) => tools.run(call.name, call.input));
    const { ok, text } = tools.run(name, input);

    if (ok) {
      throw new Error(`${name} didn't fail as its example says: ${text}`);
    }

    return { reason, text };
  });

  const refused = [LOCKED.newer, LOCKED.unreadable, LOCKED.deleted, LOCKED.storage, VERSION_ON_SHOW, PRESENTED].map((why) => ({ reason: 'MapLocked', text: refusal(why) }));
  return [...called, ...refused];
};

/** All of them, as the app's tests read them. */
export const protocolExamples = (orbit: Orbit): string => {
  const examples = {
    map: { commands: Object.values(MAP_COMMANDS), messages: Object.values(MAP_MESSAGES), answers: MAP_ANSWERS, jobs: JOB_ANSWERS, toolFailures: toolFailures(orbit) },
    // The protocol of TVs and browsers the audience's page speaks, which the app's own has to match.
    audience: { protocol: RECEIVER_PROTOCOL, commands: Object.values(AUDIENCE_COMMANDS), messages: Object.values(AUDIENCE_MESSAGES) },
  };

  return `${JSON.stringify(examples, null, 2)}\n`;
};
