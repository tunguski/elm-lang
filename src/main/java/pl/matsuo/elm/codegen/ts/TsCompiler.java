package pl.matsuo.elm.codegen.ts;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.interp.Prelude;
import pl.matsuo.elm.opt.ConstantFold;

/**
 * Compiles an Elm {@link Module} to a TypeScript module.
 *
 * <p>Framework-neutral by construction: nothing here knows about React, Mithril or Angular. A view
 * is an ordinary expression that calls ordinary functions, and which implementation of those
 * functions the project links against is the {@link FrameworkTarget}'s business.
 *
 * <p>The runtime value model is the JavaScript backend's, unchanged — nil/cons lists, {@code
 * {$:'#',vs}} tuples, {@code {$:ctor,_:[args]}} custom types, curried arrow functions — so the two
 * backends are differential-testable against each other and against the interpreter. It happens to
 * type well: a custom type becomes a discriminated union whose payload is a <em>tuple</em> type, so
 * {@code switch (v.$)} narrows and {@code v._[0]} is checked rather than cast.
 */
public final class TsCompiler implements TsTypes.Resolver {

  /** What a module offers its siblings, so an unqualified reference can be resolved to its owner. */
  public record ModuleInfo(
      String name,
      Set<String> values,
      Set<String> types,
      Map<String, List<String>> recordAliases,
      Map<String, Integer> ctorArity) {}

  /**
   * Words an Elm name cannot keep, because JavaScript reserves them.
   *
   * <p>Only genuine reserved words, plus the ones reserved in strict mode — which a module always
   * is. Notably <em>not</em> TypeScript's type keywords: {@code string}, {@code object}, {@code
   * any} and friends are ordinary identifiers, so {@code Json.Decode.string} stays {@code string}.
   * Renaming those would have silently pointed every reference at an export that does not exist.
   */
  private static final Set<String> RESERVED =
      Set.of(
          "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default",
          "delete", "do", "else", "enum", "export", "extends", "false", "finally", "for", "function",
          "if", "implements", "import", "in", "instanceof", "interface", "let", "new", "null",
          "package", "private", "protected", "public", "return", "static", "super", "switch", "this",
          "throw", "true", "try", "typeof", "var", "void", "while", "with", "yield",
          // Not reserved words, but a module is strict mode and cannot bind either name.
          "eval", "arguments");

  private static final Map<String, String> DEFAULT_UNQUALIFIED = Prelude.defaultUnqualified();

  private final Module module;
  private final Map<String, ModuleInfo> project;

  /** Import alias to the module it stands for, e.g. {@code D} to {@code Json.Decode}. */
  private final Map<String, String> aliasToModule = new HashMap<>();

  /** A name exposed by an import, to the module that exposes it. */
  private final Map<String, String> unqualifiedValues = new HashMap<>();

  private final Map<String, String> unqualifiedTypes = new HashMap<>();

  private final Map<String, Integer> ctorArity;
  private final Map<String, List<String>> recordAliases = new HashMap<>();
  private final Set<String> topLevelValues = new HashSet<>();
  private final Set<String> topLevelTypes = new HashSet<>();

  /** Elm modules this file ends up referencing — the import list is derived from it. */
  private final Set<String> usedModules = new LinkedHashSet<>();

  /** Runtime modules whose name the program also uses, imported under a separate namespace. */
  private final Set<String> runtimeOnlyModules = new LinkedHashSet<>();

  /** The runtime module holding the value model. Not an Elm module a program can declare. */
  static final String KERNEL = "Kernel";

  private final Deque<Set<String>> localFrames = new ArrayDeque<>();
  private final TsTypes types;
  private int counter;

  private TsCompiler(Module module, Map<String, ModuleInfo> project) {
    this.module = module;
    this.project = project;
    this.ctorArity = Prelude.defaultCtorArity();
    this.types = new TsTypes(this);

    for (Decl d : module.decls()) {
      switch (d) {
        case Decl.Union u -> {
          topLevelTypes.add(u.name());
          for (Decl.Union.Variant v : u.variants()) {
            ctorArity.put(v.name(), v.args().size());
          }
        }
        case Decl.TypeAlias ta -> {
          topLevelTypes.add(ta.name());
          if (ta.type() instanceof Type.Record rec && rec.base().isEmpty()) {
            recordAliases.put(ta.name(), rec.fields().stream().map(Type.Record.Field::name).toList());
          }
        }
        case Decl.Value v -> topLevelValues.add(v.name());
        case Decl.Port p -> topLevelValues.add(p.name());
        default -> {}
      }
    }

    // Only the modules this one IMPORTS contribute constructor arities and record-alias field
    // lists. Merging every module in the bundle instead would let a constructor name reused in two
    // modules resolve to whichever the map happened to iterate first — the same nondeterministic
    // miscompile the JS backend documents. Own declarations, registered above, always win.
    for (Module.Import imp : module.imports()) {
      imp.alias().ifPresent(a -> aliasToModule.put(a, imp.module()));
      ModuleInfo mi = project.get(imp.module());
      if (mi == null) {
        importRuntimeModule(imp);
        continue;
      }
      mi.recordAliases().forEach(recordAliases::putIfAbsent);
      mi.ctorArity().forEach(ctorArity::putIfAbsent);
      if (imp.exposing().open()) {
        mi.values().forEach(n -> unqualifiedValues.putIfAbsent(n, imp.module()));
        mi.types().forEach(n -> unqualifiedTypes.putIfAbsent(n, imp.module()));
        mi.ctorArity().keySet().forEach(n -> unqualifiedValues.putIfAbsent(n, imp.module()));
        mi.recordAliases().keySet().forEach(n -> unqualifiedValues.putIfAbsent(n, imp.module()));
      } else {
        for (String n : imp.exposing().names()) {
          if (mi.types().contains(n)) {
            unqualifiedTypes.putIfAbsent(n, imp.module());
            // `exposing (Type(..))` is flattened to the type name by the parser, so expose its
            // constructors too — they are what the source actually references.
            mi.ctorArity().keySet().forEach(c -> unqualifiedValues.putIfAbsent(c, imp.module()));
            if (mi.recordAliases().containsKey(n)) {
              unqualifiedValues.putIfAbsent(n, imp.module());
            }
          } else {
            unqualifiedValues.putIfAbsent(n, imp.module());
          }
        }
      }
    }
  }

  /**
   * Registers the names an import of a <em>runtime</em> module brings into scope — {@code import
   * Html exposing (Html, div, text)} and the like.
   *
   * <p>The list of what each runtime module offers is the type checker's own global table, so the
   * compiler resolves exactly the names the program was checked against; nothing is guessed. An
   * uppercase name is registered as a type and as a value, because the parser flattens {@code
   * Type(..)} to the bare type name and the source may use either.
   */
  private void importRuntimeModule(Module.Import imp) {
    String prefix = imp.module() + ".";
    if (imp.exposing().open()) {
      for (String canonical : pl.matsuo.elm.types.Signatures.globals().keySet()) {
        if (canonical.startsWith(prefix) && canonical.indexOf('.', prefix.length()) < 0) {
          register(canonical.substring(prefix.length()), imp.module());
        }
      }
    } else {
      for (String n : imp.exposing().names()) {
        register(n, imp.module());
      }
    }
  }

  private void register(String name, String owner) {
    if (!name.isEmpty() && Character.isUpperCase(name.charAt(0))) {
      unqualifiedTypes.putIfAbsent(name, owner);
    }
    unqualifiedValues.putIfAbsent(name, owner);
  }

  // ------------------------------------------------------------------ entry

  /** Builds the cross-module table {@link #compile} resolves unqualified references against. */
  public static Map<String, ModuleInfo> scan(List<Module> modules) {
    Map<String, ModuleInfo> out = new LinkedHashMap<>();
    for (Module m : modules) {
      Set<String> values = new LinkedHashSet<>();
      Set<String> typeNames = new LinkedHashSet<>();
      Map<String, List<String>> aliases = new LinkedHashMap<>();
      Map<String, Integer> ctors = new LinkedHashMap<>();
      for (Decl d : m.decls()) {
        switch (d) {
          case Decl.Value v -> values.add(v.name());
          case Decl.Port p -> values.add(p.name());
          case Decl.Union u -> {
            typeNames.add(u.name());
            u.variants().forEach(v -> ctors.put(v.name(), v.args().size()));
          }
          case Decl.TypeAlias ta -> {
            typeNames.add(ta.name());
            if (ta.type() instanceof Type.Record rec && rec.base().isEmpty()) {
              aliases.put(ta.name(), rec.fields().stream().map(Type.Record.Field::name).toList());
            }
          }
          default -> {}
        }
      }
      out.put(m.name(), new ModuleInfo(m.name(), values, typeNames, aliases, ctors));
    }
    return out;
  }

  /** Compiles one module against the table {@link #scan} produced. */
  public static TsAst.File compile(Module module, Map<String, ModuleInfo> project) {
    TsCompiler c = new TsCompiler(module, project);
    return c.run();
  }

