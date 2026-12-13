package pl.matsuo.elm.interp;

import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Expr;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.runtime.Builtin;
import pl.matsuo.elm.runtime.ElmChar;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmRecord;
import pl.matsuo.elm.runtime.ElmUnit;

/**
 * Compiles the parsed {@link Expr} AST into a tree of Truffle {@link ElmNode}s backed by indexed
 * {@link com.oracle.truffle.api.frame.VirtualFrame} slots, flat free-variable closures, flattened
 * N-ary call nodes with {@code DirectCallNode} PICs, compiled {@link FramePattern}s, and Truffle
 * {@code LoopNode} tail-recursion.
 */
public final class Compiler {

  private static final ConcurrentHashMap<String, Builtin> ACCESSOR_CACHE = new ConcurrentHashMap<>();

  private static Builtin cachedAccessor(String field) {
    String interned = field.intern();
    return ACCESSOR_CACHE.computeIfAbsent(
        interned,
        f -> {
          final ElmRecord.Shape[] lastShape = new ElmRecord.Shape[1];
          final int[] lastSlot = new int[1];
          return new Builtin(
              "." + f,
              1,
              args -> {
                ElmRecord rec = (ElmRecord) args[0];
                ElmRecord.Shape s = rec.shape();
                if (s == lastShape[0]) {
                  return rec.getAt(lastSlot[0]);
                }
                int slot = s.slotOf(f);
                if (slot >= 0) {
                  lastShape[0] = s;
                  lastSlot[0] = slot;
                  return rec.getAt(slot);
                }
                return null;
              });
        });
  }

  private record Binding(int slot, boolean isCell) {}

  /** Per-function compilation state: owns its {@link FrameDescriptor.Builder} and capture table. */
  private static final class FnCtx {
    final FnCtx parent;
    final FrameDescriptor.Builder fd = FrameDescriptor.newBuilder();
    final List<Map<String, Binding>> scopes = new ArrayList<>();
    final Map<String, Binding> capturedMap = new HashMap<>();
    /** Parallel to capturedMap indices: >= 0 = parent local slot; < 0 = ~parentCapturedIndex. */
    final List<Integer> captureSources = new ArrayList<>();

    FnCtx(FnCtx parent) {
      this.parent = parent;
    }

    int allocSlot(FrameSlotKind kind) {
      return fd.addSlot(kind, null, null);
    }

    void pushScope() {
      scopes.add(new HashMap<>());
    }

    void popScope() {
      scopes.remove(scopes.size() - 1);
    }

    Map<String, Binding> topScope() {
      return scopes.get(scopes.size() - 1);
    }

    Binding lookupLocal(String name) {
      for (int i = scopes.size() - 1; i >= 0; i--) {
        Binding b = scopes.get(i).get(name);
        if (b != null) {
          return b;
        }
      }
      return null;
    }

    /**
     * Resolves {@code name} as a local variable, a captured free variable from an enclosing
     * function (propagating captures transitively), or {@code null} if it is a global.
     */
    ElmNode resolveVar(String name) {
      Binding local = lookupLocal(name);
      if (local != null) {
        return local.isCell ? new Nodes.LocalCellVar(local.slot) : new Nodes.LocalVar(local.slot);
      }
      Binding cap = captureFromParent(name);
      if (cap != null) {
        return cap.isCell ? new Nodes.CapturedCellVar(cap.slot) : new Nodes.CapturedVar(cap.slot);
      }
      return null;
    }

    private Binding captureFromParent(String name) {
      Binding existing = capturedMap.get(name);
      if (existing != null) {
        return existing;
      }
      if (parent == null) {
        return null;
      }
      Binding parentLocal = parent.lookupLocal(name);
      if (parentLocal != null) {
        int idx = captureSources.size();
        captureSources.add(parentLocal.slot);
        Binding b = new Binding(idx, parentLocal.isCell);
        capturedMap.put(name, b);
        return b;
      }
      Binding parentCap = parent.captureFromParent(name);
      if (parentCap != null) {
        int idx = captureSources.size();
        captureSources.add(~parentCap.slot);
        Binding b = new Binding(idx, parentCap.isCell);
        capturedMap.put(name, b);
        return b;
      }
      return null;
    }

