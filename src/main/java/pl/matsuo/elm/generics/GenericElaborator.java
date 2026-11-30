package pl.matsuo.elm.generics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Expr;
import pl.matsuo.elm.ast.Module;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.ast.Type;
import pl.matsuo.elm.config.Extensions;
import pl.matsuo.elm.error.Position;
import pl.matsuo.elm.fmt.Formatter;
import pl.matsuo.elm.interp.BundledLibs;
import pl.matsuo.elm.parser.Parser;
import pl.matsuo.elm.types.Infer;
import pl.matsuo.elm.types.Signatures;

/**
 * Single AST-to-AST elaboration pass that lowers all {@code --ext=generics} constructs into 100%
 * plain standard Elm AST before any backend (Truffle, Bytecode, JS, TypeScript, linear WASM,
 * WasmGC) sees it:
 *
 * <ul>
 *   <li>{@code #field} ({@link Expr.FieldLens}) → {@code { name = "field", get = \$r -> $r.field,
 *       set = \$v $r -> { $r | field = $v } }}
 *   <li>{@code derive Protocol Type [using [...]]} ({@link Expr.Derive}) → synthesized plain Elm
 *       expression produced and type-checked by {@link Infer} + {@link Deriver}
 *   <li>{@code instance Protocol Target ...} ({@link Decl.Instance}) → top-level {@link Decl.Value}
 *       bound to its deterministic synthetic name ({@code $inst_...})
 *   <li>{@code protocol ...} ({@link Decl.Protocol}) → removed (pure compile-time metadata)
 *   <li>Synthesized {@code Tea.MsgOf} unions → emitted as ordinary {@link Decl.Union} declarations
 *   <li>Computed surface types ({@code Fields}, {@code Tea.MsgOf}, {@code Tea.SlotsOf}, {@code
 *       Tea.Msg}) → rewritten to concrete standard Elm {@link Type}s in annotations and aliases
 * </ul>
 */
public final class GenericElaborator {

  private GenericElaborator() {}

  /**
   * Parses, type-checks/derives, and elaborates a multi-module source list into plain standard Elm
   * {@link Module}s (resolving bundled libraries first).
   */
  public static List<Module> elaborateSources(List<String> rawSources, Extensions extensions) {
    List<String> sources = BundledLibs.resolve(rawSources, extensions);
    Map<String, int[]> projectFixities = new HashMap<>();
    for (String source : sources) {
      projectFixities.putAll(Parser.scanFixities(source));
    }
    List<Module> parsed = new ArrayList<>();
    for (String source : sources) {
      parsed.add(Parser.parseModule(source, projectFixities, extensions));
    }
    if (!extensions.generics()) {
      return parsed;
    }
    return elaborateModules(parsed, extensions);
  }

  /**
   * Parses, type-checks/derives, and elaborates a single-module source (pulling in any imported
   * bundled libraries if needed), returning the elaborated modules in dependency order.
   */
  public static List<Module> elaborateModules(List<Module> modules, Extensions extensions) {
    if (!extensions.generics()) {
      return modules;
    }
    // Deduplicate by module name (keeping the last occurrence — e.g. the CLI entry file when
    // `--project` also discovered it in source-directories) so every module elaborated was inferred.
    Map<String, Module> dedup = new java.util.LinkedHashMap<>();
    for (Module m : modules) {
      dedup.remove(m.name());
      dedup.put(m.name(), m);
    }
    List<Module> unique = new ArrayList<>(dedup.values());
    Infer infer = new Infer(extensions);
    if (unique.size() == 1) {
      infer.inferModule(unique.get(0), Signatures.globals());
    } else {
      infer.inferProject(unique, Signatures.globals());
    }
    List<Module> out = new ArrayList<>(unique.size());
    for (Module m : unique) {
      out.add(elaborateModule(m, infer));
    }
    return out;
  }

  /**
   * Expands a single module (optionally alongside sibling/project modules) into formatted plain
   * standard Elm source — the implementation behind {@code elm expand}.
   */
  public static String expandToSource(
      String targetSource, List<String> otherSources, Extensions extensions) {
    List<String> all = new ArrayList<>(otherSources);
    all.add(targetSource);
    String targetName = BundledLibs.moduleNameOf(targetSource);
    List<Module> elaborated = elaborateSources(all, extensions);
    for (Module m : elaborated) {
      if (m.name().equals(targetName)) {
        return Formatter.formatModule(m);
      }
    }
    return Formatter.formatModule(elaborated.get(elaborated.size() - 1));
  }

