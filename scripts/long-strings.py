#!/usr/bin/env python3
"""Fails when an APK's code loads a long string constant in a way Android 15's ART can lose.

Android 15's ART, with its mark-compact collector (and phones on Android 12 to 14 that got that ART as an update),
keeps the string a const-string instruction loaded in a per-thread cache of its interpreter. At each compaction the
collector sweeps that cache and leaves an entry it can't mark as it was. A string of 12 KiB or more, which lives in the
large object space, can be lost that way: the next time the same instruction runs, it hands out a string that's gone,
and the app throws "Attempt to invoke virtual method … on a null object reference", or crashes in native code. R8 once
made the markdown lexer's tables load that way on every turn of a loop, and every note showed blank
(app/proguard-rules.pro). Android 16's ART empties the cache instead.

Any such instruction that runs more than once is exposed: one inside a loop, and one in a method that's called again
and again. What matters is the code in the APK, not the source: D8 and R8 can load a constant again inside a loop even
where the source holds it in a local, as R8 did to the markdown lexer's tables. So every const-string of a string that
long fails the check, except the shapes in REVIEWED_SHAPES, each checked for what makes it safe.

    scripts/long-strings.py <apk>…

dexdump comes from DEXDUMP, or else from the newest build tools of the Android SDK in ANDROID_HOME (or ~/Android/Sdk).
Prints each load with its method's name as R8 left it (the build's mapping.txt has the original), and fails on any
that isn't a reviewed shape, or when it reads no code at all.
"""
import glob
import os
import re
import struct
import subprocess
import sys
import tempfile
import zipfile
from dataclasses import dataclass

# The smallest object ART puts in its large object space: three 4 KB pages.
LARGE_OBJECT_BYTES = 3 * 4096

# What a String object takes before its characters: its class, its lock, its length and its hash.
STRING_HEADER_BYTES = 16

# A method's first line in dexdump's disassembly, and each instruction's: its code units, its address, and itself.
METHOD = re.compile(r"\|\[[0-9a-f]+\] (\S+)$")
INSTRUCTION = re.compile(r"^[0-9a-f]+: ((?:[0-9a-f]{4} ?)+)\s*\|([0-9a-f]{4,8}): (.*)$")

# A branch back to an earlier address, which closes a loop: its target.
BACKWARD_BRANCH = re.compile(r"^(?:goto(?:/16|/32)?|if-\w+) .*?([0-9a-f]{4,8}) // -")

# A call: its registers, as a list or a range, and the method it calls.
INVOKE = re.compile(r"^invoke-[\w/-]+ \{([^}]*)\}, L([^;]+);\.(\S+)")

# A register an instruction names.
REGISTER = re.compile(r"\bv(\d+)\b")


@dataclass
class Load:
    """A const-string of a long string, and what the shapes need to know of it."""

    dex: str
    method: str
    address: int
    size: int

    # Whether a branch back to an earlier address passes over it, so it can run again in one call.
    in_loop: bool

    # Whether the first instruction that reads its register calls another method with it, outside java.lang.String:
    # the string then stays in that method's frame while it's read.
    handed_on: bool

    def describe(self) -> str:
        return f"{self.dex}: {self.method}, at {self.address:04x}, a string of {self.size} bytes"


@dataclass
class Calls:
    """Where a method is called from: from a static initializer, outside its loops, each such call once; or anywhere else."""

    once: int = 0
    elsewhere: int = 0


def loaded_once(load: Load, calls: dict[str, Calls]) -> bool:
    """
    Loaded outside any loop and handed on, in a static initializer, or in a method called from exactly one place: a
    static initializer, outside its loops. A static initializer runs once a process, so each call it makes does too, but
    a method two of them call (or one, twice) runs twice: its string goes through the interpreter's cache again.
    """
    if load.in_loop or not load.handed_on:
        return False

    if load.method.split(":")[0].endswith(".<clinit>"):
        return True

    callers = calls.get(load.method)
    return callers is not None and callers.once == 1 and callers.elsewhere == 0


# The loads that can't run more than once in a process, with why each is safe. A new one is a decision for a person,
# checked on an Android 15 emulator, not a pattern to add here to make the check pass.
REVIEWED_SHAPES = [
    (
        "loaded once and handed on",
        "it runs once a process, in a static initializer or in a method that one call in a static initializer makes, "
        "outside its loops, and the method it's handed to holds the string in a register for as long as it reads it: "
        "the markdown lexer's transition table, as app/proguard-rules.pro keeps it",
        loaded_once,
    ),
]


def unsigned_leb128(data: bytes, offset: int) -> tuple[int, int]:
    """The number at `offset`, and the offset after it."""
    value = 0
    shift = 0

    while True:
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift

        if byte < 0x80:
            return value, offset

        shift += 7


def string_sizes(dex: bytes) -> list[int]:
    """The size of each of the dex file's strings as an object of ART's: a byte a character when all are ASCII."""
    count, table = struct.unpack_from("<II", dex, 0x38)
    sizes = []

    for index in range(count):
        data = struct.unpack_from("<I", dex, table + 4 * index)[0]
        characters, start = unsigned_leb128(dex, data)
        encoded = dex[start:dex.index(b"\0", start)]
        all_ascii = all(0 < byte < 0x80 for byte in encoded)
        sizes.append(STRING_HEADER_BYTES + (characters if all_ascii else 2 * characters))

    return sizes


def string_index(units: list[str], jumbo: bool) -> int:
    """The string a const-string's code units name: 1aAA BBBB, or 1bAA BBBB BBBB, each unit's bytes little-endian."""
    index = int(units[1][2:] + units[1][:2], 16)

    if jumbo:
        index |= int(units[2][2:] + units[2][:2], 16) << 16

    return index


