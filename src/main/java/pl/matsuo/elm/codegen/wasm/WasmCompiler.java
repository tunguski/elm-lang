package pl.matsuo.elm.codegen.wasm;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Expr;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.parser.Parser;

/**
 * A from-scratch compiler from a numeric/boolean subset of Elm directly to a <b>WebAssembly</b>
 * binary module — no external assembler. It is a fourth backend alongside the Truffle interpreter,
 * the bytecode VM and the JavaScript compiler, and is differential-tested against them.
 *
 * <p>The supported subset is the closed, total {@code Int}/{@code Bool} fragment: integer literals,
 * {@code + - * //}, {@code negate}, {@code modBy}/{@code abs}, {@code let}, an inlined lambda
 * application {@code (\x -> body) arg}, {@code if}, comparisons ({@code < > <= >= == /=}) and the
 * boolean operators ({@code && || not}, {@code True}/{@code False}). Integers are 64-bit ({@code
 * i64}), matching the interpreter, so a host reads results as {@code BigInt}.
 *
 * <p>It also has a <b>heap</b>: a linear-memory bump allocator (which grows memory on demand, so
 * long lists and deep recursion don't trap on the first 64 KiB page) backs cons-lists (built with
 * list literals and {@code ::}, consumed by a {@code case} over {@code []} / {@code head :: tail}),
 * tuples, and <b>tagged custom types</b> — a value {@code Ctor a b} is a cell {@code {tag, a, b}}
 * whose tag is the constructor's index in its union, and a {@code case} over constructors loads the
 * tag word and dispatches, binding fields by offset (constructor-argument patterns must be
 * variable/wildcard — no nested matching). A heap value is an {@code i64} address, so values stay
 * uniformly {@code i64} on the stack. This lets recursive list functions and custom-type matching
 * (e.g. {@code area (Rect 3 4)}) compile and run in wasm.
 *
 * <p><b>First-class functions, closures and currying</b> work via a uniform closure value — a heap
 * block {@code {funcIdx, arity, count, slot…}} — and a generic {@code $apply} runtime. Every
 * function lives in a funcref table; a function used as a value (or a partial application) becomes an
 * under-applied closure, and applying one accumulates arguments until {@code count == arity}, when
 * {@code $apply} invokes it via {@code call_indirect} (dispatched on the arity). Lambdas are
 * lambda-lifted: each becomes a top-level function whose leading parameters are its captured locals,
 * and the lambda expression a closure capturing them. So higher-order code, partial application
 * ({@code inc = add 1}) and closures ({@code adder x = \\y -> x + y}) all run in wasm.
 *
 * <p><b>Strings and records</b> are <b>type-directed</b>: the backend runs Hindley–Milner inference
 * over the module and consults each expression's type (see {@code Infer.nodeTypes}). A string is a
 * heap object {@code {byteLength : i64, bytes…}} — literals allocate, {@code String.length} loads
 * the length word, and {@code ++}/{@code ==} call two hand-assembled runtime functions
 * ({@code $strConcat}, {@code $strEq}). Because string dispatch is static, {@code ++}/{@code ==}
 * need operands typed concretely as {@code String} at the use site (a polymorphic {@code
 * comparable}/{@code appendable} function does not carry that).
 *
 * <p><b>Records are self-describing</b> and fully <b>row-polymorphic</b>: a record is a heap block
 * {@code {count, fieldId…, value…}} that stores its field-name ids, so the {@code $recordGet} /
 * {@code $recordSet} runtime looks fields up by name — a function that knows only some of a record's
 * fields ({@code getX r = r.x}) works on any shape, with no need for a closed type.
 *
 * <p><b>Floats</b> are type-directed too: an {@code f64} is stored as its i64 bit pattern, so values
 * stay uniformly i64 on the stack and heap; literals and the arithmetic ({@code + - * /}),
 * comparisons, {@code negate} and the {@code toFloat}/{@code round}/{@code floor}/{@code
 * ceiling}/{@code truncate} conversions reinterpret to {@code f64} as needed.
 *
 * <p>A small <b>standard library</b> ({@link WasmPrelude}) — {@code List.map}/{@code foldl}/{@code
 * foldr}/{@code filter}/{@code length}/{@code sum}/{@code range}/{@code reverse}, {@code
 * Maybe}/{@code Result} helpers — is written in this same subset and prepended when a module uses it
 * ({@code Maybe}/{@code Result} constructors are built in). Booleans are first-class {@code i64}
 * values (0/1), so they can be stored in lists, returned and compared like any other value.
 *
 * <p>Memory is a growable bump allocator with a sound <b>arena reclamation</b> (see {@code
 * emitApp}): a call whose result is scalar and which consumes a heap argument has the heap pointer
 * reset afterwards, freeing everything it allocated — correct because the language is pure and a
 * scalar result holds no heap pointer. This keeps "reduce a structure, in a loop" programs bounded.
 * A general moving/mark-sweep collector would need object headers and root scanning (or WasmGC) and
 * remains future work; the other gap is the rest of the larger standard library (most {@code
 * String}/{@code Dict}/{@code Array} operations).
 */
public final class WasmCompiler {

  // Value types and opcodes (WebAssembly binary format).
  static final int I32 = 0x7F, I64 = 0x7E;

  private WasmCompiler() {}

  /** A compiled function: its name, parameter names (all i64) and body. */
  private record Func(String name, List<String> params, Expr body) {}

  /** Operators whose result is a {@code Bool}; in value position they widen the i32 0/1 to i64. */
  private static final Set<String> BOOL_OPS =
      Set.of("==", "/=", "<", ">", "<=", ">=", "&&", "||");

  /** Builtin constructor tags so {@code Maybe}/{@code Result} values work without a user
   *  declaration: each union's variants are tagged by position. */
  private static void registerBuiltinCtors(Map<String, Integer> ctorTag, Map<String, Integer> ctorArity) {
    ctorTag.put("Just", 0);
    ctorArity.put("Just", 1);
    ctorTag.put("Nothing", 1);
    ctorArity.put("Nothing", 0);
    ctorTag.put("Ok", 0);
    ctorArity.put("Ok", 1);
    ctorTag.put("Err", 1);
    ctorArity.put("Err", 1);
  }

  /** Compiles one expression into a module exporting {@code main : () -> i64}. */
  public static byte[] module(String expression) {
    return module(List.of(Parser.parseExpression(expression)));
  }

  /** Compiles several expressions into a module exporting {@code f0..fN}, each {@code () -> i64}. */
  public static byte[] module(List<Expr> expressions) {
    List<Func> funcs = new ArrayList<>();
    for (int i = 0; i < expressions.size(); i++) {
      funcs.add(new Func("f" + i, List.of(), pl.matsuo.elm.opt.ConstantFold.fold(expressions.get(i))));
    }
    return assemble(funcs, Map.of(), Map.of(), Map.of(), Map.of());
  }

  /**
   * Compiles all numeric top-level functions of a module to a wasm module, exporting each by name
   * (calls and recursion become wasm {@code call}s). This is what lets {@code fib} compile, so the
   * WASM backend can join the recursive benchmark and differential tests.
   */
  public static byte[] moduleFromSource(String source) {
    return moduleFromSource(source, pl.matsuo.elm.config.Extensions.STANDARD);
  }

  public static byte[] moduleFromSource(String source, pl.matsuo.elm.config.Extensions extensions) {
    if (extensions != null && extensions.generics()) {
      return moduleFromSources(List.of(source), extensions);
    }
    pl.matsuo.elm.ast.Module parsed = pl.matsuo.elm.parser.Parser.parseModule(source);
    pl.matsuo.elm.ast.Module folded =
        new pl.matsuo.elm.ast.Module(
            parsed.name(), parsed.exposing(), parsed.imports(),
            pl.matsuo.elm.opt.ConstantFold.foldDecls(parsed.decls()), parsed.pos());
    return compileModules(List.of(folded), wantsPrelude(source));
  }

  /**
   * Compiles a whole project — the entry module plus its (local or installed-package) dependency
   * modules — to one wasm binary. The modules' top-level functions are merged into a single
   * compilation unit (by simple name, the entry's first), so a cross-module call like {@code
   * Util.square} resolves to the compiled {@code square} (qualifiers are dropped at codegen). This is
   * what lets the WASM backend run code that imports other modules / installed packages.
   */
  public static byte[] moduleFromSources(List<String> sources) {
    return moduleFromSources(sources, pl.matsuo.elm.config.Extensions.STANDARD);
  }

  public static byte[] moduleFromSources(
      List<String> sources, pl.matsuo.elm.config.Extensions extensions) {
    List<pl.matsuo.elm.ast.Module> modules =
        extensions != null && extensions.generics()
            ? pl.matsuo.elm.generics.GenericElaborator.elaborateSources(sources, extensions)
            : sources.stream().map(pl.matsuo.elm.parser.Parser::parseModule).toList();
    boolean prelude = false;
    for (String s : sources) {
      prelude |= wantsPrelude(s);
    }
    return compileModules(modules, prelude);
  }

  /** Whether a source refers to a prelude (List/Maybe/Result/Basics/String) qualified name, or uses
   *  {@code ++} — which may be a list append, lowered to the prelude's {@code listAppend}. */
  private static boolean wantsPrelude(String source) {
    return source.contains("List.") || source.contains("Maybe.") || source.contains("Result.")
        || source.contains("Basics.") || source.contains("String.") || source.contains("Char.")
        || source.contains("Tuple.") || source.contains("++")
        // Bare Basics helpers defined in the prelude (max/min/clamp). Over-including the prelude is
        // harmless: a user definition of the same name wins, and unused helpers just aren't called.
        || source.contains("max") || source.contains("min") || source.contains("clamp");
  }

