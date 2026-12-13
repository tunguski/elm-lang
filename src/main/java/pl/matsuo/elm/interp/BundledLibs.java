package pl.matsuo.elm.interp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import pl.matsuo.elm.util.Resources;

/**
 * On-demand resolution of the pure bundled libraries. When a program {@code import}s one of these
 * modules and doesn't supply it itself, its source is pulled from the classpath and added to the
 * module set, so {@code import List.Extra}/{@code Maybe.Extra}/{@code Hex}/… "just work" without the
 * caller having to know which resource backs them. Resolution is transitive (a bundled lib that
 * imports another pulls it in too).
 *
 * <p>Only side-effect-free, dependency-light libraries are auto-resolved here. Context-specific
 * libraries (Posix/Bash for scripts, Server for the HTTP runner, Site for the gallery) are still
 * injected explicitly by the command that needs them, so this never changes their behaviour.
 */
public final class BundledLibs {

  private BundledLibs() {}

  /** Module name -> classpath resource for the auto-resolvable pure libraries. */
  private static final Map<String, String> KNOWN =
      Map.ofEntries(
          Map.entry("List.Extra", "/elm/lib/List/Extra.elm"),
          Map.entry("Maybe.Extra", "/elm/lib/Maybe/Extra.elm"),
          Map.entry("Result.Extra", "/elm/lib/Result/Extra.elm"),
          Map.entry("String.Extra", "/elm/lib/String/Extra.elm"),
          Map.entry("Dict.Extra", "/elm/lib/Dict/Extra.elm"),
          Map.entry("Set.Extra", "/elm/lib/Set/Extra.elm"),
          Map.entry("Tuple.Extra", "/elm/lib/Tuple/Extra.elm"),
          Map.entry("Json.Decode.Extra", "/elm/lib/Json/Decode/Extra.elm"),
          Map.entry("Hex", "/elm/lib/Hex.elm"),
          Map.entry("Base64", "/elm/lib/Base64.elm"),
          Map.entry("Url.Builder", "/elm/lib/Url/Builder.elm"));

  /** Additional pure Elm libraries auto-resolved only when {@code --ext=generics} is enabled. */
  private static final Map<String, String> GENERIC_KNOWN =
      Map.ofEntries(
          Map.entry("Field", "/elm/lib/Field.elm"),
          Map.entry("Json.Codec", "/elm/lib/Json/Codec.elm"),
          Map.entry("Json.Builder", "/elm/lib/Json/Builder.elm"),
          Map.entry("Tea", "/elm/lib/Tea.elm"),
          Map.entry("Enum", "/elm/lib/Enum.elm"),
          Map.entry("Default", "/elm/lib/Default.elm"),
          Map.entry("Db", "/elm/lib/Db.elm"),
          Map.entry("Db.Generic", "/elm/lib/Db/Generic.elm"),
          Map.entry("Kv.Codec", "/elm/lib/Kv/Codec.elm"),
          Map.entry("Form.Editor", "/elm/lib/Form/Editor.elm"),
          Map.entry("Merge", "/elm/lib/Merge.elm"),
          Map.entry("Fuzz", "/elm/lib/Fuzz.elm"),
          Map.entry("Fuzz.Generic", "/elm/lib/Fuzz/Generic.elm"),
          Map.entry("Record", "/elm/lib/Record.elm"),
          Map.entry("Walk", "/elm/lib/Walk.elm"));

  /** Whether {@code module} is a bundled generics standard-library module (allowed to declare internal protocols). */
  public static boolean isGenericStdlib(String module) {
    return module != null && GENERIC_KNOWN.containsKey(module);
  }

