package pl.matsuo.elm.types;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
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
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.error.Position;
import pl.matsuo.elm.generics.Deriver;
import pl.matsuo.elm.generics.ProtocolRegistry;
import pl.matsuo.elm.generics.ProtocolRegistry.InstanceDef;
import pl.matsuo.elm.generics.ProtocolRegistry.InstanceMatch;
import pl.matsuo.elm.generics.ProtocolRegistry.ProtocolDef;
import pl.matsuo.elm.generics.ProtocolRegistry.SynthesizedMsgUnion;

/** Algorithm-W type inference over {@link Expr}, with let-generalization and Elm's constrained
 * variables. Variables are mutated in place; call {@link Types#prune} / {@link Types#show} on the
 * result. */
public final class Infer {

  private final Extensions extensions;
  private int level = 1;
  private final Map<String, AliasDef> aliases = new HashMap<>();

  public Infer() {
    this(Extensions.STANDARD);
  }

  public Infer(Extensions extensions) {
    this.extensions = extensions == null ? Extensions.STANDARD : extensions;
  }

  /** Alias names currently being expanded by {@link #astToTy}, to break self-referential cycles. */
  private final java.util.Set<String> expandingAliases = new java.util.HashSet<>();
  private final Map<String, String> moduleAliases = new HashMap<>();
  /** The module currently being inferred. A SELF-qualified reference ({@code MyModule.foo} inside
   * {@code MyModule}) can't find its prefixed global (those are registered only after the module
   * finishes), so it alone may fall back to the unqualified local binding. */
  private String currentModule;
  private final Map<Expr, Ty> numericLiterals = new IdentityHashMap<>();
  private boolean recordNodeTypes = false;
  private final Map<Expr, Ty> nodeTypes = new IdentityHashMap<>();
  /** Cached per-module exported values+constructors for O(|M|) {@code exposing (..)} imports. */
  private final Map<String, Map<String, Scheme>> moduleExportsByModule = new HashMap<>();
  /** Reusable exhaustiveness checker sharing this Infer's union tables. */
  private Exhaustiveness exhaustiveness;

  /** Enables recording per-expression inferred types for {@link #nodeTypes()} (used by WASM). */
  public Infer enableNodeTypes() {
    this.recordNodeTypes = true;
    return this;
  }
  /** Constructors (union variants and record-alias constructors) the last module declared. */
  private final Map<String, Scheme> declaredCtors = new HashMap<>();
  /** Type aliases the last module declared (so a project checker can re-expose them). */
  private final Map<String, AliasDef> declaredAliases = new HashMap<>();
  /** Each already-checked module's OWN aliases, with their bodies fully expanded (every nested alias
   *  inlined in the defining module's scope), keyed by module name. A module is seeded with the
   *  aliases of the modules it imports. Exposing only a module's own alias names (not the nested
   *  aliases their bodies use) keeps two modules' same-named `type alias Model = …` from shadowing
   *  each other project-wide; pre-expanding the bodies means a nested alias (e.g. a record alias used
   *  inside this module's `Model`, defined in a third module the importer doesn't import) is already
   *  inlined, so the alias expands identically everywhere instead of staying opaque downstream — the
   *  two-different-expansions case that broke record unification. */
  private final Map<String, Map<String, AliasDef>> moduleAliasesByModule = new HashMap<>();
  /** Each already-checked module's own constructors (union variants + record-alias constructors),
   *  keyed by module name. An importer is seeded with the constructors of the modules it imports, so
   *  a constructor exposed via {@code import M exposing (Type(..))} — whose {@code (..)} the parser
   *  drops — resolves to M's, not to a same-named constructor from an unrelated module (e.g. two
   *  pages whose {@code Msg} both have a {@code GotFields} variant of a different payload type). */
  private final Map<String, Map<String, Scheme>> moduleCtorsByModule = new HashMap<>();

  // Union registry for exhaustiveness checking: which constructors each union has, which union a
  // constructor belongs to, and each constructor's arity. Seeded with the builtin unions and
  // accumulated across a project's modules (so a `case` can be checked against an imported union).
  private final Map<String, List<String>> unionCtors = new HashMap<>();
  private final Map<String, String> ctorUnion = new HashMap<>();
  private final Map<String, Integer> ctorArity = new HashMap<>();
  private final Map<String, Decl.Union> unionDefs = new HashMap<>();
  private final Map<String, String> ctorOwner = new HashMap<>();

  /** The unions a single module declares (variant lists / variant→union / variant→arity), captured
   * per module so the union/exhaustiveness tables can be scoped to a module's own + imported unions
   * rather than accumulated flat across the whole project. Without this, two modules' same-named
   * constructors (e.g. a {@code Lit} variant in both {@code Ast.Expr} and {@code Regex.Atom}) collide
   * — the type-namespace analogue of the alias/constructor collision handled elsewhere. */
  private final Map<String, List<String>> declaredUnions = new HashMap<>();

  private final Map<String, String> declaredCtorUnion = new HashMap<>();
  private final Map<String, Integer> declaredCtorArity = new HashMap<>();
  private final Map<String, Decl.Union> declaredUnionDefs = new HashMap<>();
  private final Map<String, String> declaredCtorOwner = new HashMap<>();
  private record ModuleUnions(
      Map<String, List<String>> unions,
      Map<String, String> ctorUnion,
      Map<String, Integer> ctorArity,
      Map<String, Decl.Union> unionDefs,
      Map<String, String> ctorOwner) {}

  /** Each already-checked module's OWN unions, so importers can see exactly the unions they import. */
  private final Map<String, ModuleUnions> moduleUnionsByModule = new HashMap<>();

  // --- Generics extension state (--ext=generics) -------------------------
  private final Map<String, ProtocolDef> protocols = new HashMap<>();
  private final Map<String, ProtocolDef> declaredProtocols = new HashMap<>();
  private final Map<String, Map<String, ProtocolDef>> moduleProtocolsByModule = new HashMap<>();

  private final Map<String, List<InstanceDef>> instances = new HashMap<>();
  private final Map<String, List<InstanceDef>> declaredInstances = new HashMap<>();
  private final Map<String, Map<String, List<InstanceDef>>> moduleInstancesByModule = new HashMap<>();

  private final Map<Expr.Derive, Expr> elaboratedDerives = new IdentityHashMap<>();
  private final Map<String, Map<String, SynthesizedMsgUnion>> synthesizedUnionsByModule =
      new LinkedHashMap<>();
  private final Map<String, Map<String, Expr>> instanceExprsByModule = new LinkedHashMap<>();
  private final Map<String, Map<Decl.Instance, String>> instanceNamesByModule = new LinkedHashMap<>();
  private final Map<String, Map<Type, Type>> expandedTypesByModule = new LinkedHashMap<>();
  private Map<String, Ty> currentAnnotationVars = Map.of();
  private Map<String, Scheme> currentGlobals;
  private java.util.Set<String> localUnionNames = java.util.Set.of();

  {
    seedBuiltinUnions();
  }

  /** (Re)seed the four built-in unions into the union tables. Called once at construction (for the
   * single-expression path) and again at the start of every module (whose tables are cleared first). */
  private void seedBuiltinUnions() {
    registerBuiltinUnion("Bool", List.of("True", "False"), List.of(0, 0));
    registerBuiltinUnion("Maybe", List.of("Just", "Nothing"), List.of(1, 0));
    registerBuiltinUnion("Result", List.of("Err", "Ok"), List.of(1, 1));
    registerBuiltinUnion("Order", List.of("LT", "EQ", "GT"), List.of(0, 0, 0));
    Position bp = new Position(1, 1, 0);
    unionDefs.put(
        "Bool",
        new Decl.Union(
            "Bool",
            List.of(),
            List.of(
                new Decl.Union.Variant("True", List.of()),
                new Decl.Union.Variant("False", List.of())),
            bp));
    unionDefs.put(
        "Maybe",
        new Decl.Union(
            "Maybe",
            List.of("a"),
            List.of(
                new Decl.Union.Variant("Just", List.of(new Type.Var("a"))),
                new Decl.Union.Variant("Nothing", List.of())),
            bp));
    unionDefs.put(
        "Result",
        new Decl.Union(
            "Result",
            List.of("e", "a"),
            List.of(
                new Decl.Union.Variant("Err", List.of(new Type.Var("e"))),
                new Decl.Union.Variant("Ok", List.of(new Type.Var("a")))),
            bp));
    unionDefs.put(
        "Order",
        new Decl.Union(
            "Order",
            List.of(),
            List.of(
                new Decl.Union.Variant("LT", List.of()),
                new Decl.Union.Variant("EQ", List.of()),
                new Decl.Union.Variant("GT", List.of())),
            bp));
  }

  private void registerBuiltinUnion(String union, List<String> ctors, List<Integer> arities) {
    unionCtors.put(union, ctors);
    for (int i = 0; i < ctors.size(); i++) {
      ctorUnion.put(ctors.get(i), union);
      ctorArity.put(ctors.get(i), arities.get(i));
    }
  }

  private record AliasDef(List<String> params, Type body) {}

  /**
   * The {@code Int} literal expressions that inference resolved to {@code Float}. The compiler uses
   * this to coerce them to floating-point at runtime, so untyped numeric literals get the right
   * representation in a {@code Float} context (e.g. {@code Rect 3 4} with {@code Float} fields).
   */
  public Set<Expr> floatLiterals() {
    Set<Expr> out = Collections.newSetFromMap(new IdentityHashMap<>());
    numericLiterals.forEach(
        (e, t) -> {
          Ty p = Types.prune(t);
          if (p instanceof Ty.Con c && c.name().equals("Float")) {
            out.add(e);
          }
        });
    return out;
  }

  private Ty fresh() {
    return new Ty.Var(level, Ty.Constraint.NONE);
  }

  // --- whole-module inference --------------------------------------------

