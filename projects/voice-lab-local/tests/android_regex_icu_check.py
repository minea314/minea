"""Independent ICU4C regex-backend check for the production tokenizer expression.

This is a Linux ICU surrogate, NOT an Android/device/instrumentation test. Android
uses ICU4C for regex, but its ICU version may differ. The whole tokenizer's token
IDs are checked separately against Hugging Face by TokenizerParity.java.

Usage:
  python tests/android_regex_icu_check.py tokenizer.json exported-pattern.json \
    tests/tokenizer-parity-fixtures.json output-report.json

Requires system libicui18n and Python tokenizers==0.21.4. No ICU headers or compiler.
The exported pattern must be produced by TokenizerPatternExport.java from the
production BpeTokenizer.compilePieces function; it is not reconstructed here.
"""
import ctypes as c
import ctypes.util
import json
import re
import sys
from pathlib import Path
from tokenizers import Regex, pre_tokenizers

lib_name = ctypes.util.find_library("icui18n")
if not lib_name:
    raise SystemExit("System ICU4C runtime is required")
lib = c.CDLL(lib_name)
version_match = re.search(r"\.so\.(\d+)", lib_name)
suffix = "_" + version_match.group(1) if version_match else ""

def function(name, result, arguments):
    try:
        f = getattr(lib, name + suffix)
    except AttributeError:
        f = getattr(lib, name)
    f.restype = result
    f.argtypes = arguments
    return f

UChar = c.c_uint16
Error = c.c_int32
Handle = c.c_void_p
open_regex = function("uregex_open", Handle, [c.POINTER(UChar), c.c_int32, c.c_uint32, c.c_void_p, c.POINTER(Error)])
close_regex = function("uregex_close", None, [Handle])
set_text = function("uregex_setText", None, [Handle, c.POINTER(UChar), c.c_int32, c.POINTER(Error)])
find_next = function("uregex_findNext", c.c_int8, [Handle, c.POINTER(Error)])
match_start = function("uregex_start", c.c_int32, [Handle, c.c_int32, c.POINTER(Error)])
match_end = function("uregex_end", c.c_int32, [Handle, c.c_int32, c.POINTER(Error)])

def utf16(text):
    raw = text.encode("utf-16-le")
    # ICU accepts explicit length zero but still receives a non-null pointer.
    data = (UChar * max(1, len(raw) // 2))()
    if raw:
        c.memmove(data, raw, len(raw))
    return raw, data

class Compiled:
    def __init__(self, pattern):
        raw, chars = utf16(pattern)
        error = Error()
        self.handle = open_regex(chars, len(raw) // 2, 0, None, c.byref(error))
        if error.value > 0 or not self.handle:
            raise AssertionError(f"ICU compile failed: error {error.value}")

    def pieces(self, text):
        raw, chars = utf16(text)
        error = Error()
        set_text(self.handle, chars, len(raw) // 2, c.byref(error))
        out, previous = [], 0
        while find_next(self.handle, c.byref(error)):
            start = match_start(self.handle, 0, c.byref(error))
            end = match_end(self.handle, 0, c.byref(error))
            if start > previous:
                out.append(raw[previous * 2:start * 2].decode("utf-16-le"))
            if end > start:
                out.append(raw[start * 2:end * 2].decode("utf-16-le"))
            previous = end
        if previous * 2 < len(raw):
            out.append(raw[previous * 2:].decode("utf-16-le"))
        if error.value > 0:
            raise AssertionError(f"ICU matching failed: error {error.value}")
        return out

    def close(self):
        close_regex(self.handle)

model = json.loads(Path(sys.argv[1]).read_text())
original = model["pre_tokenizer"]["pretokenizers"][0]["pattern"]["Regex"]
exported = json.loads(Path(sys.argv[2]).read_text())
assert exported["java_flags"] == 64, "Expected only the Android-accepted Unicode-case flag"
cases = json.loads(Path(sys.argv[3]).read_text())
oracle = pre_tokenizers.Split(Regex(original), behavior="isolated", invert=False)
original_icu, fixed_icu = Compiled(original), Compiled(exported["pattern"])
try:
    for i, case in enumerate(cases):
        text = case["text"]
        expected = [piece for piece, offsets in oracle.pre_tokenize_str(text)]
        original_pieces = original_icu.pieces(text)
        fixed_pieces = fixed_icu.pieces(text)
        if original_pieces != expected or fixed_pieces != expected:
            raise AssertionError(json.dumps({"case": i, "text": text, "expected_hf": expected,
                                            "original_icu": original_pieces, "fixed_icu": fixed_pieces}, ensure_ascii=False))
finally:
    original_icu.close()
    fixed_icu.close()
report = {
    "test_kind": "host ICU4C backend surrogate, not Android/device execution",
    "icu_library": lib_name,
    "cases": len(cases),
    "production_java_flags": exported["java_flags"],
    "native_icu_flags": 0,
    "original_icu_matches_hf_split": True,
    "production_portable_icu_matches_hf_split": True,
    "android_device_executed": False,
    "covers": ["Korean", "conditioned user text", "Unicode whitespace", "nearby non-whitespace",
               "Unicode case folding", "mixed scripts", "emoji", "newlines"]
}
Path(sys.argv[4]).write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
print(json.dumps(report, ensure_ascii=False))
