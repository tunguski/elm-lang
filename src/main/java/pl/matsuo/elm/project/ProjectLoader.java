package pl.matsuo.elm.project;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import pl.matsuo.elm.json.JsonParse;
import pl.matsuo.elm.pkg.ElmJson;
import pl.matsuo.elm.pkg.Installer;
import pl.matsuo.elm.pkg.Lockfile;
import pl.matsuo.elm.pkg.Version;

/**
 * Loads an Elm project's module sources from an {@code elm.json}: the local modules under its
 * {@code "source-directories"}, <b>plus</b> the sources of every resolved dependency that lives in
 * the package cache (laid out as {@code <cache>/<author>/<name>/<version>/src}). This is what makes
 * an installed third-party package actually usable — its modules are handed to the same type checker
 * and interpreter as the local code, so {@code import}s of it resolve, type-check and run.
 *
 * <p>Packages provided by the built-in standard library (see {@link #BUNDLED}) are skipped, since
 * the interpreter, type checker and JS kernel already supply them; loading their sources too would
 * double-define those modules.
 */
public final class ProjectLoader {

  private ProjectLoader() {}

  /** Packages whose modules are built in, so their cached sources must not be loaded again. */
  public static final Set<String> BUNDLED =
      Set.of(
          "elm/core",
          "elm/html",
          "elm/browser",
          "elm/json",
          "elm/time",
          "elm/url",
          "elm/virtual-dom",
          "elm/random",
          "elm/svg",
          "elm/http",
          "elm/bytes",
          "elm/file",
          "elm/regex",
          "elm/parser",
          "elm-explorations/webgl",
          "elm-explorations/linear-algebra",
          "evancz/elm-playground");

  /** Loads local + cached-dependency sources, using the default package cache. */
  public static List<String> loadSources(Path elmJsonOrDir) {
    return loadSources(elmJsonOrDir, Installer.defaultRegistryRoot());
  }

  /** Reads opt-in language extensions declared in {@code elm.json} (default: standard Elm). */
  public static pl.matsuo.elm.config.Extensions loadExtensions(Path elmJsonOrDir) {
    if (elmJsonOrDir == null) {
      return pl.matsuo.elm.config.Extensions.STANDARD;
    }
    Path elmJson =
        Files.isDirectory(elmJsonOrDir) ? elmJsonOrDir.resolve("elm.json") : elmJsonOrDir;
    if (!Files.exists(elmJson)) {
      return pl.matsuo.elm.config.Extensions.STANDARD;
    }
    try {
      return ElmJson.parse(Files.readString(elmJson, StandardCharsets.UTF_8)).extensions();
    } catch (Exception e) {
      return pl.matsuo.elm.config.Extensions.STANDARD;
    }
  }

  /** Accepts a path to an {@code elm.json} file or a directory containing one, plus the cache root. */
  public static List<String> loadSources(Path elmJsonOrDir, Path registryRoot) {
    return loadSources(elmJsonOrDir, registryRoot, false);
  }

