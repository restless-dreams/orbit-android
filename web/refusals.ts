// Why a change to a map is refused, as the AI is told (map-tools.ts): here,
// apart from Orbit, so the protocol's examples (protocol-examples.ts) can
// give the app each refusal as the page words it, as they're built without
// Orbit's module.

import type { Lock } from './changing';

/**
 * Why a map can't be changed, as the AI is told: the page's own reasons
 * (see changing.ts). The app sends its own for the rest: a map presented,
 * studied, sketched on or made into a path.
 */
export const LOCKED: Record<Lock, string> = {
  newer: 'a newer version of Orbit wrote it, and this version only shows it, so that none of it is lost',
  unreadable: 'Orbit couldn\'t read all of its text, so it only shows it until the person fixes the text',
  deleted: 'it was deleted',
  storage: 'a newer version of Orbit keeps the maps on this phone, and this version only shows them',
};

/** Why the map on screen can't be changed while an earlier version of it is on show. */
export const VERSION_ON_SHOW = 'the person is looking at an earlier version of it, which is only shown';

/** Why the map on screen can't be changed while it's presented, or its path made: the app says which. */
export const PRESENTED = 'the person is presenting it';

/** What the AI is told of a change refused: why, and that the map can still be read. */
export const refusal = (why: string): string => {
  return `The map can't be changed right now: ${why}. Nothing changed. You can still read it, and tell the person what you would change.`;
};
