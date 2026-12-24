/**
 * A map shared as a web page: one HTML file with Orbit, the map and its
 * pictures inside, which opens in any browser, offline. Readers explore it
 * with Orbit's own controls, or present it: one idea at a time with its note
 * as a caption, stepped with keys, clicks or swipes, full screen where the
 * browser allows.
 *
 * The app writes the map into the page as JSON (#orbit-map): its markdown,
 * the app's colors for maps without a style, the presentation's path, and
 * the app's words, in its language, which the page's `lang` names.
 *
 * Printed, the page is the map laid out for paper (web/print.ts). The app
 * prints the same page through Android's print framework: then it holds
 * only that layout, and says when its pictures are in, and how many
 * couldn't be.
 */
import { createOrbitMap, parseOrbit, renderPrintLayout } from '@restless-dreams/orbit';
import type { OrbitNode } from '@restless-dreams/orbit';
import { receive } from './audience';
import { automaticRings, knownStyle, nodeTypeFor, nodeTypes, themeOption } from './look';
import type { AppTheme } from './look';
import { picturesLoaded, printColors, printOptions, withoutPicturesLeftOut } from './print';
import type { PrintRequest } from './print';
import { pageWords, speak } from './words';
import type { PageWords } from './words';

interface PageData {
  markdown: string;
  theme: AppTheme;

  /** The ideas to present, in order; every idea in reading order when empty. */
  path?: string[];

  /** Where to download the map for Orbit, when a device on the local network serves the page. */
  download?: string | null;

  /** What the page says itself, in the app's language: the kinds of ideas, a goal ring's words, a list's made-up top idea. English without them. */
  words?: Partial<PageWords> | null;

  /** Set when the app prints the map: what its picture shows. */
  print?: PrintRequest | null;

  /** The map's sounds inside the page, as data: URLs by the address the map gives them, to play away from the phone. */
  sounds?: Record<string, string> | null;

  /** The live photos' motions inside the page, as data: URLs by the address the map gives them. */
  motions?: Record<string, string> | null;
}

declare global {
  interface Window {
    /** The app's channel to a page it prints (MapPrinter.kt): the page says when it's ready. */
    orbitPrint?: { postMessage(message: string): void };
  }
}

/** A swipe at least this long, in px, steps to the next idea or back. */
const SWIPE = 60;
/** The controls step aside after this long without the pointer moving, in ms. */
const CONTROLS_LINGER = 2_500;
/** The longest a shared page waits for a quiet moment to lay the map out for print, in ms. */
const PRINT_LAYOUT_DELAY = 2_000;

const readingOrder = (root: OrbitNode): string[] => {
  const ids: string[] = [];

  const visit = (node: OrbitNode) => {
    ids.push(node.id);
    node.children.forEach(visit);
  };

  visit(root);
  return ids;
};

const data = JSON.parse(document.getElementById('orbit-map')?.textContent ?? '{}') as PageData;
speak(data.words);
const page = document.body;
const parsed = parseOrbit(data.markdown, { untitled: pageWords().untitledMap });