  private static byte[] compileModules(List<pl.matsuo.elm.ast.Module> modules, boolean wantPrelude) {
    List<Func> funcs = new ArrayList<>();
    // Custom-type constructors: each variant gets a tag (its index in the union) and an arity, so a
    // value `Ctor a b` is a heap cell {tag, a, b} and a `case` dispatches on the loaded tag word.
    Map<String, Integer> ctorTag = new HashMap<>();
    Map<String, Integer> ctorArity = new HashMap<>();
    registerBuiltinCtors(ctorTag, ctorArity); // Maybe/Result work without a user declaration
    // Merge every module's declarations into one unit (the entry module is first; later duplicates of
    // a name are dropped, so the entry's definitions win).
    List<Decl> decls = new ArrayList<>();
    List<pl.matsuo.elm.ast.Module.Import> imports = new ArrayList<>();
    for (pl.matsuo.elm.ast.Module m : modules) {
      decls.addAll(m.decls());
      imports.addAll(m.imports());
    }
    // Append only the transitively reachable standard-library prelude functions BEFORE inference,
    // using the statically cached AST (eliminates re-parsing and compiling ~85 unused helpers).
    if (wantPrelude) {
      decls.addAll(WasmPrelude.reachableDecls(decls));
    }
    for (Decl d : decls) {
      if (d instanceof Decl.Union u) {
        for (int i = 0; i < u.variants().size(); i++) {
          Decl.Union.Variant variant = u.variants().get(i);
          ctorTag.putIfAbsent(variant.name(), i);
          ctorArity.putIfAbsent(variant.name(), variant.args().size());
        }
      }
    }
    Set<String> defined = new HashSet<>();
    for (Decl d : decls) {
      if (d instanceof Decl.Value v && defined.add(v.name())) {
        DesugaredParams dp = desugarParams(v.params(), v.body());
        funcs.add(new Func(v.name(), dp.names(), dp.body()));
      }
    }
    // Constructor wrappers: for each constructor of arity n ≥ 1, a function
    // `$mk$Name p0 … p{n-1} = Name p0 … p{n-1}`. A bare or partially-applied constructor then
    // becomes a closure over this wrapper (the saturated call still inlines the cell directly).
    pl.matsuo.elm.error.Position synth = new pl.matsuo.elm.error.Position(1, 1, 0);
    for (Map.Entry<String, Integer> e : ctorArity.entrySet()) {
      int n = e.getValue();
      if (n == 0 || e.getKey().equals("True") || e.getKey().equals("False")) {
        continue;
      }
      List<String> ps = new ArrayList<>();
      Expr body = new Expr.Ctor(null, e.getKey(), synth);
      for (int i = 0; i < n; i++) {
        ps.add("$p" + i);
        body = new Expr.App(body, new Expr.Var(null, "$p" + i, synth), synth);
      }
      funcs.add(new Func("$mk$" + e.getKey(), ps, body));
    }
    // One synthetic module holding the merged declarations, for cross-module type inference.
    pl.matsuo.elm.ast.Module module =
        new pl.matsuo.elm.ast.Module(
            "Main", pl.matsuo.elm.ast.Module.Exposing.ALL, imports, decls,
            new pl.matsuo.elm.error.Position(1, 1, 0));
    // Per-expression inferred types power the type-directed codegen for records (and strings): the
    // compiler walks the same Expr instances, so an IdentityHashMap keyed by expression resolves
    // field layouts and operator overloads. Best-effort — if inference can't type the module we just
    // proceed without it (records/strings then fall back to "unsupported").
    Map<Expr, pl.matsuo.elm.types.Ty> nodeTypes;
    try {
      pl.matsuo.elm.types.Infer infer = new pl.matsuo.elm.types.Infer().enableNodeTypes();
      infer.inferModule(module, pl.matsuo.elm.types.Signatures.globals());
      nodeTypes = infer.nodeTypes();
    } catch (RuntimeException e) {
      nodeTypes = Map.of();
    }
    // Lambda-lift: every lambda becomes a top-level function (its captured locals lead its
    // parameters), and the lambda expression a closure that captures those locals. This, together
    // with the closure/$apply runtime, is what gives WASM closures and currying.
    Set<String> globalNames = new HashSet<>(ctorArity.keySet());
    for (Func f : funcs) {
      globalNames.add(f.name());
    }
    Map<Expr.Lambda, Lifted> lifted = new java.util.IdentityHashMap<>();
    funcs = liftLambdas(funcs, globalNames, lifted);
    return assemble(funcs, ctorTag, ctorArity, nodeTypes, lifted);
  }

  /** A lambda lifted to a top-level function: the function's name, its total arity (captures + own
   *  params) and the captured local names, in the order they lead the lifted parameter list. */
  record Lifted(String name, int arity, List<String> captures) {}

  /** A function's parameters reduced to plain variable names, with the body wrapped in a {@code case}
   *  for each destructuring parameter. */
  record DesugaredParams(List<String> names, Expr body) {}

  /** Turns destructuring parameters ({@code f (a, b) = …}, {@code \(Just x) -> …}) into fresh
   *  variable parameters whose body is wrapped in {@code case <fresh> of <pattern> -> …} — the
   *  decision-tree matcher then binds the pattern. Plain variable parameters pass through unchanged. */
  private static DesugaredParams desugarParams(List<Pattern> params, Expr body) {
    List<String> names = new ArrayList<>();
    Expr wrapped = body;
    pl.matsuo.elm.error.Position pos = new pl.matsuo.elm.error.Position(1, 1, 0);
    for (int i = 0; i < params.size(); i++) {
      Pattern p = params.get(i);
      if (p instanceof Pattern.Var pv) {
        names.add(pv.name());
      } else {
        String fresh = "$arg" + i;
        names.add(fresh);
        wrapped =
            new Expr.Case(
                new Expr.Var(null, fresh, pos),
                List.of(new Expr.Case.Branch(p, wrapped)),
                pos);
      }
    }
    return new DesugaredParams(names, wrapped);
  }

  /**
   * Replaces lambdas with lifted top-level functions. Each lambda gets a fresh {@code $lamN}
   * function whose parameters are its captured free variables followed by its own parameters; the
   * lambda site records the mapping so the compiler can emit a closure capturing those locals.
   * Nested lambdas are handled by processing the lifted functions' bodies in turn.
   */
  private static List<Func> liftLambdas(
      List<Func> userFuncs, Set<String> globalNames, Map<Expr.Lambda, Lifted> out) {
    List<Func> all = new ArrayList<>(userFuncs);
    java.util.Deque<Func> work = new java.util.ArrayDeque<>(userFuncs);
    int counter = 0;
    while (!work.isEmpty()) {
      Func f = work.poll();
      List<Expr.Lambda> lambdas = new ArrayList<>();
      collectTopLambdas(f.body(), lambdas);
      for (Expr.Lambda lam : lambdas) {
        // Destructuring lambda parameters become fresh names with the body wrapped in a `case`.
        DesugaredParams dp = desugarParams(lam.params(), lam.body());
        List<String> params = dp.names();
        Expr lamBody = dp.body();
        Set<String> free = new java.util.LinkedHashSet<>();
        addFree(lamBody, new HashSet<>(params), free);
        free.removeAll(globalNames);
        List<String> captures = new ArrayList<>(free);
        String name = "$lam" + (counter++);
        List<String> liftedParams = new ArrayList<>(captures);
        liftedParams.addAll(params);
        Func lifted = new Func(name, liftedParams, lamBody);
        all.add(lifted);
        work.add(lifted);
        out.put(lam, new Lifted(name, captures.size() + params.size(), captures));
      }
    }
    return all;
  }