    int[] captureSourceArray() {
      int n = captureSources.size();
      int[] out = new int[n];
      for (int i = 0; i < n; i++) {
        out[i] = captureSources.get(i);
      }
      return out;
    }
  }

  /** State passed down while compiling tail positions of a named function. */
  private record TailInfo(
      String selfName,
      int arity,
      int[] simpleParamSlots,
      List<Pattern> params,
      Map<String, Binding> paramMap,
      boolean[] hasTail) {}

  private final RuntimeEnv env;
  private final Set<Expr> floatLiterals;

  public Compiler(RuntimeEnv env) {
    this(env, Set.of());
  }

  /** {@code floatLiterals} are Int-literal expressions that the type checker resolved to Float. */
  public Compiler(RuntimeEnv env, Set<Expr> floatLiterals) {
    this.env = env;
    this.floatLiterals = floatLiterals;
  }

  /** Compiles a standalone top-level expression or thunk body into a callable {@link RootCallTarget}. */
  public RootCallTarget compileRoot(Expr e, String name) {
    FnCtx ctx = new FnCtx(null);
    ElmNode body = compileExpr(ctx, e);
    return new ElmRootNode(ctx.fd.build(), body, null, null, name).getCallTarget();
  }

  /** Compiles a top-level named function directly into a {@link Closure} (with self-TCO). */
  public Closure compileTopLevelFunction(List<Pattern> params, Expr body, String name) {
    ElmNode fnNode = compileFunctionNode(null, params, body, name, name);
    if (fnNode instanceof Nodes.Const c) {
      return (Closure) c.executeGeneric(null);
    }
    throw new IllegalStateException("Top-level function unexpectedly captured free variables: " + name);
  }

  // --- expression compilation --------------------------------------------

  private ElmNode compileExpr(FnCtx ctx, Expr e) {
    return switch (e) {
      case Expr.IntLit i ->
          floatLiterals.contains(i)
              ? new Nodes.ConstDouble((double) i.value())
              : new Nodes.ConstLong(i.value());
      case Expr.FloatLit f -> new Nodes.ConstDouble(f.value());
      case Expr.StrLit s -> new Nodes.Const(s.value());
      case Expr.CharLit c -> new Nodes.Const(ElmChar.of(c.codePoint()));
      case Expr.Shader s -> new Nodes.Const(new ElmData("$Shader", new Object[] {s.source()}));
      case Expr.Unit ignored -> new Nodes.Const(ElmUnit.INSTANCE);
      case Expr.Var v -> compileVar(ctx, v);
      case Expr.Ctor c -> compileCtor(c);
      case Expr.OpFunc o ->
          Operators.isBuiltin(o.op())
              ? new Nodes.Const(Operators.asFunction(o.op()))
              : compileVar(ctx, new Expr.Var(null, o.op(), o.pos()));
      case Expr.ListLit l -> new Nodes.ListLit(compileAll(ctx, l.items()));
      case Expr.Tuple t -> new Nodes.TupleLit(compileAll(ctx, t.items()));
      case Expr.Record r -> compileRecord(ctx, r);
      case Expr.RecordUpdate u -> compileRecordUpdate(ctx, u);
      case Expr.RecordAccess a -> new Nodes.Access(compileExpr(ctx, a.target()), a.field());
      case Expr.Accessor a -> new Nodes.Const(cachedAccessor(a.field()));
      case Expr.FieldLens fl ->
          throw new IllegalStateException(
              "Field lens '#" + fl.field() + "' must be elaborated before compilation");
      case Expr.Derive d ->
          throw new IllegalStateException(
              "Derive '" + d.protocolName() + "' must be elaborated before compilation");
      case Expr.App app -> compileApp(ctx, app);
      case Expr.BinOp b -> compileBinOp(ctx, b);
      case Expr.Negate n -> new Nodes.Negate(compileExpr(ctx, n.operand()));
      case Expr.If iff ->
          new Nodes.If(
              compileExpr(ctx, iff.cond()),
              compileExpr(ctx, iff.thenBranch()),
              compileExpr(ctx, iff.elseBranch()));
      case Expr.Lambda l -> compileFunctionNode(ctx, l.params(), l.body(), "lambda", null);
      case Expr.Let let -> compileLet(ctx, let, null);
      case Expr.Case c -> compileCase(ctx, c, null);
    };
  }

