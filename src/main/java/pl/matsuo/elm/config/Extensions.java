package pl.matsuo.elm.config;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import pl.matsuo.elm.error.ElmSyntaxError;
import pl.matsuo.elm.error.Position;

/**
 * Opt-in language extensions that diverge from the stock Elm 0.19.1 specification.
 *
 * <p>All extensions default to <em>off</em> ({@link #STANDARD}), preserving 100% compatibility
 * with standard Elm code and third-party packages. Enable via CLI {@code --ext=generics} (or
 * {@code --ext=all}) or {@code "extensions": ["generics"]} in {@code elm.json}.
 */
public record Extensions(boolean generics) {

  /** Strict stock Elm 0.19.1 — no extensions enabled. */
  public static final Extensions STANDARD = new Extensions(false);

  /** All language extensions enabled. */
  public static final Extensions ALL = new Extensions(true);

  /** Convenience preset with the generics / protocol / TEA-routing extension enabled. */
  public static final Extensions GENERICS = new Extensions(true);

  public boolean isStandard() {
    return !generics;
  }

  /** Merges two extension sets (union of enabled flags). */
  public Extensions union(Extensions other) {
    if (other == null) {
      return this;
    }
    return new Extensions(this.generics || other.generics);
  }

  /**
   * Parses a comma-separated CLI extension specification such as {@code "generics"} or {@code "all"}.
   * {@code null} or blank returns {@link #STANDARD}.
   */
  public static Extensions parse(String spec) {
    if (spec == null || spec.isBlank()) {
      return STANDARD;
    }
    return fromList(List.of(spec.split(",")));
  }

  /** Builds an {@link Extensions} from a list of extension names (e.g. from {@code elm.json}). */
  public static Extensions fromList(Collection<String> names) {
    if (names == null || names.isEmpty()) {
      return STANDARD;
    }
    boolean generics = false;
    for (String raw : names) {
      if (raw == null) {
        continue;
      }
      String name = raw.trim().toLowerCase(Locale.ROOT);
      if (name.isEmpty() || name.equals("none") || name.equals("standard")) {
        continue;
      }
      switch (name) {
        case "generics", "generic", "all" -> generics = true;
        default ->
            throw new IllegalArgumentException(
                "Unknown language extension '" + raw.trim() + "'. Supported: generics, all.");
      }
    }
    return new Extensions(generics);
  }

  /** Throws a descriptive syntax error if the {@code generics} extension is not enabled. */
  public void requireGenerics(Position pos, String construct) {
    if (!generics) {
      throw new ElmSyntaxError(
          construct
              + " requires the 'generics' extension. Pass --ext=generics or add"
              + " \"extensions\": [\"generics\"] to elm.json.",
          pos);
    }
  }
}
