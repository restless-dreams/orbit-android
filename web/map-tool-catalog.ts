// Orbit's map tools as the app offers them to the AI, written beside the
// pages as they're built (build.ts): assets/map/map-tools.json, which the
// app reads once (MapToolCatalog in its assistant/), so it lists the tools
// and says how to use them without a page. The definitions are the ones a
// map on screen offers, show_node among them: the app offers show_node only
// for the map on screen, and the rest on any map. The instructions go in the
// AI's system prompt: for a map on screen, where each change shows as it's
// made, or for maps read and changed as text, and for an AI that only reads.
//
// Only types come from Orbit here: build.ts gives it the Orbit it builds the
// pages with.

import type { createMapTools, OrbitMapToolDefinition, OrbitSVGRenderer } from '@restless-dreams/orbit';

/** What map-tools.json holds. */
export interface MapToolCatalog {
  /** How to use the tools, for the AI's system prompt. */
  instructions: {
    onScreen: string;
    onScreenReadOnly: string;
    onText: string;
    onTextReadOnly: string;
  };

  /** The tools, as MCP lists them: a name, a description, the input as JSON Schema, and whether it only reads or can remove what's there. */
  definitions: OrbitMapToolDefinition[];
}

/**
 * A map on screen as Orbit's tools tell one (by its `getDocument` and
 * `addNode`), with nothing drawn: the tools offer what they offer a map on
 * screen, without a browser to draw one. Nothing is ever called on it: the
 * tools are only listed. The pages' tests hold what it gives to a map drawn.
 */
const NOTHING_DRAWN = {
  getDocument: () => null,
  addNode: () => null,
  updateNode: () => null,
  moveNode: () => null,
  removeNode: () => null,
  flyTo: () => false,
  getFocusedNode: () => null,
  getViewMode: () => 'focus',
} as unknown as OrbitSVGRenderer;

/** A map's text, which the tools read and change as a document. */
const SOME_TEXT = '# Map\n';

/** The catalog, from `create`, the Orbit's own `createMapTools`. */
export const mapToolCatalog = (create: typeof createMapTools): MapToolCatalog => {
  return {
    instructions: {
      onScreen: create(NOTHING_DRAWN).instructions,
      onScreenReadOnly: create(NOTHING_DRAWN, { readOnly: true }).instructions,
      onText: create(SOME_TEXT).instructions,
      onTextReadOnly: create(SOME_TEXT, { readOnly: true }).instructions,
    },
    definitions: create(NOTHING_DRAWN).definitions,
  };
};

/** The catalog as map-tools.json has it. */
export const mapToolCatalogJson = (create: typeof createMapTools): string => {
  return `${JSON.stringify(mapToolCatalog(create), null, 2)}\n`;
};