  private static final Pattern MODULE = Pattern.compile("(?m)^(?:port\\s+|effect\\s+)?module\\s+([A-Za-z0-9_.]+)");
  private static final java.util.concurrent.ConcurrentHashMap<String, List<String>> BUNDLED_IMPORTS =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** Identity-keyed resource path for every bundled library source string loaded via {@link Resources#read}. */
  private static final java.util.concurrent.ConcurrentHashMap<String, String> BUNDLED_SOURCE_RES =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** Cached immutable parsed ASTs for bundled libraries (keyed by {@code resPath + "|" + generics}). */
  private static final java.util.concurrent.ConcurrentHashMap<String, pl.matsuo.elm.ast.Module>
      BUNDLED_AST_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * Parses {@code source}, returning a cached immutable {@link pl.matsuo.elm.ast.Module} AST when
   * {@code source} is a known bundled library and no project-wide custom {@code infix} fixities
   * override operator parsing.
   */
  public static pl.matsuo.elm.ast.Module parseModule(
      String source,
      Map<String, int[]> projectFixities,
      pl.matsuo.elm.config.Extensions extensions) {
    if (projectFixities == null || projectFixities.isEmpty()) {
      String res = BUNDLED_SOURCE_RES.get(source);
      if (res != null) {
        boolean gen = extensions != null && extensions.generics();
        String key = res + "|" + gen;
        pl.matsuo.elm.ast.Module cached = BUNDLED_AST_CACHE.get(key);
        if (cached != null) {
          return cached;
        }
        pl.matsuo.elm.ast.Module parsed =
            pl.matsuo.elm.parser.Parser.parseModule(
                source, Map.of(), gen ? pl.matsuo.elm.config.Extensions.ALL : pl.matsuo.elm.config.Extensions.STANDARD);
        BUNDLED_AST_CACHE.putIfAbsent(key, parsed);
        return parsed;
      }
    }
    return pl.matsuo.elm.parser.Parser.parseModule(
        source, projectFixities == null ? Map.of() : projectFixities, extensions);
  }

  /** Whether {@code module} is one of the auto-resolvable bundled libraries. */
  public static boolean isKnown(String module) {
    return KNOWN.containsKey(module);
  }

  /** The {@code module} name declared in {@code source}, or {@code "Main"} if none is found. */
  public static String moduleNameOf(String source) {
    String name = moduleNameOrNull(source);
    return name == null ? "Main" : name;
  }

  private static String moduleNameOrNull(String source) {
    // Fast header scan: module declaration is always near the top (skip leading blanks/comments).
    int len = source.length();
    int i = 0;
    while (i < len) {
      int lineEnd = source.indexOf('\n', i);
      int end = lineEnd < 0 ? len : lineEnd;
      int s = i;
      while (s < end && (source.charAt(s) == ' ' || source.charAt(s) == '\t' || source.charAt(s) == '\r')) {
        s++;
      }
      if (s < end) {
        char c = source.charAt(s);
        if (c == '-' && s + 1 < end && source.charAt(s + 1) == '-') {
          // line comment
        } else if (c == '{' && s + 1 < end && source.charAt(s + 1) == '-') {
          int close = source.indexOf("-}", s + 2);
          if (close < 0) break;
          i = close + 2;
          continue;
        } else {
          if (source.startsWith("module ", s) || source.startsWith("port module ", s)
              || source.startsWith("effect module ", s)) {
            Matcher m = MODULE.matcher(source.substring(s, end));
            if (m.find()) {
              return m.group(1);
            }
          }
          // First non-comment line isn't `module` -> implicit Main.
          break;
        }
      }
      if (lineEnd < 0) break;
      i = lineEnd + 1;
    }
    return null;
  }

  /** Extracts imported module names from the import header of {@code source} (stops at first decl). */
  private static List<String> scanImports(String source) {
    List<String> out = new ArrayList<>();
    int len = source.length();
    int i = 0;
    boolean inBlockComment = false;
    int blockDepth = 0;
    while (i < len) {
      int lineEnd = source.indexOf('\n', i);
      int end = lineEnd < 0 ? len : lineEnd;
      int trimEnd = end;
      while (trimEnd > i && (source.charAt(trimEnd - 1) == '\r' || source.charAt(trimEnd - 1) == ' ')) {
        trimEnd--;
      }
      if (inBlockComment) {
        int j = i;
        while (j + 1 < trimEnd) {
          if (source.charAt(j) == '{' && source.charAt(j + 1) == '-') {
            blockDepth++;
            j += 2;
          } else if (source.charAt(j) == '-' && source.charAt(j + 1) == '}') {
            blockDepth--;
            j += 2;
            if (blockDepth == 0) {
              inBlockComment = false;
              break;
            }
          } else {
            j++;
          }
        }
      } else if (i < trimEnd) {
        char c0 = source.charAt(i);
        if (c0 == ' ' || c0 == '\t') {
          // indented continuation of module/exposing/import header
        } else if (c0 == '-' && i + 1 < trimEnd && source.charAt(i + 1) == '-') {
          // line comment
        } else if (c0 == '{' && i + 1 < trimEnd && source.charAt(i + 1) == '-') {
          int j = i + 2;
          blockDepth = 1;
          while (j + 1 < trimEnd && blockDepth > 0) {
            if (source.charAt(j) == '{' && source.charAt(j + 1) == '-') {
              blockDepth++;
              j += 2;
            } else if (source.charAt(j) == '-' && source.charAt(j + 1) == '}') {
              blockDepth--;
              j += 2;
            } else {
              j++;
            }
          }
          if (blockDepth > 0) {
            inBlockComment = true;
          }
        } else if (source.startsWith("import ", i) || source.startsWith("import\t", i)) {
          int p = i + 6;
          while (p < trimEnd && (source.charAt(p) == ' ' || source.charAt(p) == '\t')) p++;
          int start = p;
          while (p < trimEnd) {
            char ch = source.charAt(p);
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                || ch == '_' || ch == '.') {
              p++;
            } else {
              break;
            }
          }
          if (p > start) {
            out.add(source.substring(start, p));
          }
        } else if (source.startsWith("module ", i) || source.startsWith("port module ", i)
            || source.startsWith("effect module ", i)) {
          // header line
        } else {
          // First top-level declaration reached — Elm forbids imports after declarations.
          break;
        }
      }
      if (lineEnd < 0) break;
      i = lineEnd + 1;
    }
    return out;
  }