  /** Elaborates a single already-inferred {@link Module} into plain standard Elm AST. */
  public static Module elaborateModule(Module m, Infer infer) {
    Map<Expr.Derive, Expr> derives = infer.elaboratedDerives();
    Map<String, ProtocolRegistry.SynthesizedMsgUnion> synthUnions =
        infer.synthesizedUnionsFor(m.name());
    Map<String, Expr> instValues = infer.instanceExprsFor(m.name());
    Map<Type, Type> expandedTypes = infer.expandedTypesFor(m.name());

    List<Decl> newDecls = new ArrayList<>();
    Set<String> extraExposed = new LinkedHashSet<>();

    // 1) Emit any synthesized Tea.MsgOf union declarations first.
    for (ProtocolRegistry.SynthesizedMsgUnion synth : synthUnions.values()) {
      newDecls.add(synth.decl());
      extraExposed.add(synth.unionName());
    }

    // 2) Rewrite module declarations.
    for (Decl d : m.decls()) {
      switch (d) {
        case Decl.Protocol pr -> {
          // Pure compile-time metadata; its hook functions are normal Decl.Values.
          // Expose any local hook names in the elaborated module so generated qualified calls stay valid Elm.
          pr.hooks()
              .values()
              .forEach(
                  hv -> {
                    if (hv instanceof Expr.Var vr && vr.module() == null) {
                      extraExposed.add(vr.name());
                    }
                  });
        }
        case Decl.Instance inst -> {
          String synName = infer.syntheticNameFor(m.name(), inst);
          Expr body = instValues.get(synName);
          if (synName != null && body != null) {
            newDecls.add(
                new Decl.Value(
                    synName, List.of(), rewriteExpr(body, derives, expandedTypes), Optional.empty(), inst.pos()));
            extraExposed.add(synName);
          }
        }
        case Decl.Value v -> {
          Optional<Type> ann = v.annotation().map(t -> rewriteType(t, expandedTypes));
          newDecls.add(
              new Decl.Value(
                  v.name(), v.params(), rewriteExpr(v.body(), derives, expandedTypes), ann, v.pos()));
        }
        case Decl.Destructure de ->
            newDecls.add(
                new Decl.Destructure(
                    de.pattern(), rewriteExpr(de.body(), derives, expandedTypes), de.pos()));
        case Decl.TypeAlias ta ->
            newDecls.add(
                new Decl.TypeAlias(
                    ta.name(), ta.params(), rewriteType(ta.type(), expandedTypes), ta.pos()));
        case Decl.Union u -> {
          List<Decl.Union.Variant> variants = new ArrayList<>();
          for (Decl.Union.Variant v : u.variants()) {
            variants.add(
                new Decl.Union.Variant(
                    v.name(), v.args().stream().map(t -> rewriteType(t, expandedTypes)).toList()));
          }
          newDecls.add(new Decl.Union(u.name(), u.params(), variants, u.pos()));
        }
        case Decl.Port p ->
            newDecls.add(new Decl.Port(p.name(), rewriteType(p.type(), expandedTypes), p.pos()));
      }
    }

    // If the module uses an explicit `exposing (...)` list, include synthesized `$inst_*` values
    // and `$TeaMsg_*` unions so cross-module callers can reference them cleanly.
    Module.Exposing exposing = m.exposing();
    if (!exposing.open() && !extraExposed.isEmpty()) {
      List<String> names = new ArrayList<>(exposing.names());
      for (String n : extraExposed) {
        if (!names.contains(n)) {
          names.add(n);
        }
      }
      exposing = new Module.Exposing(false, names);
    }

    return new Module(m.name(), exposing, m.imports(), newDecls, m.pos());
  }

