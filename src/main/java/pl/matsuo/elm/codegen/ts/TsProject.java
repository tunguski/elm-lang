package pl.matsuo.elm.codegen.ts;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Module;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.parser.Parser;
import pl.matsuo.elm.util.Resources;

/**
 * Turns a set of Elm sources into a complete front-end project: one TypeScript module per Elm
 * module, the runtime the chosen {@link FrameworkTarget} needs, and a Vite scaffold around both.
 *
 * <p>Everything is produced in memory first and written in one pass, so a failure part-way through
 * leaves no half-generated project behind.
 */
public final class TsProject {

  /** How to generate: which language the app modules are printed in, and which framework. */
  public record Options(
      TsPrinter.Lang lang,
      FrameworkTarget target,
      String appName,
      String entryModule,
      pl.matsuo.elm.config.Extensions extensions) {

    public Options(TsPrinter.Lang lang, FrameworkTarget target, String appName) {
      this(lang, target, appName, null, pl.matsuo.elm.config.Extensions.STANDARD);
    }

    public Options(TsPrinter.Lang lang, FrameworkTarget target, String appName, String entryModule) {
      this(lang, target, appName, entryModule, pl.matsuo.elm.config.Extensions.STANDARD);
    }

    public static Options defaults() {
      return new Options(
          TsPrinter.Lang.TS,
          FrameworkTarget.REACT,
          "elm-app",
          null,
          pl.matsuo.elm.config.Extensions.STANDARD);
    }
  }

  /** The generated project, as a path-to-contents map relative to the output directory. */
  public record Output(Map<String, String> files, String rootModule, String rootValue) {}

  private TsProject() {}

  /** Compiles {@code sources} into a project. The entry is the module defining {@code main}. */
  public static Output build(List<String> sources, Options opts) {
    pl.matsuo.elm.config.Extensions ext =
        opts.extensions() == null ? pl.matsuo.elm.config.Extensions.STANDARD : opts.extensions();
    List<Module> modules =
        ext.generics()
            ? pl.matsuo.elm.generics.GenericElaborator.elaborateSources(sources, ext)
            : sources.stream()
                .map(s -> pl.matsuo.elm.interp.BundledLibs.parseModule(s, Map.of(), ext))
                .toList();
    return buildModules(modules, opts);
  }

  /** Compiles pre-parsed (and already-elaborated) {@link Module} ASTs into a TS/JS project. */
  public static Output buildModules(List<Module> modules, Options opts) {
    if (modules.isEmpty()) {
      throw new ElmRuntimeError("no Elm sources to compile");
    }
    for (Module m : modules) {
      if (m.name().equals(TsCompiler.KERNEL)) {
        throw new ElmRuntimeError(
            "a module named " + TsCompiler.KERNEL + " would shadow the generated runtime's own —"
                + " rename it before compiling to TypeScript");
      }
    }
    Map<String, TsCompiler.ModuleInfo> project = TsCompiler.scan(modules);

    Map<String, String> files = new LinkedHashMap<>();
    for (Module m : modules) {
      TsAst.File file = TsCompiler.compile(m, project);
      String source = TsPrinter.print(file, opts.lang());
      files.put("src/" + file.path() + opts.lang().extension(false), source);
    }

    copyRuntime(files, opts);
    Module root = entryModule(modules, opts.entryModule());
    String rootValue = root.decls().stream()
        .anyMatch(d -> d instanceof Decl.Value v && v.name().equals("main")) ? "main" : null;
    copyScaffold(files, opts, root.name(), rootValue);
    checkNoCaseCollisions(files.keySet());
    return new Output(files, root.name(), rootValue);
  }