  private TsAst.File run() {
    List<TsAst.Decl> decls = new ArrayList<>();
    for (Decl d : module.decls()) {
      switch (d) {
        case Decl.Union u -> decls.addAll(union(u));
        case Decl.TypeAlias ta -> decls.addAll(typeAlias(ta));
        case Decl.Port p -> decls.add(port(p));
        default -> {}
      }
    }
    for (Decl d : orderTopLevel(ConstantFold.foldDecls(module.decls()))) {
      if (d instanceof Decl.Value v) {
        decls.add(value(v, true));
      }
    }

    List<TsAst.Import> imports = new ArrayList<>();
    for (String m : usedModules) {
      imports.add(TsAst.Import.namespace(modulePath(m), namespaceOf(m)));
    }
    for (String m : runtimeOnlyModules) {
      imports.add(TsAst.Import.namespace(runtimePath(m), "$elm_" + m.replace('.', '_')));
    }
    return new TsAst.File(module.name().replace('.', '/'), imports, decls);
  }

  // ----------------------------------------------------------- declarations

  /**
   * A custom type becomes a discriminated union, plus one exported constructor per variant.
   *
   * <p>Compiled code builds constructor values inline and never calls these, but they are the
   * module's public API: without them, TypeScript written alongside the generated app — a React
   * component of your own, a test, the host page — would have no way to make a {@code Msg} except
   * by hand-writing the runtime representation.
   */
  private List<TsAst.Decl> union(Decl.Union u) {
    List<TsType> members = new ArrayList<>();
    for (Decl.Union.Variant v : u.variants()) {
      List<TsType> payload = v.args().stream().map(types::convert).toList();
      members.add(
          new TsType.Obj(
              List.of(
                  new TsType.Obj.Field("$", new TsType.StrLit(v.name())),
                  new TsType.Obj.Field("_", new TsType.Tuple(payload)))));
    }
    List<String> params = u.params().stream().map(TsTypes::typeVar).toList();
    List<TsAst.Decl> out = new ArrayList<>();
    out.add(new TsAst.Decl.TypeAlias(true, tsName(u.name()), params, new TsType.Union(members)));

    TsType self =
        new TsType.Ref(tsName(u.name()), params.stream().map(p -> (TsType) new TsType.Var(p)).toList());
    for (Decl.Union.Variant v : u.variants()) {
      out.add(constructor(v, self, params));
    }
    return out;
  }

  /** One variant's constructor: a constant when nullary, a curried function otherwise. */
  private TsAst.Decl constructor(Decl.Union.Variant v, TsType self, List<String> typeParams) {
    List<TsType> argTypes = v.args().stream().map(types::convert).toList();
    if (argTypes.isEmpty()) {
      return new TsAst.Decl.Const(
          true, tsName(v.name()), monomorphise(self), kernel("c0", TsAst.str(v.name())));
    }
    List<TsAst.Expr> built = new ArrayList<>();
    built.add(TsAst.str(v.name()));
    for (int i = 0; i < argTypes.size(); i++) {
      built.add(TsAst.id("$a" + i));
    }
    TsAst.Expr body = kernel("c" + argTypes.size(), built);
    for (int i = argTypes.size() - 1; i >= 1; i--) {
      body = new TsAst.Expr.Arrow(List.of(new TsAst.Param("$a" + i)), body);
    }
    return new TsAst.Decl.Fn(
        true,
        tsName(v.name()),
        typeParams,
        List.of(new TsAst.Param("$a0", argTypes.get(0))),
        TsType.curried(argTypes.subList(1, argTypes.size()), self),
        List.of(new TsAst.Stmt.Return(body)));
  }

  /**
   * A type alias becomes a TS alias. A <em>record</em> alias is also a constructor in Elm, so a
   * curried builder function is emitted under the same name — TypeScript lets a type and a value
   * share one name, which is exactly the shape Elm has.
   */
  private List<TsAst.Decl> typeAlias(Decl.TypeAlias ta) {
    List<String> params = ta.params().stream().map(TsTypes::typeVar).toList();
    List<TsAst.Decl> out = new ArrayList<>();
    out.add(new TsAst.Decl.TypeAlias(true, tsName(ta.name()), params, types.convert(ta.type())));

    List<String> fields = recordAliases.get(ta.name());
    if (fields != null && !fields.isEmpty() && topLevelTypes.contains(ta.name())) {
      Type.Record rec = (Type.Record) ta.type();
      TsType self = new TsType.Ref(tsName(ta.name()), params.stream().map(p -> (TsType) new TsType.Var(p)).toList());
      // fieldName -> ($f0) => ($f1) => ({ a: $f0, b: $f1 })
      List<TsAst.Expr.Obj.Entry> entries = new ArrayList<>();
      for (int i = 0; i < fields.size(); i++) {
        entries.add(new TsAst.Expr.Obj.Entry.Prop(fields.get(i), TsAst.id("$f" + i)));
      }
      TsAst.Expr body = new TsAst.Expr.Obj(entries);
      for (int i = fields.size() - 1; i >= 1; i--) {
        body = new TsAst.Expr.Arrow(List.of(new TsAst.Param("$f" + i)), body);
      }
      TsType ret = TsType.curried(rec.fields().stream().skip(1).map(f -> types.convert(f.type())).toList(), self);
      out.add(
          new TsAst.Decl.Fn(
              true,
              tsName(ta.name()),
              params,
              List.of(new TsAst.Param("$f0", types.convert(rec.fields().get(0).type()))),
              ret,
              List.of(new TsAst.Stmt.Return(body))));
    }
    return out;
  }

  /**
   * A port becomes a runtime-registered channel. Direction is read off the annotation: a port whose
   * result is a {@code Cmd} sends out of Elm, one whose result is a {@code Sub} receives into it.
   */
  private TsAst.Decl port(Decl.Port p) {
    Type result = TsTypes.result(p.type());
    boolean outgoing = !(result instanceof Type.Con c && c.name().equals("Sub"));
    TsAst.Expr init = kernel(outgoing ? "outgoingPort" : "incomingPort", TsAst.str(p.name()));
    // A port is a const, and a const cannot declare type variables, so the message type it is
    // polymorphic over is erased exactly as it is for any other value declaration.
    return new TsAst.Decl.Const(
        true, tsName(p.name()), monomorphise(types.convert(p.type())), init);
  }

  /** A top-level or {@code let} value/function definition. */
  private TsAst.Decl value(Decl.Value v, boolean exported) {
    Optional<Type> ann = v.annotation();
    if (v.params().isEmpty()) {
      TsType t = ann.map(types::convert).map(TsCompiler::monomorphise).orElse(null);
      return new TsAst.Decl.Const(exported, tsName(v.name()), t, assertDeclared(annotateBody(compile(v.body()), t, List.of()), t, List.of()));
    }

    List<Type> paramTypes = ann.map(TsTypes::params).orElse(List.of());
    // Which type variables each curried level binds, and the return type built around them.
    Curried curried = curry(ann, paramTypes, v.params().size());
    List<String> typeParams = curried.levelVars().isEmpty() ? List.of() : curried.levelVars().get(0);

    // The first Elm parameter lands on the function declaration; the rest stay curried arrows, so
    // `f a b` is still `f(a)(b)` and a partial application is still just a value.
    //
    // A destructuring parameter binds its names *inside the arrow that introduces it*. Hoisting
    // every such binding into the outermost body instead would put `const (a, b) = $p1` where
    // `$p1` is not yet in scope — code that compiles here and then fails to resolve in TypeScript.
    List<String> binderNames = new ArrayList<>();
    List<List<TsAst.Stmt>> destructuring = new ArrayList<>();
    Set<String> bound = new HashSet<>();
    for (int i = 0; i < v.params().size(); i++) {
      Pattern p = v.params().get(i);
      List<TsAst.Stmt> binds = new ArrayList<>();
      if (p instanceof Pattern.Var pv) {
        binderNames.add(tsName(pv.name()));
        bound.add(pv.name());
      } else {
        String tmp = "$p" + i;
        binderNames.add(tmp);
        bindPattern(p, TsAst.id(tmp), binds, bound);
      }
      destructuring.add(binds);
    }

    localFrames.push(bound);
    boolean canTco =
        v.params().stream().allMatch(p -> p instanceof Pattern.Var)
            && isSelfTailRecursive(v.name(), v.params().size(), v.body())
            && !containsClosureOrLocalShadow(v.body(), bound);
    List<TsAst.Stmt> innermostStmts = null;
    TsAst.Expr body = null;
    if (canTco) {
      List<TsAst.Stmt> loopBody = new ArrayList<>();
      emitTailStmts(v.body(), v.name(), binderNames, curried.resultType(), typeParams, loopBody);
      innermostStmts = List.of(new TsAst.Stmt.While(new TsAst.Expr.Bool(true), loopBody));
    } else {
      body =
          assertDeclared(
              annotateBody(compile(v.body()), curried.resultType(), typeParams),
              curried.resultType(),
              typeParams);
      if (body instanceof TsAst.Expr.Iife iife && !redeclaresAny(iife.body(), bound)) {
        innermostStmts = iife.body();
        body = null;
      }
    }
    localFrames.pop();

    // Every curried parameter carries a type, not just the first. Left bare, an inner arrow of an
    // un-annotated `let`-bound function has nothing to infer from and trips `noImplicitAny`.
    for (int i = v.params().size() - 1; i >= 1; i--) {
      // With an annotation the declared return type already says what every inner parameter is, so
      // the arrow is contextually typed. Annotating it again would also name a type variable the
      // inner level binds, which is not in scope at the point the annotation would be written.
      TsType pt = ann.isPresent() ? null : TsType.ANY;
      List<TsAst.Param> ps = List.of(new TsAst.Param(binderNames.get(i), pt));
      if (innermostStmts != null) {
        List<TsAst.Stmt> inner = new ArrayList<>(destructuring.get(i));
        inner.addAll(innermostStmts);
        body = new TsAst.Expr.ArrowBlock(ps, inner, null);
        innermostStmts = null;
      } else if (destructuring.get(i).isEmpty()) {
        body = new TsAst.Expr.Arrow(ps, body);
      } else {
        List<TsAst.Stmt> inner = new ArrayList<>(destructuring.get(i));
        inner.add(new TsAst.Stmt.Return(body));
        body = new TsAst.Expr.ArrowBlock(ps, inner, null);
      }
    }
    List<TsAst.Stmt> stmts = new ArrayList<>(destructuring.get(0));
    if (innermostStmts != null) {
      stmts.addAll(innermostStmts);
    } else {
      stmts.add(new TsAst.Stmt.Return(body));
    }

    return new TsAst.Decl.Fn(
        exported,
        tsName(v.name()),
        typeParams,
        List.of(new TsAst.Param(binderNames.get(0), curried.firstParam())),
        curried.returnType(),
        stmts);
  }