  /** Rewrites an expression, eliminating every {@link Expr.FieldLens} and {@link Expr.Derive}. */
  public static Expr rewriteExpr(
      Expr e, Map<Expr.Derive, Expr> derives, Map<Type, Type> expandedTypes) {
    return switch (e) {
      case Expr.IntLit _, Expr.FloatLit _, Expr.StrLit _, Expr.CharLit _, Expr.Shader _,
              Expr.Unit _, Expr.Var _, Expr.Ctor _, Expr.OpFunc _, Expr.Accessor _ ->
          e;
      case Expr.FieldLens fl -> lowerFieldLens(fl.field(), fl.pos());
      case Expr.Derive d -> {
        Expr synth = derives.get(d);
        if (synth == null) {
          throw new IllegalStateException(
              "No elaborated expression recorded for `derive " + d.protocolName() + "` at " + d.pos());
        }
        yield rewriteExpr(synth, derives, expandedTypes);
      }
      case Expr.ListLit l ->
          new Expr.ListLit(
              l.items().stream().map(x -> rewriteExpr(x, derives, expandedTypes)).toList(), l.pos());
      case Expr.Tuple t ->
          new Expr.Tuple(
              t.items().stream().map(x -> rewriteExpr(x, derives, expandedTypes)).toList(), t.pos());
      case Expr.Record r ->
          new Expr.Record(
              r.fields().stream()
                  .map(f -> new Expr.Record.Field(f.name(), rewriteExpr(f.value(), derives, expandedTypes)))
                  .toList(),
              r.pos());
      case Expr.RecordUpdate u ->
          new Expr.RecordUpdate(
              u.base(),
              u.fields().stream()
                  .map(f -> new Expr.Record.Field(f.name(), rewriteExpr(f.value(), derives, expandedTypes)))
                  .toList(),
              u.pos());
      case Expr.RecordAccess a ->
          new Expr.RecordAccess(rewriteExpr(a.target(), derives, expandedTypes), a.field(), a.pos());
      case Expr.App app ->
          new Expr.App(
              rewriteExpr(app.fn(), derives, expandedTypes),
              rewriteExpr(app.arg(), derives, expandedTypes),
              app.pos());
      case Expr.BinOp b ->
          new Expr.BinOp(
              b.op(),
              rewriteExpr(b.left(), derives, expandedTypes),
              rewriteExpr(b.right(), derives, expandedTypes),
              b.pos());
      case Expr.Negate n ->
          new Expr.Negate(rewriteExpr(n.operand(), derives, expandedTypes), n.pos());
      case Expr.If iff ->
          new Expr.If(
              rewriteExpr(iff.cond(), derives, expandedTypes),
              rewriteExpr(iff.thenBranch(), derives, expandedTypes),
              rewriteExpr(iff.elseBranch(), derives, expandedTypes),
              iff.pos());
      case Expr.Lambda l ->
          new Expr.Lambda(l.params(), rewriteExpr(l.body(), derives, expandedTypes), l.pos());
      case Expr.Let let -> {
        List<Decl> defs = new ArrayList<>();
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            defs.add(
                new Decl.Value(
                    v.name(),
                    v.params(),
                    rewriteExpr(v.body(), derives, expandedTypes),
                    v.annotation().map(t -> rewriteType(t, expandedTypes)),
                    v.pos()));
          } else if (d instanceof Decl.Destructure de) {
            defs.add(
                new Decl.Destructure(
                    de.pattern(), rewriteExpr(de.body(), derives, expandedTypes), de.pos()));
          } else {
            defs.add(d);
          }
        }
        yield new Expr.Let(defs, rewriteExpr(let.body(), derives, expandedTypes), let.pos());
      }
      case Expr.Case c ->
          new Expr.Case(
              rewriteExpr(c.scrutinee(), derives, expandedTypes),
              c.branches().stream()
                  .map(
                      br ->
                          new Expr.Case.Branch(
                              br.pattern(), rewriteExpr(br.body(), derives, expandedTypes)))
                  .toList(),
              c.pos());
    };
  }

  /** Lowers {@code #field} to {@code { name = "field", get = \gen_r -> gen_r.field, set = \gen_v gen_r -> { gen_r | field = gen_v } }}. */
  public static Expr lowerFieldLens(String field, Position pos) {
    Expr getFn =
        new Expr.Lambda(
            List.of(new Pattern.Var("gen_r")),
            new Expr.RecordAccess(new Expr.Var(null, "gen_r", pos), field, pos),
            pos);
    Expr setFn =
        new Expr.Lambda(
            List.of(new Pattern.Var("gen_v"), new Pattern.Var("gen_r")),
            new Expr.RecordUpdate(
                "gen_r", List.of(new Expr.Record.Field(field, new Expr.Var(null, "gen_v", pos))), pos),
            pos);
    return new Expr.Record(
        List.of(
            new Expr.Record.Field("name", new Expr.StrLit(field, pos)),
            new Expr.Record.Field("get", getFn),
            new Expr.Record.Field("set", setFn)),
        pos);
  }

  private static Type rewriteType(Type t, Map<Type, Type> expanded) {
    if (expanded != null && expanded.containsKey(t)) {
      return expanded.get(t);
    }
    return switch (t) {
      case Type.Var _, Type.Unit _ -> t;
      case Type.Arrow a ->
          new Type.Arrow(rewriteType(a.from(), expanded), rewriteType(a.to(), expanded));
      case Type.Tuple tu ->
          new Type.Tuple(tu.items().stream().map(x -> rewriteType(x, expanded)).toList());
      case Type.Record r ->
          new Type.Record(
              r.base(),
              r.fields().stream()
                  .map(f -> new Type.Record.Field(f.name(), rewriteType(f.type(), expanded)))
                  .toList());
      case Type.Con c ->
          new Type.Con(
              c.module(),
              c.name(),
              c.args().stream().map(x -> rewriteType(x, expanded)).toList());
    };
  }
}
