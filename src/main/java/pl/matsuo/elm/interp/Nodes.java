package pl.matsuo.elm.interp;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.profiles.CountingConditionProfile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.runtime.Builtin;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmRecord;
import pl.matsuo.elm.runtime.ElmTuple;

/** Concrete {@link ElmNode} implementations, one per expression form. */
public final class Nodes {

  private Nodes() {}

  /** A constant literal (Int/Float/String/Char/Unit). */
  public static final class Const extends ElmNode {
    @CompilationFinal private final Object value;

    public Const(Object value) {
      this.value = value;
    }

    @Override
    public Object execute(Scope scope) {
      return value;
    }
  }

  /** A (possibly qualified) variable reference, with inline caching for immutable globals. */
  public static final class Var extends ElmNode {
    private final String module;
    private final String name;
    private final RuntimeEnv env;
    private final pl.matsuo.elm.error.Position pos;
    @CompilationFinal private Object cachedGlobal;

    public Var(String module, String name, RuntimeEnv env) {
      this(module, name, env, null);
    }

    public Var(String module, String name, RuntimeEnv env, pl.matsuo.elm.error.Position pos) {
      this.module = module;
      this.name = name;
      this.env = env;
      this.pos = pos;
    }

    @Override
    public Object execute(Scope scope) {
      if (module == null) {
        Object local = scope.lookup(name);
        if (local != null) {
          return local;
        }
        Object g = cachedGlobal;
        if (g != null) {
          return g;
        }
        return resolveAndCacheGlobal();
      }
      Object g = cachedGlobal;
      if (g != null) {
        return g;
      }
      return resolveAndCacheQualified();
    }

    @CompilerDirectives.TruffleBoundary
    private Object resolveAndCacheGlobal() {
      try {
        Object v = env.resolveGlobal(name);
        CompilerDirectives.transferToInterpreterAndInvalidate();
        cachedGlobal = v;
        return v;
      } catch (pl.matsuo.elm.error.ElmRuntimeError e) {
        throw e.at(pos);
      }
    }

    @CompilerDirectives.TruffleBoundary
    private Object resolveAndCacheQualified() {
      try {
        Object v = env.resolveQualified(module, name);
        CompilerDirectives.transferToInterpreterAndInvalidate();
        cachedGlobal = v;
        return v;
      } catch (pl.matsuo.elm.error.ElmRuntimeError e) {
        throw e.at(pos);
      }
    }
  }

  /** A constructor used as a value, e.g. {@code Nothing} or {@code Just} (inline-cached). */
  public static final class Ctor extends ElmNode {
    private final String module;
    private final String name;
    private final RuntimeEnv env;
    @CompilationFinal private Object cached;

    public Ctor(String module, String name, RuntimeEnv env) {
      this.module = module;
      this.name = name;
      this.env = env;
    }

    @Override
    public Object execute(Scope scope) {
      Object v = cached;
      if (v != null) {
        return v;
      }
      return resolveAndCache();
    }

    @CompilerDirectives.TruffleBoundary
    private Object resolveAndCache() {
      Object v = env.constructorValue(module, name);
      CompilerDirectives.transferToInterpreterAndInvalidate();
      cached = v;
      return v;
    }
  }

  /** An operator used as a value, e.g. {@code (+)}. */
  public static final class OpFunc extends ElmNode {
    @CompilationFinal private final Builtin fn;

    public OpFunc(String op) {
      this.fn = Operators.asFunction(op);
    }

    @Override
    public Object execute(Scope scope) {
      return fn;
    }
  }

  public static final class ListLit extends ElmNode {
    @Children private final ElmNode[] items;

    public ListLit(ElmNode[] items) {
      this.items = items;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      ElmList result = ElmList.NIL;
      for (int i = items.length - 1; i >= 0; i--) {
        result = ElmList.cons(items[i].execute(scope), result);
      }
      return result;
    }
  }

  public static final class TupleLit extends ElmNode {
    @Children private final ElmNode[] items;

    public TupleLit(ElmNode[] items) {
      this.items = items;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      if (items.length == 2) {
        return ElmTuple.pair(items[0].execute(scope), items[1].execute(scope));
      }
      if (items.length == 3) {
        return ElmTuple.triple(
            items[0].execute(scope), items[1].execute(scope), items[2].execute(scope));
      }
      Object[] values = new Object[items.length];
      for (int i = 0; i < items.length; i++) {
        values[i] = items[i].execute(scope);
      }
      return new ElmTuple(values);
    }
  }

  public static final class RecordLit extends ElmNode {
    private final ElmRecord.Shape shape;
    @CompilationFinal(dimensions = 1) private final int[] slotOrder;
    @Children private final ElmNode[] values;