def registers(listed: str) -> set[int]:
    """The registers of a call's braces: each one listed, or each one in a range (`v0 .. v5`)."""
    numbers = [int(number) for number in REGISTER.findall(listed)]

    if ".." in listed and len(numbers) == 2:
        return set(range(numbers[0], numbers[1] + 1))

    return set(numbers)


def handed_on(instructions: list[tuple[int, list[str], str]], position: int) -> bool:
    """Whether the first instruction after `position` that names its register calls a method outside String with it."""
    register = REGISTER.search(instructions[position][2]).group(1)
    named = re.compile(rf"\bv{register}\b")

    for _, _, text in instructions[position + 1:]:
        # Its operands, without a string's characters or dexdump's comment.
        operands = text.split('"')[0].split(" // ")[0]

        if not named.search(operands):
            continue

        call = INVOKE.match(text)
        return call is not None and int(register) in registers(call.group(1)) and call.group(2) != "java/lang/String"

    return False


def check_method(
    dex: str,
    method: str,
    instructions: list[tuple[int, list[str], str]],
    sizes: list[int],
    loads: list[Load],
    calls: dict[str, Calls],
):
    """Notes the method's loads of long strings, and the methods it calls."""
    loops = []

    for address, _, text in instructions:
        branch = BACKWARD_BRANCH.match(text)

        if branch:
            loops.append((int(branch.group(1), 16), address))

    in_clinit = method.split(":")[0].endswith(".<clinit>")

    for position, (address, units, text) in enumerate(instructions):
        in_loop = any(start <= address < end for start, end in loops)
        call = INVOKE.match(text)

        if call:
            callee = calls.setdefault(f"{call.group(2).replace('/', '.')}.{call.group(3)}", Calls())

            if in_clinit and not in_loop:
                callee.once += 1
            else:
                callee.elsewhere += 1

            continue

        if not text.startswith("const-string"):
            continue

        size = sizes[string_index(units, text.startswith("const-string/jumbo"))]

        if size >= LARGE_OBJECT_BYTES:
            loads.append(Load(dex, method, address, size, in_loop, handed_on(instructions, position)))


def read_dex(name: str, dex: bytes, dexdump: str, loads: list[Load], calls: dict[str, Calls]):
    """Reads one dex file's code through dexdump, a line at a time, and fails when dexdump reads no code from it."""
    sizes = string_sizes(dex)
    methods = 0
    lines = 0

    with tempfile.NamedTemporaryFile(suffix=".dex") as file:
        file.write(dex)
        file.flush()

        with subprocess.Popen(
            [dexdump, "-d", file.name], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, errors="replace"
        ) as process:
            method = None
            instructions = []

            for line in process.stdout:
                header = METHOD.search(line)

                if header:
                    if method:
                        check_method(name, method, instructions, sizes, loads, calls)

                    method = header.group(1)
                    instructions = []
                    methods += 1
                    continue

                instruction = INSTRUCTION.match(line)

                if instruction and method:
                    address = int(instruction.group(2), 16)
                    instructions.append((address, instruction.group(1).split(), instruction.group(3)))
                    lines += 1

            if method:
                check_method(name, method, instructions, sizes, loads, calls)

    if process.returncode != 0:
        sys.exit(f"{dexdump} failed on {name} ({process.returncode})")

    if methods == 0 or lines == 0:
        sys.exit(f"{dexdump} read no code from {name}: is it dexdump, and does it still print what this script reads?")


def newest_dexdump() -> str:
    """DEXDUMP, or dexdump from the newest build tools of the Android SDK in ANDROID_HOME, or in ~/Android/Sdk."""
    if os.environ.get("DEXDUMP"):
        return os.environ["DEXDUMP"]

    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or os.path.expanduser("~/Android/Sdk")
    found = glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump"))
    versions = sorted(found, key=lambda path: [int(part) for part in re.findall(r"\d+", path)])

    if not versions:
        sys.exit(f"No dexdump in {sdk}/build-tools: set DEXDUMP to its path")

    return versions[-1]


def check_apk(path: str, dexdump: str) -> bool:
    """Prints the APK's loads of long strings, and whether each is a reviewed shape. False when any isn't."""
    loads = []
    calls = {}

    with zipfile.ZipFile(path) as apk:
        names = sorted(name for name in apk.namelist() if re.fullmatch(r"classes\d*\.dex", name))

        if not names:
            sys.exit(f"{path} holds no code (classes.dex)")

        for name in names:
            read_dex(name, apk.read(name), dexdump, loads, calls)

    unreviewed = []

    for load in loads:
        shape = next((shape for shape in REVIEWED_SHAPES if shape[2](load, calls)), None)

        if shape:
            print(f"{path}: {load.describe()}: {shape[0]}, so it's safe: {shape[1]}")
        else:
            unreviewed.append(load)

    if unreviewed:
        print(f"{path}: long string constants that Android 15's ART can lose:", file=sys.stderr)

        for load in unreviewed:
            where = "inside a loop" if load.in_loop else "in a method that may run more than once"
            print(f"  {load.describe()}, {where}", file=sys.stderr)

    return not unreviewed


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)

    dexdump = newest_dexdump()
    results = [check_apk(path, dexdump) for path in sys.argv[1:]]

    if not all(results):
        print(
            "Find each method in the build's mapping.txt. Load the string once and hand it on, or keep R8 from "
            "inlining the code that does, as app/proguard-rules.pro does for the markdown lexer, and check the change "
            "on an Android 15 emulator.",
            file=sys.stderr,
        )
        sys.exit(1)


if __name__ == "__main__":
    main()