  private ElmNode compileVar(FnCtx ctx, Expr.Var v) {
    if (v.module() == null && ctx != null) {
      ElmNode lexical = ctx.resolveVar(v.name());
      if (lexical != null) {
        return lexical;
      }
    }
    return new Nodes.GlobalVar(v.module(), v.name(), env, v.pos());
  }

  private ElmNode compileCtor(Expr.Ctor c) {
    if (c.module() == null) {
      if (c.name().equals("True")) {
        return new Nodes.ConstBool(true);
      }
      if (c.name().equals("False")) {
        return new Nodes.ConstBool(false);
      }
    }
    return new Nodes.Ctor(c.module(), c.name(), env);
  }

  private ElmNode compileBinOp(FnCtx ctx, Expr.BinOp b) {
    String op = b.op();
    return switch (op) {
      case "|>" -> compileApp(ctx, new Expr.App(b.right(), b.left(), b.pos()));
      case "<|" -> compileApp(ctx, new Expr.App(b.left(), b.right(), b.pos()));
      case "&&" -> new Nodes.And(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "||" -> new Nodes.Or(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "::" -> new Nodes.Cons(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "+" -> new Nodes.Add(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "-" -> new Nodes.Sub(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "*" -> new Nodes.Mul(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "//" -> new Nodes.IntDiv(compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "<" -> new Nodes.Cmp(Nodes.Cmp.LT, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "<=" -> new Nodes.Cmp(Nodes.Cmp.LE, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case ">" -> new Nodes.Cmp(Nodes.Cmp.GT, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case ">=" -> new Nodes.Cmp(Nodes.Cmp.GE, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "==" -> new Nodes.Eq(false, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      case "/=" -> new Nodes.Eq(true, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()));
      default ->
          Operators.isBuiltin(op)
              ? new Nodes.BinOp(op, compileExpr(ctx, b.left()), compileExpr(ctx, b.right()))
              : new Nodes.Call2(
                  compileVar(ctx, new Expr.Var(null, op, b.pos())),
                  compileExpr(ctx, b.left()),
                  compileExpr(ctx, b.right()));
    };
  }

  private ElmNode compileApp(FnCtx ctx, Expr.App app) {
    List<Expr> args = new ArrayList<>();
    Expr cur = app;
    while (cur instanceof Expr.App a) {
      args.add(0, a.arg());
      cur = a.fn();
    }
    if (cur instanceof Expr.Ctor c) {
      ElmNode direct = compileSaturatedCtor(ctx, c.module(), c.name(), args);
      if (direct != null) {
        return direct;
      }
    }
    ElmNode fnNode = compileExpr(ctx, cur);
    int n = args.size();
    return switch (n) {
      case 1 -> new Nodes.Call1(fnNode, compileExpr(ctx, args.get(0)));
      case 2 ->
          new Nodes.Call2(fnNode, compileExpr(ctx, args.get(0)), compileExpr(ctx, args.get(1)));
      case 3 ->
          new Nodes.Call3(
              fnNode,
              compileExpr(ctx, args.get(0)),
              compileExpr(ctx, args.get(1)),
              compileExpr(ctx, args.get(2)));
      default -> new Nodes.CallN(fnNode, compileAll(ctx, args));
    };
  }

  private ElmNode compileSaturatedCtor(FnCtx ctx, String module, String name, List<Expr> args) {
    List<String> fields = env.recordConstructorFields(module, name);
    if (fields != null) {
      return args.size() == fields.size()
          ? new Nodes.RecordLit(fields.toArray(new String[0]), compileAll(ctx, args))
          : null;
    }
    int arity = env.unionConstructorArity(module, name);
    return arity >= 1 && args.size() == arity
        ? new Nodes.CtorApp(name, compileAll(ctx, args))
        : null;
  }

  private ElmNode[] compileAll(FnCtx ctx, List<Expr> exprs) {
    ElmNode[] nodes = new ElmNode[exprs.size()];
    for (int i = 0; i < nodes.length; i++) {
      nodes[i] = compileExpr(ctx, exprs.get(i));
    }
    return nodes;
  }

  private ElmNode compileRecord(FnCtx ctx, Expr.Record r) {
    String[] names = new String[r.fields().size()];
    ElmNode[] values = new ElmNode[r.fields().size()];
    for (int i = 0; i < names.length; i++) {
      names[i] = r.fields().get(i).name();
      values[i] = compileExpr(ctx, r.fields().get(i).value());
    }
    return new Nodes.RecordLit(names, values);
  }

  private ElmNode compileRecordUpdate(FnCtx ctx, Expr.RecordUpdate u) {
    String[] names = new String[u.fields().size()];
    ElmNode[] values = new ElmNode[u.fields().size()];
    for (int i = 0; i < names.length; i++) {
      names[i] = u.fields().get(i).name();
      values[i] = compileExpr(ctx, u.fields().get(i).value());
    }
    ElmNode base = compileVar(ctx, new Expr.Var(null, u.base(), u.pos()));
    return new Nodes.RecordUpdate(base, names, values);
  }

  // --- function / lambda compilation -------------------------------------

  private ElmNode compileFunctionNode(
      FnCtx parent, List<Pattern> params, Expr body, String debugName, String selfName) {
    FnCtx fnCtx = new FnCtx(parent);
    fnCtx.pushScope();
    Map<String, Binding> paramMap = fnCtx.topScope();

    boolean allSimple = true;
    for (Pattern p : params) {
      if (!(p instanceof Pattern.Var || p instanceof Pattern.Wildcard)) {
        allSimple = false;
        break;
      }
    }

    int[] simpleParamSlots = null;
    FramePattern[] complexParamPatterns = null;
    if (allSimple) {
      simpleParamSlots = new int[params.size()];
      for (int i = 0; i < params.size(); i++) {
        Pattern p = params.get(i);
        if (p instanceof Pattern.Var v) {
          int slot = fnCtx.allocSlot(FrameSlotKind.Illegal);
          paramMap.put(v.name(), new Binding(slot, false));
          simpleParamSlots[i] = slot;
        } else {
          simpleParamSlots[i] = -1;
        }
      }
    } else {
      complexParamPatterns = new FramePattern[params.size()];
      for (int i = 0; i < params.size(); i++) {
        complexParamPatterns[i] =
            FramePattern.compile(
                params.get(i),
                name -> {
                  int slot = fnCtx.allocSlot(FrameSlotKind.Illegal);
                  paramMap.put(name, new Binding(slot, false));
                  return slot << 1;
                });
      }
    }

    ElmNode bodyNode;
    if (selfName != null && !paramsBind(params, selfName)) {
      boolean[] hasTail = {false};
      TailInfo tail =
          new TailInfo(selfName, params.size(), simpleParamSlots, params, paramMap, hasTail);
      ElmNode compiled = compileTail(fnCtx, body, tail);
      if (hasTail[0]) {
        int resultSlot = fnCtx.allocSlot(FrameSlotKind.Illegal);
        bodyNode = new Nodes.TailLoop(compiled, resultSlot);
      } else {
        bodyNode = compiled;
      }
    } else {
      bodyNode = compileExpr(fnCtx, body);
    }

    fnCtx.popScope();
    RootCallTarget target =
        new ElmRootNode(
                fnCtx.fd.build(), bodyNode, simpleParamSlots, complexParamPatterns, debugName)
            .getCallTarget();

    int[] capSources = fnCtx.captureSourceArray();
    if (capSources.length == 0) {
      // Closed lambda / top-level function: hoist to a compile-time constant Closure!
      return new Nodes.Const(new Closure(debugName, target, Closure.EMPTY_CAPTURED, params.size()));
    }
    return new Nodes.Lambda(debugName, target, params.size(), capSources);
  }

  private ElmNode compileTail(FnCtx ctx, Expr e, TailInfo tail) {
    if (e instanceof Expr.BinOp b) {
      if (b.op().equals("|>")) {
        return compileTail(ctx, new Expr.App(b.right(), b.left(), b.pos()), tail);
      }
      if (b.op().equals("<|")) {
        return compileTail(ctx, new Expr.App(b.left(), b.right(), b.pos()), tail);
      }
    }
    Expr[] selfArgs = saturatedSelfCall(e, tail.selfName, tail.arity);
    if (selfArgs != null) {
      tail.hasTail[0] = true;
      ElmNode[] argNodes = compileAll(ctx, java.util.Arrays.asList(selfArgs));
      if (tail.simpleParamSlots != null) {
        if (tail.arity == 1) {
          return new Nodes.SelfTailCall1(argNodes[0], tail.simpleParamSlots[0]);
        }
        if (tail.arity == 2) {
          return new Nodes.SelfTailCall2(
              argNodes[0], argNodes[1], tail.simpleParamSlots[0], tail.simpleParamSlots[1]);
        }
        return new Nodes.SelfTailCallN(argNodes, tail.simpleParamSlots, null);
      }
      // Fresh FramePattern nodes targeting the SAME parameter slots as ElmRootNode.
      FramePattern[] rebind = new FramePattern[tail.params.size()];
      for (int i = 0; i < rebind.length; i++) {
        rebind[i] =
            FramePattern.compile(
                tail.params.get(i),
                name -> {
                  Binding b = tail.paramMap.get(name);
                  return (b.slot << 1) | (b.isCell ? 1 : 0);
                });
      }
      return new Nodes.SelfTailCallN(argNodes, null, rebind);
    }
    return switch (e) {
      case Expr.If iff ->
          new Nodes.If(
              compileExpr(ctx, iff.cond()),
              compileTail(ctx, iff.thenBranch(), tail),
              compileTail(ctx, iff.elseBranch(), tail));
      case Expr.Let let -> compileLet(ctx, let, tail);
      case Expr.Case c -> compileCase(ctx, c, tail);
      default -> compileExpr(ctx, e);
    };
  }

  private static Expr[] saturatedSelfCall(Expr e, String self, int arity) {
    java.util.Deque<Expr> args = new java.util.ArrayDeque<>();
    Expr cur = e;
    while (cur instanceof Expr.App app) {
      args.push(app.arg());
      cur = app.fn();
    }
    if (args.size() == arity
        && cur instanceof Expr.Var v
        && v.module() == null
        && self.equals(v.name())) {
      return args.toArray(new Expr[0]);
    }
    return null;
  }

  // --- let & case compilation --------------------------------------------

  private ElmNode compileLet(FnCtx ctx, Expr.Let let, TailInfo tail) {
    Set<String> letNames = new HashSet<>();
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v) {
        letNames.add(v.name());
      } else if (d instanceof Decl.Destructure de) {
        collectPatternNames(de.pattern(), letNames);
      }
    }

    // Any let-binding referenced free inside a function/lambda in the SAME let gets a 1-field
    // Cell box so mutual recursion and order-independent function/value references work cleanly.
    Set<String> usedInLambdas = new HashSet<>();
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v) {
        if (!v.params().isEmpty()) {
          Set<String> paramBound = new HashSet<>();
          for (Pattern p : v.params()) {
            collectPatternNames(p, paramBound);
          }
          collectFreeVars(v.body(), paramBound, usedInLambdas);
        } else {
          collectFreeVarsInsideLambdas(v.body(), Set.of(), usedInLambdas);
        }
      } else if (d instanceof Decl.Destructure de) {
        collectFreeVarsInsideLambdas(de.body(), Set.of(), usedInLambdas);
      }
    }

    ctx.pushScope();
    Map<String, Binding> letScope = ctx.topScope();

    List<Integer> cellSlotList = new ArrayList<>();
    for (String name : letNames) {
      if (usedInLambdas.contains(name)) {
        int slot = ctx.allocSlot(FrameSlotKind.Object);
        letScope.put(name, new Binding(slot, true));
        cellSlotList.add(slot);
      }
    }

    List<FramePattern> targets = new ArrayList<>();
    List<ElmNode> rhs = new ArrayList<>();

    // Pass 1: function bindings first (so values can call functions declared below them).
    for (Decl d : let.defs()) {
      if (d instanceof Decl.Value v && !v.params().isEmpty()) {
        ElmNode fnNode = compileFunctionNode(ctx, v.params(), v.body(), v.name(), v.name());
        Binding existing = letScope.get(v.name());
        if (existing != null) {
          targets.add(
              existing.isCell
                  ? new FramePattern.CellVarPat(existing.slot)
                  : new FramePattern.VarPat(existing.slot));
        } else {
          int slot = ctx.allocSlot(FrameSlotKind.Illegal);
          letScope.put(v.name(), new Binding(slot, false));
          targets.add(new FramePattern.VarPat(slot));
        }
        rhs.add(fnNode);
      }
    }

    // Pass 2: value and destructuring bindings in source order.
    for (Decl d : let.defs()) {
      switch (d) {
        case Decl.Value v -> {
          if (v.params().isEmpty()) {
            ElmNode valNode = compileExpr(ctx, v.body());
            Binding existing = letScope.get(v.name());
            if (existing != null) {
              targets.add(
                  existing.isCell
                      ? new FramePattern.CellVarPat(existing.slot)
                      : new FramePattern.VarPat(existing.slot));
            } else {
              int slot = ctx.allocSlot(FrameSlotKind.Illegal);
              letScope.put(v.name(), new Binding(slot, false));
              targets.add(new FramePattern.VarPat(slot));
            }
            rhs.add(valNode);
          }
        }
        case Decl.Destructure de -> {
          ElmNode valNode = compileExpr(ctx, de.body());
          FramePattern pat =
              FramePattern.compile(
                  de.pattern(),
                  name -> {
                    Binding existing = letScope.get(name);
                    if (existing != null) {
                      return (existing.slot << 1) | (existing.isCell ? 1 : 0);
                    }
                    int slot = ctx.allocSlot(FrameSlotKind.Illegal);
                    letScope.put(name, new Binding(slot, false));
                    return slot << 1;
                  });
          targets.add(pat);
          rhs.add(valNode);
        }
        case Decl.Union ignored -> {}
        case Decl.TypeAlias ignored -> {}
        default -> throw new ElmRuntimeError("Unsupported declaration in let: " + d);
      }
    }

    boolean shadowed = tail != null && letNames.contains(tail.selfName);
    ElmNode bodyNode =
        (tail != null && !shadowed)
            ? compileTail(ctx, let.body(), tail)
            : compileExpr(ctx, let.body());
    ctx.popScope();

    int[] cellSlots = new int[cellSlotList.size()];
    for (int i = 0; i < cellSlots.length; i++) {
      cellSlots[i] = cellSlotList.get(i);
    }
    return new Nodes.Let(
        cellSlots,
        targets.toArray(new FramePattern[0]),
        rhs.toArray(new ElmNode[0]),
        bodyNode);
  }

  private ElmNode compileCase(FnCtx ctx, Expr.Case c, TailInfo tail) {
    ElmNode scrutinee = compileExpr(ctx, c.scrutinee());
    int n = c.branches().size();
    FramePattern[] patterns = new FramePattern[n];
    ElmNode[] bodies = new ElmNode[n];
    for (int i = 0; i < n; i++) {
      Expr.Case.Branch br = c.branches().get(i);
      ctx.pushScope();
      Map<String, Binding> branchScope = ctx.topScope();
      patterns[i] =
          FramePattern.compile(
              br.pattern(),
              name -> {
                int slot = ctx.allocSlot(FrameSlotKind.Illegal);
                branchScope.put(name, new Binding(slot, false));
                return slot << 1;
              });
      boolean shadowed = tail != null && patternBinds(br.pattern(), tail.selfName);
      bodies[i] =
          (tail != null && !shadowed)
              ? compileTail(ctx, br.body(), tail)
              : compileExpr(ctx, br.body());
      ctx.popScope();
    }
    return new Nodes.Case(scrutinee, patterns, bodies, c.pos());
  }

  // --- free-variable helpers ---------------------------------------------

  private static boolean paramsBind(List<Pattern> params, String name) {
    for (Pattern p : params) {
      if (patternBinds(p, name)) {
        return true;
      }
    }
    return false;
  }

  private static boolean patternBinds(Pattern p, String name) {
    return switch (p) {
      case Pattern.Var v -> v.name().equals(name);
      case Pattern.Alias a -> a.name().equals(name) || patternBinds(a.pattern(), name);
      case Pattern.Cons c -> patternBinds(c.head(), name) || patternBinds(c.tail(), name);
      case Pattern.Tuple t -> t.items().stream().anyMatch(x -> patternBinds(x, name));
      case Pattern.ListPat l -> l.items().stream().anyMatch(x -> patternBinds(x, name));
      case Pattern.Ctor c -> c.args().stream().anyMatch(x -> patternBinds(x, name));
      case Pattern.RecordPat r -> r.fields().contains(name);
      default -> false;
    };
  }

  private static void collectPatternNames(Pattern p, Set<String> out) {
    switch (p) {
      case Pattern.Var v -> out.add(v.name());
      case Pattern.Alias a -> {
        out.add(a.name());
        collectPatternNames(a.pattern(), out);
      }
      case Pattern.Cons c -> {
        collectPatternNames(c.head(), out);
        collectPatternNames(c.tail(), out);
      }
      case Pattern.Tuple t -> {
        for (Pattern it : t.items()) collectPatternNames(it, out);
      }
      case Pattern.ListPat l -> {
        for (Pattern it : l.items()) collectPatternNames(it, out);
      }
      case Pattern.Ctor c -> {
        for (Pattern it : c.args()) collectPatternNames(it, out);
      }
      case Pattern.RecordPat r -> out.addAll(r.fields());
      default -> {}
    }
  }

  private static void collectFreeVars(Expr e, Set<String> bound, Set<String> out) {
    switch (e) {
      case Expr.Var v -> {
        if (v.module() == null && !bound.contains(v.name())) out.add(v.name());
      }
      case Expr.OpFunc o -> {
        if (!Operators.isBuiltin(o.op()) && !bound.contains(o.op())) out.add(o.op());
      }
      case Expr.ListLit l -> {
        for (Expr it : l.items()) collectFreeVars(it, bound, out);
      }
      case Expr.Tuple t -> {
        for (Expr it : t.items()) collectFreeVars(it, bound, out);
      }
      case Expr.Record r -> {
        for (Expr.Record.Field f : r.fields()) collectFreeVars(f.value(), bound, out);
      }
      case Expr.RecordUpdate u -> {
        if (!bound.contains(u.base())) out.add(u.base());
        for (Expr.Record.Field f : u.fields()) collectFreeVars(f.value(), bound, out);
      }
      case Expr.RecordAccess a -> collectFreeVars(a.target(), bound, out);
      case Expr.App app -> {
        collectFreeVars(app.fn(), bound, out);
        collectFreeVars(app.arg(), bound, out);
      }
      case Expr.BinOp b -> {
        if (!Operators.isBuiltin(b.op()) && !bound.contains(b.op())) out.add(b.op());
        collectFreeVars(b.left(), bound, out);
        collectFreeVars(b.right(), bound, out);
      }
      case Expr.Negate n -> collectFreeVars(n.operand(), bound, out);
      case Expr.If iff -> {
        collectFreeVars(iff.cond(), bound, out);
        collectFreeVars(iff.thenBranch(), bound, out);
        collectFreeVars(iff.elseBranch(), bound, out);
      }
      case Expr.Lambda l -> {
        Set<String> inner = new HashSet<>(bound);
        for (Pattern p : l.params()) collectPatternNames(p, inner);
        collectFreeVars(l.body(), inner, out);
      }
      case Expr.Let let -> {
        Set<String> inner = new HashSet<>(bound);
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) inner.add(v.name());
          else if (d instanceof Decl.Destructure de) collectPatternNames(de.pattern(), inner);
        }
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            Set<String> fnBound = new HashSet<>(inner);
            for (Pattern p : v.params()) collectPatternNames(p, fnBound);
            collectFreeVars(v.body(), fnBound, out);
          } else if (d instanceof Decl.Destructure de) {
            collectFreeVars(de.body(), inner, out);
          }
        }
        collectFreeVars(let.body(), inner, out);
      }
      case Expr.Case c -> {
        collectFreeVars(c.scrutinee(), bound, out);
        for (Expr.Case.Branch br : c.branches()) {
          Set<String> inner = new HashSet<>(bound);
          collectPatternNames(br.pattern(), inner);
          collectFreeVars(br.body(), inner, out);
        }
      }
      default -> {}
    }
  }

  /** Collects free vars of any {@link Expr.Lambda} or {@code let}-function nested inside {@code e}. */
  private static void collectFreeVarsInsideLambdas(Expr e, Set<String> bound, Set<String> out) {
    switch (e) {
      case Expr.Lambda l -> collectFreeVars(l, bound, out);
      case Expr.ListLit l -> {
        for (Expr it : l.items()) collectFreeVarsInsideLambdas(it, bound, out);
      }
      case Expr.Tuple t -> {
        for (Expr it : t.items()) collectFreeVarsInsideLambdas(it, bound, out);
      }
      case Expr.Record r -> {
        for (Expr.Record.Field f : r.fields()) collectFreeVarsInsideLambdas(f.value(), bound, out);
      }
      case Expr.RecordUpdate u -> {
        for (Expr.Record.Field f : u.fields()) collectFreeVarsInsideLambdas(f.value(), bound, out);
      }
      case Expr.RecordAccess a -> collectFreeVarsInsideLambdas(a.target(), bound, out);
      case Expr.App app -> {
        collectFreeVarsInsideLambdas(app.fn(), bound, out);
        collectFreeVarsInsideLambdas(app.arg(), bound, out);
      }
      case Expr.BinOp b -> {
        collectFreeVarsInsideLambdas(b.left(), bound, out);
        collectFreeVarsInsideLambdas(b.right(), bound, out);
      }
      case Expr.Negate n -> collectFreeVarsInsideLambdas(n.operand(), bound, out);
      case Expr.If iff -> {
        collectFreeVarsInsideLambdas(iff.cond(), bound, out);
        collectFreeVarsInsideLambdas(iff.thenBranch(), bound, out);
        collectFreeVarsInsideLambdas(iff.elseBranch(), bound, out);
      }
      case Expr.Let let -> {
        Set<String> inner = new HashSet<>(bound);
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) inner.add(v.name());
          else if (d instanceof Decl.Destructure de) collectPatternNames(de.pattern(), inner);
        }
        for (Decl d : let.defs()) {
          if (d instanceof Decl.Value v) {
            if (!v.params().isEmpty()) {
              Set<String> fnBound = new HashSet<>(inner);
              for (Pattern p : v.params()) collectPatternNames(p, fnBound);
              collectFreeVars(v.body(), fnBound, out);
            } else {
              collectFreeVarsInsideLambdas(v.body(), inner, out);
            }
          } else if (d instanceof Decl.Destructure de) {
            collectFreeVarsInsideLambdas(de.body(), inner, out);
          }
        }
        collectFreeVarsInsideLambdas(let.body(), inner, out);
      }
      case Expr.Case c -> {
        collectFreeVarsInsideLambdas(c.scrutinee(), bound, out);
        for (Expr.Case.Branch br : c.branches()) {
          Set<String> inner = new HashSet<>(bound);
          collectPatternNames(br.pattern(), inner);
          collectFreeVarsInsideLambdas(br.body(), inner, out);
        }
      }
      default -> {}
    }
  }
}
