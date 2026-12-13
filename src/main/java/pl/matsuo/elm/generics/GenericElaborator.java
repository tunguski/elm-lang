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
    List<Module> parsed = new ArrayList<>(sources.size());
    for (String source : sources) {
      parsed.add(BundledLibs.parseModule(source, projectFixities, extensions));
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
    List<Module> unique = deduplicateModules(modules);
    Infer infer = new Infer(extensions);
    if (unique.size() == 1) {
      infer.inferModule(unique.get(0), Signatures.globals());
    } else {
      infer.inferProject(unique, Signatures.globals());
    }
    return elaborateWithInfer(unique, infer);
  }

  /** Deduplicates modules by name, keeping the last occurrence (so the CLI entry wins). */
  public static List<Module> deduplicateModules(List<Module> modules) {
    Map<String, Module> dedup = new java.util.LinkedHashMap<>(modules.size() * 2);
    for (Module m : modules) {
      dedup.remove(m.name());
      dedup.put(m.name(), m);
    }
    return new ArrayList<>(dedup.values());
  }

  /** Elaborates already-inferred modules using the given {@link Infer} instance (zero second pass). */
  public static List<Module> elaborateWithInfer(List<Module> unique, Infer infer) {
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
      case Expr.ListLit l -> {
        List<Expr> items = rewriteExprList(l.items(), derives, expandedTypes);
        yield items == l.items() ? l : new Expr.ListLit(items, l.pos());
      }
      case Expr.Tuple t -> {
        List<Expr> items = rewriteExprList(t.items(), derives, expandedTypes);
        yield items == t.items() ? t : new Expr.Tuple(items, t.pos());
      }
      case Expr.Record r -> {
        List<Expr.Record.Field> fields = rewriteFields(r.fields(), derives, expandedTypes);
        yield fields == r.fields() ? r : new Expr.Record(fields, r.pos());
      }
      case Expr.RecordUpdate u -> {
        List<Expr.Record.Field> fields = rewriteFields(u.fields(), derives, expandedTypes);
        yield fields == u.fields() ? u : new Expr.RecordUpdate(u.base(), fields, u.pos());
      }
      case Expr.RecordAccess a -> {
        Expr target = rewriteExpr(a.target(), derives, expandedTypes);
        yield target == a.target() ? a : new Expr.RecordAccess(target, a.field(), a.pos());
      }
      case Expr.App app -> {
        Expr fn = rewriteExpr(app.fn(), derives, expandedTypes);
        Expr arg = rewriteExpr(app.arg(), derives, expandedTypes);
        yield (fn == app.fn() && arg == app.arg()) ? app : new Expr.App(fn, arg, app.pos());
      }
      case Expr.BinOp b -> {
        Expr l = rewriteExpr(b.left(), derives, expandedTypes);
        Expr r = rewriteExpr(b.right(), derives, expandedTypes);
        yield (l == b.left() && r == b.right()) ? b : new Expr.BinOp(b.op(), l, r, b.pos());
      }
      case Expr.Negate n -> {
        Expr op = rewriteExpr(n.operand(), derives, expandedTypes);
        yield op == n.operand() ? n : new Expr.Negate(op, n.pos());
      }
      case Expr.If iff -> {
        Expr c = rewriteExpr(iff.cond(), derives, expandedTypes);
        Expr t = rewriteExpr(iff.thenBranch(), derives, expandedTypes);
        Expr el = rewriteExpr(iff.elseBranch(), derives, expandedTypes);
        yield (c == iff.cond() && t == iff.thenBranch() && el == iff.elseBranch())
            ? iff
            : new Expr.If(c, t, el, iff.pos());
      }
      case Expr.Lambda l -> {
        Expr body = rewriteExpr(l.body(), derives, expandedTypes);
        yield body == l.body() ? l : new Expr.Lambda(l.params(), body, l.pos());
      }
      case Expr.Let let -> {
        boolean changed = false;
        List<Decl> origDefs = let.defs();
        List<Decl> defs = new ArrayList<>(origDefs.size());
        boolean hasExp = !expandedTypes.isEmpty();
        for (Decl d : origDefs) {
          if (d instanceof Decl.Value v) {
            Expr nb = rewriteExpr(v.body(), derives, expandedTypes);
            Optional<Type> na = hasExp ? v.annotation().map(t -> rewriteType(t, expandedTypes)) : v.annotation();
            if (nb != v.body() || !na.equals(v.annotation())) {
              changed = true;
              defs.add(new Decl.Value(v.name(), v.params(), nb, na, v.pos()));
            } else {
              defs.add(v);
            }
          } else if (d instanceof Decl.Destructure de) {
            Expr nb = rewriteExpr(de.body(), derives, expandedTypes);
            if (nb != de.body()) {
              changed = true;
              defs.add(new Decl.Destructure(de.pattern(), nb, de.pos()));
            } else {
              defs.add(de);
            }
          } else {
            defs.add(d);
          }
        }
        Expr newBody = rewriteExpr(let.body(), derives, expandedTypes);
        yield (!changed && newBody == let.body()) ? let : new Expr.Let(defs, newBody, let.pos());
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

  private static List<Expr> rewriteExprList(
      List<Expr> items, Map<Expr.Derive, Expr> derives, Map<Type, Type> expandedTypes) {
    int n = items.size();
    List<Expr> out = null;
    for (int i = 0; i < n; i++) {
      Expr orig = items.get(i);
      Expr next = rewriteExpr(orig, derives, expandedTypes);
      if (out != null) {
        out.add(next);
      } else if (next != orig) {
        out = new ArrayList<>(n);
        for (int j = 0; j < i; j++) out.add(items.get(j));
        out.add(next);
      }
    }
    return out == null ? items : out;
  }

  private static List<Expr.Record.Field> rewriteFields(
      List<Expr.Record.Field> fields,
      Map<Expr.Derive, Expr> derives,
      Map<Type, Type> expandedTypes) {
    int n = fields.size();
    List<Expr.Record.Field> out = null;
    for (int i = 0; i < n; i++) {
      Expr.Record.Field f = fields.get(i);
      Expr nv = rewriteExpr(f.value(), derives, expandedTypes);
      if (out != null) {
        out.add(nv == f.value() ? f : new Expr.Record.Field(f.name(), nv));
      } else if (nv != f.value()) {
        out = new ArrayList<>(n);
        for (int j = 0; j < i; j++) out.add(fields.get(j));
        out.add(new Expr.Record.Field(f.name(), nv));
      }
    }
    return out == null ? fields : out;
  }

  private static Type rewriteType(Type t, Map<Type, Type> expanded) {
    if (expanded == null || expanded.isEmpty()) {
      return t;
    }
    Type direct = expanded.get(t);
    if (direct != null) {
      return direct;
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
