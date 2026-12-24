import { afterEach, describe, expect, test } from 'bun:test';
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

// scripts/long-strings.py, which CI runs on the release builds before any device: an APK whose code loads a long
// string constant, with dexdump's disassembly of it, from a dexdump of the test's own. Its string is long enough for
// ART's large object space; what calls the method that loads it is what each test changes.
const SCRIPT = join(import.meta.dir, '../scripts/long-strings.py');

// The method that loads the long string and hands it on, as R8 leaves the markdown lexer's tables, and its callers.
const LOADER = 'com.example.Tables.unpack:()[I';
const CALL_LOADER = 'invoke-static {}, Lcom/example/Tables;.unpack:()[I // method@0002';
const STATIC_INITIALIZER = 'com.example.Grammar.<clinit>:()V';
const OTHER_STATIC_INITIALIZER = 'com.example.Syntax.<clinit>:()V';
const ORDINARY_METHOD = 'com.example.Grammar.read:()V';
const folders: string[] = [];

afterEach(() => {
  folders.splice(0).forEach((folder) => rmSync(folder, { recursive: true, force: true }));
});

/** An instruction as `dexdump -d` prints it: where it is in the file, its code units, its address and itself. */
const instruction = (address: number, units: string, text: string): string => {
  return `000200: ${units.padEnd(39)}|${address.toString(16).padStart(4, '0')}: ${text}`;
};

/** A method as `dexdump -d` prints it: its first line, then its instructions. */
const method = (name: string, instructions: string[]): string => {
  return [`000100:                                        |[000100] ${name}`, ...instructions].join('\n');
};

/** Loads the long string (string@0000) and hands it on to a method outside String, outside any loop. */
const loadsAndHandsOn = (name: string): string => {
  return method(name, [
    instruction(0, '1a00 0000', 'const-string v0, "aaaa" // string@0000'),
    instruction(2, '7110 0100 0000', 'invoke-static {v0}, Lcom/example/Lexer;.read:(Ljava/lang/String;)[I // method@0001'),
    instruction(5, '1100', 'return-object v0'),
  ]);
};

/** Calls the loader `times` times, one after another, outside any loop. */
const callsLoader = (name: string, times: number): string => {
  const calls = Array.from({ length: times }, (_, call) => instruction(call * 3, '7100 0200 0000', CALL_LOADER));
  return method(name, [...calls, instruction(times * 3, '0e00', 'return-void')]);
};

/** Calls the loader once, inside a loop: a branch back to the call, after it. */
const callsLoaderInALoop = (name: string): string => {
  return method(name, [
    instruction(0, '7100 0200 0000', CALL_LOADER),
    instruction(3, '28fd', 'goto 0000 // -0003'),
  ]);
};

/** Loads the long string inside a loop, and hands it on each time. */
const loadsInALoop = (name: string): string => {
  return method(name, [
    instruction(0, '1a00 0000', 'const-string v0, "aaaa" // string@0000'),
    instruction(2, '7110 0100 0000', 'invoke-static {v0}, Lcom/example/Lexer;.read:(Ljava/lang/String;)[I // method@0001'),
    instruction(5, '28fb', 'goto 0000 // -0005'),
  ]);
};

/** An unsigned LEB128 number, as a dex file writes a string's length. */
const leb128 = (value: number): number[] => {
  const bytes = [];
  let rest = value;

  while (rest >= 0x80) {
    bytes.push((rest & 0x7f) | 0x80);
    rest >>>= 7;
  }

  bytes.push(rest);
  return bytes;
};

/** A dex file with only what the script reads of it: its table of strings, the first one 13,000 ASCII characters. */
const dex = (): Uint8Array => {
  const strings = ['a'.repeat(13_000), 'b'];
  const header = 0x70;
  const table = header;
  const data = strings.map((text) => [...leb128(text.length), ...new TextEncoder().encode(text), 0]);
  const bytes = new Uint8Array(table + 4 * strings.length + data.reduce((size, encoded) => size + encoded.length, 0));
  const view = new DataView(bytes.buffer);
  bytes.set(new TextEncoder().encode('dex\n035\0'));
  view.setUint32(0x38, strings.length, true);
  view.setUint32(0x3c, table, true);
  let offset = table + 4 * strings.length;

  data.forEach((encoded, index) => {
    view.setUint32(table + 4 * index, offset, true);
    bytes.set(encoded, offset);
    offset += encoded.length;
  });

  return bytes;
};