    public RecordLit(String[] names, ElmNode[] values) {
      ElmRecord.Layout layout = ElmRecord.Layout.forNames(names);
      this.shape = layout.shape();
      this.slotOrder = layout.slots();
      this.values = values;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      Object[] slots = new Object[values.length];
      for (int i = 0; i < values.length; i++) {
        slots[slotOrder[i]] = values[i].execute(scope);
      }
      return ElmRecord.of(shape, slots);
    }
  }

  public static final class RecordUpdate extends ElmNode {
    @Child private ElmNode base;
    @CompilationFinal(dimensions = 1) private final String[] names;
    @Children private final ElmNode[] values;
    @CompilationFinal private ElmRecord.Shape cachedShape;
    @CompilationFinal(dimensions = 1) private int[] cachedSlots;
    @CompilationFinal private boolean megamorphic;

    public RecordUpdate(ElmNode base, String[] names, ElmNode[] values) {
      this.base = base;
      this.names = names;
      this.values = values;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      Object b = base.execute(scope);
      if (!(b instanceof ElmRecord rec)) {
        throw nonRecordUpdate();
      }
      ElmRecord.Shape shape = rec.shape();
      if (!megamorphic && shape == cachedShape) {
        if (names.length == 1) {
          return rec.withAt(cachedSlots[0], values[0].execute(scope));
        }
        Object[] evaluated = new Object[names.length];
        for (int i = 0; i < names.length; i++) {
          evaluated[i] = values[i].execute(scope);
        }
        return rec.withSlots(cachedSlots, evaluated);
      }
      return updateSlow(scope, rec, shape);
    }

    private Object updateSlow(Scope scope, ElmRecord rec, ElmRecord.Shape shape) {
      if (!megamorphic) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        if (cachedShape == null) {
          int[] slots = new int[names.length];
          boolean allFound = true;
          for (int i = 0; i < names.length; i++) {
            slots[i] = shape.slotOf(names[i]);
            if (slots[i] < 0) allFound = false;
          }
          if (allFound) {
            cachedShape = shape;
            cachedSlots = slots;
            if (names.length == 1) {
              return rec.withAt(slots[0], values[0].execute(scope));
            }
            Object[] evaluated = new Object[names.length];
            for (int i = 0; i < names.length; i++) {
              evaluated[i] = values[i].execute(scope);
            }
            return rec.withSlots(slots, evaluated);
          }
        }
        megamorphic = true;
      }
      if (names.length == 1) {
        return rec.with(names[0], values[0].execute(scope));
      }
      Object[] evaluated = new Object[names.length];
      for (int i = 0; i < names.length; i++) {
        evaluated[i] = values[i].execute(scope);
      }
      return rec.withAll(names, evaluated);
    }