  /** Adds the lambdas in {@code e} that are not nested inside another lambda (those belong to the
   *  inner lambda's lifted function and are handled when it is processed). */
  private static void collectTopLambdas(Expr e, List<Expr.Lambda> out) {
    switch (e) {
      case Expr.Lambda lam -> out.add(lam); // do not descend; its body is the lifted function's
      case Expr.App a -> {
        collectTopLambdas(a.fn(), out);
        collectTopLambdas(a.arg(), out);
      }
      case Expr.BinOp b -> {
        collectTopLambdas(b.left(), out);
        collectTopLambdas(b.right(), out);
      }
      case Expr.If i -> {
        collectTopLambdas(i.cond(), out);
        collectTopLambdas(i.thenBranch(), out);
        collectTopLambdas(i.elseBranch(), out);
      }
      case Expr.Negate n -> collectTopLambdas(n.operand(), out);
      case Expr.Let let -> {
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            collectTopLambdas(v.body(), out);
          }
        }
        collectTopLambdas(let.body(), out);
      }
      case Expr.Case c -> {
        collectTopLambdas(c.scrutinee(), out);
        c.branches().forEach(br -> collectTopLambdas(br.body(), out));
      }
      case Expr.ListLit l -> l.items().forEach(x -> collectTopLambdas(x, out));
      case Expr.Tuple t -> t.items().forEach(x -> collectTopLambdas(x, out));
      case Expr.Record r -> r.fields().forEach(fld -> collectTopLambdas(fld.value(), out));
      case Expr.RecordAccess a -> collectTopLambdas(a.target(), out);
      case Expr.RecordUpdate u -> u.fields().forEach(fld -> collectTopLambdas(fld.value(), out));
      default -> {}
    }
  }

  /** Accumulates the free lowercase variable names of {@code e} given the currently-bound names. */
  private static void addFree(Expr e, Set<String> bound, Set<String> out) {
    switch (e) {
      case Expr.Var v -> {
        if (v.module() == null && !v.name().isEmpty() && Character.isLowerCase(v.name().charAt(0))
            && !bound.contains(v.name())) {
          out.add(v.name());
        }
      }
      case Expr.App a -> {
        addFree(a.fn(), bound, out);
        addFree(a.arg(), bound, out);
      }
      case Expr.BinOp b -> {
        addFree(b.left(), bound, out);
        addFree(b.right(), bound, out);
      }
      case Expr.If i -> {
        addFree(i.cond(), bound, out);
        addFree(i.thenBranch(), bound, out);
        addFree(i.elseBranch(), bound, out);
      }
      case Expr.Negate n -> addFree(n.operand(), bound, out);
      case Expr.Lambda lam -> {
        Set<String> inner = new HashSet<>(bound);
        for (Pattern p : lam.params()) {
          patternVars(p, inner);
        }
        addFree(lam.body(), inner, out);
      }
      case Expr.Let let -> {
        Set<String> inner = new HashSet<>(bound);
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            inner.add(v.name());
          }
        }
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            Set<String> defScope = new HashSet<>(inner);
            for (Pattern p : v.params()) {
              patternVars(p, defScope);
            }
            addFree(v.body(), defScope, out);
          }
        }
        addFree(let.body(), inner, out);
      }
      case Expr.Case c -> {
        addFree(c.scrutinee(), bound, out);
        for (Expr.Case.Branch br : c.branches()) {
          Set<String> inner = new HashSet<>(bound);
          patternVars(br.pattern(), inner);
          addFree(br.body(), inner, out);
        }
      }
      case Expr.ListLit l -> l.items().forEach(x -> addFree(x, bound, out));
      case Expr.Tuple t -> t.items().forEach(x -> addFree(x, bound, out));
      case Expr.Record r -> r.fields().forEach(fld -> addFree(fld.value(), bound, out));
      case Expr.RecordAccess a -> addFree(a.target(), bound, out);
      case Expr.RecordUpdate u -> {
        if (!bound.contains(u.base())) {
          out.add(u.base());
        }
        u.fields().forEach(fld -> addFree(fld.value(), bound, out));
      }
      default -> {}
    }
  }

  /** Adds the names a pattern binds to {@code bound}. */
  private static void patternVars(Pattern p, Set<String> bound) {
    switch (p) {
      case Pattern.Var v -> bound.add(v.name());
      case Pattern.Alias a -> {
        bound.add(a.name());
        patternVars(a.pattern(), bound);
      }
      case Pattern.Ctor c -> c.args().forEach(x -> patternVars(x, bound));
      case Pattern.Tuple t -> t.items().forEach(x -> patternVars(x, bound));
      case Pattern.ListPat l -> l.items().forEach(x -> patternVars(x, bound));
      case Pattern.Cons cs -> {
        patternVars(cs.head(), bound);
        patternVars(cs.tail(), bound);
      }
      case Pattern.RecordPat r -> bound.addAll(r.fields());
      default -> {}
    }
  }

  // --- per-function code generation --------------------------------------

  /**
   * Interned static data pool placed at the start of linear memory (address 16, 8-byte aligned)
   * before {@code $hp}. Immutable string literals and nullary custom-type constructors live here so
   * evaluating them emits a single {@code i64.const addr} with zero runtime allocation.
   */
  private static final class StaticData {
    static final int BASE = 16;
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private final Map<String, Integer> strings = new HashMap<>();
    private final Map<Integer, Integer> nullaryTags = new HashMap<>();

    int stringAddr(String s) {
      Integer existing = strings.get(s);
      if (existing != null) return existing;
      int addr = BASE + buf.size();
      byte[] utf8 = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
      writeI64LE(utf8.length);
      buf.writeBytes(utf8);
      pad8();
      strings.put(s, addr);
      return addr;
    }

    int nullaryCtorAddr(int tag) {
      Integer existing = nullaryTags.get(tag);
      if (existing != null) return existing;
      int addr = BASE + buf.size();
      writeI64LE(tag);
      nullaryTags.put(tag, addr);
      return addr;
    }

    int size() {
      return buf.size();
    }

    byte[] toByteArray() {
      return buf.toByteArray();
    }

    private void writeI64LE(long v) {
      for (int i = 0; i < 8; i++) buf.write((int) ((v >>> (8 * i)) & 0xFF));
    }

    private void pad8() {
      int rem = buf.size() & 7;
      if (rem != 0) {
        for (int i = rem; i < 8; i++) buf.write(0);
      }
    }
  }

  private static final class FunctionGen {
    private final Map<String, Integer> locals = new HashMap<>(); // name -> local index
    private final Map<String, int[]> funcs; // function name -> {index, arity}
    private final Map<String, Integer> ctorTag; // constructor name -> tag (index in its union)
    private final Map<String, Integer> ctorArity; // constructor name -> number of fields
    private final Map<Integer, Integer> arityType; // call arity -> wasm type index (for call_indirect)
    private final Map<Expr, pl.matsuo.elm.types.Ty> nodeTypes; // inferred type per expression
    private final Map<Expr.Lambda, Lifted> lifted; // lambda -> its lifted top-level function
    private final Map<String, Integer> fieldIds; // record field name -> small global id (shared)
    private final StaticData staticData;
    private final String currentFuncName;
    private int localCount; // all locals are i64; params occupy 0..numParams-1
    private final int numParams;
    private final ByteArrayOutputStream code = new ByteArrayOutputStream();

    FunctionGen(
        String currentFuncName,
        Map<String, int[]> funcs,
        List<String> params,
        Map<String, Integer> ctorTag,
        Map<String, Integer> ctorArity,
        Map<Integer, Integer> arityType,
        Map<Expr, pl.matsuo.elm.types.Ty> nodeTypes,
        Map<Expr.Lambda, Lifted> lifted,
        Map<String, Integer> fieldIds,
        StaticData staticData) {
      this.currentFuncName = currentFuncName;
      this.funcs = funcs;
      this.ctorTag = ctorTag;
      this.ctorArity = ctorArity;
      this.arityType = arityType;
      this.nodeTypes = nodeTypes;
      this.lifted = lifted;
      this.fieldIds = fieldIds;
      this.staticData = staticData;
      this.numParams = params.size();
      for (int i = 0; i < params.size(); i++) {
        locals.put(params.get(i), i);
      }
      this.localCount = params.size();
    }

    /** Compiles an Int-typed expression into a complete code entry (locals + body + end). */
    byte[] compile(Expr e) {
      tailExpr(e); // the body is in tail position: a direct self/other call becomes a return_call
      // Locals declaration covers only the non-parameter locals; params are implicit (0..n-1).
      int extra = localCount - numParams;
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      if (extra == 0) {
        body.write(0x00); // no local groups
      } else {
        body.write(0x01); // one group
        leb(body, extra);
        body.write(I64);
      }
      byte[] c = code.toByteArray();
      body.write(c, 0, c.length);
      body.write(0x0B); // end
      ByteArrayOutputStream entry = new ByteArrayOutputStream();
      leb(entry, body.size());
      byte[] b = body.toByteArray();
      entry.write(b, 0, b.length);
      return entry.toByteArray();
    }

    private int local(String name) {
      return locals.computeIfAbsent(name, n -> localCount++);
    }

    private int freshLocal() {
      return localCount++;
    }

    /** Emits code leaving an i64 (the value of an Int-typed expression) on the stack. */
    private void intExpr(Expr e) {
      switch (e) {
        case Expr.IntLit lit -> {
          if (isFloat(lit)) {
            // A numeric literal inference resolved to Float (e.g. a Float record field).
            emitFloatConst(lit.value());
          } else {
            code.write(0x42); // i64.const
            sleb(code, lit.value());
          }
        }
        case Expr.FloatLit lit -> emitFloatConst(lit.value());
        case Expr.CharLit lit -> {
          code.write(0x42); // i64.const (a Char is its Unicode code point)
          sleb(code, lit.codePoint());
        }
        case Expr.Negate n -> {
          if (isFloat(n)) {
            pushF64(n.operand());
            code.write(0x9A); // f64.neg
            code.write(0xBD); // back to i64 bits
          } else {
            code.write(0x42);
            sleb(code, 0);
            intExpr(n.operand());
            code.write(0x7D); // i64.sub  (0 - x)
          }
        }
        case Expr.BinOp b -> intBinOp(b);
        case Expr.If iff -> {
          boolExpr(iff.cond());
          code.write(0x04); // if
          code.write(I64); // -> i64
          intExpr(iff.thenBranch());
          code.write(0x05); // else
          intExpr(iff.elseBranch());
          code.write(0x0B); // end
        }
        case Expr.Let let -> {
          for (Decl d : let.defs()) {
            if (d instanceof Decl.Value v && v.params().isEmpty()) {
              int idx = local(v.name());
              intExpr(v.body());
              code.write(0x21); // local.set
              leb(code, idx);
            } else {
              throw unsupported("let definition with parameters");
            }
          }
          intExpr(let.body());
        }
        case Expr.Var v -> {
          String name = resolvedName(v); // maps qualified stdlib names (List.map) to prelude funcs
          Integer idx = locals.get(name);
          if (idx != null) {
            code.write(0x20); // local.get
            leb(code, idx);
          } else if (funcs.containsKey(name) && funcs.get(name)[1] == 0) {
            code.write(0x10); // call (a zero-arg top-level value)
            leb(code, funcs.get(name)[0]);
          } else if (funcs.containsKey(name)) {
            // A top-level function used as a first-class value: an un-applied closure over it.
            makeClosure(funcs.get(name)[0], funcs.get(name)[1], List.of());
          } else {
            throw unsupported("variable " + (v.module() == null ? "" : v.module() + ".") + v.name());
          }
        }
        case Expr.App app -> emitApp(app);
        case Expr.ListLit l -> emitList(l.items(), 0);
        case Expr.Tuple t -> emitTuple(t.items());
        // Booleans are first-class i64 values (0/1), so they can be stored, returned and compared.
        case Expr.Ctor c when c.name().equals("True") -> { code.write(0x42); sleb(code, 1); }
        case Expr.Ctor c when c.name().equals("False") -> { code.write(0x42); sleb(code, 0); }
        case Expr.Ctor c when ctorTag.containsKey(c.name()) -> {
          int n = ctorArity.getOrDefault(c.name(), 0);
          if (n == 0) {
            emitCtor(c.name(), List.of()); // a nullary constructor is just its tagged cell
          } else {
            // A constructor used as a value: a closure over its wrapper (apply args later).
            makeClosure(funcs.get("$mk$" + c.name())[0], n, List.of());
          }
        }
        case Expr.Case c -> intCase(c, this::intExpr);
        case Expr.Record r -> emitRecord(r);
        case Expr.RecordAccess a -> emitRecordAccess(a);
        case Expr.RecordUpdate u -> emitRecordUpdate(u);
        case Expr.StrLit s -> emitStringLit(s.value());
        case Expr.Lambda lam -> {
          Lifted l = lifted.get(lam);
          if (l == null) {
            throw unsupported("lambda (not lifted)");
          }
          emitClosure(l);
        }
        default -> throw unsupported(e.getClass().getSimpleName());
      }
    }

    // --- heap: cons-lists and tuples live in linear memory via a bump allocator -------------
    // A list value is an i64: 0 means [], a non-zero value is the address of a 2-word cons cell
    // {head, tail}. A tuple of arity n is the address of n contiguous i64 words. The pointer is
    // carried as an i64 (zero-extended address) so every value stays a uniform i64 on the stack.

    /** Builds the cons chain for {@code items[i..]}, leaving its i64 pointer (0 for the empty tail). */
    private void emitList(List<Expr> items, int i) {
      if (i >= items.size()) {
        code.write(0x42); // i64.const 0  -> Nil
        sleb(code, 0);
        return;
      }
      emitCons(() -> intExpr(items.get(i)), () -> emitList(items, i + 1));
    }

    /** Allocates a 2-word cons cell {head, tail}, leaving its address (as i64) on the stack. */
    private void emitCons(Runnable head, Runnable tail) {
      int addr = freshLocal(); // i64 local holding the zero-extended cell address
      code.write(0x23);
      leb(code, 0); // global.get $hp (i32)
      code.write(0xAD); // i64.extend_i32_u
      code.write(0x21);
      leb(code, addr); // local.set addr
      bumpHeap(16);
      store(addr, 0, head);
      store(addr, 8, tail);
      code.write(0x20);
      leb(code, addr); // local.get addr -> the i64 pointer
    }

    /** Allocates {@code items.size()} contiguous words, leaving the tuple's address (as i64). */
    private void emitTuple(List<Expr> items) {
      int addr = freshLocal();
      code.write(0x23);
      leb(code, 0);
      code.write(0xAD);
      code.write(0x21);
      leb(code, addr);
      bumpHeap(items.size() * 8);
      for (int j = 0; j < items.size(); j++) {
        int item = j;
        store(addr, j * 8, () -> intExpr(items.get(item)));
      }
      code.write(0x20);
      leb(code, addr);
    }

    /**
     * Emits {@code $hp += n} (the global heap pointer, an i32) and then grows linear memory by
     * <em>as many pages as needed</em> if the new pointer has passed the current capacity. Computing
     * the exact deficit (rather than always growing one page) means a single allocation larger than a
     * 64 KiB page — a big string or list literal — no longer overruns capacity and traps; small
     * allocations still grow exactly one page. This keeps heap-heavy, long-running programs sound.
     */
    private void bumpHeap(int n) {
      code.write(0x23);
      leb(code, 0); // global.get $hp
      code.write(0x41);
      sleb(code, n); // i32.const n
      code.write(0x6A); // i32.add
      code.write(0x24);
      leb(code, 0); // global.set $hp
      // Fast check against cached byte limit global $hlim (global 1); slow path calls $growHeap.
      code.write(0x23);
      leb(code, 0); // global.get $hp
      code.write(0x23);
      leb(code, 1); // global.get $hlim
      code.write(0x4B); // i32.gt_u
      code.write(0x04);
      code.write(0x40); // if (void)
      code.write(0x10);
      leb(code, funcs.get("$growHeap")[0]);
      code.write(0x1A); // drop
      code.write(0x0B); // end
    }

    /** Stores the i64 produced by {@code value} at word offset {@code off} of cell {@code addrLocal}. */
    private void store(int addrLocal, int off, Runnable value) {
      code.write(0x20);
      leb(code, addrLocal); // local.get addr (i64)
      code.write(0xA7); // i32.wrap_i64 -> address
      value.run(); // i64 value
      code.write(0x37); // i64.store
      leb(code, 3); // align = 2^3 = 8
      leb(code, off);
    }

    /** Loads the i64 word at offset {@code off} of the cell whose i64 address is in {@code addrLocal}. */
    private void load(int addrLocal, int off) {
      code.write(0x20);
      leb(code, addrLocal);
      code.write(0xA7); // i32.wrap_i64
      code.write(0x29); // i64.load
      leb(code, 3);
      leb(code, off);
    }

    /** Allocates a custom-type value: a cell {tag, field0, field1, …}, leaving its address (i64). */
    private void emitCtor(String name, List<Expr> args) {
      if (args.size() != ctorArity.getOrDefault(name, -1)) {
        throw unsupported("partially-applied constructor " + name);
      }
      int tag = ctorTag.get(name);
      if (args.isEmpty()) {
        // Nullary constructor: interned immutable cell in static data (zero heap allocation).
        code.write(0x42);
        sleb(code, staticData.nullaryCtorAddr(tag));
        return;
      }
      int addr = freshLocal();
      code.write(0x23);
      leb(code, 0);
      code.write(0xAD);
      code.write(0x21);
      leb(code, addr);
      bumpHeap(8 * (1 + args.size()));
      store(
          addr,
          0,
          () -> {
            code.write(0x42); // i64.const tag
            sleb(code, tag);
          });
      for (int j = 0; j < args.size(); j++) {
        int arg = j;
        store(addr, (1 + j) * 8, () -> intExpr(args.get(arg)));
      }
      code.write(0x20);
      leb(code, addr);
    }

    // --- records: a heap block of one i64 word per field, in canonical (name-sorted) order ------
    // Layout: {count:i64, fieldId_0..fieldId_{n-1}, value_0..value_{n-1}} (fields name-sorted). The
    // stored field-name ids make access and update look fields up by name at runtime, so even a
    // row-polymorphic function — which knows only some of a record's fields — resolves correctly.

    /** A small global integer id for a field name (shared across the module via {@code fieldIds}). */
    private int fieldId(String name) {
      return fieldIds.computeIfAbsent(name, k -> fieldIds.size());
    }

    /** Allocates a self-describing record literal; leaves the i64 pointer. */
    private void emitRecord(Expr.Record rec) {
      List<Expr.Record.Field> fs = new ArrayList<>(rec.fields());
      fs.sort(java.util.Comparator.comparing(Expr.Record.Field::name));
      int n = fs.size();
      int addr = freshLocal();
      code.write(0x23);
      leb(code, 0);
      code.write(0xAD);
      code.write(0x21);
      leb(code, addr);
      bumpHeap((1 + 2 * n) * 8);
      store(addr, 0, () -> { code.write(0x42); sleb(code, n); }); // count
      for (int j = 0; j < n; j++) {
        int id = fieldId(fs.get(j).name());
        store(addr, (1 + j) * 8, () -> { code.write(0x42); sleb(code, id); }); // field id
      }
      for (int j = 0; j < n; j++) {
        int jj = j;
        store(addr, (1 + n + j) * 8, () -> intExpr(fs.get(jj).value())); // value
      }
      code.write(0x20);
      leb(code, addr);
    }

    /** Returns sorted field names when {@code e} has a closed record type, else null. */
    private List<String> closedRecordFields(Expr e) {
      pl.matsuo.elm.types.Ty t = nodeTypes.get(e);
      if (t != null) t = pl.matsuo.elm.types.Types.prune(t);
      if (t instanceof pl.matsuo.elm.types.Ty.Record rec && rec.tail() == null) {
        List<String> names = new ArrayList<>(rec.fields().keySet());
        names.sort(String::compareTo);
        return names;
      }
      return null;
    }

    /** Loads {@code target.field}: direct offset {@code i64.load} for closed records, else {@code $recordGet}. */
    private void emitRecordAccess(Expr.RecordAccess acc) {
      List<String> closed = closedRecordFields(acc.target());
      if (closed != null) {
        int idx = closed.indexOf(acc.field());
        if (idx >= 0) {
          intExpr(acc.target());
          code.write(0xA7); // i32.wrap_i64
          code.write(0x29); // i64.load
          leb(code, 3);
          leb(code, (1 + closed.size() + idx) * 8);
          return;
        }
      }
      intExpr(acc.target()); // i64 record pointer
      code.write(0x42); // i64.const fieldId
      sleb(code, fieldId(acc.field()));
      code.write(0x10); // call $recordGet
      leb(code, funcs.get("$recordGet")[0]);
    }

    /** {@code { base | f = v, … }}: single-pass copy+patch for closed records, else {@code $recordSet}. */
    private void emitRecordUpdate(Expr.RecordUpdate up) {
      List<String> closed = closedRecordFields(up);
      if (closed != null) {
        int n = closed.size();
        int bytes = (1 + 2 * n) * 8;
        int src = freshLocal();
        int dst = freshLocal();
        Integer baseLocal = locals.get(up.base());
        if (baseLocal != null) {
          code.write(0x20);
          leb(code, baseLocal);
        } else if (funcs.containsKey(up.base()) && funcs.get(up.base())[1] == 0) {
          code.write(0x10);
          leb(code, funcs.get(up.base())[0]);
        } else {
          throw unsupported("record update of non-local '" + up.base() + "'");
        }
        code.write(0x21);
        leb(code, src);
        code.write(0x23);
        leb(code, 0);
        code.write(0xAD);
        code.write(0x21);
        leb(code, dst);
        bumpHeap(bytes);
        // memory.copy(dst, src, bytes)
        code.write(0x20); leb(code, dst); code.write(0xA7);
        code.write(0x20); leb(code, src); code.write(0xA7);
        code.write(0x41); sleb(code, bytes);
        code.write(0xFC); leb(code, 10); code.write(0x00); code.write(0x00);
        for (Expr.Record.Field f : up.fields()) {
          int idx = closed.indexOf(f.name());
          if (idx >= 0) {
            store(dst, (1 + n + idx) * 8, () -> intExpr(f.value()));
          }
        }
        code.write(0x20);
        leb(code, dst);
        return;
      }
      Integer baseLocal = locals.get(up.base());
      if (baseLocal != null) {
        code.write(0x20);
        leb(code, baseLocal); // a local record pointer
      } else if (funcs.containsKey(up.base()) && funcs.get(up.base())[1] == 0) {
        code.write(0x10); // call a zero-arg top-level record value
        leb(code, funcs.get(up.base())[0]);
      } else {
        throw unsupported("record update of non-local '" + up.base() + "'");
      }
      for (Expr.Record.Field f : up.fields()) {
        code.write(0x42); // i64.const fieldId
        sleb(code, fieldId(f.name()));
        intExpr(f.value());
        code.write(0x10); // call $recordSet(rec, id, value) -> new record
        leb(code, funcs.get("$recordSet")[0]);
      }
    }

    // --- strings: a heap/static object {byteLength : i64, bytes…}; value is the i64 pointer -----

    /** Emits a pointer to an interned static string literal (zero runtime allocation). */
    private void emitStringLit(String s) {
      code.write(0x42); // i64.const addr
      sleb(code, staticData.stringAddr(s));
    }

    /** Whether the recorded type of {@code e} is {@code String}. */
    private boolean isString(Expr e) {
      return nodeTypes.get(e) instanceof pl.matsuo.elm.types.Ty.Con c
          && c.name().equals("String")
          && c.args().isEmpty();
    }

    /** Whether the recorded type of {@code e} is {@code List _} (so {@code ++} means list append). */
    private boolean isList(Expr e) {
      return nodeTypes.get(e) instanceof pl.matsuo.elm.types.Ty.Con c
          && c.name().equals("List")
          && c.args().size() == 1;
    }

    // --- floats: an f64 stored as its i64 bit pattern, so values stay uniformly i64 -------------
    // Arithmetic/comparison reinterpret the bits to f64 (0xBF), compute, and (for results) back to
    // i64 (0xBD). Whether an expression is a Float is read from its inferred type.

    /** Whether the recorded type of {@code e} is {@code Float}. */
    private boolean isFloat(Expr e) {
      return nodeTypes.get(e) instanceof pl.matsuo.elm.types.Ty.Con c
          && c.name().equals("Float")
          && c.args().isEmpty();
    }

    /** Leaves an f64 on the stack: evaluates {@code e} (an i64 bit pattern) and reinterprets it. */
    private void pushF64(Expr e) {
      intExpr(e);
      code.write(0xBF); // f64.reinterpret_i64
    }

    /** Pushes a bare f64 constant (8 little-endian bytes) onto the stack. */
    private void emitRawF64Const(double v) {
      code.write(0x44); // f64.const
      long bits = Double.doubleToRawLongBits(v);
      for (int i = 0; i < 8; i++) {
        code.write((int) ((bits >> (8 * i)) & 0xFF));
      }
    }

    /** Pushes the f64 constant {@code v} as its i64 bit pattern (the uniform value representation). */
    private void emitFloatConst(double v) {
      emitRawF64Const(v);
      code.write(0xBD); // i64.reinterpret_f64
    }

    /** Dispatches a {@code case} to the list or the custom-type compiler by its branch patterns. */
    /**
     * Compiles an expression in <b>tail position</b>: a direct, exactly-applied call to a top-level
     * function becomes a {@code return_call} (reusing the current frame), so recursive Elm runs at
     * any depth instead of overflowing the wasm call stack. Tail position flows through {@code if}
     * branches, {@code let} bodies and {@code case} branches; anything else falls back to the
     * ordinary value-leaving compilation (and is returned implicitly at the function's end).
     */
    private void tailExpr(Expr e) {
      switch (e) {
        case Expr.If iff -> {
          boolExpr(iff.cond());
          code.write(0x04);
          code.write(I64); // if -> i64
          tailExpr(iff.thenBranch());
          code.write(0x05);
          tailExpr(iff.elseBranch());
          code.write(0x0B);
        }
        case Expr.Let let -> {
          for (Decl d : let.defs()) {
            if (d instanceof Decl.Value v && v.params().isEmpty()) {
              int idx = local(v.name());
              intExpr(v.body());
              code.write(0x21);
              leb(code, idx);
            } else {
              throw unsupported("let definition with parameters");
            }
          }
          tailExpr(let.body());
        }
        case Expr.Case c -> intCase(c, this::tailExpr);
        case Expr.App app -> tailApp(app);
        default -> intExpr(e);
      }
    }

    /** A direct, exactly-applied call to a known top-level function in tail position emits {@code
     *  return_call}; anything else is left to the ordinary {@link #intApp}. */
    private void tailApp(Expr.App app) {
      List<Expr> args = new ArrayList<>();
      Expr head = app;
      while (head instanceof Expr.App a) {
        args.add(0, a.arg());
        head = a.fn();
      }
      if (head instanceof Expr.Var v
          && funcs.containsKey(resolvedName(v))
          && !locals.containsKey(resolvedName(v))
          && funcs.get(resolvedName(v))[1] == args.size()
          && (resolvedName(v).equals(currentFuncName) || !arenaResettable(app))) {
        // Direct saturated tail call: self-recursion always uses return_call (O(1) stack);
        // non-self calls skip return_call only when they construct a fresh heap arg to reclaim.
        for (Expr arg : args) {
          intExpr(arg);
        }
        code.write(0x12); // return_call
        leb(code, funcs.get(resolvedName(v))[0]);
        return;
      }
      // Otherwise go through emitApp so arena reclamation still runs (a tail call could not reset
      // the heap pointer afterwards). Builtins/ctors/partial/closures land here too.
      emitApp(app);
    }

    /**
     * Compiles a {@code case} as a decision tree. The scrutinee is held in a local; each branch is
     * wrapped in a {@code $matched}(i64)/{@code $fail}(void) block pair — the pattern's tests
     * {@code br_if $fail} on any mismatch (bindings happen inline as the value is taken apart), and on
     * a full match the body runs and {@code br}s out with its value; a failed branch falls through to
     * the next. This handles every pattern shape, including <b>nested</b> and refutable sub-patterns.
     */
    private void intCase(Expr.Case c, java.util.function.Consumer<Expr> body) {
      int s = freshLocal();
      intExpr(c.scrutinee());
      code.write(0x21);
      leb(code, s); // local.set scrutinee
      emitMatch(c.branches(), 0, s, body);
    }

    private void emitMatch(
        List<Expr.Case.Branch> branches, int idx, int s, java.util.function.Consumer<Expr> body) {
      if (idx >= branches.size()) {
        code.write(0x00); // unreachable: a well-typed case is exhaustive
        return;
      }
      Expr.Case.Branch br = branches.get(idx);
      code.write(0x02);
      code.write(I64); // block (result i64) -- $matched
      code.write(0x02);
      code.write(0x40); // block -- $fail (br 0 here on a mismatch)
      emitPatternTest(s, br.pattern());
      body.accept(br.body());
      code.write(0x0C);
      leb(code, 1); // br $matched (success)
      code.write(0x0B); // end $fail
      emitMatch(branches, idx + 1, s, body); // the else: try the next branch
      code.write(0x0B); // end $matched
    }

    /** Tests {@code pattern} against the value in local {@code scrut}, emitting {@code br_if 0} (to the
     *  enclosing {@code $fail} block) on any mismatch and binding the pattern's variables inline. No
     *  blocks are opened here, so every {@code br_if} targets {@code $fail}. */
    private void emitPatternTest(int scrut, Pattern pattern) {
      switch (pattern) {
        case Pattern.Var v -> {
          code.write(0x20);
          leb(code, scrut);
          code.write(0x21);
          leb(code, local(v.name())); // bind the whole value
        }
        case Pattern.Wildcard ignored -> {}
        case Pattern.Unit ignored -> {}
        case Pattern.IntLit lit -> emitScalarTest(scrut, lit.value());
        case Pattern.CharLit lit -> emitScalarTest(scrut, lit.codePoint());
        case Pattern.StrLit lit -> {
          code.write(0x20);
          leb(code, scrut);
          emitStringLit(lit.value());
          code.write(0x10); // call $strEq -> i64 (1 if equal)
          leb(code, funcs.get("$strEq")[0]);
          code.write(0x50); // i64.eqz -> 1 if NOT equal
          code.write(0x0D);
          leb(code, 0); // br_if $fail
        }
        case Pattern.Ctor ctor -> {
          load(scrut, 0); // tag word
          code.write(0x42);
          sleb(code, ctorTag.get(ctor.name())); // i64.const tag
          code.write(0x52); // i64.ne
          code.write(0x0D);
          leb(code, 0); // br_if $fail
          for (int i = 0; i < ctor.args().size(); i++) {
            int f = freshLocal();
            load(scrut, (1 + i) * 8); // field i at word 1+i
            code.write(0x21);
            leb(code, f);
            emitPatternTest(f, ctor.args().get(i));
          }
        }
        case Pattern.Tuple t -> {
          for (int i = 0; i < t.items().size(); i++) {
            int f = freshLocal();
            load(scrut, i * 8);
            code.write(0x21);
            leb(code, f);
            emitPatternTest(f, t.items().get(i));
          }
        }
        case Pattern.RecordPat r -> {
          for (String field : r.fields()) {
            code.write(0x20);
            leb(code, scrut);
            code.write(0x42);
            sleb(code, fieldId(field));
            code.write(0x10); // call $recordGet
            leb(code, funcs.get("$recordGet")[0]);
            code.write(0x21);
            leb(code, local(field));
          }
        }
        case Pattern.ListPat lp -> {
          if (lp.items().isEmpty()) {
            code.write(0x20);
            leb(code, scrut);
            code.write(0x50); // i64.eqz (1 if []),
            code.write(0x45); // i32.eqz -> 1 if NOT []
            code.write(0x0D);
            leb(code, 0); // br_if $fail
          } else {
            // [a, b, …] is a :: [b, …] — reuse the cons logic.
            emitPatternTest(
                scrut,
                new Pattern.Cons(
                    lp.items().get(0),
                    new Pattern.ListPat(lp.items().subList(1, lp.items().size()))));
          }
        }
        case Pattern.Cons cons -> {
          code.write(0x20);
          leb(code, scrut);
          code.write(0x50); // i64.eqz (1 if [])
          code.write(0x0D);
          leb(code, 0); // br_if $fail — a cons can't match []
          int h = freshLocal();
          load(scrut, 0);
          code.write(0x21);
          leb(code, h);
          emitPatternTest(h, cons.head());
          int t = freshLocal();
          load(scrut, 8);
          code.write(0x21);
          leb(code, t);
          emitPatternTest(t, cons.tail());
        }
        case Pattern.Alias a -> {
          code.write(0x20);
          leb(code, scrut);
          code.write(0x21);
          leb(code, local(a.name())); // bind the whole value
          emitPatternTest(scrut, a.pattern());
        }
        default -> throw unsupported("case pattern in WASM: " + pattern.getClass().getSimpleName());
      }
    }

    /** {@code if scrut != value then br $fail} — a scalar (Int/Char) literal test. */
    private void emitScalarTest(int scrut, long value) {
      code.write(0x20);
      leb(code, scrut);
      code.write(0x42);
      sleb(code, value);
      code.write(0x52); // i64.ne
      code.write(0x0D);
      leb(code, 0); // br_if $fail
    }

    private void intBinOp(Expr.BinOp b) {
      if (b.op().equals("::")) {
        emitCons(() -> intExpr(b.left()), () -> intExpr(b.right()));
        return;
      }
      // A comparison or boolean operator used as a value: compute the i32 0/1 and widen to i64, so
      // booleans are first-class (stored in lists, returned from functions, etc.).
      if (BOOL_OPS.contains(b.op())) {
        boolBinOp(b);
        code.write(0xAD); // i64.extend_i32_u
        return;
      }
      if (b.op().equals("++")) {
        if (isString(b.left()) || isString(b.right())) {
          intExpr(b.left());
          intExpr(b.right());
          code.write(0x10); // call $strConcat
          leb(code, funcs.get("$strConcat")[0]);
          return;
        }
        if (isList(b.left()) || isList(b.right())) {
          // List append: copy the left spine onto the (shared) right list via the prelude's listAppend.
          intExpr(b.left());
          intExpr(b.right());
          code.write(0x10); // call listAppend
          leb(code, funcs.get("listAppend")[0]);
          return;
        }
        throw unsupported("++ on a non-String, non-List type");
      }
      // Float arithmetic: `/` is float-only; `+ - *` are float when the operands are Float.
      if (b.op().equals("/") || ((b.op().equals("+") || b.op().equals("-") || b.op().equals("*"))
          && (isFloat(b.left()) || isFloat(b.right())))) {
        pushF64(b.left());
        pushF64(b.right());
        code.write(
            switch (b.op()) {
              case "+" -> 0xA0; // f64.add
              case "-" -> 0xA1; // f64.sub
              case "*" -> 0xA2; // f64.mul
              default -> 0xA3; // f64.div
            });
        code.write(0xBD); // i64.reinterpret_f64 -> uniform i64 bits
        return;
      }
      int op =
          switch (b.op()) {
            case "+" -> 0x7C; // i64.add
            case "-" -> 0x7D; // i64.sub
            case "*" -> 0x7E; // i64.mul
            case "//" -> 0x7F; // i64.div_s
            default -> throw unsupported("operator " + b.op());
          };
      intExpr(b.left());
      intExpr(b.right());
      code.write(op);
    }

    /**
     * Compiles an application, with a sound <b>arena reclamation</b>: if the call's result type is a
     * scalar ({@code Int}/{@code Float}/{@code Bool}) and it consumes a heap argument, the heap
     * pointer is saved before the call and restored after. Everything the call allocated is then
     * reclaimed — provably dead, since a scalar result holds no heap pointer and the language is pure
     * (no mutation makes those allocations reachable). This keeps memory bounded for the common
     * "reduce a structure, in a loop" shape (e.g. repeatedly {@code List.sum (List.range …)}).
     */
    private void emitApp(Expr.App app) {
      if (!arenaResettable(app)) {
        intApp(app);
        return;
      }
      int saved = freshLocal();
      code.write(0x23);
      leb(code, 0); // global.get $hp
      code.write(0xAD); // i64.extend_i32_u
      code.write(0x21);
      leb(code, saved); // saved = $hp
      intApp(app); // leaves the (scalar) result on the stack
      code.write(0x20);
      leb(code, saved);
      code.write(0xA7); // i32.wrap_i64 -> the saved address
      code.write(0x24);
      leb(code, 0); // global.set $hp (reclaim everything the call allocated)
    }

    /** Whether {@code app}'s result is scalar and it consumes a heap argument (so resetting the heap
     *  pointer after the call is both sound and worthwhile). */
    private boolean arenaResettable(Expr.App app) {
      if (!isScalarType(nodeTypes.get(app))) {
        return false;
      }
      Expr head = app;
      boolean anyConstructedHeapArg = false;
      while (head instanceof Expr.App a) {
        if (isHeapType(nodeTypes.get(a.arg())) && !(a.arg() instanceof Expr.Var)) {
          anyConstructedHeapArg = true;
        }
        head = a.fn();
      }
      return anyConstructedHeapArg;
    }

    /** A scalar (non-heap) result/value type: Int, Float or Bool. */
    private static boolean isScalarType(pl.matsuo.elm.types.Ty t) {
      return t instanceof pl.matsuo.elm.types.Ty.Con c
          && c.args().isEmpty()
          && (c.name().equals("Int") || c.name().equals("Float") || c.name().equals("Bool"));
    }

    /** A definitely heap-allocated type (a known compound type), used to gate arena reclamation. */
    private static boolean isHeapType(pl.matsuo.elm.types.Ty t) {
      return t != null && !(t instanceof pl.matsuo.elm.types.Ty.Var) && !isScalarType(t);
    }

    /** Handles the builtin applications {@code modBy m x}, {@code abs x} and {@code (\x->..) arg}. */
    private void intApp(Expr.App app) {
      // (\x -> body) arg  ->  let x = arg
      if (app.fn() instanceof Expr.Lambda lam
          && lam.params().size() == 1
          && lam.params().get(0) instanceof Pattern.Var pv) {
        int idx = local(pv.name());
        intExpr(app.arg());
        code.write(0x21); // local.set
        leb(code, idx);
        intExpr(lam.body());
        return;
      }
      // String.length s  ->  load the string's i64 length word
      if (app.fn() instanceof Expr.Var sv
          && "String".equals(sv.module())
          && sv.name().equals("length")) {
        intExpr(app.arg()); // i64 pointer
        code.write(0xA7); // i32.wrap_i64
        code.write(0x29); // i64.load (offset 0 = the length)
        leb(code, 3);
        leb(code, 0);
        return;
      }
      // Int/Float conversions (Basics): toFloat : Int -> Float, and round/floor/ceiling/truncate :
      // Float -> Int. Results stay in the uniform i64 representation (float bits, or an integer).
      if (app.fn() instanceof Expr.Var cv && cv.module() == null) {
        switch (cv.name()) {
          case "toFloat" -> {
            intExpr(app.arg()); // i64 integer
            code.write(0xB9); // f64.convert_i64_s
            code.write(0xBD); // i64.reinterpret_f64 -> float bits
            return;
          }
          case "floor", "ceiling", "truncate" -> {
            pushF64(app.arg());
            code.write(switch (cv.name()) {
              case "floor" -> 0x9C; // f64.floor
              case "ceiling" -> 0x9B; // f64.ceil
              default -> 0x9D; // f64.trunc
            });
            code.write(0xB0); // i64.trunc_f64_s
            return;
          }
          case "round" -> {
            // Elm/JS round is half-up: floor(x + 0.5).
            pushF64(app.arg());
            emitRawF64Const(0.5);
            code.write(0xA0); // f64.add
            code.write(0x9C); // f64.floor
            code.write(0xB0); // i64.trunc_f64_s
            return;
          }
          default -> {}
        }
      }
      // abs x
      if (app.fn() instanceof Expr.Var v && v.name().equals("abs")) {
        int t = freshLocal();
        intExpr(app.arg());
        code.write(0x22); // local.tee
        leb(code, t);
        code.write(0x42);
        sleb(code, 0);
        code.write(0x59); // i64.ge_s  (x >= 0)
        code.write(0x04);
        code.write(I64); // if -> i64
        code.write(0x20);
        leb(code, t); // then: x
        code.write(0x05); // else
        code.write(0x42);
        sleb(code, 0);
        code.write(0x20);
        leb(code, t);
        code.write(0x7D); // 0 - x
        code.write(0x0B);
        return;
      }
      // modBy m x  ->  ((x % m) + m) % m   (evaluate m once into a local)
      if (app.fn() instanceof Expr.App inner
          && inner.fn() instanceof Expr.Var v
          && v.name().equals("modBy")) {
        Expr m = inner.arg(), x = app.arg();
        int ml = freshLocal();
        intExpr(m);
        code.write(0x21);
        leb(code, ml);
        intExpr(x);
        code.write(0x20);
        leb(code, ml);
        code.write(0x81); // i64.rem_s
        code.write(0x20);
        leb(code, ml);
        code.write(0x7C); // i64.add
        code.write(0x20);
        leb(code, ml);
        code.write(0x81); // i64.rem_s
        return;
      }
      // A fully-applied call to a known top-level function (incl. recursion), or constructor.
      List<Expr> args = new ArrayList<>();
      Expr head = app;
      while (head instanceof Expr.App a) {
        args.add(0, a.arg());
        head = a.fn();
      }
      // A constructor application: saturated -> a tagged heap cell {tag, a, b}; partial -> a closure
      // over the constructor's wrapper that captures the supplied arguments.
      if (head instanceof Expr.Ctor ctor && ctorTag.containsKey(ctor.name())) {
        int n = ctorArity.getOrDefault(ctor.name(), 0);
        if (args.size() < n) {
          makeClosure(funcs.get("$mk$" + ctor.name())[0], n, args);
        } else {
          emitCtor(ctor.name(), args);
        }
        return;
      }
      // `String.append a b` is `a ++ b` on strings. The polymorphic prelude function can't be
      // statically dispatched, so intercept the call and emit the $strConcat native directly.
      if (head instanceof Expr.Var sv
          && "String".equals(sv.module())
          && "append".equals(sv.name())
          && args.size() == 2) {
        intExpr(args.get(0));
        intExpr(args.get(1));
        code.write(0x10); // call $strConcat
        leb(code, funcs.get("$strConcat")[0]);
        return;
      }
      // `String.left n s` -> the $strLeft native (byte-based prefix), dispatched like String.append.
      if (head instanceof Expr.Var sl
          && "String".equals(sl.module())
          && "left".equals(sl.name())
          && args.size() == 2) {
        intExpr(args.get(0)); // n
        intExpr(args.get(1)); // str
        code.write(0x10);
        leb(code, funcs.get("$strLeft")[0]);
        return;
      }
      // `String.dropLeft n s` -> the $strDropLeft native.
      if (head instanceof Expr.Var sd
          && "String".equals(sd.module())
          && "dropLeft".equals(sd.name())
          && args.size() == 2) {
        intExpr(args.get(0)); // n
        intExpr(args.get(1)); // str
        code.write(0x10);
        leb(code, funcs.get("$strDropLeft")[0]);
        return;
      }
      // `String.reverse s` -> the $strReverse native (2nd arg is ignored; pass 0 to avoid double eval).
      if (head instanceof Expr.Var sr
          && "String".equals(sr.module())
          && "reverse".equals(sr.name())
          && args.size() == 1) {
        intExpr(args.get(0));
        code.write(0x42); sleb(code, 0);
        code.write(0x10);
        leb(code, funcs.get("$strReverse")[0]);
        return;
      }
      // `String.fromChar c` -> the $strFromChar native (2nd arg ignored).
      if (head instanceof Expr.Var sf
          && "String".equals(sf.module())
          && "fromChar".equals(sf.name())
          && args.size() == 1) {
        intExpr(args.get(0));
        code.write(0x42); sleb(code, 0);
        code.write(0x10);
        leb(code, funcs.get("$strFromChar")[0]);
        return;
      }
      // `String.toList s` -> the $strToList native (2nd arg ignored).
      if (head instanceof Expr.Var st
          && "String".equals(st.module())
          && "toList".equals(st.name())
          && args.size() == 1) {
        intExpr(args.get(0));
        code.write(0x42); sleb(code, 0);
        code.write(0x10);
        leb(code, funcs.get("$strToList")[0]);
        return;
      }
      // `String.toUpper s` / `String.toLower s` -> the case-folding natives (2nd arg ignored).
      if (head instanceof Expr.Var sc
          && "String".equals(sc.module())
          && ("toUpper".equals(sc.name()) || "toLower".equals(sc.name()))
          && args.size() == 1) {
        intExpr(args.get(0));
        code.write(0x42); sleb(code, 0);
        code.write(0x10);
        leb(code, funcs.get(sc.name().equals("toUpper") ? "$strUpper" : "$strLower")[0]);
        return;
      }
      // A call to a known top-level function (or a qualified stdlib name mapped to a prelude
      // function) that is NOT shadowed by a local.
      if (head instanceof Expr.Var v
          && funcs.containsKey(resolvedName(v))
          && !locals.containsKey(resolvedName(v))) {
        String fn = resolvedName(v);
        int arity = funcs.get(fn)[1];
        if (args.size() == arity) {
          for (Expr arg : args) {
            intExpr(arg);
          }
          code.write(0x10); // call (fast path: exact arity)
          leb(code, funcs.get(fn)[0]);
          return;
        }
        if (args.size() < arity) {
          // Partial application: a closure capturing the supplied args.
          makeClosure(funcs.get(fn)[0], arity, args);
          return;
        }
        // Over-application: call the function, then apply the surplus args to its result.
        for (int i = 0; i < arity; i++) {
          intExpr(args.get(i));
        }
        code.write(0x10);
        leb(code, funcs.get(fn)[0]);
        for (int i = arity; i < args.size(); i++) {
          intExpr(args.get(i));
          code.write(0x10); // call $apply
          leb(code, funcs.get("$apply")[0]);
        }
        return;
      }
      // Otherwise the head is a value (a local closure, a lambda, an application result): evaluate
      // it to a closure and apply each argument through the $apply runtime (currying).
      intExpr(head);
      for (Expr arg : args) {
        intExpr(arg);
        code.write(0x10); // call $apply
        leb(code, funcs.get("$apply")[0]);
      }
    }

    /** A variable's effective top-level name: a qualified stdlib name ({@code List.map}) maps to its
     *  prelude function ({@code listMap}); everything else keeps its own name. */
    private String resolvedName(Expr.Var v) {
      if (v.module() != null) {
        String qualified = v.module() + "." + v.name();
        if (WasmPrelude.NAMES.containsKey(qualified)) {
          return WasmPrelude.NAMES.get(qualified);
        }
      }
      return v.name();
    }

    /**
     * Allocates a closure {@code {funcIdx, arity, count, slot…}} (one i64 word each) with {@code
     * count} initially-applied arguments (captures for a lambda, or the leading args of a partial
     * application); leaves its i64 pointer. Closures are always under-applied, so count &lt; arity.
     */
    private void makeClosure(int funcIdx, int arity, List<Expr> argExprs) {
      int addr = freshLocal();
      code.write(0x23);
      leb(code, 0);
      code.write(0xAD);
      code.write(0x21);
      leb(code, addr); // addr = $hp (i64)
      bumpHeap((3 + argExprs.size()) * 8);
      store(addr, 0, () -> { code.write(0x42); sleb(code, funcIdx); });
      store(addr, 8, () -> { code.write(0x42); sleb(code, arity); });
      store(addr, 16, () -> { code.write(0x42); sleb(code, argExprs.size()); });
      for (int j = 0; j < argExprs.size(); j++) {
        int jj = j;
        store(addr, (3 + j) * 8, () -> intExpr(argExprs.get(jj)));
      }
      code.write(0x20);
      leb(code, addr);
    }

    /** Emits the closure for a lifted lambda, capturing the named locals it closed over. */
    private void emitClosure(Lifted l) {
      int funcIdx = funcs.get(l.name())[0];
      int addr = freshLocal();
      code.write(0x23);
      leb(code, 0);
      code.write(0xAD);
      code.write(0x21);
      leb(code, addr);
      bumpHeap((3 + l.captures().size()) * 8);
      store(addr, 0, () -> { code.write(0x42); sleb(code, funcIdx); });
      store(addr, 8, () -> { code.write(0x42); sleb(code, l.arity()); });
      store(addr, 16, () -> { code.write(0x42); sleb(code, l.captures().size()); });
      for (int j = 0; j < l.captures().size(); j++) {
        Integer local = locals.get(l.captures().get(j));
        if (local == null) {
          throw unsupported("lambda capturing non-local '" + l.captures().get(j) + "'");
        }
        store(addr, (3 + j) * 8, () -> { code.write(0x20); leb(code, local); });
      }
      code.write(0x20);
      leb(code, addr);
    }

    /** Emits code leaving an i32 (0/1) for a Bool-typed expression. */
    private void boolExpr(Expr e) {
      switch (e) {
        case Expr.Ctor c when c.name().equals("True") -> i32const(1);
        case Expr.Ctor c when c.name().equals("False") -> i32const(0);
        case Expr.BinOp b -> boolBinOp(b);
        case Expr.App app when app.fn() instanceof Expr.Var v && v.name().equals("not") -> {
          boolExpr(app.arg());
          code.write(0x45); // i32.eqz
        }
        default -> {
          // Any other Bool-valued expression (a variable, a function call like `pred h`, an `if`):
          // evaluate it as the uniform i64 (0/1) and narrow to the i32 a condition needs.
          intExpr(e);
          code.write(0xA7); // i32.wrap_i64
        }
      }
    }

    private void boolBinOp(Expr.BinOp b) {
      switch (b.op()) {
        case "&&" -> {
          boolExpr(b.left());
          code.write(0x04);
          code.write(I32);
          boolExpr(b.right());
          code.write(0x05);
          i32const(0);
          code.write(0x0B);
        }
        case "||" -> {
          boolExpr(b.left());
          code.write(0x04);
          code.write(I32);
          i32const(1);
          code.write(0x05);
          boolExpr(b.right());
          code.write(0x0B);
        }
        case "<", ">", "<=", ">=", "==", "/=" -> {
          if ((b.op().equals("==") || b.op().equals("/=")) && (isString(b.left()) || isString(b.right()))) {
            // String (in)equality: compare via the $strEq runtime, then map its i64 0/1 to an i32.
            intExpr(b.left());
            intExpr(b.right());
            code.write(0x10); // call $strEq
            leb(code, funcs.get("$strEq")[0]);
            code.write(0xA7); // i32.wrap_i64 -> 0/1
            if (b.op().equals("/=")) {
              code.write(0x45); // i32.eqz -> invert
            }
            return;
          }
          if (isFloat(b.left()) || isFloat(b.right())) {
            pushF64(b.left());
            pushF64(b.right());
            code.write(
                switch (b.op()) {
                  case "<" -> 0x63; // f64.lt
                  case ">" -> 0x64; // f64.gt
                  case "<=" -> 0x65; // f64.le
                  case ">=" -> 0x66; // f64.ge
                  case "==" -> 0x61; // f64.eq
                  default -> 0x62; // f64.ne
                });
            return;
          }
          intExpr(b.left());
          intExpr(b.right());
          code.write(
              switch (b.op()) {
                case "<" -> 0x53; // i64.lt_s
                case ">" -> 0x55; // i64.gt_s
                case "<=" -> 0x57; // i64.le_s
                case ">=" -> 0x59; // i64.ge_s
                case "==" -> 0x51; // i64.eq
                default -> 0x52; // i64.ne
              });
        }
        default -> throw unsupported("boolean operator " + b.op());
      }
    }

    private void i32const(int v) {
      code.write(0x41); // i32.const
      sleb(code, v);
    }
  }

  static ElmRuntimeError unsupported(String what) {
    return new ElmRuntimeError("WASM backend does not support " + what + " (numeric subset only)");
  }

  // --- native string runtime ----------------------------------------------
  // A String is a heap object {byteLength : i64 at offset 0, then the UTF-8 bytes}. Its value is the
  // i64 pointer, like every other heap value. Equality and concatenation need byte loops, so they
  // are emitted once as two hand-assembled wasm functions ($strEq, $strConcat) and called directly.

  /** A function whose body is pre-assembled wasm bytes (the string runtime), not compiled Elm. */
  record Native(String name, int arity, byte[] entry) {}

  static byte[] entry(ByteArrayOutputStream body, int[][] localGroups) {
    ByteArrayOutputStream full = new ByteArrayOutputStream();
    leb(full, localGroups.length);
    for (int[] g : localGroups) {
      leb(full, g[0]);
      full.write(g[1]);
    }
    full.writeBytes(body.toByteArray());
    full.write(0x0B); // end
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    leb(out, full.size());
    out.writeBytes(full.toByteArray());
    return out.toByteArray();
  }

  // --- module assembly ----------------------------------------------------

  private static byte[] assemble(
      List<Func> funcList,
      Map<String, Integer> ctorTag,
      Map<String, Integer> ctorArity,
      Map<Expr, pl.matsuo.elm.types.Ty> nodeTypes,
      Map<Expr.Lambda, Lifted> lifted) {
    // One wasm function type per distinct arity: (i64 x arity) -> i64. Computed over the user/lifted
    // functions plus arity 2 (every native — $strEq, $strConcat, $apply — takes two i64s).
    List<Integer> arities = new ArrayList<>();
    Map<Integer, Integer> arityType = new HashMap<>();
    for (Func f : funcList) {
      arityType.computeIfAbsent(f.params().size(), a -> { arities.add(a); return arities.size() - 1; });
    }
    arityType.computeIfAbsent(0, a -> { arities.add(a); return arities.size() - 1; }); // $growHeap
    arityType.computeIfAbsent(2, a -> { arities.add(a); return arities.size() - 1; }); // 2-arg natives
    arityType.computeIfAbsent(3, a -> { arities.add(a); return arities.size() - 1; }); // $recordSet

    // Field-name ids are assigned lazily but shared across every function, so a record literal and a
    // later access/update agree on each field's id.
    Map<String, Integer> fieldIds = new HashMap<>();

    // The closure runtime ($apply) dispatches over the arities a closure may carry — i.e. the
    // arities of the user/lifted functions (>= 1), each mapped to its function-type index.
    java.util.SortedMap<Integer, Integer> dispatch = new java.util.TreeMap<>();
    for (Func f : funcList) {
      if (f.params().size() >= 1) {
        dispatch.put(f.params().size(), arityType.get(f.params().size()));
      }
    }

    // Natives are appended after the user/lifted functions: positions are user funcs 0..U-1, then
    // the natives. Every function (user + native) shares the table, type, element and code sections.
    List<Native> natives = new ArrayList<>(WasmNativeFns.stringRuntime());
    natives.add(new Native("$apply", 2, WasmNativeFns.applyEntry(dispatch)));
    natives.add(new Native("$recordGet", 2, WasmNativeFns.recordGetEntry()));
    natives.add(new Native("$recordSet", 3, WasmNativeFns.recordSetEntry()));
    natives.add(new Native("$growHeap", 0, WasmNativeFns.growHeapEntry()));
    int userCount = funcList.size();
    int total = userCount + natives.size();

    // Function table: name -> {index, arity}, so calls/recursion resolve to a call index.
    Map<String, int[]> table = new HashMap<>();
    for (int i = 0; i < userCount; i++) {
      table.put(funcList.get(i).name(), new int[] {i, funcList.get(i).params().size()});
    }
    for (int i = 0; i < natives.size(); i++) {
      table.put(natives.get(i).name(), new int[] {userCount + i, natives.get(i).arity()});
    }

    // Compile all user function bodies up front so interned string literals & nullary constructors
    // populate StaticData before we emit the Memory, Global ($hp/$hlim), and Data sections.
    StaticData staticData = new StaticData();
    List<byte[]> compiledUserBodies = new ArrayList<>(userCount);
    for (Func f : funcList) {
      compiledUserBodies.add(
          new FunctionGen(
                  f.name(), table, f.params(), ctorTag, ctorArity, arityType, nodeTypes, lifted,
                  fieldIds, staticData)
              .compile(f.body()));
    }
    int heapStart = StaticData.BASE + staticData.size();
    int initPages = Math.max(1, (heapStart + 65535) >>> 16);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00}); // magic + version

    // Type section: one functype per distinct arity.
    ByteArrayOutputStream types = new ByteArrayOutputStream();
    leb(types, arities.size());
    for (int a : arities) {
      types.write(0x60);
      leb(types, a);
      for (int i = 0; i < a; i++) {
        types.write(I64);
      }
      leb(types, 1);
      types.write(I64);
    }
    section(out, 1, types);

    // Function section: each function's type index (by its arity), user functions then natives.
    ByteArrayOutputStream funcs = new ByteArrayOutputStream();
    leb(funcs, total);
    for (Func f : funcList) {
      leb(funcs, arityType.get(f.params().size()));
    }
    for (Native n : natives) {
      leb(funcs, arityType.get(n.arity()));
    }
    section(out, 3, funcs);

    // Table section (id 4): one funcref table holding every function, so a function value (carried
    // as its index) can be invoked with call_indirect. Sized exactly to the function count.
    ByteArrayOutputStream tableSec = new ByteArrayOutputStream();
    leb(tableSec, 1); // one table
    tableSec.write(0x70); // funcref
    tableSec.write(0x00); // limits: min only
    leb(tableSec, total); // min = number of functions
    section(out, 4, tableSec);

    // Memory section (id 5): one memory, min initPages (64 KiB each), growable.
    ByteArrayOutputStream memory = new ByteArrayOutputStream();
    leb(memory, 1); // one memory
    memory.write(0x00); // limits: min only (growable, no maximum)
    leb(memory, initPages);
    section(out, 5, memory);

    // Global section (id 6): global 0 = $hp (past static data), global 1 = $hlim (byte limit).
    ByteArrayOutputStream globals = new ByteArrayOutputStream();
    leb(globals, 2); // two globals: $hp, $hlim
    globals.write(I32);
    globals.write(0x01); // mutable
    globals.write(0x41); // i32.const
    sleb(globals, heapStart);
    globals.write(0x0B); // end
    globals.write(I32);
    globals.write(0x01); // mutable
    globals.write(0x41); // i32.const
    sleb(globals, initPages * 65536);
    globals.write(0x0B); // end
    section(out, 6, globals);

    // Export section: each function by its name, plus f0..fN by position and "main".
    ByteArrayOutputStream exports = new ByteArrayOutputStream();
    java.util.LinkedHashMap<String, Integer> exportNames = new java.util.LinkedHashMap<>();
    for (int i = 0; i < funcList.size(); i++) {
      exportNames.putIfAbsent(funcList.get(i).name(), i);
      exportNames.putIfAbsent("f" + i, i);
    }
    exportNames.putIfAbsent("main", table.containsKey("main") ? table.get("main")[0] : 0);
    leb(exports, exportNames.size() + 1); // + the memory export
    exportNames.forEach(
        (name, idx) -> {
          name(exports, name);
          exports.write(0x00); // func export
          leb(exports, idx);
        });
    name(exports, "memory");
    exports.write(0x02); // memory export
    leb(exports, 0); // memory index 0
    section(out, 7, exports);

    // Element section (id 9): one active segment filling the table with funcref i -> function i, so
    // that a function's index is also its table slot (what a first-class function value carries).
    ByteArrayOutputStream elem = new ByteArrayOutputStream();
    leb(elem, 1); // one segment
    leb(elem, 0); // flags: active, table 0, funcidx vector
    elem.write(0x41);
    sleb(elem, 0); // i32.const 0 (offset)
    elem.write(0x0B); // end
    leb(elem, total);
    for (int i = 0; i < total; i++) {
      leb(elem, i);
    }
    section(out, 9, elem);

    // Code section: user functions (compiled from Elm) then the native runtime (raw bytes).
    ByteArrayOutputStream code = new ByteArrayOutputStream();
    leb(code, total);
    for (byte[] bodyBytes : compiledUserBodies) {
      code.writeBytes(bodyBytes);
    }
    for (Native n : natives) {
      code.writeBytes(n.entry());
    }
    section(out, 10, code);

    // Data section (id 11): interned string literals & nullary constructors at address 16.
    if (staticData.size() > 0) {
      byte[] dataBytes = staticData.toByteArray();
      ByteArrayOutputStream data = new ByteArrayOutputStream();
      leb(data, 1); // one active data segment
      leb(data, 0); // flags: active, memory 0
      data.write(0x41);
      sleb(data, StaticData.BASE);
      data.write(0x0B);
      leb(data, dataBytes.length);
      data.writeBytes(dataBytes);
      section(out, 11, data);
    }

    // Name section (custom, id 0): maps function indices back to their Elm names so disassemblers
    // and stack traces show `mySum` / `$apply` instead of `func[7]`. Index space is user funcs
    // 0..U-1 then the natives, matching the code section above.
    List<String> funcNames = new ArrayList<>();
    List<List<String>> localNames = new ArrayList<>();
    for (Func f : funcList) {
      funcNames.add(f.name());
      localNames.add(f.params()); // parameter names for the local-names subsection
    }
    for (Native n : natives) {
      funcNames.add(n.name());
      localNames.add(List.of()); // runtime helpers have no source-level parameter names
    }
    nameSection(out, funcNames, localNames);
    return out.toByteArray();
  }

  /** Emits the WebAssembly "name" custom section: a module name plus a function-name map. */
  // Binary-format plumbing lives in WasmEncoding (shared with WasmGc); these thin wrappers keep the
  // many unqualified call sites in this file unchanged.
  static void nameSection(ByteArrayOutputStream out, List<String> funcNames) {
    WasmEncoding.nameSection(out, funcNames);
  }

  static void nameSection(
      ByteArrayOutputStream out, List<String> funcNames, List<List<String>> localNames) {
    WasmEncoding.nameSection(out, funcNames, localNames);
  }

  static void nameSection(
      ByteArrayOutputStream out,
      List<String> funcNames,
      List<List<String>> localNames,
      List<String> typeNames,
      List<List<String>> fieldNames) {
    WasmEncoding.nameSection(out, funcNames, localNames, typeNames, fieldNames);
  }

  private static void section(ByteArrayOutputStream out, int id, ByteArrayOutputStream content) {
    WasmEncoding.section(out, id, content);
  }

  private static void name(ByteArrayOutputStream out, String s) {
    WasmEncoding.name(out, s);
  }

  static void leb(ByteArrayOutputStream out, long value) {
    WasmEncoding.leb(out, value);
  }

  static void sleb(ByteArrayOutputStream out, long value) {
    WasmEncoding.sleb(out, value);
  }
}