/** Runs the check on an APK whose code dexdump disassembles as `methods`: whether it passes, and what it says. */
const check = (methods: string[]): { passes: boolean; said: string } => {
  const folder = mkdtempSync(join(tmpdir(), 'long-strings-'));
  folders.push(folder);
  writeFileSync(join(folder, 'classes.dex'), dex());
  writeFileSync(join(folder, 'disassembly.txt'), `${methods.join('\n')}\n`);
  writeFileSync(join(folder, 'dexdump'), `#!/bin/sh\ncat '${join(folder, 'disassembly.txt')}'\n`);
  chmodSync(join(folder, 'dexdump'), 0o755);
  const apk = join(folder, 'app.apk');
  const zip = Bun.spawnSync(['python3', '-I', '-c', 'import sys, zipfile; zipfile.ZipFile(sys.argv[1], "w").write(sys.argv[2], "classes.dex")', apk, join(folder, 'classes.dex')]);

  if (zip.exitCode !== 0) {
    throw new Error(`The APK wasn't made: ${zip.stderr.toString()}`);
  }

  const run = Bun.spawnSync(['python3', '-I', SCRIPT, apk], { env: { ...process.env, DEXDUMP: join(folder, 'dexdump') } });
  return { passes: run.exitCode === 0, said: `${run.stdout.toString()}${run.stderr.toString()}` };
};

describe('a long string loaded by a method a static initializer calls', () => {
  test('called from nowhere the check reads, it fails: something it can\'t see may call it again and again', () => {
    const { passes, said } = check([loadsAndHandsOn(LOADER)]);

    expect(passes).toBe(false);
    expect(said).toContain(`${LOADER}, at 0000, a string of 13016 bytes, in a method that may run more than once`);
  });

  test('called once, from one static initializer, outside its loops, it passes', () => {
    const { passes, said } = check([loadsAndHandsOn(LOADER), callsLoader(STATIC_INITIALIZER, 1)]);

    expect(passes).toBe(true);
    expect(said).toContain(`${LOADER}, at 0000, a string of 13016 bytes: loaded once and handed on`);
  });

  test('called twice by one static initializer, it fails: it runs twice', () => {
    const { passes, said } = check([loadsAndHandsOn(LOADER), callsLoader(STATIC_INITIALIZER, 2)]);

    expect(passes).toBe(false);
    expect(said).toContain(`${LOADER}, at 0000, a string of 13016 bytes, in a method that may run more than once`);
  });

  test('called once each by two static initializers, it fails: each runs once, so it runs twice', () => {
    const { passes } = check([loadsAndHandsOn(LOADER), callsLoader(STATIC_INITIALIZER, 1), callsLoader(OTHER_STATIC_INITIALIZER, 1)]);

    expect(passes).toBe(false);
  });

  test('called once, inside a static initializer\'s loop, it fails', () => {
    const { passes } = check([loadsAndHandsOn(LOADER), callsLoaderInALoop(STATIC_INITIALIZER)]);

    expect(passes).toBe(false);
  });

  test('called once, from a method that isn\'t a static initializer, it fails', () => {
    const { passes } = check([loadsAndHandsOn(LOADER), callsLoader(ORDINARY_METHOD, 1)]);

    expect(passes).toBe(false);
  });

  test('called once from a static initializer and once from another method, it fails', () => {
    const { passes } = check([loadsAndHandsOn(LOADER), callsLoader(STATIC_INITIALIZER, 1), callsLoader(ORDINARY_METHOD, 1)]);

    expect(passes).toBe(false);
  });
});

describe('a long string loaded by a static initializer itself', () => {
  test('outside its loops, it passes', () => {
    const { passes, said } = check([loadsAndHandsOn(STATIC_INITIALIZER)]);

    expect(passes).toBe(true);
    expect(said).toContain('loaded once and handed on');
  });

  test('inside a loop, it fails', () => {
    const { passes, said } = check([loadsInALoop(STATIC_INITIALIZER)]);

    expect(passes).toBe(false);
    expect(said).toContain(`${STATIC_INITIALIZER}, at 0000, a string of 13016 bytes, inside a loop`);
  });
});
