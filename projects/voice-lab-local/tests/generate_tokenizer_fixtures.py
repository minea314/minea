"""Generate independent tokenizer fixtures: python -m pip install tokenizers==0.21.4.

Usage: python tests/generate_tokenizer_fixtures.py path/to/tokenizer.json output.json
The expected IDs come from the Hugging Face Rust tokenizer, not the Java tokenizer.
"""
import json
import random
import sys
from pathlib import Path
from tokenizers import Tokenizer

tokenizer = Tokenizer.from_file(sys.argv[1])
cases = [
    "안녕하세요.", "음 충전이 조금 이상해요", "느리게 충전되는데요", "수리받고 나서 부터요", "다른 가족서는 잘돼요",
    "안녕하세요. 수리 후 사용 상태를 확인하는 자동 안내입니다. 잠시 통화 괜찮으실까요?",
    "2026년 11월 19일 오후 2시 30분입니다.", "갤럭시 S26 Ultra, USB-C 충전기를 확인해주세요.",
    "네, 010-1234-5678 번호로 연락 주세요.", "가 나 다\r\n안녕하세요\t반갑습니다",
    "Hello, I'm testing Korean TTS.", "Àéôß привет こんにちは 你好 한국어",
    "🙂 😭 👨‍👩‍👧‍👦 오늘도 좋은 하루 되세요!", "空白\u00a0안녕\u2003문장\u2028끝\n", "", "  공백  ",
    "HA1 HE1 NI3 ZUO5 안녕", "<|begin_of_text|>안녕<|end_of_text|>",
]
prefix = ("<|caption_begin|><|caption_end|><|accent_begin|><|accent_end|>"
          "<|speaker_start|>None<|speaker_end|><|lang_begin|>Korean<|lang_end|>")
cases += [prefix + "제 목소리입니다. " + text for text in cases[:16]]
randomizer = random.Random(77)
characters = "가나다라마바사아자차카타파하0123456789ABCDEFGHIJK abcdefgh!?.,\n\t\u00a0"
cases += ["".join(randomizer.choice(characters) for _ in range(randomizer.randint(1, 150))) for _ in range(80)]
# Regression: Android uses Unicode whitespace without the unsupported desktop
# flag. Exercise every Unicode White_Space character and nearby non-whitespace
# characters, including leading/trailing and newline-adjacent contexts.
unicode_whitespace = [*range(0x09, 0x0E), 0x20, 0x85, 0xA0, 0x1680,
                      *range(0x2000, 0x200B), 0x2028, 0x2029, 0x202F, 0x205F, 0x3000]
for codepoint in unicode_whitespace:
    gap = chr(codepoint)
    cases += ["가" + gap + "나 123", gap * 2 + "Hello" + gap,
              "문장" + gap + "\r\n" + gap + "끝"]
for codepoint in [0x001C, 0x001D, 0x001E, 0x001F, 0x180E, 0x200B, 0xFEFF]:
    gap = chr(codepoint)
    cases += ["가" + gap + "나", gap + "Hello" + gap]
cases += ["I'm I'M we're WE'RE they've THEY'VE he'll HE'LL she'd SHE'D",
          "it’s it's it'S it'ſ", "'ſ 's 'S\u00a0'S\t'ſ\n'S", "I'ſ testing 한국어",
          "Kelvin k K ı I İ i ſ S s", "e\u0301 é 한\u0301글",
          prefix + "안녕하세요. 수리 후 사용은 괜찮으신가요? 충전 속도가 느려 불편하셨겠습니다."]
user_reference = "안녕하세요. 수리 후 사용은 괜찮으신가요?"
user_target = "충전 속도가 느려 불편하셨겠습니다. 잠시만 기다려 주시면 담당자에게 연결해 드리겠습니다."
cases += [user_target, prefix + user_reference + " " + user_target]
Path(sys.argv[2]).write_text(json.dumps([
    {"text": text, "ids": tokenizer.encode(text).ids} for text in cases
], ensure_ascii=False), encoding="utf-8")
print(f"Wrote {len(cases)} independent tokenizer test cases")
