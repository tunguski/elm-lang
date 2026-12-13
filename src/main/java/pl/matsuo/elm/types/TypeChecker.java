package pl.matsuo.elm.types;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.ast.Expr;
import pl.matsuo.elm.ast.Module;
import pl.matsuo.elm.config.Extensions;
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.error.ElmTypeErrors;
import pl.matsuo.elm.parser.Parser;

/** Entry point for type inference. */
public final class TypeChecker {

  private TypeChecker() {}

  /** Infers the type of an expression and returns its rendered form (e.g. {@code "List number"}). */
  public static String infer(String expression) {
    return infer(expression, Extensions.STANDARD);
  }

  public static String infer(String expression, Extensions extensions) {
    Expr e = Parser.parseExpression(expression, extensions);
    try {
      Ty t = new Infer(extensions).infer(TypeEnv.root(Signatures.globals()), e);
      return Types.show(t);
    } catch (ElmTypeError err) {
      throw locate(expression, err);
    }
  }

  /**
   * Type-checks a whole module, returning each top-level definition's inferred type (rendered).
   * Throws {@link ElmTypeError} (with a source excerpt, caret and hint) on a type error.
   */
  public static Map<String, String> checkModule(String source) {
    return checkModule(source, Extensions.STANDARD);
  }

  public static Map<String, String> checkModule(String source, Extensions extensions) {
    // If the module imports pure bundled libraries (List.Extra, Maybe.Extra, …), type-check them
    // together as a project so the imported names resolve. The user module stays the entry (last).
    List<String> withLibs = pl.matsuo.elm.interp.BundledLibs.resolve(List.of(source), extensions);
    if (withLibs.size() > 1) {
      return checkProject(extensions, withLibs.toArray(new String[0]));
    }
    Module module = Parser.parseModule(source, extensions);
    try {
      Map<String, Scheme> schemes = new Infer(extensions).inferModule(module, Signatures.globals());
      Map<String, String> result = new LinkedHashMap<>();
      schemes.forEach((name, scheme) -> result.put(name, Types.show(scheme.body())));
      return result;
    } catch (ElmTypeErrors errs) {
      throw combine(source, errs);
    } catch (ElmTypeError err) {
      throw locate(source, err);
    }
  }

  /**
   * Type-checks a multi-module project (e.g. an example plus the {@code Playground} source it
   * imports). The entry module is the one defining {@code main} (else the last). Returns the entry
   * module's inferred top-level types.
   */
  public static Map<String, String> checkProject(String... sources) {
    return checkProject(Extensions.STANDARD, sources);
  }

  /**
   * Result of a single unified frontend pass: parsed (and, when {@code --ext=generics} is enabled,
   * already elaborated) {@link Module} ASTs plus the entry module's inferred types. Passing this to
   * backends ({@code JsCompiler.appBundleModules}, {@code TsProject.buildModules}, {@code
   * Project.loadModules}) eliminates 2–3× redundant lex/parse/infer/derive passes.
   */
  public record CompiledProject(List<Module> modules, Map<String, String> types) {}

  /**
   * Single-pass frontend: resolves bundled libraries, scans project fixities, parses each module
   * once (reusing cached bundled-lib ASTs), type-checks via {@link Infer}, and — when generics are
   * enabled — elaborates using the exact same {@link Infer} instance.
   */
  public static CompiledProject compileProject(Extensions extensions, String... sources) {
    Extensions ext = extensions == null ? Extensions.STANDARD : extensions;
    List<String> resolved = pl.matsuo.elm.interp.BundledLibs.resolve(List.of(sources), ext);
    Map<String, int[]> projectFixities = new java.util.HashMap<>();
    for (String s : resolved) {
      projectFixities.putAll(Parser.scanFixities(s));
    }
    List<Module> modules = new ArrayList<>(resolved.size());
    Map<String, String> sourceByModule = new LinkedHashMap<>(resolved.size() * 2);
    for (String s : resolved) {
      Module m = pl.matsuo.elm.interp.BundledLibs.parseModule(s, projectFixities, ext);
      modules.add(m);
      sourceByModule.put(m.name(), s);
    }
    List<Module> unique = pl.matsuo.elm.generics.GenericElaborator.deduplicateModules(modules);
    String entry = sources[sources.length - 1];
    try {
      Infer infer = new Infer(ext);
      Map<String, Scheme> schemes =
          unique.size() == 1
              ? infer.inferModule(unique.get(0), Signatures.globals())
              : infer.inferProject(unique, Signatures.globals());
      Map<String, String> result = new LinkedHashMap<>(schemes.size() * 2);
      schemes.forEach((name, scheme) -> result.put(name, Types.show(scheme.body())));
      List<Module> finalModules =
          ext.generics()
              ? pl.matsuo.elm.generics.GenericElaborator.elaborateWithInfer(unique, infer)
              : unique;
      return new CompiledProject(finalModules, result);
    } catch (ElmTypeErrors errs) {
      throw combine(sourceByModule, entry, errs);
    } catch (ElmTypeError err) {
      throw locate(sourceFor(sourceByModule, entry, err), err);
    }
  }

