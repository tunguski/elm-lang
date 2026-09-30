// Elm's `Char`. A Char is a code point, so the classification predicates work on code points rather
// than on UTF-16 code units.

import { Char, chr } from "./Kernel";

export type { Char };

export const toCode = (c: Char): number => c.c;

export const fromCode = (n: number): Char => chr(n);

const single = (c: Char, f: (s: string) => string): Char =>
  chr(f(String.fromCodePoint(c.c)).codePointAt(0)!);

export const toUpper = (c: Char): Char => single(c, (s) => s.toUpperCase());

export const toLower = (c: Char): Char => single(c, (s) => s.toLowerCase());

export const toLocaleUpper = (c: Char): Char => single(c, (s) => s.toLocaleUpperCase());

export const toLocaleLower = (c: Char): Char => single(c, (s) => s.toLocaleLowerCase());

export const isDigit = (c: Char): boolean => c.c >= 0x30 && c.c <= 0x39;

export const isOctDigit = (c: Char): boolean => c.c >= 0x30 && c.c <= 0x37;

export const isHexDigit = (c: Char): boolean =>
  isDigit(c) || (c.c >= 0x41 && c.c <= 0x46) || (c.c >= 0x61 && c.c <= 0x66);

export const isUpper = (c: Char): boolean => c.c >= 0x41 && c.c <= 0x5a;

export const isLower = (c: Char): boolean => c.c >= 0x61 && c.c <= 0x7a;

export const isAlpha = (c: Char): boolean => isUpper(c) || isLower(c);

export const isAlphaNum = (c: Char): boolean => isAlpha(c) || isDigit(c);

export const isSpace = (c: Char): boolean =>
  c.c === 0x20 || c.c === 0x09 || c.c === 0x0a || c.c === 0x0d || c.c === 0x0b || c.c === 0x0c;

export const isControl = (c: Char): boolean => c.c < 0x20 || (c.c >= 0x7f && c.c <= 0x9f);

export const isPunctuation = (c: Char): boolean => /[\p{P}\p{S}]/u.test(String.fromCodePoint(c.c));