  /** Infers the types of all top-level definitions, registering the module's custom types, record
   * aliases and constructors; throws {@link ElmTypeError} on a type error. */
  public Map<String, Scheme> inferModule(Module module, Map<String, Scheme> base) {
    Map<String, Scheme> globals = new HashMap<>(base);
    currentModule = module.name();
    aliases.clear();
    moduleAliases.clear();
    // Scope the union/exhaustiveness tables to this module: builtins + the unions it imports + its
    // own (registered below). Accumulating these flat across the whole project lets a constructor
    // name shared by two modules (e.g. `Lit` in both `Ast.Expr` and `Regex.Atom`) collide.
    unionCtors.clear();
    ctorUnion.clear();
    ctorArity.clear();
    unionDefs.clear();
    ctorOwner.clear();
    seedBuiltinUnions();
    declaredUnions.clear();
    declaredCtorUnion.clear();
    declaredCtorArity.clear();
    declaredUnionDefs.clear();
    declaredCtorOwner.clear();
    protocols.clear();
    declaredProtocols.clear();
    instances.clear();
    declaredInstances.clear();
    currentGlobals = globals;
    localUnionNames = new java.util.HashSet<>();
    for (Decl d : module.decls()) {
      if (d instanceof Decl.Union u) {
        localUnionNames.add(u.name());
      }
    }
    for (Module.Import imp : module.imports()) {
      ModuleUnions u = moduleUnionsByModule.get(imp.module());
      if (u != null) {
        unionCtors.putAll(u.unions());
        ctorUnion.putAll(u.ctorUnion());
        ctorArity.putAll(u.ctorArity());
        unionDefs.putAll(u.unionDefs());
        ctorOwner.putAll(u.ctorOwner());
      }
      Map<String, ProtocolDef> impProtos = moduleProtocolsByModule.get(imp.module());
      if (impProtos != null) {
        impProtos.forEach((k, p) -> {
          protocols.put(p.canonicalName(), p);
          protocols.putIfAbsent(p.name(), p);
        });
      }
      Map<String, List<InstanceDef>> impInsts = moduleInstancesByModule.get(imp.module());
      if (impInsts != null) {
        impInsts.forEach(
            (k, list) -> instances.computeIfAbsent(k, ignored -> new ArrayList<>()).addAll(list));
      }
    }
    // Builtin type aliases. `type alias Svg msg = Html msg`, so an annotation mentioning `Svg msg`
    // must expand to `Html msg` and unify with Html nodes. (A module-defined alias of the same
    // name, added below, takes precedence.)
    aliases.put(
        "Svg",
        new AliasDef(
            List.of("msg"), new Type.Con(null, "Html", List.of(new Type.Var("msg")))));
    // elm-explorations/webgl WebGL.Texture.Options is a record alias; model it so a record literal
    // type-checks against an `: Texture.Options` annotation (mirrors loadWith's parameter type).
    aliases.put(
        "Options",
        new AliasDef(
            List.of(),
            new Type.Record(
                java.util.Optional.empty(),
                List.of(
                    new Type.Record.Field("magnify", con("Resize")),
                    new Type.Record.Field("minify", con("Resize")),
                    new Type.Record.Field("horizontalWrap", con("Wrap")),
                    new Type.Record.Field("verticalWrap", con("Wrap")),
                    new Type.Record.Field("flipY", con("Bool"))))));
    // Browser.Dom.Viewport record alias (matches Browser.Dom.getViewport's result type).
    Type floatT = con("Float");
    Type scene =
        new Type.Record(
            java.util.Optional.empty(),
            List.of(
                new Type.Record.Field("width", floatT),
                new Type.Record.Field("height", floatT)));
    Type vp =
        new Type.Record(
            java.util.Optional.empty(),
            List.of(
                new Type.Record.Field("x", floatT),
                new Type.Record.Field("y", floatT),
                new Type.Record.Field("width", floatT),
                new Type.Record.Field("height", floatT)));
    aliases.put(
        "Viewport",
        new AliasDef(
            List.of(),
            new Type.Record(
                java.util.Optional.empty(),
                List.of(
                    new Type.Record.Field("scene", scene),
                    new Type.Record.Field("viewport", vp)))));
    // Browser.Dom.Element record alias (matches Browser.Dom.getElement's result type).
    aliases.put(
        "Element",
        new AliasDef(
            List.of(),
            new Type.Record(
                java.util.Optional.empty(),
                List.of(
                    new Type.Record.Field("scene", scene),
                    new Type.Record.Field("viewport", vp),
                    new Type.Record.Field("element", vp)))));
    // elm/url's `Url` is a record alias, so a value annotated `: Url` supports field access
    // (`url.fragment`, `url.path`, …) and unifies with `Url.fromString`/`onUrlChange`'s record. The
    // matching shape is used inline by Url.fromString/toString and Browser.application's url fields.
    Type stringT = con("String");
    Type maybeStrT = new Type.Con(null, "Maybe", List.of(stringT));
    aliases.put(
        "Url",
        new AliasDef(
            List.of(),
            new Type.Record(
                java.util.Optional.empty(),
                List.of(
                    new Type.Record.Field("protocol", con("Protocol")),
                    new Type.Record.Field("host", stringT),
                    new Type.Record.Field("port_", new Type.Con(null, "Maybe", List.of(con("Int")))),
                    new Type.Record.Field("path", stringT),
                    new Type.Record.Field("query", maybeStrT),
                    new Type.Record.Field("fragment", maybeStrT)))));
    // Browser.Document is a record alias `{ title : String, body : List (Html msg) }`, so a view
    // returning a `{ title = …, body = [ … ] }` literal unifies with a `: Document msg` annotation.
    aliases.put(
        "Document",
        new AliasDef(
            List.of("msg"),
            new Type.Record(
                java.util.Optional.empty(),
                List.of(
                    new Type.Record.Field("title", stringT),
                    new Type.Record.Field(
                        "body",
                        new Type.Con(
                            null,
                            "List",
                            List.of(new Type.Con(null, "Html", List.of(new Type.Var("msg"))))))))));
    // Seed only the aliases of the modules THIS module imports (scoped per import, not a flat
    // project-wide map): two pages may each define `type alias Model = …`, and a module must see the
    // `Model` of the module it imports — not whichever module happened to be checked last.
    for (Module.Import imp : module.imports()) {
      Map<String, AliasDef> fromImport = moduleAliasesByModule.get(imp.module());
      if (fromImport != null) {
        aliases.putAll(fromImport);
      }
    }
    declaredCtors.clear();
    declaredAliases.clear();
    for (Decl d : module.decls()) {
      if (d instanceof Decl.TypeAlias ta) {
        AliasDef def = new AliasDef(ta.params(), ta.type());
        aliases.put(ta.name(), def);
        declaredAliases.put(ta.name(), def);
      } else if (d instanceof Decl.Union u) {
        // A module's own custom type shadows any imported type alias with the same simple name.
        // Qualified references (e.g. `Fuzz.Fuzzer`) still resolve via `moduleAliasesByModule`.
        aliases.remove(u.name());
      }
    }
    // Mirror the runtime's import resolution so exposed names resolve during inference.
    for (Module.Import imp : module.imports()) {
      imp.alias().ifPresent(a -> moduleAliases.put(a, imp.module()));
      // Bring in the imported module's constructors (scoped to this import), so a constructor
      // exposed via `import M exposing (Type(..))` resolves to M's — not to a same-named constructor
      // from an unrelated module. The module's own constructors (registered below) still win.
      Map<String, Scheme> importedCtors = moduleCtorsByModule.get(imp.module());
      if (importedCtors != null) {
        importedCtors.forEach(globals::putIfAbsent);
      }
      if (imp.exposing().open()) {
        Map<String, Scheme> modExports = moduleExportsByModule.get(imp.module());
        if (modExports != null) {
          modExports.forEach(globals::putIfAbsent);
        } else {
          Map<String, Scheme> builtinMod = Signatures.moduleGlobals(imp.module());
          if (builtinMod != null) {
            builtinMod.forEach(globals::putIfAbsent);
          } else {
            String prefix = imp.module() + ".";
            for (String key : new java.util.ArrayList<>(globals.keySet())) {
              if (key.startsWith(prefix)) {
                globals.putIfAbsent(key.substring(prefix.length()), globals.get(key));
              }
            }
          }
        }
      } else {
        for (String name : imp.exposing().names()) {
          Scheme s = globals.get(imp.module() + "." + name);
          if (s != null) {
            globals.put(name, s);
          }
        }
      }
    }
    // Register protocols & instances BEFORE unions so `Tea.MsgOf` inside `type Msg` can see them.
    Map<String, Decl.Value> syntheticInstanceValues = new LinkedHashMap<>();
    if (extensions.generics()) {
      for (Decl d : module.decls()) {
        if (d instanceof Decl.Protocol pr) {
          if (!pl.matsuo.elm.interp.BundledLibs.isGenericStdlib(currentModule)) {
            throw new ElmTypeError(
                "`protocol` declarations are internal to the standard library. Use `derive` with"
                    + " a built-in library (such as `Json.Codec`, `Enum`, `Default`, `Merge`,"
                    + " `Record`, `Walk`, `Tea`) instead.",
                pr.pos());
          }
          Map<String, Expr> canonicalHooks = new LinkedHashMap<>();
          pr.hooks()
              .forEach(
                  (hk, hv) -> {
                    if (hv instanceof Expr.Ctor c && c.module() != null) {
                      String real = moduleAliases.getOrDefault(c.module(), c.module());
                      canonicalHooks.put(hk, new Expr.Ctor(real, c.name(), c.pos()));
                    } else if (hv instanceof Expr.Var vr && vr.module() != null) {
                      String real = moduleAliases.getOrDefault(vr.module(), vr.module());
                      canonicalHooks.put(hk, new Expr.Var(real, vr.name(), vr.pos()));
                    } else {
                      canonicalHooks.put(hk, hv);
                    }
                  });
          ProtocolDef pdef =
              new ProtocolDef(
                  currentModule,
                  pr.name(),
                  pr.params(),
                  pr.assocTypes(),
                  pr.methods(),
                  canonicalHooks,
                  pr.pos());
          protocols.put(pdef.canonicalName(), pdef);
          protocols.put(pdef.name(), pdef);
          declaredProtocols.put(pdef.canonicalName(), pdef);
        }
      }
      for (Decl d : module.decls()) {
        if (d instanceof Decl.Instance inst) {
          registerInstance(inst, syntheticInstanceValues);
        }
      }
    }

    for (Decl d : module.decls()) {
      if (d instanceof Decl.Union u) {
        registerUnion(u, globals);
      } else if (d instanceof Decl.TypeAlias ta && ta.type() instanceof Type.Record) {
        registerRecordAliasConstructor(ta, globals);
      }
    }
    // A port declares a value of its annotated type (outgoing `a -> Cmd msg`, incoming
    // `(a -> msg) -> Sub msg`). Generalize it so `msg` stays polymorphic, like any signature.
    Map<String, Scheme> ports = new LinkedHashMap<>();
    for (Decl d : module.decls()) {
      if (d instanceof Decl.Port p) {
        Scheme s = Types.generalize(Types.prune(astToTy(p.type(), new HashMap<>())), 0);
        globals.put(p.name(), s);
        ports.put(p.name(), s);
      }
    }

    // Infer top-level definitions in dependency order, one strongly-connected component (mutually
    // recursive group) at a time, generalizing each group before the next. This gives proper
    // module-level let-polymorphism: a helper like `render : ... -> Html msg` is generalized before
    // its callers, so each caller instantiates it with a fresh `msg` instead of forcing one type.
    Map<String, Decl.Value> values = new LinkedHashMap<>();
    values.putAll(syntheticInstanceValues);
    for (Decl d : module.decls()) {
      if (d instanceof Decl.Value v) {
        // A top-level name must be unique. Without this, a second definition silently overwrote the
        // first (last-wins), so a duplicate fixture could quietly hijack existing references — a real
        // checker gap. (A type annotation `f : T` is already merged into its `f = …` value by the
        // parser, so it is not a false duplicate.)
        if (values.put(v.name(), v) != null) {
          throw new ElmTypeError(
              "The name `" + v.name() + "` is defined more than once at the top level of this"
                  + " module. Remove or rename one of the definitions.",
              v.pos());
        }
      }
    }
    TypeEnv env = TypeEnv.root(globals);
    Map<String, Scheme> result = new LinkedHashMap<>();
    // Error recovery: instead of aborting on the first bad definition, record its error, bind it to
    // a fresh polymorphic type and carry on, so one pass reports every independent mistake. A group
    // that depends on a failed one stays permissive (its dependency unifies with anything), which
    // avoids spurious cascade errors.
    List<ElmTypeError> errors = new ArrayList<>();
    for (List<String> group : sccOrder(values, syntheticInstanceValues.keySet())) {
      int outer = level;
      level++;
      Map<String, Ty> placeholders = new LinkedHashMap<>();
      java.util.Set<String> failed = new java.util.HashSet<>();
      TypeEnv rec = env;
      for (String name : group) {
        Ty ph = fresh();
        placeholders.put(name, ph);
        rec = rec.extend(name, Scheme.mono(ph));
      }
      for (String name : group) {
        Decl.Value v = values.get(name);
        Ty ph = placeholders.get(name);
        try {
          // Unify the annotation (the expected type) before the body, so an annotation/body
          // mismatch reads "expected <annotation> but got <body>". Locate it at the definition.
          Map<String, Ty> annVars = new HashMap<>();
          Ty expectedAnn = v.annotation().map(ann -> astToTy(ann, annVars)).orElse(null);
          if (expectedAnn != null) {
            Unify.unify(expectedAnn, ph);
          }
          currentAnnotationVars = annVars;
          Ty rhs;
          try {
            rhs =
                v.params().isEmpty()
                    ? infer(rec, v.body())
                    : inferLambda(rec, v.params(), v.body(), expectedAnn);
          } finally {
            currentAnnotationVars = Map.of();
          }
          Unify.unify(ph, rhs);
        } catch (ElmTypeError e) {
          errors.add(e.at(v.pos(), hintFor(e)));
          failed.add(name);
        }
      }
      level = outer;
      for (String name : group) {
        // A failed definition is generalized as `∀a. a` so dependents type-check against anything.
        Ty ty = failed.contains(name) ? new Ty.Var(outer + 1, Ty.Constraint.NONE) : Types.prune(placeholders.get(name));
        Scheme s = Types.generalize(ty, outer);
        result.put(name, s);
        // Put generalized top-level bindings into module `globals` HashMap (O(1) lookup) rather
        // than appending onto the `TypeEnv` linked list (which made every lookup O(N) per decl).
        globals.put(name, s);
      }
    }
    result.putAll(ports); // ports are values too; expose their declared types
    if (!errors.isEmpty()) {
      // Report in source order (SCC order is dependency order), so the list reads top-to-bottom.
      errors.sort(
          java.util.Comparator.comparingInt(
                  (ElmTypeError e) -> e.position == null ? 0 : e.position.line())
              .thenComparingInt(e -> e.position == null ? 0 : e.position.col()));
      throw errors.size() == 1
          ? errors.get(0)
          : new pl.matsuo.elm.error.ElmTypeErrors(errors.get(0).rawMessage(), errors);
    }
    return result;
  }