  public static Map<String, String> checkProject(Extensions extensions, String... sources) {
    Extensions ext = extensions == null ? Extensions.STANDARD : extensions;
    List<String> resolved = pl.matsuo.elm.interp.BundledLibs.resolve(List.of(sources), ext);
    Map<String, int[]> projectFixities = new java.util.HashMap<>();
    for (String s : resolved) {
      projectFixities.putAll(Parser.scanFixities(s));
    }
    List<Module> modules = new ArrayList<>(resolved.size());
    Map<String, String> sourceByModule = new LinkedHashMap<>(resolved.size() * 2);
    for (String s : resolved) {
      Module m = pl.matsuo.elm.interp.BundledLibs.parseModule(s, projectFixities, ext);
      modules.add(m);
      sourceByModule.put(m.name(), s); // so an error from module M is rendered against M's source
    }
    String entry = sources[sources.length - 1];
    try {
      Map<String, Scheme> schemes = new Infer(ext).inferProject(modules, Signatures.globals());
      Map<String, String> result = new LinkedHashMap<>(schemes.size() * 2);
      schemes.forEach((name, scheme) -> result.put(name, Types.show(scheme.body())));
      return result;
    } catch (ElmTypeErrors errs) {
      throw combine(sourceByModule, entry, errs);
    } catch (ElmTypeError err) {
      throw locate(sourceFor(sourceByModule, entry, err), err);
    }
  }

  /** The source the error should be rendered against: its tagged module's, or the entry as fallback. */
  private static String sourceFor(Map<String, String> sourceByModule, String entry, ElmTypeError err) {
    return err.module != null ? sourceByModule.getOrDefault(err.module, entry) : entry;
  }

  /** Locates every error in a multi-error result and joins them into one Elm-style report. The
   * returned exception keeps the individual (bare, located) errors in {@link ElmTypeErrors#errors}
   * so callers like the LSP can place one diagnostic per error. */
  static ElmTypeErrors combine(String source, ElmTypeErrors errs) {
    return combine(Map.of(), source, errs);
  }

  /** As {@link #combine(String, ElmTypeErrors)} but picks each error's source by its tagged module
   * (falling back to {@code entry}), so a multi-module report locates every excerpt in the right file. */
  static ElmTypeErrors combine(Map<String, String> sourceByModule, String entry, ElmTypeErrors errs) {
    StringBuilder b = new StringBuilder();
    b.append("Found ").append(errs.errors.size()).append(" type errors:\n");
    for (int i = 0; i < errs.errors.size(); i++) {
      b.append("\n");
      if (i > 0) {
        b.append("─".repeat(50)).append("\n\n");
      }
      ElmTypeError e = errs.errors.get(i);
      b.append(locate(sourceFor(sourceByModule, entry, e), e).getMessage()).append("\n");
    }
    return new ElmTypeErrors(b.toString(), errs.errors);
  }

  /** Rebuilds an error with an Elm-style source excerpt, a caret under the offending code and a hint. */
  static ElmTypeError locate(String source, ElmTypeError err) {
    if (err.position == null) {
      return err;
    }
    StringBuilder b = new StringBuilder(err.rawMessage());
    String[] lines = source.split("\n", -1);
    int ln = err.position.line();
    if (ln >= 1 && ln <= lines.length) {
      String gutter = ln + " | ";
      b.append("\n\n").append(gutter).append(lines[ln - 1]);
      b.append("\n")
          .append(" ".repeat(gutter.length() + Math.max(0, err.position.col() - 1)))
          .append("^");
    }
    b.append("\n\n  at ")
        .append(err.module != null ? "module " + err.module + ", " : "")
        .append("line ").append(err.position.line()).append(", column ").append(err.position.col());
    if (err.hint != null) {
      b.append("\n\nHint: ").append(err.hint);
    }
    return new ElmTypeError(b.toString(), err.position, err.hint);
  }
}
