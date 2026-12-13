package pl.matsuo.elm.runtime;

/** An Elm {@code Char}, stored as a Unicode code point (distinct from {@code Int}). */
public record ElmChar(int codePoint) {

  private static final ElmChar[] ASCII_CACHE = new ElmChar[128];

  static {
    for (int i = 0; i < ASCII_CACHE.length; i++) {
      ASCII_CACHE[i] = new ElmChar(i);
    }
  }

  /** Returns a cached instance for ASCII code points, or allocates for non-ASCII. */
  public static ElmChar of(int codePoint) {
    return (codePoint >= 0 && codePoint < ASCII_CACHE.length)
        ? ASCII_CACHE[codePoint]
        : new ElmChar(codePoint);
  }

  @Override
  public String toString() {
    return "'" + new String(Character.toChars(codePoint)) + "'";
  }
}