  /** Writes a built project to {@code dir}, creating parent directories as needed. */
  public static void write(Output out, Path dir) {
    try {
      for (Map.Entry<String, String> e : out.files().entrySet()) {
        Path p = dir.resolve(e.getKey());
        Files.createDirectories(p.getParent());
        Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Fails if two generated paths differ only by case.
   *
   * <p>Windows and macOS would silently write one over the other, so a scaffold file named {@code
   * src/main.ts} would quietly replace the module compiled from {@code Main.elm} — the project
   * still builds, and the app it builds is missing a module. Better to stop here and say so.
   */
  private static void checkNoCaseCollisions(java.util.Set<String> paths) {
    Map<String, String> seen = new LinkedHashMap<>();
    for (String path : paths) {
      String previous = seen.put(path.toLowerCase(java.util.Locale.ROOT), path);
      if (previous != null && !previous.equals(path)) {
        throw new ElmRuntimeError(
            "two generated files differ only by case, which collides on Windows and macOS: "
                + previous
                + " and "
                + path);
      }
    }
  }

  /**
   * The entry module: the one named by {@code entry}, else the <em>last</em> module defining
   * {@code main}, else the last module given.
   *
   * <p>Last rather than first because the CLI appends explicitly-named files after the project's
   * own sources, and a project may well have more than one {@code main} — bbx-web has a second in
   * the module that renders its documentation as a standalone page. Taking the first would compile
   * a working project whose entry point is the wrong program.
   */
  private static Module entryModule(List<Module> modules, String entry) {
    if (entry != null) {
      for (Module m : modules) {
        if (m.name().equals(entry)) {
          return m;
        }
      }
      throw new ElmRuntimeError("no module named " + entry + " among the sources being compiled");
    }
    for (int i = modules.size() - 1; i >= 0; i--) {
      for (Decl d : modules.get(i).decls()) {
        if (d instanceof Decl.Value v && v.name().equals("main")) {
          return modules.get(i);
        }
      }
    }
    return modules.get(modules.size() - 1);
  }

  /**
   * Copies the target's runtime roots into {@code src/elm/}. Roots are applied in order, so a
   * framework root replaces the neutral core's file of the same name — that is the whole mechanism
   * by which React, Mithril and Angular differ.
   */
  private static void copyRuntime(Map<String, String> files, Options opts) {
    for (String root : opts.target().runtimeRoots()) {
      for (String rel : manifest(root)) {
        files.put("src/elm/" + rel, Resources.read(root + "/" + rel));
      }
    }
  }

  private static void copyScaffold(
      Map<String, String> files, Options opts, String rootModule, String rootValue) {
    String root = opts.target().scaffoldRoot();
    for (String rel : manifest(root)) {
      String body = Resources.read(root + "/" + rel);
      files.put(rel, substitute(body, opts, rootModule, rootValue));
    }
  }

  /** Fills the scaffold placeholders. */
  private static String substitute(String body, Options opts, String rootModule, String rootValue) {
    return body.replace("__APP_NAME__", opts.appName())
        .replace("__ROOT_MODULE__", rootModule)
        .replace("__ROOT_MODULE_PATH__", "@/" + rootModule.replace('.', '/'))
        .replace("__ROOT_VALUE__", rootValue == null ? "main" : rootValue)
        .replace("__DEPENDENCIES__", jsonDeps(opts.target().dependencies()))
        .replace("__DEV_DEPENDENCIES__", jsonDeps(devDependencies(opts.target())));
  }

  /** Dev dependencies every target needs, plus the target's own. */
  private static Map<String, String> devDependencies(FrameworkTarget target) {
    Map<String, String> deps = new LinkedHashMap<>(target.devDependencies());
    deps.put("typescript", "^5.6.3");
    deps.put("vite", "^6.0.3");
    return deps;
  }

  /** Renders a dependency map as the body of a package.json object, already indented. */
  private static String jsonDeps(Map<String, String> deps) {
    List<String> lines = new ArrayList<>();
    deps.forEach((k, v) -> lines.add("    \"" + k + "\": \"" + v + "\""));
    return String.join(",\n", lines);
  }

  /**
   * The files a bundled resource directory contains. A directory inside a JAR cannot be walked, so
   * each root carries a {@code manifest.txt} listing its files, one relative path per line.
   */
  private static List<String> manifest(String root) {
    String text = Resources.read(root + "/manifest.txt");
    List<String> out = new ArrayList<>();
    for (String line : text.split("\n")) {
      String trimmed = line.strip();
      if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
        out.add(trimmed);
      }
    }
    return out;
  }
}