  /**
   * Loads a project's sources, first checking {@code elm.lock} against {@code elm.json}: when the
   * locked versions don't match (or no lockfile exists for a project that has dependencies), this
   * warns to stderr — or, when {@code frozen} is set, fails. Keeps builds reproducible.
   */
  @SuppressWarnings("unchecked")
  public static List<String> loadSources(Path elmJsonOrDir, Path registryRoot, boolean frozen) {
    Path elmJson =
        Files.isDirectory(elmJsonOrDir) ? elmJsonOrDir.resolve("elm.json") : elmJsonOrDir;
    Path root = elmJson.toAbsolutePath().getParent();
    String text;
    try {
      text = Files.readString(elmJson, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }

    // Parse elm.json once for both source-directories and dependency/lockfile checks.
    Map<String, Version> deps = resolvedDependencies(text);
    checkLockfile(root, deps, frozen);

    List<String> sources = new ArrayList<>();

    // 1) Local modules under the project's source-directories.
    List<String> dirs = new ArrayList<>();
    Object cfg = JsonParse.parse(text);
    Object sd = cfg instanceof Map<?, ?> m ? ((Map<String, Object>) m).get("source-directories") : null;
    if (sd instanceof List<?> list) {
      for (Object d : list) {
        dirs.add(String.valueOf(d));
      }
    }
    if (dirs.isEmpty()) {
      dirs.add("src"); // Elm's default
    }
    for (String dir : dirs) {
      gatherElm(root.resolve(dir), sources);
    }

    // 1b) Vendored source dependencies declared in elm.vendored.json: clone/update each to its pinned
    // revision under git-deps/ (or use a local-override path), and add its selected modules.
    for (VendoredDeps.Resolved dep : VendoredDeps.resolve(root, frozen)) {
      gatherElm(dep.sourceRoot(), sources, dep.include(), dep.exclude());
    }

    // 2) Resolved dependencies' sources from the package cache (skipping the built-in packages).
    for (Map.Entry<String, Version> dep : deps.entrySet()) {
      if (BUNDLED.contains(dep.getKey())) {
        continue;
      }
      Path pkgSrc = packageSrc(registryRoot, dep.getKey(), dep.getValue());
      if (Files.isDirectory(pkgSrc)) {
        gatherElm(pkgSrc, sources);
      }
    }
    return sources;
  }

  /**
   * Verifies {@code elm.lock} against {@code elm.json}'s resolved dependencies. A project with
   * dependencies but no lockfile, or whose lock disagrees on a version, is a warning by default and a
   * hard error under {@code frozen}. A project with no dependencies needs no lockfile.
   */
  private static void checkLockfile(Path root, Map<String, Version> deps, boolean frozen) {
    if (deps.isEmpty()) {
      return; // nothing to lock
    }
    Path lockPath = root.resolve(Lockfile.FILENAME);
    if (!Files.exists(lockPath)) {
      reportLock(frozen, List.of("no " + Lockfile.FILENAME + " (run `elm install` to create one)"));
      return;
    }
    try {
      Lockfile lock = Lockfile.parse(Files.readString(lockPath, StandardCharsets.UTF_8));
      reportLock(frozen, lock.checkVersions(deps));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void reportLock(boolean frozen, List<String> problems) {
    if (problems.isEmpty()) {
      return;
    }
    if (frozen) {
      throw new IllegalStateException(
          "Frozen build: lockfile is out of date:\n  - " + String.join("\n  - ", problems));
    }
    for (String p : problems) {
      System.err.println("warning: " + p);
    }
  }

  /** The pinned dependencies (direct + indirect) of an application {@code elm.json}; empty if it
   *  isn't an application or declares none. */
  private static Map<String, Version> resolvedDependencies(String elmJsonText) {
    try {
      return ElmJson.parse(elmJsonText).all();
    } catch (RuntimeException e) {
      return Map.of();
    }
  }

  private static Path packageSrc(Path registryRoot, String pkg, Version version) {
    int slash = pkg.indexOf('/');
    Path base =
        slash < 0
            ? registryRoot.resolve(pkg)
            : registryRoot.resolve(pkg.substring(0, slash)).resolve(pkg.substring(slash + 1));
    return base.resolve(version.toString()).resolve("src");
  }

  /** Appends the contents of every {@code .elm} file beneath {@code base} (sorted) to {@code out}. */
  private static void gatherElm(Path base, List<String> out) {
    gatherElm(base, out, List.of(), List.of());
  }

  /**
   * Gathers {@code .elm} modules under {@code base}, filtered by {@code include}/{@code exclude} globs
   * (matched against each module's path relative to {@code base}, with {@code /} separators). An empty
   * {@code include} means "all"; {@code exclude} is applied afterwards — so {@code exclude:["Main.elm"]}
   * drops a vendored library's own entry point that would otherwise clash with the consumer's.
   */
  private static void gatherElm(Path base, List<String> out, List<String> include, List<String> exclude) {
    if (!Files.isDirectory(base)) {
      return;
    }
    List<java.nio.file.PathMatcher> inc = include.stream().map(ProjectLoader::glob).toList();
    List<java.nio.file.PathMatcher> exc = exclude.stream().map(ProjectLoader::glob).toList();
    try (Stream<Path> walk = Files.walk(base)) {
      walk.filter(p -> p.toString().endsWith(".elm"))
          .sorted()
          .forEach(
              p -> {
                Path rel = Path.of(base.relativize(p).toString().replace('\\', '/'));
                if (!inc.isEmpty() && inc.stream().noneMatch(m -> m.matches(rel))) {
                  return;
                }
                if (exc.stream().anyMatch(m -> m.matches(rel))) {
                  return;
                }
                try {
                  out.add(Files.readString(p, StandardCharsets.UTF_8));
                } catch (IOException e) {
                  throw new UncheckedIOException(e);
                }
              });
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static java.nio.file.PathMatcher glob(String pattern) {
    return java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + pattern);
  }
}