  /**
   * Orders the value definitions into mutually-recursive groups (Tarjan SCCs) such that a group is
   * listed after every group it depends on. References are over-approximated (shadowing may add a
   * spurious edge), which stays sound — it only ever groups too coarsely.
   */
  private static List<List<String>> sccOrder(
      Map<String, Decl.Value> values, java.util.Set<String> syntheticInstNames) {
    Map<String, java.util.Set<String>> deps = new LinkedHashMap<>();
    for (var e : values.entrySet()) {
      java.util.Set<String> refs = new java.util.HashSet<>();
      collectRefs(e.getValue().body(), values.keySet(), syntheticInstNames, refs);
      refs.remove(e.getKey());
      deps.put(e.getKey(), refs);
    }
    // Tarjan's strongly-connected-components algorithm; emits SCCs in reverse-topological order,
    // which is exactly dependency order (a node's dependencies come out before it).
    Map<String, Integer> index = new HashMap<>();
    Map<String, Integer> low = new HashMap<>();
    java.util.Deque<String> stack = new java.util.ArrayDeque<>();
    java.util.Set<String> onStack = new java.util.HashSet<>();
    int[] counter = {0};
    List<List<String>> out = new ArrayList<>();
    for (String v : values.keySet()) {
      if (!index.containsKey(v)) {
        strongConnect(v, deps, index, low, stack, onStack, counter, out);
      }
    }
    return out;
  }

  private static void strongConnect(
      String v,
      Map<String, java.util.Set<String>> deps,
      Map<String, Integer> index,
      Map<String, Integer> low,
      java.util.Deque<String> stack,
      java.util.Set<String> onStack,
      int[] counter,
      List<List<String>> out) {
    index.put(v, counter[0]);
    low.put(v, counter[0]);
    counter[0]++;
    stack.push(v);
    onStack.add(v);
    for (String w : deps.get(v)) {
      if (!index.containsKey(w)) {
        strongConnect(w, deps, index, low, stack, onStack, counter, out);
        low.put(v, Math.min(low.get(v), low.get(w)));
      } else if (onStack.contains(w)) {
        low.put(v, Math.min(low.get(v), index.get(w)));
      }
    }
    if (low.get(v).equals(index.get(v))) {
      List<String> scc = new ArrayList<>();
      String w;
      do {
        w = stack.pop();
        onStack.remove(w);
        scc.add(w);
      } while (!w.equals(v));
      out.add(scc);
    }
  }