  /** True if any direct statement in {@code stmts} declares a `const`/`let` colliding with {@code bound}. */
  private static boolean redeclaresAny(List<TsAst.Stmt> stmts, Set<String> bound) {
    for (TsAst.Stmt s : stmts) {
      if (s instanceof TsAst.Stmt.Const c && bound.contains(c.name())) return true;
      if (s instanceof TsAst.Stmt.Let l && bound.contains(l.name())) return true;
    }
    return false;
  }

  /** True if {@code body} contains a lambda or nested binding shadowing any loop parameter. */
  private static boolean containsClosureOrLocalShadow(Expr e, Set<String> loopParams) {
    return switch (e) {
      case Expr.Lambda ignored -> true;
      case Expr.If i ->
          containsClosureOrLocalShadow(i.cond(), loopParams)
              || containsClosureOrLocalShadow(i.thenBranch(), loopParams)
              || containsClosureOrLocalShadow(i.elseBranch(), loopParams);
      case Expr.App a ->
          containsClosureOrLocalShadow(a.fn(), loopParams)
              || containsClosureOrLocalShadow(a.arg(), loopParams);
      case Expr.BinOp b ->
          containsClosureOrLocalShadow(b.left(), loopParams)
              || containsClosureOrLocalShadow(b.right(), loopParams);
      case Expr.Let l -> {
        for (Decl d : l.defs()) {
          if (d instanceof Decl.Value v) {
            if (!v.params().isEmpty() || loopParams.contains(v.name())) yield true;
            if (containsClosureOrLocalShadow(v.body(), loopParams)) yield true;
          } else if (d instanceof Decl.Destructure de) {
            Set<String> names = new HashSet<>();
            collectPatVars(de.pattern(), names);
            for (String n : names) if (loopParams.contains(n)) yield true;
            if (containsClosureOrLocalShadow(de.body(), loopParams)) yield true;
          }
        }
        yield containsClosureOrLocalShadow(l.body(), loopParams);
      }
      case Expr.Case c -> {
        if (containsClosureOrLocalShadow(c.scrutinee(), loopParams)) yield true;
        for (Expr.Case.Branch br : c.branches()) {
          Set<String> names = new HashSet<>();
          collectPatVars(br.pattern(), names);
          for (String n : names) if (loopParams.contains(n)) yield true;
          if (containsClosureOrLocalShadow(br.body(), loopParams)) yield true;
        }
        yield false;
      }
      case Expr.Negate n -> containsClosureOrLocalShadow(n.operand(), loopParams);
      case Expr.ListLit l -> l.items().stream().anyMatch(x -> containsClosureOrLocalShadow(x, loopParams));
      case Expr.Tuple t -> t.items().stream().anyMatch(x -> containsClosureOrLocalShadow(x, loopParams));
      case Expr.Record r -> r.fields().stream().anyMatch(f -> containsClosureOrLocalShadow(f.value(), loopParams));
      case Expr.RecordAccess a -> containsClosureOrLocalShadow(a.target(), loopParams);
      case Expr.RecordUpdate u -> u.fields().stream().anyMatch(f -> containsClosureOrLocalShadow(f.value(), loopParams));
      default -> false;
    };
  }

  private static void collectPatVars(Pattern p, Set<String> out) {
    switch (p) {
      case Pattern.Var v -> out.add(v.name());
      case Pattern.Alias a -> { out.add(a.name()); collectPatVars(a.pattern(), out); }
      case Pattern.Ctor c -> c.args().forEach(x -> collectPatVars(x, out));
      case Pattern.Tuple t -> t.items().forEach(x -> collectPatVars(x, out));
      case Pattern.ListPat l -> l.items().forEach(x -> collectPatVars(x, out));
      case Pattern.Cons cs -> { collectPatVars(cs.head(), out); collectPatVars(cs.tail(), out); }
      case Pattern.RecordPat r -> out.addAll(r.fields());
      default -> {}
    }
  }

  private static boolean isSelfTailRecursive(String fnName, int arity, Expr body) {
    return hasSelfTailCall(fnName, arity, body) && !hasNonTailSelfCall(fnName, arity, body, true);
  }

  private static List<Expr> collectSelfCallArgs(String fnName, int arity, Expr e) {
    List<Expr> args = new ArrayList<>();
    Expr head = e;
    while (head instanceof Expr.App a) {
      args.add(0, a.arg());
      head = a.fn();
    }
    if (args.size() == arity && head instanceof Expr.Var v && v.module() == null && v.name().equals(fnName)) {
      return args;
    }
    return null;
  }

  private static boolean hasSelfTailCall(String fnName, int arity, Expr e) {
    return switch (e) {
      case Expr.If i ->
          hasSelfTailCall(fnName, arity, i.thenBranch())
              || hasSelfTailCall(fnName, arity, i.elseBranch());
      case Expr.Let l -> hasSelfTailCall(fnName, arity, l.body());
      case Expr.Case c -> c.branches().stream().anyMatch(br -> hasSelfTailCall(fnName, arity, br.body()));
      case Expr.App a -> collectSelfCallArgs(fnName, arity, a) != null;
      default -> false;
    };
  }

  private static boolean hasNonTailSelfCall(String fnName, int arity, Expr e, boolean inTail) {
    return switch (e) {
      case Expr.Var v -> v.module() == null && v.name().equals(fnName);
      case Expr.If i ->
          hasNonTailSelfCall(fnName, arity, i.cond(), false)
              || hasNonTailSelfCall(fnName, arity, i.thenBranch(), inTail)
              || hasNonTailSelfCall(fnName, arity, i.elseBranch(), inTail);
      case Expr.Let l -> {
        for (Decl d : l.defs()) {
          if (d instanceof Decl.Value v && hasNonTailSelfCall(fnName, arity, v.body(), false)) yield true;
          if (d instanceof Decl.Destructure de && hasNonTailSelfCall(fnName, arity, de.body(), false)) yield true;
        }
        yield hasNonTailSelfCall(fnName, arity, l.body(), inTail);
      }
      case Expr.Case c ->
          hasNonTailSelfCall(fnName, arity, c.scrutinee(), false)
              || c.branches().stream().anyMatch(br -> hasNonTailSelfCall(fnName, arity, br.body(), inTail));
      case Expr.App a -> {
        List<Expr> selfArgs = inTail ? collectSelfCallArgs(fnName, arity, a) : null;
        if (selfArgs != null) {
          yield selfArgs.stream().anyMatch(arg -> hasNonTailSelfCall(fnName, arity, arg, false));
        }
        yield hasNonTailSelfCall(fnName, arity, a.fn(), false)
            || hasNonTailSelfCall(fnName, arity, a.arg(), false);
      }
      case Expr.BinOp b ->
          hasNonTailSelfCall(fnName, arity, b.left(), false)
              || hasNonTailSelfCall(fnName, arity, b.right(), false);
      case Expr.Negate n -> hasNonTailSelfCall(fnName, arity, n.operand(), false);
      case Expr.ListLit l -> l.items().stream().anyMatch(x -> hasNonTailSelfCall(fnName, arity, x, false));
      case Expr.Tuple t -> t.items().stream().anyMatch(x -> hasNonTailSelfCall(fnName, arity, x, false));
      case Expr.Record r -> r.fields().stream().anyMatch(f -> hasNonTailSelfCall(fnName, arity, f.value(), false));
      case Expr.RecordAccess a -> hasNonTailSelfCall(fnName, arity, a.target(), false);
      case Expr.RecordUpdate u -> u.fields().stream().anyMatch(f -> hasNonTailSelfCall(fnName, arity, f.value(), false));
      default -> false;
    };
  }