  /**
   * Returns the source of every auto-resolvable bundled library that {@code sources} import
   * (transitively) and don't already define, followed by {@code sources} unchanged. Resolved
   * libraries are placed <em>first</em> so the caller's original last source stays last — callers
   * that treat the last source as the entry module keep working.
   */
  public static List<String> resolve(List<String> sources) {
    return resolve(sources, pl.matsuo.elm.config.Extensions.STANDARD);
  }

  public static List<String> resolve(
      List<String> sources, pl.matsuo.elm.config.Extensions extensions) {
    List<String> libs = new ArrayList<>();
    Set<String> present = new HashSet<>();
    for (String s : sources) {
      String name = moduleNameOrNull(s);
      if (name != null) {
        present.add(name);
      }
    }
    Deque<List<String>> toScan = new ArrayDeque<>(sources.size());
    for (String s : sources) {
      toScan.add(scanImports(s));
    }
    boolean generics = extensions != null && extensions.generics();
    while (!toScan.isEmpty()) {
      for (String imp : toScan.poll()) {
        String res = KNOWN.get(imp);
        if (res == null && generics) {
          res = GENERIC_KNOWN.get(imp);
        }
        if (res != null && present.add(imp)) {
          String libSource = Resources.read(res);
          BUNDLED_SOURCE_RES.putIfAbsent(libSource, res);
          libs.add(libSource);
          toScan.add(BUNDLED_IMPORTS.computeIfAbsent(res, k -> List.copyOf(scanImports(libSource))));
        }
      }
    }
    if (libs.isEmpty()) {
      return new ArrayList<>(sources);
    }
    libs.addAll(sources);
    return libs;
  }
}