    @CompilerDirectives.TruffleBoundary
    private static ElmRuntimeError nonRecordUpdate() {
      return new ElmRuntimeError("Record update on a non-record value");
    }
  }

  public static final class Access extends ElmNode {
    @Child private ElmNode target;
    private final String field;
    @CompilationFinal private ElmRecord.Shape cachedShape;
    @CompilationFinal private int cachedSlot = -1;
    @CompilationFinal private boolean megamorphic;

    public Access(ElmNode target, String field) {
      this.target = target;
      this.field = field.intern();
    }

    @Override
    public Object execute(Scope scope) {
      Object t = target.execute(scope);
      if (!(t instanceof ElmRecord rec)) {
        throw nonRecordAccess(field);
      }
      ElmRecord.Shape shape = rec.shape();
      if (!megamorphic && shape == cachedShape) {
        return rec.getAt(cachedSlot);
      }
      return accessSlow(rec, shape);
    }

    private Object accessSlow(ElmRecord rec, ElmRecord.Shape shape) {
      if (!megamorphic) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        if (cachedShape == null) {
          int slot = shape.slotOf(field);
          if (slot >= 0) {
            cachedShape = shape;
            cachedSlot = slot;
            return rec.getAt(slot);
          }
        }
        megamorphic = true;
      }
      return rec.get(field);
    }

    @CompilerDirectives.TruffleBoundary
    private static ElmRuntimeError nonRecordAccess(String field) {
      return new ElmRuntimeError("Field access ." + field + " on a non-record value");
    }
  }

  public static final class Accessor extends ElmNode {
    @CompilationFinal private final Builtin fn;

    public Accessor(String field) {
      this.fn = new Builtin("." + field, 1, args -> ((ElmRecord) args[0]).get(field));
    }

    @Override
    public Object execute(Scope scope) {
      return fn;
    }
  }

  /**
   * A constructor applied to exactly its arity, built directly as an {@link ElmData} — skipping the
   * curried {@link Builtin} and the {@link Apply}/{@link pl.matsuo.elm.runtime.PartialApp} chain a
   * one-argument-at-a-time application would allocate. (Saturated record-alias constructors compile
   * to a {@link RecordLit} instead.)
   */
  public static final class CtorApp extends ElmNode {
    private final String name;
    @Children private final ElmNode[] args;

    public CtorApp(String name, ElmNode[] args) {
      this.name = name;
      this.args = args;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      Object[] values = new Object[args.length];
      for (int i = 0; i < args.length; i++) {
        values[i] = args[i].execute(scope);
      }
      return new pl.matsuo.elm.runtime.ElmData(name, values);
    }
  }

  public static final class App extends ElmNode {
    @Child private ElmNode fn;
    @Child private ElmNode arg;

    public App(ElmNode fn, ElmNode arg) {
      this.fn = fn;
      this.arg = arg;
    }

    @Override
    public Object execute(Scope scope) {
      return Apply.apply(fn.execute(scope), arg.execute(scope));
    }
  }

  /**
   * Binary operator node. {@code &&}/{@code ||} short-circuit; {@code + - * < ==} (and the derived
   * {@code > <= >= /=}) dispatch through self-specializing Truffle DSL nodes; the rest use
   * {@link Operators}.
   */
  public static final class BinOp extends ElmNode {
    private final String op;
    @Child private ElmNode left;
    @Child private ElmNode right;
    @Child private pl.matsuo.elm.interp.num.BinaryOp opNode;
    private final boolean swap;
    private final boolean negate;

    public BinOp(String op, ElmNode left, ElmNode right) {
      this.op = op;
      this.left = left;
      this.right = right;
      this.opNode = makeOpNode(op);
      this.swap = op.equals(">") || op.equals("<=");
      this.negate = op.equals("<=") || op.equals(">=") || op.equals("/=");
    }

    private static pl.matsuo.elm.interp.num.BinaryOp makeOpNode(String op) {
      return switch (op) {
        case "+" -> pl.matsuo.elm.interp.num.AddNodeGen.create();
        case "-" -> pl.matsuo.elm.interp.num.SubNodeGen.create();
        case "*" -> pl.matsuo.elm.interp.num.MulNodeGen.create();
        case "//" -> pl.matsuo.elm.interp.num.IntDivNodeGen.create();
        case "<", ">", "<=", ">=" -> pl.matsuo.elm.interp.num.LessNodeGen.create();
        case "==", "/=" -> pl.matsuo.elm.interp.num.EqualsNodeGen.create();
        default -> null;
      };
    }

    @Override
    public Object execute(Scope scope) {
      if (op.equals("&&")) {
        return (Boolean) left.execute(scope) ? right.execute(scope) : Boolean.FALSE;
      }
      if (op.equals("||")) {
        return (Boolean) left.execute(scope) ? Boolean.TRUE : right.execute(scope);
      }
      Object l = left.execute(scope);
      Object r = right.execute(scope);
      if (opNode == null) {
        return Operators.binary(op, l, r);
      }
      Object result = swap ? opNode.execute(r, l) : opNode.execute(l, r);
      return negate ? !(Boolean) result : result;
    }
  }

  public static final class Negate extends ElmNode {
    @Child private ElmNode operand;

    public Negate(ElmNode operand) {
      this.operand = operand;
    }

    @Override
    public Object execute(Scope scope) {
      return Operators.negate(operand.execute(scope));
    }
  }

  /** Short-circuiting {@code &&}. */
  public static final class And extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    private final CountingConditionProfile profile = CountingConditionProfile.create();

    public And(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public Object execute(Scope scope) {
      return profile.profile((Boolean) left.execute(scope)) ? right.execute(scope) : Boolean.FALSE;
    }
  }

  /** Short-circuiting {@code ||}. */
  public static final class Or extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    private final CountingConditionProfile profile = CountingConditionProfile.create();

    public Or(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public Object execute(Scope scope) {
      return profile.profile((Boolean) left.execute(scope)) ? Boolean.TRUE : right.execute(scope);
    }
  }

  /** Direct list cons {@code head :: tail} (bypasses {@link Operators#binary} switch). */
  public static final class Cons extends ElmNode {
    @Child private ElmNode head;
    @Child private ElmNode tail;

    public Cons(ElmNode head, ElmNode tail) {
      this.head = head;
      this.tail = tail;
    }

    @Override
    public Object execute(Scope scope) {
      return ElmList.cons(head.execute(scope), (ElmList) tail.execute(scope));
    }
  }

  public static final class If extends ElmNode {
    @Child private ElmNode cond;
    @Child private ElmNode thenBranch;
    @Child private ElmNode elseBranch;
    private final CountingConditionProfile profile = CountingConditionProfile.create();

    public If(ElmNode cond, ElmNode thenBranch, ElmNode elseBranch) {
      this.cond = cond;
      this.thenBranch = thenBranch;
      this.elseBranch = elseBranch;
    }

    @Override
    public Object execute(Scope scope) {
      return profile.profile((Boolean) cond.execute(scope))
          ? thenBranch.execute(scope)
          : elseBranch.execute(scope);
    }
  }

  /** Evaluates to a {@link Closure} capturing the current scope. */
  public static final class Lambda extends ElmNode {
    private final String name;
    private final RootCallTarget target;
    private final List<Pattern> params;

    public Lambda(String name, RootCallTarget target, List<Pattern> params) {
      this.name = name;
      this.target = target;
      this.params = params;
    }

    @Override
    public Object execute(Scope scope) {
      return new Closure(name, target, scope, params);
    }
  }

  public static final class Let extends ElmNode {
    @CompilationFinal(dimensions = 1) private final Pattern[] targets;
    @Children private final ElmNode[] rhs;
    @Child private ElmNode body;

    public Let(Pattern[] targets, ElmNode[] rhs, ElmNode body) {
      this.targets = targets;
      this.rhs = rhs;
      this.body = body;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      Scope local = scope.child();
      for (int i = 0; i < targets.length; i++) {
        Object value = rhs[i].execute(local);
        if (!PatternMatcher.match(targets[i], value, local)) {
          throw letMatchError();
        }
      }
      return body.execute(local);
    }

    @CompilerDirectives.TruffleBoundary
    private static ElmRuntimeError letMatchError() {
      return new ElmRuntimeError("Let binding pattern did not match");
    }
  }

  /**
   * Wraps a function body that contains self-tail-calls. Runs the body; if it yields a {@link
   * TailSignal}, rebinds the parameters in a fresh scope and loops instead of growing the stack.
   */
  public static final class TailLoop extends ElmNode {
    @Child private ElmNode body;
    @CompilationFinal(dimensions = 1) private final Pattern[] params;

    public TailLoop(ElmNode body, Pattern[] params) {
      this.body = body;
      this.params = params;
    }

    @Override
    public Object execute(Scope scope) {
      Scope base = scope.parent(); // the captured scope the parameters were bound under
      Scope current = scope;
      while (true) {
        Object result = body.execute(current);
        if (result instanceof TailSignal signal) {
          Scope next = base.child();
          rebindParams(signal.args(), next);
          current = next;
        } else {
          return result;
        }
      }
    }

    @ExplodeLoop
    private void rebindParams(Object[] args, Scope next) {
      for (int i = 0; i < params.length; i++) {
        Pattern p = params[i];
        if (p instanceof Pattern.Var v) {
          next.bind(v.name(), args[i]);
        } else {
          PatternMatcher.match(p, args[i], next);
        }
      }
    }
  }

  /** A saturated tail call to the enclosing function; evaluates args and yields a {@link TailSignal}. */
  public static final class SelfTailCall extends ElmNode {
    @Children private final ElmNode[] args;

    public SelfTailCall(ElmNode[] args) {
      this.args = args;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      Object[] values = new Object[args.length];
      for (int i = 0; i < args.length; i++) {
        values[i] = args[i].execute(scope);
      }
      return new TailSignal(values);
    }
  }

  public static final class Case extends ElmNode {
    @Child private ElmNode scrutinee;
    @CompilationFinal(dimensions = 1) private final Pattern[] patterns;
    @Children private final ElmNode[] bodies;
    private final pl.matsuo.elm.error.Position pos;

    public Case(ElmNode scrutinee, Pattern[] patterns, ElmNode[] bodies) {
      this(scrutinee, patterns, bodies, null);
    }

    public Case(
        ElmNode scrutinee,
        Pattern[] patterns,
        ElmNode[] bodies,
        pl.matsuo.elm.error.Position pos) {
      this.scrutinee = scrutinee;
      this.patterns = patterns;
      this.bodies = bodies;
      this.pos = pos;
    }

    @Override
    @ExplodeLoop
    public Object execute(Scope scope) {
      Object value = scrutinee.execute(scope);
      // One child frame reused across attempts: a failed branch runs no body, so nothing captures
      // its (reset) bindings; the matching branch keeps the frame and is never reset afterwards.
      Scope branch = scope.child();
      for (int i = 0; i < patterns.length; i++) {
        branch.reset();
        if (PatternMatcher.match(patterns[i], value, branch)) {
          return bodies[i].execute(branch);
        }
      }
      throw nonExhaustive(value, pos);
    }

    @CompilerDirectives.TruffleBoundary
    private static ElmRuntimeError nonExhaustive(Object value, pl.matsuo.elm.error.Position pos) {
      return new ElmRuntimeError("Non-exhaustive pattern match on: " + value, pos);
    }
  }
}