  private void emitTailStmts(
      Expr e, String fnName, List<String> paramNames, TsType resultType, List<String> typeParams,
      List<TsAst.Stmt> out) {
    if (e instanceof Expr.If iff) {
      List<TsAst.Stmt> thenStmts = new ArrayList<>();
      List<TsAst.Stmt> elseStmts = new ArrayList<>();
      emitTailStmts(iff.thenBranch(), fnName, paramNames, resultType, typeParams, thenStmts);
      emitTailStmts(iff.elseBranch(), fnName, paramNames, resultType, typeParams, elseStmts);
      out.add(new TsAst.Stmt.If(compile(iff.cond()), thenStmts, elseStmts));
      return;
    }
    if (e instanceof Expr.Let let) {
      Set<String> names = new HashSet<>();
      for (Decl d : let.defs()) {
        if (d instanceof Decl.Value v) names.add(v.name());
        else if (d instanceof Decl.Destructure de) patternNames(de.pattern(), names);
      }
      localFrames.push(names);
      for (Decl d : let.defs()) {
        if (d instanceof Decl.Value v && !v.params().isEmpty()) out.add(declToStmt(value(v, false)));
      }
      for (Decl d : let.defs()) {
        if (d instanceof Decl.Value v && v.params().isEmpty()) {
          out.add(declToStmt(value(v, false)));
        } else if (d instanceof Decl.Destructure de) {
          String tmp = "$d" + (counter++);
          out.add(new TsAst.Stmt.Const(tmp, compile(de.body())));
          bindPattern(de.pattern(), TsAst.id(tmp), out, new HashSet<>());
        }
      }
      emitTailStmts(let.body(), fnName, paramNames, resultType, typeParams, out);
      localFrames.pop();
      return;
    }
    if (e instanceof Expr.Case c) {
      String subj = "$s" + (counter++);
      out.add(new TsAst.Stmt.Const(subj, compile(c.scrutinee())));
      for (Expr.Case.Branch br : c.branches()) {
        List<TsAst.Expr> conds = new ArrayList<>();
        List<TsAst.Stmt> binds = new ArrayList<>();
        Set<String> names = new HashSet<>();
        matchPattern(br.pattern(), TsAst.id(subj), conds, binds, names);
        localFrames.push(names);
        List<TsAst.Stmt> branch = new ArrayList<>(binds);
        emitTailStmts(br.body(), fnName, paramNames, resultType, typeParams, branch);
        localFrames.pop();
        if (conds.isEmpty()) {
          out.addAll(branch);
          return;
        }
        out.add(new TsAst.Stmt.If(and(conds), branch, List.of()));
      }
      out.add(nonExhaustive());
      return;
    }
    if (e instanceof Expr.App app) {
      List<Expr> selfArgs = collectSelfCallArgs(fnName, paramNames.size(), app);
      if (selfArgs != null) {
        if (paramNames.size() == 1) {
          out.add(new TsAst.Stmt.ExprStmt(new TsAst.Expr.Bin("=", TsAst.id(paramNames.get(0)), compile(selfArgs.get(0)))));
        } else {
          List<String> tmps = new ArrayList<>(paramNames.size());
          for (int i = 0; i < paramNames.size(); i++) {
            String tmp = "$n" + (counter++);
            tmps.add(tmp);
            out.add(new TsAst.Stmt.Const(tmp, compile(selfArgs.get(i))));
          }
          for (int i = 0; i < paramNames.size(); i++) {
            out.add(new TsAst.Stmt.ExprStmt(new TsAst.Expr.Bin("=", TsAst.id(paramNames.get(i)), TsAst.id(tmps.get(i)))));
          }
        }
        out.add(new TsAst.Stmt.Raw("continue;"));
        return;
      }
    }
    TsAst.Expr res = assertDeclared(annotateBody(compile(e), resultType, typeParams), resultType, typeParams);
    out.add(new TsAst.Stmt.Return(res));
  }

  /** A curried signature split into the type variables each level binds. */
  private record Curried(
      List<List<String>> levelVars, TsType firstParam, TsType returnType, TsType resultType) {}

  /**
   * Annotates a {@code case}/{@code let} that forms a whole function body with the type that body
   * must have.
   *
   * <p>Without it TypeScript infers the immediately-invoked arrow's type from the union of its
   * branches — so a {@code case} whose branches build {@code Ok} and {@code Err} comes out as a
   * union of two anonymous shapes rather than the declared {@code Result}, and every payload the
   * branches did not pin down degrades to {@code unknown}. Annotating the arrow makes each branch
   * checked against the declared type instead of merely collected.
   */
  private static TsAst.Expr annotateBody(
      TsAst.Expr body, TsType resultType, List<String> inScope) {
    if (resultType == null || !(body instanceof TsAst.Expr.Iife iife) || iife.ret() != null) {
      return body;
    }
    // Only when every variable the type names is bound where the annotation would be written. A
    // variable bound on an inner *type* level has no binding on the value side, so naming it here
    // would emit code referring to a type that does not exist at that point.
    if (!inScope.containsAll(TsType.freeVars(resultType))) {
      return body;
    }
    return new TsAst.Expr.Iife(iife.body(), resultType);
  }

  /**
   * Asserts a declaration's body has the type its Elm annotation gives it.
   *
   * <p>Elm's inference is stronger than TypeScript's in the direction that matters here: it solves
   * for a type variable from <em>any</em> use, while TypeScript fixes a call's type arguments at
   * the first application and cannot revisit them. So a body Elm proved has type {@code Result
   * String Expr} can come out of TypeScript's reckoning as {@code Result<unknown, unknown>} —
   * wider, not wrong.
   *
   * <p>The cast records the type Elm proved. It is deliberately confined to the declaration
   * boundary: every expression inside is still checked against its neighbours, and the signature
   * the rest of the program sees stays exact. TypeScript still rejects a cast between genuinely
   * unrelated types, so a real mistake in this compiler would not slip through here.
   */
  private static TsAst.Expr assertDeclared(TsAst.Expr body, TsType declared, List<String> inScope) {
    if (declared == null || !inScope.containsAll(TsType.freeVars(declared))) {
      return body;
    }
    return new TsAst.Expr.Cast(body, declared);
  }

  /**
   * Splits an annotation into per-level type parameters and the return type built around them.
   *
   * <p>Each variable is bound at the earliest level whose parameter mentions it, so
   * {@code andMap : Decoder a -> Decoder (a -> b) -> Decoder b} becomes
   * {@code andMap<$a>(d: Decoder<$a>): <$b>(f: Decoder<($a) => $b>) => Decoder<$b>}. Binding both
   * up front is what produced {@code Decoder<unknown>} at every call: TypeScript resolves all of a
   * signature's type parameters at the first application, and {@code $b} is not knowable there.
   *
   * <p>A variable only the result mentions is bound at the last level, which is where the caller
   * finally gets to choose it.
   */
  private Curried curry(Optional<Type> ann, List<Type> paramTypes, int arity) {
    if (ann.isEmpty() || paramTypes.isEmpty()) {
      return new Curried(List.of(), TsType.ANY, null, null);
    }
    int levels = Math.min(arity, paramTypes.size());
    List<TsType> tsParams = new ArrayList<>();
    for (int i = 0; i < levels; i++) {
      tsParams.add(types.convert(paramTypes.get(i)));
    }
    Type rest = TsTypes.resultAfter(ann.get(), levels);
    TsType tsResult = rest == null ? TsType.ANY : types.convert(rest);

    Set<String> seen = new LinkedHashSet<>();
    List<List<String>> levelVars = new ArrayList<>();
    for (TsType p : tsParams) {
      List<String> fresh = new ArrayList<>();
      for (String var : TsType.freeVars(p)) {
        if (seen.add(var)) {
          fresh.add(var);
        }
      }
      levelVars.add(fresh);
    }
    List<String> resultOnly = new ArrayList<>();
    for (String var : TsType.freeVars(tsResult)) {
      if (seen.add(var)) {
        resultOnly.add(var);
      }
    }
    if (!resultOnly.isEmpty()) {
      levelVars.get(levels - 1).addAll(resultOnly);
    }

    TsType ret = tsResult;
    for (int i = levels - 1; i >= 1; i--) {
      ret = new TsType.Fn(levelVars.get(i), List.of(tsParams.get(i)), ret);
    }
    // Beyond the annotation's arrows the program takes more arguments than the type names; nothing
    // sensible can be said about them, so the chain simply ends.
    return new Curried(levelVars, tsParams.get(0), arity <= paramTypes.size() ? ret : null, tsResult);
  }

  /**
   * Replaces the type variables of a <em>value</em> annotation with {@code any}. TypeScript has no
   * generic constants, so {@code empty : List a} cannot keep its variable; a function annotation
   * keeps its variables, because a function declaration can carry them.
   */
  private static TsType monomorphise(TsType t) {
    return switch (t) {
      case TsType.Var ignored -> TsType.ANY;
      case TsType.Ref r -> new TsType.Ref(r.name(), r.args().stream().map(TsCompiler::monomorphise).toList());
      case TsType.Fn f ->
          new TsType.Fn(f.params().stream().map(TsCompiler::monomorphise).toList(), monomorphise(f.ret()));
      case TsType.Obj o ->
          new TsType.Obj(
              o.fields().stream()
                  .map(fl -> new TsType.Obj.Field(fl.name(), monomorphise(fl.type())))
                  .toList());
      case TsType.Tuple tu -> new TsType.Tuple(tu.items().stream().map(TsCompiler::monomorphise).toList());
      case TsType.Union u -> new TsType.Union(u.members().stream().map(TsCompiler::monomorphise).toList());
      case TsType.Inter in -> new TsType.Inter(in.members().stream().map(TsCompiler::monomorphise).toList());
      default -> t;
    };
  }