/** Each sound plays from inside the page: its address swapped for the one the app put in, by its place in the map's folder. */
const withSounds = (node: OrbitNode, sounds: Record<string, string>): void => {
  const inside = node.audio ? sounds[node.audio.src.replace(/^\.\//, '')] : undefined;

  if (node.audio && inside) {
    node.audio = { ...node.audio, src: inside };
  }

  node.children.forEach((child) => withSounds(child, sounds));
};

withSounds(parsed.root, data.sounds ?? {});

/** Each live photo plays its motion from inside the page, where the app put it in; one left out shows still. */
const withMotions = (node: OrbitNode, motions: Record<string, string>): void => {
  const motion = node.image?.motion;
  const inside = motion ? motions[motion.src.replace(/^\.\//, '')] : undefined;

  if (node.image && motion && inside) {
    node.image = { ...node.image, motion: { ...motion, src: inside } };
  }

  node.children.forEach((child) => withMotions(child, motions));
};

withMotions(parsed.root, data.motions ?? {});
const style = knownStyle(parsed.options.theme);
const printed = document.getElementById('print') as HTMLElement;
let laidOut = false;

/** Lays the map out for paper, once: the page shows only that in print. */
const layOutForPrint = (): void => {
  if (laidOut) {
    return;
  }

  laidOut = true;
  const options = printOptions(parsed, data.theme, style, data.print, document.documentElement.lang);

  for (const [name, value] of Object.entries(printColors(options.theme ?? parsed.options.theme))) {
    printed.style.setProperty(name, value);
  }

  renderPrintLayout(printed, parsed, options);
  withoutPicturesLeftOut(printed, parsed.options.baseUrl);
};

/** The page as people explore and present it. */
const startExploring = (): void => {
  const explore = createOrbitMap(document.getElementById('explore') as HTMLElement, parsed, {
    theme: themeOption(data.theme, style),
    nodeTypes: nodeTypes(),
    nodeTypeFor: nodeTypeFor(() => automaticRings(parsed)),
    // The page carries the map's pictures and sounds, never its ideas' files: it lists them, and says they stayed with the map.
    openFiles: false,
  });
  const order = data.path?.length ? data.path : readingOrder(parsed.root);
  const count = document.querySelector<HTMLElement>('.page__count')!;
  const title = document.querySelector<HTMLElement>('.audience__title')!;
  const caption = document.querySelector<HTMLElement>('.audience__caption')!;
  const presentButton = document.querySelector<HTMLButtonElement>('button.page__present')!;
  const controls = document.querySelector<HTMLElement>('.page__controls')!;
  const download = document.querySelector<HTMLAnchorElement>('.page__download');

  if (data.download && download) {
    download.href = data.download;
    download.hidden = false;
    page.classList.add('page--downloadable');
  }

  let index = 0;
  let presenting = false;
  let linger = 0;

  /** Presents from the idea being explored, or from the top. */
  const present = (): void => {
    presenting = true;
    index = Math.max(0, order.indexOf(explore.getFocusedNode()?.id ?? ''));
    page.classList.add('page--presenting');
    receive({ type: 'show', markdown: data.markdown, theme: data.theme, focus: order[index], captions: true });
    step(0);
    showControls();
    // Present hides: the title of the idea shown takes the focus, and the keys with it. Left to the browser, focus
    // drops onto the page, or in Safari, gone full screen, can stay with the hidden button.
    title.focus({ preventScroll: true });
    document.documentElement.requestFullscreen?.().catch(() => undefined);
  };

  const stop = (): void => {
    presenting = false;
    receive({ type: 'end' });
    page.classList.remove('page--presenting', 'page--controls');
    // Focus goes back to Present, where it was, rather than onto the page with the title it was on.
    presentButton.focus({ preventScroll: true });

    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => undefined);
    }

    // The map to explore picks up where the presentation was.
    explore.flyTo(order[index]);
  };

  const step = (by: number): void => {
    index = Math.min(order.length - 1, Math.max(0, index + by));
    receive({ type: 'step', id: order[index], index, total: order.length });
    count.textContent = `${index + 1} / ${order.length}`;
  };

  /** Shows the controls, which step aside after a moment: not while the keyboard is on one of them, which they wait for to leave. */
  const showControls = (): void => {
    // Focus leaving them as the presentation stops brings nothing back.
    if (!presenting) {
      return;
    }

    page.classList.add('page--controls');
    window.clearTimeout(linger);

    linger = window.setTimeout(() => {
      if (!controls.contains(document.activeElement)) {
        page.classList.remove('page--controls');
      }
    }, CONTROLS_LINGER);
  };

  controls.addEventListener('focusin', showControls);
  controls.addEventListener('focusout', showControls);

  presentButton.addEventListener('click', present);
  document.querySelector('[data-close]')?.addEventListener('click', stop);

  document.querySelectorAll<HTMLElement>('[data-step]').forEach((button) => {
    button.addEventListener('click', () => {
      step(Number(button.dataset.step));
      showControls();
    });
  });

  document.addEventListener('keydown', (event) => {
    if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey) {
      return;
    }

    if (!presenting) {
      if (event.key === 'p' || event.key === 'P' || event.key === 'F5') {
        event.preventDefault();
        present();
      }

      return;
    }

    // Tab goes on to the idea shown's links, then to the controls, as the page orders them, and Shift+Tab back: the
    // browser's. Where the browser would leave the keyboard on nothing, the page goes on instead: from the page itself,
    // to the first of the controls, or the last with Shift+Tab; from the idea shown, first of all, back to the last of
    // them; and from its first link back to the idea shown, which the browser's Tab never stops on by itself.
    if (event.key === 'Tab') {
      const focused = document.activeElement;
      const onNothing = !focused || focused === document.body || focused === document.documentElement;
      const firstLink = caption.querySelector('a[href], button, [tabindex]:not([tabindex="-1"])');

      if (event.shiftKey && firstLink !== null && focused === firstLink) {
        event.preventDefault();
        title.focus({ preventScroll: true });
      } else if (onNothing || (focused === title && event.shiftKey)) {
        const buttons = controls.querySelectorAll<HTMLButtonElement>('button');
        event.preventDefault();
        buttons[event.shiftKey ? buttons.length - 1 : 0]?.focus({ preventScroll: true });
      }

      return;
    }

    const forward = ['ArrowRight', 'ArrowDown', 'PageDown', ' ', 'Enter'];
    const back = ['ArrowLeft', 'ArrowUp', 'PageUp', 'Backspace'];

    // On a control, Enter and Space press it, as anywhere on the web.
    if ((event.key === 'Enter' || event.key === ' ') && (event.target as Element | null)?.closest?.('button, a[href]')) {
      return;
    }

    if (forward.includes(event.key) || back.includes(event.key)) {
      event.preventDefault();

      // A key held down steps once: its repeats, as the browser sends them while it's held, don't.
      if (!event.repeat) {
        step(forward.includes(event.key) ? 1 : -1);
      }
    } else if (event.key === 'Escape') {
      stop();
    }
  });

  // Leaving full screen with the browser's own Escape also ends the presentation.
  document.addEventListener('fullscreenchange', () => {
    if (presenting && !document.fullscreenElement && document.fullscreenEnabled) {
      stop();
    }
  });

  // While presenting, a swipe steps and a tap shows the controls; the pointer moving shows them too.
  let start: { x: number; y: number } | null = null;

  page.addEventListener('pointerdown', (event) => {
    if (presenting && !(event.target as Element).closest('.page__controls')) {
      start = { x: event.clientX, y: event.clientY };
    }
  });

  page.addEventListener('pointerup', (event) => {
    if (!presenting || !start) {
      return;
    }

    const dx = event.clientX - start.x;
    const dy = event.clientY - start.y;
    start = null;

    if (Math.abs(dx) >= SWIPE && Math.abs(dx) > Math.abs(dy)) {
      step(dx < 0 ? 1 : -1);
    } else if (Math.abs(dx) < 10 && Math.abs(dy) < 10) {
      showControls();
    }
  });

  page.addEventListener('pointermove', (event) => {
    if (presenting && event.pointerType === 'mouse') {
      showControls();
    }
  });
};

if (data.print) {
  // The app is printing the map: the page is only its layout. It tells the app once that's done, so a big map's layout
  // takes none of its pictures' time, and the app prints once the pictures are in, saying how many it goes without
  // (`ready:2`), as pictures from the web the phone couldn't reach.
  layOutForPrint();
  window.orbitPrint?.postMessage('laid-out');
  void picturesLoaded(printed).then((missing) => window.orbitPrint?.postMessage(missing > 0 ? `ready:${missing}` : 'ready'));
} else {
  startExploring();
  // Printed from a browser, the page is the map laid out for paper: before it prints, or once it's quiet.
  window.addEventListener('beforeprint', layOutForPrint);

  if (typeof window.requestIdleCallback === 'function') {
    window.requestIdleCallback(layOutForPrint, { timeout: PRINT_LAYOUT_DELAY });
  } else {
    window.setTimeout(layOutForPrint, PRINT_LAYOUT_DELAY);
  }
}