  /** Over-approximates the top-level value names referenced within {@code e}. */
  private static void collectRefs(
      Expr e,
      java.util.Set<String> names,
      java.util.Set<String> syntheticInstNames,
      java.util.Set<String> out) {
    switch (e) {
      case Expr.Var v -> {
        if (v.module() == null && names.contains(v.name())) {
          out.add(v.name());
        }
      }
      case Expr.App a -> {
        collectRefs(a.fn(), names, syntheticInstNames, out);
        collectRefs(a.arg(), names, syntheticInstNames, out);
      }
      case Expr.BinOp b -> {
        if (names.contains(b.op())) {
          out.add(b.op()); // a custom infix operator is a reference to its defining function
        }
        collectRefs(b.left(), names, syntheticInstNames, out);
        collectRefs(b.right(), names, syntheticInstNames, out);
      }
      case Expr.OpFunc o -> {
        if (names.contains(o.op())) {
          out.add(o.op()); // (op) used as a value references its defining function
        }
      }
      case Expr.Negate n -> collectRefs(n.operand(), names, syntheticInstNames, out);
      case Expr.If i -> {
        collectRefs(i.cond(), names, syntheticInstNames, out);
        collectRefs(i.thenBranch(), names, syntheticInstNames, out);
        collectRefs(i.elseBranch(), names, syntheticInstNames, out);
      }
      case Expr.Lambda l -> collectRefs(l.body(), names, syntheticInstNames, out);
      case Expr.Let let -> {
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value dv) {
            collectRefs(dv.body(), names, syntheticInstNames, out);
          } else if (d instanceof Decl.Destructure dd) {
            collectRefs(dd.body(), names, syntheticInstNames, out);
          }
        }
        collectRefs(let.body(), names, syntheticInstNames, out);
      }
      case Expr.Case c -> {
        collectRefs(c.scrutinee(), names, syntheticInstNames, out);
        c.branches().forEach(br -> collectRefs(br.body(), names, syntheticInstNames, out));
      }
      case Expr.ListLit l -> l.items().forEach(i -> collectRefs(i, names, syntheticInstNames, out));
      case Expr.Tuple t -> t.items().forEach(i -> collectRefs(i, names, syntheticInstNames, out));
      case Expr.Record r -> r.fields().forEach(f -> collectRefs(f.value(), names, syntheticInstNames, out));
      case Expr.RecordUpdate u -> {
        if (names.contains(u.base())) {
          out.add(u.base());
        }
        u.fields().forEach(f -> collectRefs(f.value(), names, syntheticInstNames, out));
      }
      case Expr.RecordAccess a -> collectRefs(a.target(), names, syntheticInstNames, out);
      case Expr.Derive d -> {
        // A `derive` expression may resolve to any local `instance` synthesized in this module, so
        // order all local synthetic instance values before the deriving definition.
        out.addAll(syntheticInstNames);
        d.usingExprs().forEach(x -> collectRefs(x, names, syntheticInstNames, out));
      }
      default -> {}
    }
  }

  /**
   * Type-checks a multi-module project. Modules are ordered so that imported modules are checked
   * first; each module's exported values, constructors and aliases are then made visible (qualified
   * as {@code Module.name}) to the modules that import it. Returns the inferred top-level types of
   * the entry module (the one that defines {@code main}, else the last given).
   */
  public Map<String, Scheme> inferProject(List<Module> modules, Map<String, Scheme> base) {
    List<Module> ordered = orderByImports(modules);
    Map<String, Scheme> globals = new HashMap<>(base);
    moduleExportsByModule.clear();
    moduleAliasesByModule.clear();
    moduleCtorsByModule.clear();
    moduleUnionsByModule.clear();
    moduleProtocolsByModule.clear();
    moduleInstancesByModule.clear();
    elaboratedDerives.clear();
    synthesizedUnionsByModule.clear();
    instanceExprsByModule.clear();
    instanceNamesByModule.clear();
    expandedTypesByModule.clear();
    Map<String, Scheme> entryTypes = Map.of();
    String entryName = null;
    for (Module m : ordered) {
      boolean hasMain =
          m.decls().stream().anyMatch(d -> d instanceof Decl.Value v && v.name().equals("main"));
      Map<String, Scheme> values;
      try {
        values = inferModule(m, globals);
      } catch (ElmTypeError e) {
        // Tag the error with the module it came from, so the report locates the excerpt against THIS
        // module's source and names it — not the entry file's line at the same number.
        throw e.inModule(m.name());
      }
      String prefix = m.name() + ".";
      Map<String, Scheme> modAll = new HashMap<>((values.size() + declaredCtors.size()) * 2);
      values.forEach((n, s) -> {
        globals.put(prefix + n, s);
        modAll.put(n, s);
      });
      declaredCtors.forEach((n, s) -> {
        globals.put(prefix + n, s);
        modAll.put(n, s);
      });
      moduleExportsByModule.put(m.name(), modAll);
      // Record this module's own constructors so the modules that import it (and only those) can
      // resolve them unqualified — `import M exposing (Type(..))` brings M's constructors into scope.
      // Scoping per import (rather than a flat project-wide table) keeps two modules' same-named
      // constructors (e.g. a `GotFields` variant in each page's `Msg`) from colliding.
      moduleCtorsByModule.put(m.name(), new HashMap<>(declaredCtors));
      moduleUnionsByModule.put(
          m.name(),
          new ModuleUnions(
              new HashMap<>(declaredUnions),
              new HashMap<>(declaredCtorUnion),
              new HashMap<>(declaredCtorArity),
              new HashMap<>(declaredUnionDefs),
              new HashMap<>(declaredCtorOwner)));
      if (extensions.generics()) {
        moduleProtocolsByModule.put(m.name(), new HashMap<>(declaredProtocols));
        moduleInstancesByModule.put(m.name(), ProtocolRegistry.copyInstanceMap(declaredInstances));
      }
      // Store this module's OWN aliases with bodies fully expanded (nested aliases inlined in this
      // module's scope), so importers get self-contained definitions: no opacity (the alias expands
      // the same downstream as here) and no name bleed (only this module's alias names are exposed,
      // not the third-module aliases their bodies happen to use).
      Map<String, AliasDef> exported = new HashMap<>();
      declaredAliases.forEach(
          (name, def) ->
              exported.put(
                  name, new AliasDef(def.params(), expandAliasesInType(def.body(), new java.util.HashSet<>()))));
      // Re-exported aliases: a type alias the module lists in its explicit `exposing (...)` but
      // imported from another module rather than declaring itself. Those live (already expanded) in
      // the `aliases` scope built from this module's imports. Without re-exposing them, an importer of
      // a facade module sees the name as opaque — e.g. `Rogue.Game` re-exposes `Rogue.Game.Types.Game`,
      // so `g.field` on a `Game` from `Rogue.Game` failed with "expected Game but got { ... }".
      if (!m.exposing().open()) {
        for (String name : m.exposing().names()) {
          if (!name.isEmpty()
              && Character.isUpperCase(name.charAt(0))
              && !exported.containsKey(name)
              && aliases.containsKey(name)) {
            exported.put(name, aliases.get(name));
          }
        }
      }
      moduleAliasesByModule.put(m.name(), exported);
      if (hasMain || entryName == null) {
        entryTypes = values;
        entryName = m.name();
      }
    }
    return entryTypes;
  }

  /** Orders modules so an imported module precedes its importer (best-effort; cycles keep order). */
  private static List<Module> orderByImports(List<Module> modules) {
    Map<String, Module> byName = new LinkedHashMap<>();
    for (Module m : modules) {
      byName.put(m.name(), m);
    }
    List<Module> out = new ArrayList<>();
    java.util.Set<String> done = new java.util.HashSet<>();
    boolean progress = true;
    while (out.size() < modules.size() && progress) {
      progress = false;
      for (Module m : modules) {
        if (done.contains(m.name())) {
          continue;
        }
        boolean ready =
            m.imports().stream()
                .allMatch(imp -> !byName.containsKey(imp.module()) || done.contains(imp.module()));
        if (ready) {
          out.add(m);
          done.add(m.name());
          progress = true;
        }
      }
    }
    for (Module m : modules) { // any left over (import cycle) — append in original order
      if (!done.contains(m.name())) {
        out.add(m);
      }
    }
    return out;
  }

  private void registerUnion(Decl.Union u, Map<String, Scheme> globals) {
    Map<String, Ty> params = new LinkedHashMap<>();
    for (String p : u.params()) {
      params.put(p, fresh());
    }
    Ty result = new Ty.Con(u.name(), new ArrayList<>(params.values()));
    List<Ty.Var> vars = params.values().stream().map(t -> (Ty.Var) t).toList();
    List<String> variantNames = new ArrayList<>();
    for (Decl.Union.Variant variant : u.variants()) {
      variantNames.add(variant.name());
      ctorUnion.put(variant.name(), u.name());
      ctorArity.put(variant.name(), variant.args().size());
      declaredCtorUnion.put(variant.name(), u.name());
      declaredCtorArity.put(variant.name(), variant.args().size());
      if (currentModule != null) {
        ctorOwner.put(variant.name(), currentModule);
        declaredCtorOwner.put(variant.name(), currentModule);
      }
    }
    unionCtors.put(u.name(), variantNames);
    declaredUnions.put(u.name(), variantNames);
    unionDefs.put(u.name(), u);
    declaredUnionDefs.put(u.name(), u);
    for (Decl.Union.Variant variant : u.variants()) {
      Ty ctor = result;
      List<Type> args = variant.args();
      for (int i = args.size() - 1; i >= 0; i--) {
        ctor = new Ty.Arrow(astToTy(args.get(i), reuse(params)), ctor);
      }
      Scheme scheme = new Scheme(vars, ctor);
      globals.put(variant.name(), scheme);
      declaredCtors.put(variant.name(), scheme);
    }
  }

  private void registerRecordAliasConstructor(Decl.TypeAlias ta, Map<String, Scheme> globals) {
    Map<String, Ty> params = new LinkedHashMap<>();
    for (String p : ta.params()) {
      params.put(p, fresh());
    }
    Type.Record rec = (Type.Record) ta.type();
    Ty recordTy = astToTy(ta.type(), reuse(params));
    Ty ctor = recordTy;
    List<Type.Record.Field> fields = rec.fields();
    for (int i = fields.size() - 1; i >= 0; i--) {
      ctor = new Ty.Arrow(astToTy(fields.get(i).type(), reuse(params)), ctor);
    }
    Scheme scheme = new Scheme(params.values().stream().map(t -> (Ty.Var) t).toList(), ctor);
    globals.put(ta.name(), scheme);
    declaredCtors.put(ta.name(), scheme);
  }

  /** A param map that reuses the same variable objects (so a scheme's vars stay shared). */
  private Map<String, Ty> reuse(Map<String, Ty> params) {
    return new HashMap<>(params);
  }

  /** A nullary surface type constructor, e.g. {@code con("Bool")} = the {@code Bool} type. */
  private static Type con(String name) {
    return new Type.Con(null, name, List.of());
  }

  /**
   * Inlines every alias reference in {@code t} using the current {@link #aliases} scope — so the
   * result is self-contained (no {@code Con} that names an alias). Used to pre-expand a module's
   * exported alias bodies before handing them to importers, so the alias expands identically there.
   * {@code expanding} guards against (illegal) self-referential aliases by leaving them opaque.
   */
  private Type expandAliasesInType(Type t, java.util.Set<String> expanding) {
    return switch (t) {
      case Type.Var v -> v;
      case Type.Unit u -> u;
      case Type.Arrow a ->
          new Type.Arrow(expandAliasesInType(a.from(), expanding), expandAliasesInType(a.to(), expanding));
      case Type.Tuple tu ->
          new Type.Tuple(tu.items().stream().map(x -> expandAliasesInType(x, expanding)).toList());
      case Type.Record r ->
          new Type.Record(
              r.base(),
              r.fields().stream()
                  .map(f -> new Type.Record.Field(f.name(), expandAliasesInType(f.type(), expanding)))
                  .toList());
      case Type.Con c -> {
        // Resolve by the reference's defining module (not the flat simple-name table), and key the
        // cycle guard by defining-module + name, so a qualified cross-module alias nested in another
        // alias's body (`B.Model`'s `ws : A.Model doc`) expands instead of being dropped opaque as a
        // false self-cycle when it shares a simple name with the enclosing alias.
        AliasDef a = resolveAlias(c.module(), c.name());
        String key = aliasKey(c.module(), c.name());
        if (a != null && a.params().size() == c.args().size() && !expanding.contains(key)) {
          Map<String, Type> sub = new HashMap<>();
          for (int i = 0; i < a.params().size() && i < c.args().size(); i++) {
            sub.put(a.params().get(i), expandAliasesInType(c.args().get(i), expanding));
          }
          expanding.add(key);
          Type expanded = expandAliasesInType(substTypeVars(a.body(), sub), expanding);
          expanding.remove(key);
          yield expanded;
        }
        // Not an alias here (or a partially-applied higher-kinded alias reference like `FieldCodec`
        // inside `Fields FieldCodec r`): pin a module-defined type/alias to its defining module so
        // importers can resolve it unambiguously.
        String module = c.module();
        if (module != null) {
          module = moduleAliases.getOrDefault(module, module);
        } else if (declaredUnions.containsKey(c.name())
            || localUnionNames.contains(c.name())
            || declaredAliases.containsKey(c.name())) {
          module = currentModule;
        }
        yield new Type.Con(
            module, c.name(), c.args().stream().map(x -> expandAliasesInType(x, expanding)).toList());
      }
    };
  }

  /** Substitutes alias type parameters (e.g. the {@code a} of {@code type alias Box a = …}) by name. */
  private Type substTypeVars(Type t, Map<String, Type> sub) {
    return switch (t) {
      case Type.Var v -> sub.getOrDefault(v.name(), v);
      case Type.Unit u -> u;
      case Type.Arrow a -> new Type.Arrow(substTypeVars(a.from(), sub), substTypeVars(a.to(), sub));
      case Type.Tuple tu -> new Type.Tuple(tu.items().stream().map(x -> substTypeVars(x, sub)).toList());
      case Type.Record r ->
          new Type.Record(
              r.base(),
              r.fields().stream()
                  .map(f -> new Type.Record.Field(f.name(), substTypeVars(f.type(), sub)))
                  .toList());
      case Type.Con c ->
          new Type.Con(c.module(), c.name(), c.args().stream().map(x -> substTypeVars(x, sub)).toList());
    };
  }

  /** Resolves a type-alias reference. A QUALIFIED reference ({@code Tickets.Model}) resolves against
   * its module's exposed aliases, so two pages' {@code Model} don't collapse to one (the flat
   * by-simple-name table can't tell {@code Login.Model} from {@code Tickets.Model}). Falls back to
   * the simple-name table for unqualified references and modules not in the project map. */
  private AliasDef resolveAlias(String module, String name) {
    if (module != null) {
      String real = moduleAliases.getOrDefault(module, module);
      Map<String, AliasDef> ofModule = moduleAliasesByModule.get(real);
      if (ofModule != null) {
        // A known project module: a QUALIFIED reference resolves ONLY against that module's aliases.
        // If the module defines no alias of this name it's a union/opaque type (e.g. `Validation.Rule`
        // is `type Rule`, not `type alias Rule`) — return null so it stays an opaque `Con`. Falling
        // back to the flat by-simple-name table here would wrongly resolve it to an unrelated module's
        // same-named alias that the importer brought into scope unqualified (e.g. `Style.Rule`'s
        // record), the type-namespace analogue of the constructor-collision bug.
        return ofModule.get(name);
      }
    }
    return aliases.get(name);
  }

  /** A cycle-guard key for an alias reference: the alias's DEFINING module (resolving an import alias)
   * and name. Keying by the defining module — not just the simple name — lets two genuinely different
   * aliases that share a simple name (e.g. {@code A.Model} nested inside {@code B.Model}) each expand,
   * while a self-referential alias (e.g. {@code type alias Io = Posix.Io}) still terminates. */
  private String aliasKey(String module, String name) {
    return (module == null ? "" : moduleAliases.getOrDefault(module, module)) + ":" + name;
  }

  /** Converts a surface {@link Type} to an inference {@link Ty}, expanding type aliases. */
  private Ty astToTy(Type type, Map<String, Ty> vars) {
    return switch (type) {
      case Type.Var v -> vars.computeIfAbsent(v.name(), n -> fresh());
      case Type.Unit ignored -> Ty.UNIT;
      case Type.Arrow a -> new Ty.Arrow(astToTy(a.from(), vars), astToTy(a.to(), vars));
      case Type.Tuple t -> {
        List<Type> items = t.items();
        List<Ty> out = new ArrayList<>(items.size());
        for (int i = 0, n = items.size(); i < n; i++) out.add(astToTy(items.get(i), vars));
        yield new Ty.Tuple(out);
      }
      case Type.Record r -> {
        Map<String, Ty> fields = new LinkedHashMap<>(r.fields().size() * 2);
        for (Type.Record.Field f : r.fields()) {
          fields.put(f.name(), astToTy(f.type(), vars));
        }
        Ty tail = r.base().map(b -> vars.computeIfAbsent(b, n -> fresh())).orElse(null);
        yield new Ty.Record(fields, tail);
      }
      case Type.Con c -> {
        if (extensions.generics()) {
          Ty computed = tryExpandComputedType(c, vars);
          if (computed != null) {
            yield computed;
          }
        }
        AliasDef alias = resolveAlias(c.module(), c.name());
        if (alias != null && alias.params().size() == c.args().size()) {
          String key = aliasKey(c.module(), c.name());
          if (expandingAliases.add(key)) {
            Map<String, Ty> sub = new HashMap<>(alias.params().size() * 2);
            for (int i = 0, n = alias.params().size(); i < n; i++) {
              sub.put(alias.params().get(i), astToTy(c.args().get(i), vars));
            }
            Ty expanded = astToTy(alias.body(), sub);
            expandingAliases.remove(key);
            yield expanded;
          }
        }
        List<Type> cargs = c.args();
        if (cargs.isEmpty()) {
          yield switch (c.name()) {
            case "Int" -> Ty.INT;
            case "Float" -> Ty.FLOAT;
            case "Bool" -> Ty.BOOL;
            case "String" -> Ty.STRING;
            case "Char" -> Ty.CHAR;
            default -> new Ty.Con(c.name());
          };
        }
        List<Ty> out = new ArrayList<>(cargs.size());
        for (int i = 0, n = cargs.size(); i < n; i++) out.add(astToTy(cargs.get(i), vars));
        yield new Ty.Con(c.name(), out);
      }
    };
  }

  private Ty fresh(Ty.Constraint c) {
    return new Ty.Var(level, c);
  }

  /**
   * Per-expression inferred types (deep-pruned), recorded during inference. Lets a backend that
   * needs type information — notably the type-directed WASM codegen for strings and records — look
   * up the type of any sub-expression after {@link #inferModule}/{@link #inferProject} has run.
   */
  public Map<Expr, Ty> nodeTypes() {
    Map<Expr, Ty> out = new IdentityHashMap<>();
    nodeTypes.forEach((e, t) -> out.put(e, Types.deepPrune(t)));
    return out;
  }

  public Ty infer(TypeEnv env, Expr expr) {
    try {
      Ty t = infer0(env, expr);
      if (recordNodeTypes) {
        nodeTypes.put(expr, t);
      }
      return t;
    } catch (ElmTypeError e) {
      // Attach the innermost expression's location (and a hint) the first time an error bubbles
      // through an expression that has one, so the report points at the actual offending code.
      throw e.at(expr.pos(), hintFor(e));
    }
  }

  private Ty infer0(TypeEnv env, Expr expr) {
    return switch (expr) {
      case Expr.IntLit lit -> {
        Ty t = fresh(Ty.Constraint.NUMBER);
        numericLiterals.put(lit, t);
        yield t;
      }
      case Expr.FloatLit ignored -> Ty.FLOAT;
      case Expr.StrLit ignored -> Ty.STRING;
      case Expr.CharLit ignored -> Ty.CHAR;
      case Expr.Unit ignored -> new Ty.Unit();
      case Expr.Shader ignored -> fresh();
      case Expr.Var v -> instantiate(resolve(env, v.module(), v.name()));
      case Expr.Ctor c -> instantiate(resolve(env, c.module(), c.name()));
      case Expr.OpFunc o -> {
        Scheme s = Signatures.operator(o.op());
        yield instantiate(s != null ? s : resolve(env, null, o.op()));
      }
      case Expr.ListLit l -> {
        Ty elem = fresh();
        for (int i = 0; i < l.items().size(); i++) {
          Ty itemTy = infer(env, l.items().get(i));
          try {
            Unify.unify(elem, itemTy);
          } catch (ElmTypeError ex) {
            // A heterogeneous list: keep the list context instead of a bare leaf mismatch.
            throw new ElmTypeError(
                "All elements of a list must have the same type, but element " + (i + 1)
                    + " is `" + Types.show(itemTy) + "` while the earlier element(s) are `"
                    + Types.show(elem) + "`.");
          }
        }
        yield Ty.list(elem);
      }
      case Expr.Tuple t -> new Ty.Tuple(t.items().stream().map(i -> infer(env, i)).toList());
      case Expr.Record r -> {
        Map<String, Ty> fields = new LinkedHashMap<>();
        for (Expr.Record.Field f : r.fields()) {
          fields.put(f.name(), infer(env, f.value()));
        }
        yield new Ty.Record(fields, null);
      }
      case Expr.RecordAccess a -> {
        Ty target = infer(env, a.target());
        Ty result = fresh();
        try {
          Unify.unify(target, new Ty.Record(Map.of(a.field(), result), fresh()));
        } catch (ElmTypeError ex) {
          Ty pruned = Types.prune(target);
          if (pruned instanceof Ty.Record rec && rec.tail() == null && !rec.fields().containsKey(a.field())) {
            String suggestion = pl.matsuo.elm.util.Suggest.closest(a.field(), rec.fields().keySet());
            throw new ElmTypeError(
                "This record has no field `" + a.field() + "`."
                    + (suggestion != null ? " Did you mean `" + suggestion + "`?" : "")
                    + " It has: " + String.join(", ", rec.fields().keySet()) + ".");
          }
          throw ex;
        }
        yield result;
      }
      case Expr.Accessor a -> {
        Ty result = fresh();
        yield new Ty.Arrow(new Ty.Record(Map.of(a.field(), result), fresh()), result);
      }
      case Expr.FieldLens fl -> {
        Ty val = fresh();
        Ty rec = new Ty.Record(Map.of(fl.field(), val), fresh());
        Map<String, Ty> lensFields = new LinkedHashMap<>();
        lensFields.put("name", Ty.STRING);
        lensFields.put("get", new Ty.Arrow(rec, val));
        lensFields.put("set", new Ty.Arrow(val, new Ty.Arrow(rec, rec)));
        yield new Ty.Record(lensFields, null);
      }
      case Expr.Derive d -> inferDerive(env, d);
      case Expr.RecordUpdate u -> {
        Ty base = instantiate(resolve(env, null, u.base()));
        Map<String, Ty> fields = new LinkedHashMap<>();
        for (Expr.Record.Field f : u.fields()) {
          fields.put(f.name(), infer(env, f.value()));
        }
        Unify.unify(base, new Ty.Record(fields, fresh()));
        yield base;
      }
      case Expr.App app -> {
        Ty fn = infer(env, app.fn());
        Ty arg = infer(env, app.arg());
        Ty result = fresh();
        try {
          Unify.unify(fn, new Ty.Arrow(arg, result));
        } catch (ElmTypeError ex) {
          // For a plain type mismatch, say which argument is wrong. (A richer message — e.g. a record
          // "did you mean?" — is kept as-is, and applying a non-function keeps the generic hint.)
          Ty pruned = Types.prune(fn);
          String raw = ex.rawMessage();
          boolean alreadySpecific =
              raw == null
                  || raw.startsWith("Record mismatch")
                  || raw.contains(" argument to ")
                  || raw.startsWith("The branches of this")
                  || raw.startsWith("All elements of a list")
                  || raw.startsWith("Infinite type");
          if (pruned instanceof Ty.Arrow fa && !alreadySpecific) {
            throw new ElmTypeError(
                "The " + ordinal(argumentIndex(app)) + " argument to " + calleeName(app)
                    + " is `" + Types.show(arg) + "` but " + calleeName(app) + " expects `"
                    + Types.show(fa.from()) + "`.");
          }
          throw ex;
        }
        yield result;
      }
      case Expr.BinOp b -> {
        // A built-in operator has a prelude signature; otherwise resolve a same-named value (a
        // user/package-defined infix function, e.g. `(+++) a b = …`).
        Scheme opScheme = Signatures.operator(b.op());
        Ty op = instantiate(opScheme != null ? opScheme : resolve(env, null, b.op()));
        Ty result = fresh();
        Unify.unify(op, new Ty.Arrow(infer(env, b.left()), new Ty.Arrow(infer(env, b.right()), result)));
        yield result;
      }
      case Expr.Negate n -> {
        Ty t = fresh(Ty.Constraint.NUMBER);
        Unify.unify(t, infer(env, n.operand()));
        yield t;
      }
      case Expr.If iff -> {
        Unify.unify(Ty.BOOL, infer(env, iff.cond()));
        Ty thenTy = infer(env, iff.thenBranch());
        Ty elseTy = infer(env, iff.elseBranch());
        try {
          Unify.unify(thenTy, elseTy);
        } catch (ElmTypeError ex) {
          throw new ElmTypeError(
              "The branches of this `if` must have the same type, but the `then` branch is `"
                  + Types.show(thenTy) + "` and the `else` branch is `" + Types.show(elseTy) + "`.");
        }
        yield thenTy;
      }
      case Expr.Lambda l -> inferLambda(env, l.params(), l.body());
      case Expr.Let let -> inferLet(env, let);
      case Expr.Case c -> inferCase(env, c);
    };
  }

  /** The 1-based position of {@code app}'s argument in its call spine ({@code f a b}: b is 2nd). */
  private static int argumentIndex(Expr.App app) {
    int index = 1;
    Expr head = app.fn();
    while (head instanceof Expr.App inner) {
      index++;
      head = inner.fn();
    }
    return index;
  }

  /** The called function, as "`name`" if it is a plain variable/constructor, else "this function". */
  private static String calleeName(Expr.App app) {
    Expr head = app.fn();
    while (head instanceof Expr.App inner) {
      head = inner.fn();
    }
    if (head instanceof Expr.Var v) {
      return "`" + (v.module() == null ? v.name() : v.module() + "." + v.name()) + "`";
    }
    if (head instanceof Expr.Ctor c) {
      return "`" + (c.module() == null ? c.name() : c.module() + "." + c.name()) + "`";
    }
    return "this function";
  }

  private static String ordinal(int n) {
    return switch (n) {
      case 1 -> "1st";
      case 2 -> "2nd";
      case 3 -> "3rd";
      default -> n + "th";
    };
  }

  private Ty inferLambda(TypeEnv env, List<Pattern> params, Expr body) {
    return inferLambda(env, params, body, null);
  }

  private Ty inferLambda(TypeEnv env, List<Pattern> params, Expr body, Ty expectedFnType) {
    Map<String, Ty> binds = new LinkedHashMap<>();
    List<Ty> paramTypes = new ArrayList<>();
    Ty curExpected = expectedFnType;
    for (Pattern p : params) {
      Ty pt = inferPattern(env, p, binds);
      if (curExpected != null && Types.prune(curExpected) instanceof Ty.Arrow arr) {
        Unify.unify(arr.from(), pt);
        curExpected = arr.to();
      } else {
        curExpected = null;
      }
      paramTypes.add(pt);
    }
    TypeEnv body_env = extendMono(env, binds);
    Ty result = infer(body_env, body);
    for (int i = paramTypes.size() - 1; i >= 0; i--) {
      result = new Ty.Arrow(paramTypes.get(i), result);
    }
    return result;
  }

  private Ty inferLet(TypeEnv env, Expr.Let let) {
    // Bind each definition monomorphically (for recursion), infer, then generalize.
    int outer = level;
    level++;
    record Binding(String name, Ty placeholder) {}
    List<Binding> bindings = new ArrayList<>();
    TypeEnv rec = env;
    // Let-local `type` / `type alias` declarations: register their constructors and alias
    // definitions (into the shared globals/alias registries) so the rest of the let can use them.
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Union u) {
        registerUnion(u, env.globals());
      } else if (d instanceof Decl.TypeAlias ta) {
        aliases.put(ta.name(), new AliasDef(ta.params(), ta.type()));
        if (ta.type() instanceof Type.Record) {
          registerRecordAliasConstructor(ta, env.globals());
        }
      }
    }
    Map<String, Ty> valuePlaceholders = new HashMap<>();
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v) {
        Ty ph = fresh();
        bindings.add(new Binding(v.name(), ph));
        valuePlaceholders.put(v.name(), ph);
        rec = rec.extend(v.name(), Scheme.mono(ph));
      }
    }
    for (Decl d : let.defs()) {
      switch (d) {
        case Decl.Value v -> {
          Ty rhs = v.params().isEmpty() ? infer(rec, v.body()) : inferLambda(rec, v.params(), v.body());
          Unify.unify(valuePlaceholders.get(v.name()), rhs);
        }
        case Decl.Destructure de -> {
          Map<String, Ty> binds = new LinkedHashMap<>();
          Ty pat = inferPattern(rec, de.pattern(), binds);
          Unify.unify(pat, infer(rec, de.body()));
          for (var e : binds.entrySet()) {
            rec = rec.extend(e.getKey(), Scheme.mono(e.getValue()));
            bindings.add(new Binding(e.getKey(), e.getValue()));
          }
        }
        case Decl.Union ignored -> {} // already registered above (type-level only)
        case Decl.TypeAlias ignored -> {} // already registered above (type-level only)
        default -> throw new ElmTypeError("Unsupported declaration in let");
      }
    }
    level = outer;
    TypeEnv body_env = env;
    for (Binding b : bindings) {
      body_env = body_env.extend(b.name(), Types.generalize(Types.prune(b.placeholder()), outer));
    }
    return infer(body_env, let.body());
  }

  private Ty inferCase(TypeEnv env, Expr.Case c) {
    Ty scrut = infer(env, c.scrutinee());
    Ty result = fresh();
    int index = 0;
    for (Expr.Case.Branch branch : c.branches()) {
      index++;
      Map<String, Ty> binds = new LinkedHashMap<>();
      Ty pat = inferPattern(env, branch.pattern(), binds);
      Unify.unify(pat, scrut);
      Ty bodyTy = infer(extendMono(env, binds), branch.body());
      try {
        Unify.unify(result, bodyTy);
      } catch (ElmTypeError ex) {
        throw new ElmTypeError(
            "The branches of this `case` must all have the same type, but branch " + index
                + " is `" + Types.show(bodyTy) + "` while earlier branches are `"
                + Types.show(result) + "`.");
      }
    }
    if (exhaustiveness == null) {
      exhaustiveness = new Exhaustiveness(unionCtors, ctorUnion, ctorArity);
    }
    exhaustiveness.check(c);
    return result;
  }

  // --- patterns ----------------------------------------------------------

  private Ty inferPattern(TypeEnv env, Pattern pattern, Map<String, Ty> binds) {
    return switch (pattern) {
      case Pattern.Wildcard ignored -> fresh();
      case Pattern.Var v -> {
        Ty t = fresh();
        binds.put(v.name(), t);
        yield t;
      }
      case Pattern.Unit ignored -> Ty.UNIT;
      case Pattern.IntLit ignored -> fresh(Ty.Constraint.NUMBER);
      case Pattern.StrLit ignored -> Ty.STRING;
      case Pattern.CharLit ignored -> Ty.CHAR;
      case Pattern.Tuple t -> new Ty.Tuple(t.items().stream().map(p -> inferPattern(env, p, binds)).toList());
      case Pattern.ListPat l -> {
        Ty elem = fresh();
        for (Pattern p : l.items()) {
          Unify.unify(elem, inferPattern(env, p, binds));
        }
        yield Ty.list(elem);
      }
      case Pattern.Cons cons -> {
        Ty elem = inferPattern(env, cons.head(), binds);
        Unify.unify(Ty.list(elem), inferPattern(env, cons.tail(), binds));
        yield Ty.list(elem);
      }
      case Pattern.RecordPat r -> {
        Map<String, Ty> fields = new LinkedHashMap<>();
        for (String field : r.fields()) {
          Ty t = fresh();
          fields.put(field, t);
          binds.put(field, t);
        }
        yield new Ty.Record(fields, fresh());
      }
      case Pattern.Alias a -> {
        Ty t = inferPattern(env, a.pattern(), binds);
        binds.put(a.name(), t);
        yield t;
      }
      case Pattern.Ctor c -> {
        Ty ctor = instantiate(resolve(env, c.module(), c.name()));
        Ty cur = ctor;
        for (Pattern arg : c.args()) {
          Ty argTy = inferPattern(env, arg, binds);
          Ty rest = fresh();
          Unify.unify(cur, new Ty.Arrow(argTy, rest));
          cur = rest;
        }
        yield cur;
      }
    };
  }

  /** A one-line hint for common mistakes, derived from the bare error message, or {@code null}. */
  private static String hintFor(ElmTypeError e) {
    String m = e.rawMessage();
    if (m == null) {
      return null;
    }
    if (m.startsWith("All elements of a list")) {
      return "A list holds values of a single type. To combine different shapes, wrap them in a custom"
          + " type, or use a tuple/record for a fixed-size collection.";
    }
    if (m.startsWith("The branches of this `if`") || m.startsWith("The branches of this `case`")) {
      return "Every branch must produce the same type, since the expression has one type no matter"
          + " which branch is taken.";
    }
    if (m.contains(" argument to ")) {
      return "Check the argument's type — and that the function's arguments are in the right order.";
    }
    boolean hasInt = m.contains("Int"), hasFloat = m.contains("Float"), hasStr = m.contains("String");
    if (hasStr && (m.contains("number") || hasInt || hasFloat)) {
      return "Elm does not coerce numbers and strings. Convert with String.fromInt / String.fromFloat"
          + " (or String.toInt / String.toFloat).";
    }
    if (hasInt && hasFloat) {
      return "Int and Float are distinct in Elm. Use toFloat to widen an Int, or round/floor/truncate"
          + " to narrow a Float.";
    }
    if (m.contains("'number'")) {
      return "A 'number' must be an Int or a Float (the operator + - * works on both, but / needs Float"
          + " and // needs Int).";
    }
    if (m.contains("'appendable'")) {
      return "++ joins appendables: two Strings or two Lists of the same element type.";
    }
    if (m.contains("'comparable'")) {
      return "Comparison and ordering need a comparable: Int, Float, Char, String, or a List/tuple of"
          + " those.";
    }
    if (m.startsWith("Infinite type")) {
      return "A value cannot contain itself. This often means a function is applied to one too few or"
          + " too many arguments.";
    }
    if (m.startsWith("Record mismatch")) {
      return "Two records must have the same set of fields. A `{ r | … }` annotation only requires the"
          + " fields it names; check for a missing, extra or misspelled field.";
    }
    if (m.startsWith("Type mismatch") && m.contains("->")) {
      return "If this is a function call, check the number of arguments — a function/non-function"
          + " mismatch usually means it was applied to too many (or too few) arguments.";
    }
    return null;
  }

  // --- helpers -----------------------------------------------------------

  private TypeEnv extendMono(TypeEnv env, Map<String, Ty> binds) {
    TypeEnv e = env;
    for (var entry : binds.entrySet()) {
      e = e.extend(entry.getKey(), Scheme.mono(entry.getValue()));
    }
    return e;
  }

  private Ty instantiate(Scheme scheme) {
    return Types.instantiate(scheme, level);
  }

  private Scheme resolve(TypeEnv env, String module, String name) {
    // A qualified reference (e.g. `D.map`) must resolve through its module first: otherwise an
    // unqualified name brought in by `import X exposing (..)` (say `map` from Html) would shadow
    // the qualified `Json.Decode.map`.
    if (module != null) {
      String real = moduleAliases.getOrDefault(module, module);
      Scheme s = env.globals().get(real + "." + name);
      // Fall back to the unqualified binding ONLY for a SELF-qualified reference (`MyModule.foo`
      // inside `MyModule`), whose prefixed global isn't registered until the module finishes. For a
      // reference to ANOTHER module, never fall back: a same-named local/global (e.g. a `let`-bound
      // `backend` while resolving a missing `Workspace.Browser.backend`) would be grabbed silently,
      // turning a missing import into a baffling "Infinite type" via self-application. Let it fall
      // through to the clear "Cannot find module" diagnostic below instead.
      if (s == null && real.equals(currentModule)) {
        s = env.lookup(name);
        if (s == null) {
          s = env.globals().get(name);
        }
      }
      if (s == null) {
        // Distinguish "the module isn't in scope" from "the module is loaded but has no such member".
        // When NOTHING is known under the module's prefix, the real problem is an unresolved import
        // (e.g. `make` on a single file without its siblings, or no `--project`), not a typo in the
        // member name — say so instead of the misleading "Unknown name: Sheet.rawAt".
        String prefix = real + ".";
        boolean moduleKnown =
            moduleCtorsByModule.containsKey(real)
                || moduleAliasesByModule.containsKey(real)
                || env.globals().keySet().stream().anyMatch(k -> k.startsWith(prefix));
        if (!moduleKnown) {
          throw new ElmTypeError(
              "Cannot find module `"
                  + real
                  + "` — its import is unresolved. Check the import, or load the full module set"
                  + " (pass --project, or list the sibling .elm files).");
        }
        throw new ElmTypeError(
            "Unknown name: " + module + "." + name + suggest(name, env));
      }
      return s;
    }
    Scheme s = env.lookup(name);
    if (s == null) {
      throw new ElmTypeError("Unknown name: " + name + suggest(name, env));
    }
    return s;
  }

  private Scheme operator(String op) {
    Scheme s = Signatures.operator(op);
    if (s == null) {
      throw new ElmTypeError("Unknown operator: " + op);
    }
    return s;
  }

  /** A "Did you mean …?" hint for an unknown {@code name}, drawn from the names in scope. */
  private static String suggest(String name, TypeEnv env) {
    return pl.matsuo.elm.util.Suggest.hint(name, env.candidateNames());
  }

  // --- Generics extension (--ext=generics) -------------------------------

  public Map<Expr.Derive, Expr> elaboratedDerives() {
    return elaboratedDerives;
  }

  public Map<String, SynthesizedMsgUnion> synthesizedUnionsFor(String module) {
    return synthesizedUnionsByModule.getOrDefault(module, Map.of());
  }

  public Map<String, Expr> instanceExprsFor(String module) {
    return instanceExprsByModule.getOrDefault(module, Map.of());
  }

  public String syntheticNameFor(String module, Decl.Instance inst) {
    Map<Decl.Instance, String> m = instanceNamesByModule.get(module);
    return m == null ? null : m.get(inst);
  }

  public Map<Type, Type> expandedTypesFor(String module) {
    return expandedTypesByModule.getOrDefault(module, Map.of());
  }

  private void registerInstance(Decl.Instance inst, Map<String, Decl.Value> syntheticValues) {
    ProtocolDef proto = resolveProtocol(inst.protocolModule(), inst.protocolName());
    String canonicalProto =
        proto != null
            ? proto.canonicalName()
            : (inst.protocolModule() != null
                ? moduleAliases.getOrDefault(inst.protocolModule(), inst.protocolModule())
                    + "."
                    + inst.protocolName()
                : (currentModule != null ? currentModule + "." : "") + inst.protocolName());

    if (!pl.matsuo.elm.interp.BundledLibs.isGenericStdlib(currentModule)
        && !"Tea.Component".equals(canonicalProto)) {
      throw new ElmTypeError(
          "Custom `instance` declarations are only allowed for `Tea.Component`. To customize `"
              + canonicalProto
              + "` for a specific type, pass it locally with `derive "
              + canonicalProto
              + " MyType using [ ... ]`.",
          inst.pos());
    }

    Type expandedTarget = expandAliasesInType(inst.targetType(), new java.util.HashSet<>());
    Map<String, Type> expandedAssoc = new LinkedHashMap<>();
    inst.assocTypes()
        .forEach((k, t) -> expandedAssoc.put(k, expandAliasesInType(t, new java.util.HashSet<>())));

    String synName = ProtocolRegistry.syntheticInstanceName(canonicalProto, expandedTarget);
    // Avoid collisions if two instances hash identically within the same module.
    if (syntheticValues.containsKey(synName)) {
      synName = synName + "_" + inst.pos().offset();
    }

    Expr body;
    if (inst.value().isPresent()) {
      body = inst.value().get();
    } else if (inst.members().containsKey("value") && inst.members().size() == 1) {
      // Parameterized container instance (e.g. `instance Tea.Component (Dict k child) where type Msg = ...; value = dictComponent`).
      body = inst.members().get("value");
    } else {
      List<Expr.Record.Field> fields = new ArrayList<>();
      inst.members().forEach((k, v) -> fields.add(new Expr.Record.Field(k, v)));
      body = new Expr.Record(fields, inst.pos());
    }

    InstanceDef def =
        new InstanceDef(
            currentModule,
            canonicalProto,
            expandedTarget,
            synName,
            inst.value(),
            expandedAssoc,
            inst.members(),
            inst.pos());

    // Prepend so local instances take precedence over imported ones.
    instances.computeIfAbsent(canonicalProto, ignored -> new ArrayList<>()).add(0, def);
    declaredInstances.computeIfAbsent(canonicalProto, ignored -> new ArrayList<>()).add(def);

    syntheticValues.put(
        synName, new Decl.Value(synName, List.of(), body, Optional.empty(), inst.pos()));
    if (currentModule != null) {
      instanceExprsByModule
          .computeIfAbsent(currentModule, ignored -> new LinkedHashMap<>())
          .put(synName, body);
      instanceNamesByModule
          .computeIfAbsent(currentModule, ignored -> new IdentityHashMap<>())
          .put(inst, synName);
    }
  }

  private ProtocolDef resolveProtocol(String module, String name) {
    if (module != null) {
      String real = moduleAliases.getOrDefault(module, module);
      ProtocolDef p = protocols.get(real + "." + name);
      if (p != null) {
        return p;
      }
      Map<String, ProtocolDef> modProtos = moduleProtocolsByModule.get(real);
      if (modProtos != null) {
        return modProtos.get(real + "." + name);
      }
      return null;
    }
    ProtocolDef p = protocols.get((currentModule != null ? currentModule + "." : "") + name);
    return p != null ? p : protocols.get(name);
  }

  private Ty inferDerive(TypeEnv env, Expr.Derive d) {
    ProtocolDef proto = resolveProtocol(d.protocolModule(), d.protocolName());
    if (proto == null) {
      String qname =
          d.protocolModule() == null ? d.protocolName() : d.protocolModule() + "." + d.protocolName();
      throw new ElmTypeError(
          "Unknown protocol `" + qname + "` in `derive`. Did you forget to import its module?",
          d.pos());
    }
    List<Deriver.UsingEntry> usings = new ArrayList<>();
    for (Expr u : d.usingExprs()) {
      usings.add(new Deriver.UsingEntry(u, infer(env, u)));
    }
    Map<String, Ty> typeVarScope = new HashMap<>(currentAnnotationVars);
    Ty targetTy = Types.deepPrune(astToTy(d.targetType(), typeVarScope));

    Deriver deriver =
        new Deriver(
            new Deriver.Context() {
              @Override
              public String currentModule() {
                return currentModule;
              }

              @Override
              public ProtocolDef resolveProtocol(String module, String name) {
                return Infer.this.resolveProtocol(module, name);
              }

              private final Map<String, List<InstanceDef>> instancesCache = new HashMap<>();

              @Override
              public List<InstanceDef> instancesOf(String canonicalProtocol) {
                return instancesCache.computeIfAbsent(
                    canonicalProtocol,
                    key -> {
                      List<InstanceDef> base = instances.getOrDefault(key, List.of());
                      int dot = key.lastIndexOf('.');
                      if (dot <= 0) {
                        return base;
                      }
                      String protoMod = key.substring(0, dot);
                      Map<String, List<InstanceDef>> modInsts = moduleInstancesByModule.get(protoMod);
                      if (modInsts == null) {
                        return base;
                      }
                      List<InstanceDef> defaults = modInsts.get(key);
                      if (defaults == null || defaults.isEmpty()) {
                        return base;
                      }
                      if (base.isEmpty()) {
                        return defaults;
                      }
                      List<InstanceDef> combined = new ArrayList<>(base.size() + defaults.size());
                      combined.addAll(base);
                      java.util.Set<InstanceDef> seen = new java.util.HashSet<>(base);
                      for (InstanceDef d : defaults) {
                        if (seen.add(d)) {
                          combined.add(d);
                        }
                      }
                      return combined;
                    });
              }

              @Override
              public Decl.Union lookupUnion(String unionName) {
                return unionDefs.get(unionName);
              }

              @Override
              public Ty instantiateType(Type astType, Map<String, Ty> typeVars) {
                return astToTy(astType, new HashMap<>(typeVars));
              }

              @Override
              public SynthesizedMsgUnion synthesizeTeaMsgUnion(Ty modelTy, Position pos) {
                return Infer.this.synthesizeTeaMsgUnion(modelTy, pos);
              }

              @Override
              public Expr ctorRef(String ctorName, Position pos) {
                String owner = ctorOwner.get(ctorName);
                if (owner != null && !owner.equals(currentModule)) {
                  // Only qualify if not already exposed unqualified.
                  if (currentGlobals == null || !currentGlobals.containsKey(ctorName)) {
                    return new Expr.Ctor(owner, ctorName, pos);
                  }
                }
                return new Expr.Ctor(null, ctorName, pos);
              }
            },
            usings,
            d.pos());

    Expr synthesized = deriver.derive(proto, targetTy);
    elaboratedDerives.put(d, synthesized);
    return infer(env, synthesized);
  }

  /** Handles type-level computed types under {@code --ext=generics}: {@code Fields}, {@code Tea.Msg},
   * {@code Tea.MsgOf}, and {@code Tea.SlotsOf}. Returns {@code null} for ordinary types. */
  private Ty tryExpandComputedType(Type.Con c, Map<String, Ty> vars) {
    String realMod = c.module() == null ? null : moduleAliases.getOrDefault(c.module(), c.module());
    // 1) Fields f r  ->  { k1 : f r T1, k2 : f r T2, ... }
    if ((realMod == null || realMod.equals("Field")) && c.name().equals("Fields") && c.args().size() == 2) {
      Ty recTy = Types.prune(astToTy(c.args().get(1), vars));
      if (recTy instanceof Ty.Record rec && rec.tail() == null) {
        Map<String, Ty> mapped = new LinkedHashMap<>();
        for (var e : rec.fields().entrySet()) {
          mapped.put(e.getKey(), applyTypeFunc2(c.args().get(0), recTy, e.getValue(), vars));
        }
        Ty result = new Ty.Record(mapped, null);
        recordExpandedType(c, result);
        return result;
      }
      return null;
    }

    // 2) Tea.Msg m  ->  associated `Msg` type of `Tea.Component m`
    if (isTeaCon(realMod, c.name(), "Msg") && c.args().size() == 1) {
      Ty mTy = Types.prune(astToTy(c.args().get(0), vars));
      Ty resolved = resolveTeaMsgType(mTy);
      if (resolved != null) {
        recordExpandedType(c, resolved);
        return resolved;
      }
      return null;
    }

    // 3) Tea.MsgOf model  ->  synthesized union of all Tea.Component slots in `model`
    if (isTeaCon(realMod, c.name(), "MsgOf") && c.args().size() == 1) {
      Ty mTy = Types.prune(astToTy(c.args().get(0), vars));
      if (mTy instanceof Ty.Record || mTy instanceof Ty.Con) {
        SynthesizedMsgUnion synth = synthesizeTeaMsgUnion(mTy, new Position(1, 1, 0));
        Ty result = new Ty.Con(synth.unionName(), List.of());
        recordExpandedType(c, result);
        return result;
      }
      return null;
    }

    // 4) Tea.SlotsOf model parentMsg routeMsg -> { slotField : Tea.Slot model parentMsg child childMsg routeMsg, ... }
    if (isTeaCon(realMod, c.name(), "SlotsOf") && c.args().size() == 3) {
      Ty modelTy = Types.prune(astToTy(c.args().get(0), vars));
      Ty parentMsgTy = Types.prune(astToTy(c.args().get(1), vars));
      Ty routeMsgTy = Types.prune(astToTy(c.args().get(2), vars));
      if ((modelTy instanceof Ty.Record r && r.tail() == null) || modelTy instanceof Ty.Con) {
        SynthesizedMsgUnion synth = synthesizeTeaMsgUnion(modelTy, new Position(1, 1, 0));
        AliasDef slotAlias = resolveAlias("Tea", synth.isUnionModel() ? "UnionSlot" : "Slot");
        if (slotAlias == null) {
          slotAlias = resolveAlias(null, synth.isUnionModel() ? "UnionSlot" : "Slot");
        }
        Map<String, Ty> fields = new LinkedHashMap<>();
        for (SynthesizedMsgUnion.SlotMapping sm : synth.slots()) {
          String fname =
              synth.isUnionModel()
                  ? (sm.keyName().isEmpty()
                      ? sm.keyName()
                      : Character.toLowerCase(sm.keyName().charAt(0)) + sm.keyName().substring(1))
                  : sm.keyName();
          Ty slotTy;
          if (slotAlias != null && slotAlias.params().size() == 5) {
            Map<String, Ty> sub = new HashMap<>();
            sub.put(slotAlias.params().get(0), modelTy);
            sub.put(slotAlias.params().get(1), parentMsgTy);
            sub.put(slotAlias.params().get(2), sm.childModelTy());
            sub.put(slotAlias.params().get(3), sm.childMsgTy());
            sub.put(slotAlias.params().get(4), routeMsgTy);
            slotTy = astToTy(slotAlias.body(), sub);
          } else {
            slotTy =
                new Ty.Con(
                    synth.isUnionModel() ? "UnionSlot" : "Slot",
                    List.of(modelTy, parentMsgTy, sm.childModelTy(), sm.childMsgTy(), routeMsgTy));
          }
          fields.put(fname, slotTy);
        }
        Ty result = new Ty.Record(fields, null);
        recordExpandedType(c, result);
        return result;
      }
      return null;
    }

    return null;
  }

  private boolean isTeaCon(String realMod, String name, String expected) {
    if (!name.equals(expected)) {
      return false;
    }
    return "Tea".equals(realMod) || "Tea".equals(currentModule) || realMod == null;
  }

  private void recordExpandedType(Type surface, Ty resolved) {
    if (currentModule != null) {
      expandedTypesByModule
          .computeIfAbsent(currentModule, ignored -> new IdentityHashMap<>())
          .put(surface, ProtocolRegistry.tyToAst(resolved));
    }
  }

  private Ty applyTypeFunc2(Type fType, Ty arg1, Ty arg2, Map<String, Ty> vars) {
    if (fType instanceof Type.Con fc) {
      AliasDef alias = resolveAlias(fc.module(), fc.name());
      if (alias != null && alias.params().size() == fc.args().size() + 2) {
        Map<String, Ty> sub = new HashMap<>();
        int n = fc.args().size();
        for (int i = 0; i < n; i++) {
          sub.put(alias.params().get(i), astToTy(fc.args().get(i), vars));
        }
        sub.put(alias.params().get(n), arg1);
        sub.put(alias.params().get(n + 1), arg2);
        return astToTy(alias.body(), sub);
      }
      List<Ty> args = new ArrayList<>();
      for (Type a : fc.args()) {
        args.add(astToTy(a, vars));
      }
      args.add(arg1);
      args.add(arg2);
      return new Ty.Con(fc.name(), args);
    }
    throw new ElmTypeError("First argument to `Fields` must be a type constructor or alias.");
  }

  private Ty resolveTeaMsgFromMatch(InstanceMatch match) {
    Type assocMsg = match.instance().assocTypes().get("Msg");
    if (assocMsg == null) {
      return null;
    }
    return Types.deepPrune(astToTy(assocMsg, new HashMap<>(match.typeVarBindings())));
  }

  private Ty resolveTeaMsgType(Ty modelTy0) {
    Ty modelTy = Types.deepPrune(modelTy0);
    List<InstanceDef> compInsts = instances.getOrDefault("Tea.Component", List.of());
    Optional<InstanceMatch> match = ProtocolRegistry.findComponentInstance(compInsts, modelTy);
    return match.isEmpty() ? null : resolveTeaMsgFromMatch(match.get());
  }

  private SynthesizedMsgUnion synthesizeTeaMsgUnion(Ty modelTy0, Position pos) {
    Ty modelTy = Types.deepPrune(modelTy0);
    String key = ProtocolRegistry.tyKey(modelTy);
    String modKey = currentModule != null ? currentModule : "Main";
    Map<String, SynthesizedMsgUnion> modSynths =
        synthesizedUnionsByModule.computeIfAbsent(modKey, ignored -> new LinkedHashMap<>());
    SynthesizedMsgUnion existing = modSynths.get(key);
    if (existing != null) {
      return existing;
    }

    String shortHash = Integer.toHexString(key.hashCode() & 0xFFFF);
    String unionName = "TeaMsg_" + shortHash;
    List<InstanceDef> compInsts = instances.getOrDefault("Tea.Component", List.of());
    List<SynthesizedMsgUnion.SlotMapping> slots = new ArrayList<>();
    List<Decl.Union.Variant> variants = new ArrayList<>();
    boolean isUnionModel = false;

    if (modelTy instanceof Ty.Record rec && rec.tail() == null) {
      for (var entry : rec.fields().entrySet()) {
        String fname = entry.getKey();
        Ty fty = Types.deepPrune(entry.getValue());
        Optional<InstanceMatch> match = ProtocolRegistry.findComponentInstance(compInsts, fty);
        if (match.isEmpty()) {
          continue; // sparse matching: skip plain parent fields like `title : String`
        }
        Ty childMsgTy = resolveTeaMsgFromMatch(match.get());
        if (childMsgTy == null) {
          throw new ElmTypeError(
              "`Tea.Component` instance for field `" + fname + " : " + Types.show(fty)
                  + "` does not declare `type Msg = ...`.",
              pos);
        }
        String ctorName = unionName + "_" + fname;
        slots.add(new SynthesizedMsgUnion.SlotMapping(fname, ctorName, fty, childMsgTy, match.get()));
        variants.add(new Decl.Union.Variant(ctorName, List.of(ProtocolRegistry.tyToAst(childMsgTy))));
      }
    } else if (modelTy instanceof Ty.Con con) {
      Decl.Union u = unionDefs.get(con.name());
      if (u == null) {
        throw new ElmTypeError(
            "`Tea.MsgOf` requires a closed record or custom type, got `" + Types.show(modelTy) + "`.",
            pos);
      }
      isUnionModel = true;
      Map<String, Ty> typeArgs = new HashMap<>();
      for (int i = 0; i < u.params().size() && i < con.args().size(); i++) {
        typeArgs.put(u.params().get(i), con.args().get(i));
      }
      for (Decl.Union.Variant v : u.variants()) {
        if (v.args().size() != 1) {
          continue;
        }
        Ty payloadTy = Types.deepPrune(astToTy(v.args().get(0), new HashMap<>(typeArgs)));
        Optional<InstanceMatch> match = ProtocolRegistry.findComponentInstance(compInsts, payloadTy);
        if (match.isEmpty()) {
          continue;
        }
        Ty childMsgTy = resolveTeaMsgFromMatch(match.get());
        if (childMsgTy == null) {
          continue;
        }
        String ctorName = unionName + "_" + v.name();
        slots.add(
            new SynthesizedMsgUnion.SlotMapping(v.name(), ctorName, payloadTy, childMsgTy, match.get()));
        variants.add(new Decl.Union.Variant(ctorName, List.of(ProtocolRegistry.tyToAst(childMsgTy))));
      }
    } else {
      throw new ElmTypeError(
          "`Tea.MsgOf` requires a closed record or custom type, got `" + Types.show(modelTy) + "`.",
          pos);
    }

    if (variants.isEmpty()) {
      variants.add(new Decl.Union.Variant(unionName + "_None", List.of()));
    }
    Decl.Union decl = new Decl.Union(unionName, List.of(), variants, pos);
    SynthesizedMsgUnion synth = new SynthesizedMsgUnion(unionName, decl, slots, isUnionModel);
    modSynths.put(key, synth);

    // Register the synthesized union & constructors into Infer's active scope immediately so
    // `Tea.Router` elaboration and `case` exhaustiveness checking both see it!
    if (currentGlobals != null) {
      registerUnion(decl, currentGlobals);
    }
    return synth;
  }
}