  // ------------------------------------------------------- top-level order

  /**
   * Orders top-level definitions so no binding is read before it is assigned.
   *
   * <p>Elm's top levels are order-independent; TypeScript's {@code const} is not (the temporal dead
   * zone throws). Only <em>eager</em> references matter: a reference from inside a lambda runs when
   * the function is later called, by which point everything is assigned. So a definition with
   * parameters never has eager dependencies, and the sort mostly hoists functions above the values
   * that call them.
   */
  private List<Decl> orderTopLevel(List<Decl> decls) {
    List<Decl.Value> values = new ArrayList<>();
    for (Decl d : decls) {
      if (d instanceof Decl.Value v) {
        values.add(v);
      }
    }
    Map<String, Decl.Value> byName = new LinkedHashMap<>();
    values.forEach(v -> byName.put(v.name(), v));

    Map<String, Set<String>> deps = new LinkedHashMap<>();
    for (Decl.Value v : values) {
      Set<String> eager = new LinkedHashSet<>();
      if (v.params().isEmpty()) {
        collectEager(v.body(), byName, eager, new HashSet<>(), new HashSet<>());
      }
      deps.put(v.name(), eager);
    }

    List<Decl> ordered = new ArrayList<>();
    Set<String> emitted = new LinkedHashSet<>();
    Set<String> visiting = new HashSet<>();
    for (Decl.Value v : values) {
      visit(v.name(), byName, deps, emitted, visiting, ordered);
    }
    return ordered;
  }

  private void visit(
      String name,
      Map<String, Decl.Value> byName,
      Map<String, Set<String>> deps,
      Set<String> emitted,
      Set<String> visiting,
      List<Decl> out) {
    if (emitted.contains(name) || !byName.containsKey(name)) {
      return;
    }
    if (!visiting.add(name)) {
      return; // a cycle among eager values is an Elm error; emit in source order and move on
    }
    for (String d : deps.getOrDefault(name, Set.of())) {
      visit(d, byName, deps, emitted, visiting, out);
    }
    visiting.remove(name);
    if (emitted.add(name)) {
      out.add(byName.get(name));
    }
  }

  /**
   * Top-level names {@code e} reads at initialisation time. A lambda body does not count — it runs
   * when the lambda is called — but a <em>function this expression calls</em> does: calling it
   * forces whatever its own body reads, so the walk follows through it.
   *
   * <p>Without that step a value like {@code config = configWith defaults} looks as though it
   * depends only on {@code configWith}, while the record {@code configWith} builds reads a decoder
   * declared further down the module — and the generated code throws on load, reading a `const`
   * that has not been initialised yet.
   */
  private void collectEager(
      Expr e,
      Map<String, Decl.Value> byName,
      Set<String> out,
      Set<String> shadowed,
      Set<String> visitedFns) {
    Set<String> topLevel = byName.keySet();
    switch (e) {
      case Expr.Var v -> {
        if (v.module() == null && topLevel.contains(v.name()) && !shadowed.contains(v.name())) {
          out.add(v.name());
          Decl.Value target = byName.get(v.name());
          if (target != null && !target.params().isEmpty() && visitedFns.add(v.name())) {
            collectEager(target.body(), byName, out, shadowed, visitedFns);
          }
        }
      }
      case Expr.Lambda ignored -> {} // deferred: the body runs when the lambda is called
      case Expr.App a -> {
        collectEager(a.fn(), byName, out, shadowed, visitedFns);
        collectEager(a.arg(), byName, out, shadowed, visitedFns);
      }
      case Expr.BinOp b -> {
        collectEager(b.left(), byName, out, shadowed, visitedFns);
        collectEager(b.right(), byName, out, shadowed, visitedFns);
      }
      case Expr.Negate n -> collectEager(n.operand(), byName, out, shadowed, visitedFns);
      case Expr.If i -> {
        collectEager(i.cond(), byName, out, shadowed, visitedFns);
        collectEager(i.thenBranch(), byName, out, shadowed, visitedFns);
        collectEager(i.elseBranch(), byName, out, shadowed, visitedFns);
      }
      case Expr.ListLit l -> l.items().forEach(i -> collectEager(i, byName, out, shadowed, visitedFns));
      case Expr.Tuple t -> t.items().forEach(i -> collectEager(i, byName, out, shadowed, visitedFns));
      case Expr.Record r -> r.fields().forEach(f -> collectEager(f.value(), byName, out, shadowed, visitedFns));
      case Expr.RecordUpdate u -> {
        if (topLevel.contains(u.base()) && !shadowed.contains(u.base())) {
          out.add(u.base());
        }
        u.fields().forEach(f -> collectEager(f.value(), byName, out, shadowed, visitedFns));
      }
      case Expr.RecordAccess a -> collectEager(a.target(), byName, out, shadowed, visitedFns);
      case Expr.Let let -> {
        Set<String> inner = new HashSet<>(shadowed);
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            inner.add(v.name());
          }
        }
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v && v.params().isEmpty()) {
            collectEager(v.body(), byName, out, inner, visitedFns);
          } else if (d instanceof Decl.Destructure de) {
            collectEager(de.body(), byName, out, inner, visitedFns);
          }
        }
        collectEager(let.body(), byName, out, inner, visitedFns);
      }
      case Expr.Case c -> {
        collectEager(c.scrutinee(), byName, out, shadowed, visitedFns);
        c.branches().forEach(b -> collectEager(b.body(), byName, out, shadowed, visitedFns));
      }
      default -> {}
    }
  }

  // ------------------------------------------------------------ expressions

  private TsAst.Expr compile(Expr e) {
    return switch (e) {
      case Expr.IntLit i -> new TsAst.Expr.Num(i.value(), true);
      case Expr.FloatLit f -> new TsAst.Expr.Num(f.value(), false);
      case Expr.StrLit s -> TsAst.str(s.value());
      case Expr.CharLit c -> kernel("chr", TsAst.num(c.codePoint()));
      case Expr.Shader s -> kernel("shader", TsAst.str(s.source()));
      case Expr.Unit ignored -> kernelValue("unit");
      case Expr.Var v -> var(v);
      case Expr.Ctor c -> ctor(c.name(), List.of());
      case Expr.OpFunc o -> opAsFunction(o.op(), o.pos());
      case Expr.ListLit l -> kernel("list", new TsAst.Expr.Arr(l.items().stream().map(this::compile).toList()));
      case Expr.Tuple t ->
          kernel("tuple" + t.items().size(), t.items().stream().map(this::compile).toArray(TsAst.Expr[]::new));
      case Expr.Record r -> record(r);
      case Expr.RecordUpdate u -> recordUpdate(u);
      case Expr.RecordAccess a -> new TsAst.Expr.Member(compile(a.target()), a.field());
      case Expr.Accessor a -> kernel("access", TsAst.str(a.field()));
      case Expr.FieldLens fl ->
          throw new IllegalStateException(
              "Field lens '#" + fl.field() + "' must be elaborated before TS compilation");
      case Expr.Derive d ->
          throw new IllegalStateException(
              "Derive '" + d.protocolName() + "' must be elaborated before TS compilation");
      case Expr.App app -> app(app);
      case Expr.BinOp b -> binOp(b.op(), b.left(), b.right());
      case Expr.Negate n -> new TsAst.Expr.Un("-", compile(n.operand()));
      case Expr.If i ->
          new TsAst.Expr.Ternary(compile(i.cond()), compile(i.thenBranch()), compile(i.elseBranch()));
      case Expr.Lambda l -> lambda(l.params(), l.body(), false);
      case Expr.Let let -> let(let);
      case Expr.Case c -> caseOf(c);
    };
  }

  private TsAst.Expr record(Expr.Record r) {
    List<TsAst.Expr.Obj.Entry> entries = new ArrayList<>();
    for (Expr.Record.Field f : r.fields()) {
      entries.add(new TsAst.Expr.Obj.Entry.Prop(f.name(), compile(f.value())));
    }
    return new TsAst.Expr.Obj(entries);
  }

  /** {@code { base | x = e }} is a spread — which is both the right semantics and the right type. */
  private TsAst.Expr recordUpdate(Expr.RecordUpdate u) {
    List<TsAst.Expr.Obj.Entry> entries = new ArrayList<>();
    entries.add(new TsAst.Expr.Obj.Entry.Spread(var(new Expr.Var(null, u.base(), u.pos()))));
    for (Expr.Record.Field f : u.fields()) {
      entries.add(new TsAst.Expr.Obj.Entry.Prop(f.name(), compile(f.value())));
    }
    return new TsAst.Expr.Obj(entries);
  }

  /** Flattens curried application, building a saturated constructor directly where it can. */
  private TsAst.Expr app(Expr.App app) {
    List<Expr> args = new ArrayList<>();
    Expr cur = app;
    while (cur instanceof Expr.App a) {
      args.add(0, a.arg());
      cur = a.fn();
    }
    if (cur instanceof Expr.Ctor c) {
      return ctor(c.name(), args);
    }
    TsAst.Expr out = compile(cur);
    for (Expr arg : args) {
      out = new TsAst.Expr.Call(out, List.of(argument(arg)));
    }
    return out;
  }

  /**
   * An argument to a call.
   *
   * <p>Lambdas keep their {@code any} parameters here rather than being left for TypeScript to type
   * contextually. Contextual typing only helps when the callee's parameter type is already
   * concrete, and the callees in compiled Elm are overwhelmingly curried and generic — for
   * {@code List.map<a, b>(f: (x: a) => b)}, TypeScript infers {@code a} <em>from</em> the lambda
   * rather than supplying it, so an unannotated parameter yields {@code unknown} and takes the
   * whole call's inference down with it.
   */
  private TsAst.Expr argument(Expr e) {
    return compile(e);
  }

  /**
   * A constructor reference, applied to {@code args}. Saturated applications are built directly;
   * anything shorter becomes the curried function Elm says it is.
   */
  private TsAst.Expr ctor(String name, List<Expr> args) {
    if (name.equals("True") || name.equals("False")) {
      return new TsAst.Expr.Bool(name.equals("True"));
    }
    List<String> fields = recordAliases.get(name);
    int arity =
        fields != null
            ? fields.size()
            : ctorArity.containsKey(name) ? ctorArity.get(name) : builtinCtorArity(name);

    if (args.size() < arity) {
      // Partially applied: eta-expand to a curried builder, then apply what we were given.
      List<Expr> synthetic = new ArrayList<>(args);
      List<TsAst.Param> params = new ArrayList<>();
      for (int i = args.size(); i < arity; i++) {
        params.add(new TsAst.Param("$a" + i, TsType.ANY));
        synthetic.add(null); // placeholder; filled by position below
      }
      List<TsAst.Expr> compiled = new ArrayList<>();
      for (Expr a : args) {
        compiled.add(compile(a));
      }
      for (int i = args.size(); i < arity; i++) {
        compiled.add(TsAst.id("$a" + i));
      }
      TsAst.Expr built = buildCtor(name, fields, compiled);
      for (int i = params.size() - 1; i >= 0; i--) {
        built = new TsAst.Expr.Arrow(List.of(params.get(i)), built);
      }
      return built;
    }

    List<TsAst.Expr> compiled = args.stream().map(this::compile).toList();
    if (args.size() == arity) {
      return buildCtor(name, fields, compiled);
    }
    // Over-applied: the constructor yields a function that takes the rest.
    TsAst.Expr out = buildCtor(name, fields, compiled.subList(0, arity));
    for (TsAst.Expr extra : compiled.subList(arity, compiled.size())) {
      out = new TsAst.Expr.Call(out, List.of(extra));
    }
    return out;
  }

  /**
   * How many arguments a constructor the <em>runtime</em> declares takes — {@code Http.BadStatus},
   * {@code Browser.Internal}, {@code Time.Jan} and the like.
   *
   * <p>These are not in the interpreter's constructor table (it registers them as builtin
   * functions), so without this they would all look nullary and {@code Http.BadStatus 404} would
   * compile to a nullary value applied to an argument. The type checker's signature table is the
   * authority on their arity, and counting the arrows in the declared type gives it.
   */
  private static int builtinCtorArity(String name) {
    return BUILTIN_CTOR_ARITY.getOrDefault(name, 0);
  }

  /** Simple constructor name to arity, read once out of the type checker's signature table. */
  private static final Map<String, Integer> BUILTIN_CTOR_ARITY = builtinCtorArities();

  private static Map<String, Integer> builtinCtorArities() {
    Map<String, Integer> out = new HashMap<>();
    pl.matsuo.elm.types.Signatures.globals()
        .forEach(
            (canonical, scheme) -> {
              int dot = canonical.lastIndexOf('.');
              String simple = dot < 0 ? canonical : canonical.substring(dot + 1);
              if (simple.isEmpty() || !Character.isUpperCase(simple.charAt(0))) {
                return; // a constructor name is uppercase; everything else is a function
              }
              int arity = 0;
              pl.matsuo.elm.types.Ty t = scheme.body();
              while (t instanceof pl.matsuo.elm.types.Ty.Arrow a) {
                arity++;
                t = a.to();
              }
              out.put(simple, arity);
            });
    return Map.copyOf(out);
  }

  /** The value a saturated constructor makes: a record for an alias, a tagged payload otherwise. */
  private TsAst.Expr buildCtor(String name, List<String> fields, List<TsAst.Expr> args) {
    if (fields != null) {
      List<TsAst.Expr.Obj.Entry> entries = new ArrayList<>();
      for (int i = 0; i < fields.size(); i++) {
        entries.add(new TsAst.Expr.Obj.Entry.Prop(fields.get(i), args.get(i)));
      }
      return new TsAst.Expr.Obj(entries);
    }
    List<TsAst.Expr> callArgs = new ArrayList<>();
    callArgs.add(TsAst.str(name));
    callArgs.addAll(args);
    return kernel("c" + args.size(), callArgs);
  }

  /**
   * Compiles a lambda.
   *
   * <p>{ contextual} says whether TypeScript will supply the parameter types itself — true in
   * an argument position, where the callee's signature types the lambda. There the annotation is
   * left off, because writing { any} would erase what the surrounding call needs to infer its
   * own type arguments. Anywhere else there is no context to draw on, and an unannotated parameter
   * would be { unknown} rather than inferred, so { any} it is.
   */
  private TsAst.Expr lambda(List<Pattern> params, Expr body, boolean contextual) {
    TsType paramType = contextual ? null : TsType.ANY;
    List<String> binderNames = new ArrayList<>();
    List<TsAst.Stmt> prelude = new ArrayList<>();
    Set<String> bound = new HashSet<>();
    for (int i = 0; i < params.size(); i++) {
      Pattern p = params.get(i);
      if (p instanceof Pattern.Var pv) {
        binderNames.add(tsName(pv.name()));
        bound.add(pv.name());
      } else {
        String tmp = "$l" + (counter++);
        binderNames.add(tmp);
        bindPattern(p, TsAst.id(tmp), prelude, bound);
      }
    }
    localFrames.push(bound);
    TsAst.Expr compiled = compile(body);
    localFrames.pop();

    if (!prelude.isEmpty()) {
      List<TsAst.Stmt> stmts = new ArrayList<>(prelude);
      stmts.add(new TsAst.Stmt.Return(compiled));
      TsAst.Expr inner =
          new TsAst.Expr.ArrowBlock(
              List.of(new TsAst.Param(binderNames.get(binderNames.size() - 1), paramType)), stmts, null);
      for (int i = binderNames.size() - 2; i >= 0; i--) {
        inner = new TsAst.Expr.Arrow(List.of(new TsAst.Param(binderNames.get(i), paramType)), inner);
      }
      return inner;
    }
    TsAst.Expr out = compiled;
    for (int i = binderNames.size() - 1; i >= 0; i--) {
      out = new TsAst.Expr.Arrow(List.of(new TsAst.Param(binderNames.get(i), paramType)), out);
    }
    return out;
  }

  /**
   * A {@code let} becomes an immediately-invoked arrow.
   *
   * <p>Function bindings are emitted first: their bodies only run when called, so they carry no
   * initialisation-time dependency, and Elm's {@code let} is recursive — a value may legitimately
   * use a helper defined below it. Value bindings then follow in source order.
   */
  private TsAst.Expr let(Expr.Let let) {
    Set<String> names = new HashSet<>();
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v) {
        names.add(v.name());
      } else if (d instanceof Decl.Destructure de) {
        patternNames(de.pattern(), names);
      }
    }
    localFrames.push(names);

    List<TsAst.Stmt> stmts = new ArrayList<>();
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v && !v.params().isEmpty()) {
        stmts.add(declToStmt(value(v, false)));
      }
    }
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v && v.params().isEmpty()) {
        stmts.add(declToStmt(value(v, false)));
      } else if (d instanceof Decl.Destructure de) {
        String tmp = "$d" + (counter++);
        stmts.add(new TsAst.Stmt.Const(tmp, compile(de.body())));
        bindPattern(de.pattern(), TsAst.id(tmp), stmts, new HashSet<>());
      }
    }
    stmts.add(new TsAst.Stmt.Return(compile(let.body())));
    localFrames.pop();
    return new TsAst.Expr.Iife(stmts, null);
  }

  /** Re-homes a declaration produced by {@link #value} inside a statement list. */
  private static TsAst.Stmt declToStmt(TsAst.Decl d) {
    return switch (d) {
      case TsAst.Decl.Const c -> new TsAst.Stmt.Const(c.name(), c.type(), c.init());
      case TsAst.Decl.Fn f ->
          new TsAst.Stmt.Const(
              f.name(),
              null,
              new TsAst.Expr.ArrowBlock(f.params(), f.body(), f.ret()));
      default -> throw new ElmRuntimeError("unexpected let binding: " + d);
    };
  }

  // ------------------------------------------------------------------ case

  private TsAst.Expr caseOf(Expr.Case c) {
    String subj = "$s" + (counter++);
    List<TsAst.Stmt> stmts = new ArrayList<>();
    stmts.add(new TsAst.Stmt.Const(subj, compile(c.scrutinee())));

    List<TsAst.Stmt> dispatch = tagSwitch(c, subj);
    if (dispatch != null) {
      stmts.addAll(dispatch);
    } else {
      for (Expr.Case.Branch br : c.branches()) {
        List<TsAst.Expr> conds = new ArrayList<>();
        List<TsAst.Stmt> binds = new ArrayList<>();
        Set<String> names = new HashSet<>();
        matchPattern(br.pattern(), TsAst.id(subj), conds, binds, names);
        localFrames.push(names);
        TsAst.Expr body = compile(br.body());
        localFrames.pop();
        List<TsAst.Stmt> branch = new ArrayList<>(binds);
        branch.add(new TsAst.Stmt.Return(body));
        if (conds.isEmpty()) {
          stmts.addAll(branch);
        } else {
          stmts.add(new TsAst.Stmt.If(and(conds), branch, List.of()));
        }
      }
      stmts.add(nonExhaustive());
    }
    return new TsAst.Expr.Iife(stmts, null);
  }

  /**
   * Compiles a {@code case} to a {@code switch} on the value's tag when every branch dispatches on
   * one — a custom-type constructor, {@code ::} or {@code []}.
   *
   * <p>Worth doing for more than speed: {@code switch (s.$)} is exactly the shape TypeScript
   * narrows a discriminated union on, so inside {@code case "Just":} the payload {@code s._[0]} is
   * checked against the constructor's declared argument type rather than taken on trust.
   *
   * <p>Returns null when the branches are not a tag dispatch.
   */
  private List<TsAst.Stmt> tagSwitch(Expr.Case c, String subj) {
    List<Expr.Case.Branch> branches = c.branches();
    Expr.Case.Branch fallback = null;
    int dispatched = branches.size();
    Pattern last = branches.get(branches.size() - 1).pattern();
    if (last instanceof Pattern.Wildcard || last instanceof Pattern.Var) {
      fallback = branches.get(branches.size() - 1);
      dispatched--;
    }
    if (dispatched == 0) {
      return null;
    }
    Map<String, List<Expr.Case.Branch>> groups = new LinkedHashMap<>();
    for (int i = 0; i < dispatched; i++) {
      Expr.Case.Branch b = branches.get(i);
      String tag = tagOf(b.pattern());
      if (tag == null) {
        return null;
      }
      groups.computeIfAbsent(tag, k -> new ArrayList<>()).add(b);
    }

    List<TsAst.Stmt.Switch.Case> cases = new ArrayList<>();
    for (Map.Entry<String, List<Expr.Case.Branch>> g : groups.entrySet()) {
      List<TsAst.Stmt> body = new ArrayList<>();
      boolean alwaysReturns = false;
      for (Expr.Case.Branch b : g.getValue()) {
        List<TsAst.Expr> conds = new ArrayList<>();
        List<TsAst.Stmt> binds = new ArrayList<>();
        Set<String> names = new HashSet<>();
        matchInside(b.pattern(), TsAst.id(subj), conds, binds, names);
        localFrames.push(names);
        TsAst.Expr compiled = compile(b.body());
        localFrames.pop();
        List<TsAst.Stmt> branch = new ArrayList<>(binds);
        branch.add(new TsAst.Stmt.Return(compiled));
        if (conds.isEmpty()) {
          body.addAll(branch);
          alwaysReturns = true;
          break; // later branches for this tag are unreachable
        }
        body.add(new TsAst.Stmt.If(and(conds), branch, List.of()));
      }
      if (!alwaysReturns) {
        body.add(new TsAst.Stmt.Raw("break;")); // fall out to the default below
      }
      cases.add(new TsAst.Stmt.Switch.Case(TsAst.str(g.getKey()), body));
    }

    List<TsAst.Stmt> out = new ArrayList<>();
    out.add(new TsAst.Stmt.Switch(new TsAst.Expr.Member(TsAst.id(subj), "$"), cases));
    if (fallback != null) {
      Set<String> names = new HashSet<>();
      if (fallback.pattern() instanceof Pattern.Var v) {
        out.add(new TsAst.Stmt.Const(tsName(v.name()), TsAst.id(subj)));
        names.add(v.name());
      }
      localFrames.push(names);
      out.add(new TsAst.Stmt.Return(compile(fallback.body())));
      localFrames.pop();
    } else {
      out.add(nonExhaustive());
    }
    return out;
  }

  /** The runtime tag a pattern dispatches on, or null if it does not dispatch on one. */
  private static String tagOf(Pattern p) {
    return switch (p) {
      case Pattern.Ctor c when !c.name().equals("True") && !c.name().equals("False") -> c.name();
      case Pattern.Cons ignored -> "::";
      case Pattern.ListPat l -> l.items().isEmpty() ? "[]" : "::";
      case Pattern.Alias a -> tagOf(a.pattern());
      default -> null;
    };
  }

  /** Matches a pattern whose top-level tag the enclosing {@code switch} has already established. */
  private void matchInside(
      Pattern p, TsAst.Expr subj, List<TsAst.Expr> conds, List<TsAst.Stmt> binds, Set<String> names) {
    switch (p) {
      case Pattern.Ctor c -> {
        for (int i = 0; i < c.args().size(); i++) {
          matchPattern(c.args().get(i), payload(subj, i), conds, binds, names);
        }
      }
      case Pattern.Cons cons -> {
        matchPattern(cons.head(), new TsAst.Expr.Member(subj, "a"), conds, binds, names);
        matchPattern(cons.tail(), new TsAst.Expr.Member(subj, "b"), conds, binds, names);
      }
      case Pattern.ListPat l -> {
        TsAst.Expr cur = subj;
        for (int i = 0; i < l.items().size(); i++) {
          if (i > 0) {
            conds.add(tagIs(cur, "::"));
          }
          matchPattern(l.items().get(i), new TsAst.Expr.Member(cur, "a"), conds, binds, names);
          cur = new TsAst.Expr.Member(cur, "b");
        }
        conds.add(tagIs(cur, "[]"));
      }
      case Pattern.Alias a -> {
        matchInside(a.pattern(), subj, conds, binds, names);
        binds.add(new TsAst.Stmt.Const(tsName(a.name()), subj));
        names.add(a.name());
      }
      default -> matchPattern(p, subj, conds, binds, names);
    }
  }

  /** Structural tests plus bindings for a pattern matched against {@code subj}. */
  private void matchPattern(
      Pattern p, TsAst.Expr subj, List<TsAst.Expr> conds, List<TsAst.Stmt> binds, Set<String> names) {
    switch (p) {
      case Pattern.Wildcard ignored -> {}
      case Pattern.Unit ignored -> {}
      case Pattern.Var v -> {
        binds.add(new TsAst.Stmt.Const(tsName(v.name()), subj));
        names.add(v.name());
      }
      case Pattern.IntLit i ->
          conds.add(new TsAst.Expr.Bin("===", subj, new TsAst.Expr.Num(i.value(), true)));
      case Pattern.StrLit s -> conds.add(new TsAst.Expr.Bin("===", subj, TsAst.str(s.value())));
      case Pattern.CharLit c ->
          conds.add(
              new TsAst.Expr.Bin("===", new TsAst.Expr.Member(subj, "c"), TsAst.num(c.codePoint())));
      case Pattern.Alias a -> {
        matchPattern(a.pattern(), subj, conds, binds, names);
        binds.add(new TsAst.Stmt.Const(tsName(a.name()), subj));
        names.add(a.name());
      }
      case Pattern.Ctor c -> {
        if (c.name().equals("True") || c.name().equals("False")) {
          conds.add(new TsAst.Expr.Bin("===", subj, new TsAst.Expr.Bool(c.name().equals("True"))));
        } else {
          conds.add(tagIs(subj, c.name()));
          for (int i = 0; i < c.args().size(); i++) {
            matchPattern(c.args().get(i), payload(subj, i), conds, binds, names);
          }
        }
      }
      case Pattern.Tuple t -> {
        for (int i = 0; i < t.items().size(); i++) {
          matchPattern(
              t.items().get(i),
              new TsAst.Expr.Index(new TsAst.Expr.Member(subj, "vs"), TsAst.num(i)),
              conds,
              binds,
              names);
        }
      }
      case Pattern.Cons cons -> {
        conds.add(tagIs(subj, "::"));
        matchPattern(cons.head(), new TsAst.Expr.Member(subj, "a"), conds, binds, names);
        matchPattern(cons.tail(), new TsAst.Expr.Member(subj, "b"), conds, binds, names);
      }
      case Pattern.ListPat l -> {
        TsAst.Expr cur = subj;
        for (Pattern item : l.items()) {
          conds.add(tagIs(cur, "::"));
          matchPattern(item, new TsAst.Expr.Member(cur, "a"), conds, binds, names);
          cur = new TsAst.Expr.Member(cur, "b");
        }
        conds.add(tagIs(cur, "[]"));
      }
      case Pattern.RecordPat r -> {
        for (String f : r.fields()) {
          binds.add(new TsAst.Stmt.Const(tsName(f), new TsAst.Expr.Member(subj, f)));
          names.add(f);
        }
      }
    }
  }

  /** Bindings only, for an irrefutable pattern (a parameter or a {@code let} destructuring). */
  private void bindPattern(Pattern p, TsAst.Expr subj, List<TsAst.Stmt> binds, Set<String> names) {
    matchPattern(p, subj, new ArrayList<>(), binds, names);
  }

  private void patternNames(Pattern p, Set<String> names) {
    matchPattern(p, TsAst.id("$x"), new ArrayList<>(), new ArrayList<>(), names);
  }

  private static TsAst.Expr payload(TsAst.Expr subj, int i) {
    return new TsAst.Expr.Index(new TsAst.Expr.Member(subj, "_"), TsAst.num(i));
  }

  private static TsAst.Expr tagIs(TsAst.Expr subj, String tag) {
    return new TsAst.Expr.Bin("===", new TsAst.Expr.Member(subj, "$"), TsAst.str(tag));
  }

  private static TsAst.Expr and(List<TsAst.Expr> conds) {
    TsAst.Expr out = conds.get(0);
    for (int i = 1; i < conds.size(); i++) {
      out = new TsAst.Expr.Bin("&&", out, conds.get(i));
    }
    return out;
  }

  private TsAst.Stmt nonExhaustive() {
    return new TsAst.Stmt.Throw(
        new TsAst.Expr.Raw("new Error(" + TsPrinter.quote("non-exhaustive pattern in " + module.name()) + ")"));
  }

  // ------------------------------------------------------------- operators

  private static boolean isPrimitiveScalar(Expr e) {
    return e instanceof Expr.IntLit
        || e instanceof Expr.FloatLit
        || e instanceof Expr.StrLit
        || (e instanceof Expr.Ctor c && (c.name().equals("True") || c.name().equals("False")));
  }

  private static boolean isOrderedPrimitive(Expr e) {
    return e instanceof Expr.IntLit || e instanceof Expr.FloatLit || e instanceof Expr.StrLit;
  }

  private TsAst.Expr binOp(String op, Expr leftExpr, Expr rightExpr) {
    if (!pl.matsuo.elm.interp.Operators.isBuiltin(op)) {
      // A package-defined operator is the function `(op)` applied to both sides.
      TsAst.Expr fn = var(new Expr.Var(null, op, leftExpr.pos()));
      return new TsAst.Expr.Call(
          new TsAst.Expr.Call(fn, List.of(compile(leftExpr))), List.of(compile(rightExpr)));
    }
    TsAst.Expr l = compile(leftExpr);
    TsAst.Expr r = compile(rightExpr);
    return switch (op) {
      case "+", "-", "*", "/" -> new TsAst.Expr.Bin(op, l, r);
      case "//" -> kernel("idiv", l, r);
      case "^" -> new TsAst.Expr.Call(TsAst.dot(TsAst.id("Math"), "pow"), List.of(l, r));
      case "==" ->
          (isPrimitiveScalar(leftExpr) || isPrimitiveScalar(rightExpr))
              ? new TsAst.Expr.Bin("===", l, r)
              : kernel("eq", l, r);
      case "/=" ->
          (isPrimitiveScalar(leftExpr) || isPrimitiveScalar(rightExpr))
              ? new TsAst.Expr.Bin("!==", l, r)
              : new TsAst.Expr.Un("!", kernel("eq", l, r));
      case "<" ->
          (isOrderedPrimitive(leftExpr) || isOrderedPrimitive(rightExpr))
              ? new TsAst.Expr.Bin("<", l, r)
              : new TsAst.Expr.Bin("<", kernel("cmp", l, r), TsAst.num(0));
      case ">" ->
          (isOrderedPrimitive(leftExpr) || isOrderedPrimitive(rightExpr))
              ? new TsAst.Expr.Bin(">", l, r)
              : new TsAst.Expr.Bin(">", kernel("cmp", l, r), TsAst.num(0));
      case "<=" ->
          (isOrderedPrimitive(leftExpr) || isOrderedPrimitive(rightExpr))
              ? new TsAst.Expr.Bin("<=", l, r)
              : new TsAst.Expr.Bin("<=", kernel("cmp", l, r), TsAst.num(0));
      case ">=" ->
          (isOrderedPrimitive(leftExpr) || isOrderedPrimitive(rightExpr))
              ? new TsAst.Expr.Bin(">=", l, r)
              : new TsAst.Expr.Bin(">=", kernel("cmp", l, r), TsAst.num(0));
      case "&&", "||" -> new TsAst.Expr.Bin(op, l, r);
      case "++" -> kernel("append", l, r);
      case "::" -> kernel("cons", l, r);
      case "|>" -> new TsAst.Expr.Call(r, List.of(l));
      case "<|" -> new TsAst.Expr.Call(l, List.of(r));
      case "<<" -> kernel("compose", l, r);
      case ">>" -> kernel("compose", r, l);
      default -> throw new ElmRuntimeError("unknown operator in TS codegen: " + op);
    };
  }

  /** An operator used as a value, e.g. {@code (+)} — an eta-expanded curried function. */
  private TsAst.Expr opAsFunction(String op, pl.matsuo.elm.error.Position pos) {
    if (!pl.matsuo.elm.interp.Operators.isBuiltin(op)) {
      return var(new Expr.Var(null, op, pos));
    }
    return kernel("op", TsAst.str(op));
  }

  // ------------------------------------------------------- name resolution

  private TsAst.Expr var(Expr.Var v) {
    String name = v.name();
    if (v.module() == null) {
      if (isLocal(name) || topLevelValues.contains(name)) {
        return TsAst.id(tsName(name));
      }
      String owner = unqualifiedValues.get(name);
      if (owner != null) {
        return member(owner, name);
      }
      String canonical = DEFAULT_UNQUALIFIED.get(name);
      if (canonical != null) {
        int dot = canonical.lastIndexOf('.');
        return member(canonical.substring(0, dot), canonical.substring(dot + 1));
      }
      return TsAst.id(tsName(name));
    }
    String owner = aliasToModule.getOrDefault(v.module(), v.module());
    return member(owner, name);
  }

  /** A reference into another module, recording the import it needs. */
  private TsAst.Expr member(String moduleName, String name) {
    if (moduleName.equals(module.name())) {
      return TsAst.id(tsName(name));
    }
    usedModules.add(moduleName);
    return new TsAst.Expr.Member(TsAst.id(namespaceOf(moduleName)), tsName(name));
  }

  /** Whether this module declares or imports a type by that name — see {@link TsTypes.Resolver}. */
  @Override
  public boolean declaresType(String name) {
    return topLevelTypes.contains(name) || unqualifiedTypes.containsKey(name);
  }

  /**
   * A type the runtime declares. The module name is taken literally — no alias lookup — so a
   * program that imports something of its own as {@code Kernel} cannot capture the runtime's.
   */
  @Override
  public String runtimeTypeName(String moduleName, String name) {
    if (project.containsKey(moduleName)) {
      // The program has a module of the same name. Import the runtime's under a distinct
      // namespace rather than letting one shadow the other.
      runtimeOnlyModules.add(moduleName);
      return "$elm_" + moduleName.replace('.', '_') + "." + name;
    }
    usedModules.add(moduleName);
    return namespaceOf(moduleName) + "." + name;
  }

  /** Resolves a type name the same way a value reference is resolved, for {@link TsTypes}. */
  @Override
  public String typeName(String qualifier, String name) {
    if (qualifier == null) {
      if (topLevelTypes.contains(name)) {
        return tsName(name);
      }
      String owner = unqualifiedTypes.get(name);
      if (owner == null || owner.equals(module.name())) {
        return tsName(name);
      }
      usedModules.add(owner);
      return namespaceOf(owner) + "." + tsName(name);
    }
    String owner = aliasToModule.getOrDefault(qualifier, qualifier);
    if (owner.equals(module.name())) {
      return tsName(name);
    }
    usedModules.add(owner);
    return namespaceOf(owner) + "." + tsName(name);
  }

  private boolean isLocal(String name) {
    for (Set<String> frame : localFrames) {
      if (frame.contains(name)) {
        return true;
      }
    }
    return false;
  }

  /**
   * The local identifier a module is imported under. Always {@code $}-prefixed with dots turned
   * into underscores: Elm identifiers cannot contain {@code $}, so {@code $Json_Decode} is
   * guaranteed not to collide with anything the program declares. The kernel gets the bare {@code
   * $}, so {@code $.cons(x, xs)} reads as a primitive rather than as a call into some module.
   */
  static String namespaceOf(String moduleName) {
    return moduleName.equals(KERNEL) ? "$" : "$" + moduleName.replace('.', '_');
  }

  /** Where a module's generated file lives, as an import specifier. */
  private String modulePath(String moduleName) {
    return project.containsKey(moduleName) && !moduleName.equals(KERNEL)
        ? "@/" + moduleName.replace('.', '/')
        : runtimePath(moduleName);
  }

  static String runtimePath(String moduleName) {
    return "@/elm/" + moduleName.replace('.', '/');
  }

  /** An Elm name as a TypeScript identifier, kept intact unless it would collide with a keyword. */
  static String tsName(String elmName) {
    return RESERVED.contains(elmName) ? elmName + "_" : elmName;
  }

  // -------------------------------------------------------- kernel helpers

  private TsAst.Expr kernel(String fn, TsAst.Expr... args) {
    return kernel(fn, List.of(args));
  }

  private TsAst.Expr kernel(String fn, List<TsAst.Expr> args) {
    return new TsAst.Expr.Call(kernelValue(fn), args);
  }

  private TsAst.Expr kernelValue(String name) {
    usedModules.add(KERNEL);
    return TsAst.dot(TsAst.id(namespaceOf(KERNEL)), name);
  }
}
