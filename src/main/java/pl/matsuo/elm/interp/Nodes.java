package pl.matsuo.elm.interp;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RepeatingNode;
import com.oracle.truffle.api.nodes.UnexpectedResultException;
import com.oracle.truffle.api.profiles.CountingConditionProfile;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.error.Position;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmRecord;
import pl.matsuo.elm.runtime.ElmTuple;

/** Concrete {@link ElmNode} implementations backed by Truffle {@link VirtualFrame}s. */
public final class Nodes {

  private Nodes() {}

  // --- constants ---------------------------------------------------------

  public static final class Const extends ElmNode {
    @CompilationFinal private final Object value;

    public Const(Object value) {
      this.value = value;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return value;
    }
  }

  public static final class ConstLong extends ElmNode {
    private final long value;

    public ConstLong(long value) {
      this.value = value;
    }

    @Override
    public long executeLong(VirtualFrame frame) {
      return value;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return value;
    }
  }

  public static final class ConstDouble extends ElmNode {
    private final double value;

    public ConstDouble(double value) {
      this.value = value;
    }

    @Override
    public double executeDouble(VirtualFrame frame) {
      return value;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return value;
    }
  }

  public static final class ConstBool extends ElmNode {
    private final boolean value;

    public ConstBool(boolean value) {
      this.value = value;
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) {
      return value;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return value;
    }
  }

  // --- lexical / captured / global variables -----------------------------

  /** Reads a local variable or parameter directly from its {@link VirtualFrame} slot. */
  public static final class LocalVar extends ElmNode {
    private final int slot;

    public LocalVar(int slot) {
      this.slot = slot;
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      if (frame.isLong(slot)) {
        return frame.getLong(slot);
      }
      throw new UnexpectedResultException(frame.getValue(slot));
    }

    @Override
    public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
      if (frame.isDouble(slot)) {
        return frame.getDouble(slot);
      }
      throw new UnexpectedResultException(frame.getValue(slot));
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) throws UnexpectedResultException {
      if (frame.isBoolean(slot)) {
        return frame.getBoolean(slot);
      }
      throw new UnexpectedResultException(frame.getValue(slot));
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return frame.getValue(slot);
    }
  }

  /** Reads a mutable {@link Cell} local binding (only used for recursive {@code let} bindings). */
  public static final class LocalCellVar extends ElmNode {
    private final int slot;

    public LocalCellVar(int slot) {
      this.slot = slot;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return ((Cell) frame.getObject(slot)).value;
    }
  }

  /** Reads a free variable captured by value from {@code frame.getArguments()[0]}. */
  public static final class CapturedVar extends ElmNode {
    private final int index;

    public CapturedVar(int index) {
      this.index = index;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return ((Object[]) frame.getArguments()[0])[index];
    }
  }

  /** Reads a captured {@link Cell} free variable from {@code frame.getArguments()[0]}. */
  public static final class CapturedCellVar extends ElmNode {
    private final int index;

    public CapturedCellVar(int index) {
      this.index = index;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return ((Cell) ((Object[]) frame.getArguments()[0])[index]).value;
    }
  }

  /** A global (unqualified or qualified) variable reference with {@code @CompilationFinal} IC. */
  public static final class GlobalVar extends ElmNode {
    private final String module;
    private final String name;
    private final RuntimeEnv env;
    private final Position pos;
    @CompilationFinal private Object cachedGlobal;

    public GlobalVar(String module, String name, RuntimeEnv env, Position pos) {
      this.module = module;
      this.name = name;
      this.env = env;
      this.pos = pos;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      Object g = cachedGlobal;
      if (g != null) {
        return g;
      }
      return resolveAndCache();
    }

    @CompilerDirectives.TruffleBoundary
    private Object resolveAndCache() {
      try {
        Object v = module == null ? env.resolveGlobal(name) : env.resolveQualified(module, name);
        CompilerDirectives.transferToInterpreterAndInvalidate();
        cachedGlobal = v;
        return v;
      } catch (ElmRuntimeError e) {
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
    public Object executeGeneric(VirtualFrame frame) {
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

  // --- data constructors & records ---------------------------------------

  public static final class ListLit extends ElmNode {
    @Children private final ElmNode[] items;

    public ListLit(ElmNode[] items) {
      this.items = items;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      ElmList result = ElmList.NIL;
      for (int i = items.length - 1; i >= 0; i--) {
        result = ElmList.cons(items[i].executeGeneric(frame), result);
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
    public Object executeGeneric(VirtualFrame frame) {
      if (items.length == 2) {
        return ElmTuple.pair(items[0].executeGeneric(frame), items[1].executeGeneric(frame));
      }
      if (items.length == 3) {
        return ElmTuple.triple(
            items[0].executeGeneric(frame),
            items[1].executeGeneric(frame),
            items[2].executeGeneric(frame));
      }
      Object[] values = new Object[items.length];
      for (int i = 0; i < items.length; i++) {
        values[i] = items[i].executeGeneric(frame);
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
    public Object executeGeneric(VirtualFrame frame) {
      Object[] slots = new Object[values.length];
      for (int i = 0; i < values.length; i++) {
        slots[slotOrder[i]] = values[i].executeGeneric(frame);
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
    public Object executeGeneric(VirtualFrame frame) {
      Object b = base.executeGeneric(frame);
      if (!(b instanceof ElmRecord rec)) {
        throw nonRecordUpdate();
      }
      ElmRecord.Shape shape = rec.shape();
      if (!megamorphic && shape == cachedShape) {
        if (names.length == 1) {
          return rec.withAt(cachedSlots[0], values[0].executeGeneric(frame));
        }
        Object[] evaluated = new Object[names.length];
        for (int i = 0; i < names.length; i++) {
          evaluated[i] = values[i].executeGeneric(frame);
        }
        return rec.withSlots(cachedSlots, evaluated);
      }
      return updateSlow(frame, rec, shape);
    }

    private Object updateSlow(VirtualFrame frame, ElmRecord rec, ElmRecord.Shape shape) {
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
              return rec.withAt(slots[0], values[0].executeGeneric(frame));
            }
            Object[] evaluated = new Object[names.length];
            for (int i = 0; i < names.length; i++) {
              evaluated[i] = values[i].executeGeneric(frame);
            }
            return rec.withSlots(slots, evaluated);
          }
        }
        megamorphic = true;
      }
      if (names.length == 1) {
        return rec.with(names[0], values[0].executeGeneric(frame));
      }
      Object[] evaluated = new Object[names.length];
      for (int i = 0; i < names.length; i++) {
        evaluated[i] = values[i].executeGeneric(frame);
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
    public Object executeGeneric(VirtualFrame frame) {
      Object t = target.executeGeneric(frame);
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

  public static final class CtorApp extends ElmNode {
    private final String name;
    @Children private final ElmNode[] args;

    public CtorApp(String name, ElmNode[] args) {
      this.name = name;
      this.args = args;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      Object[] values = new Object[args.length];
      for (int i = 0; i < args.length; i++) {
        values[i] = args[i].executeGeneric(frame);
      }
      return new ElmData(name, values);
    }
  }

  public static final class Cons extends ElmNode {
    @Child private ElmNode head;
    @Child private ElmNode tail;

    public Cons(ElmNode head, ElmNode tail) {
      this.head = head;
      this.tail = tail;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return ElmList.cons(head.executeGeneric(frame), (ElmList) tail.executeGeneric(frame));
    }
  }

  // --- flattened N-ary calls with DirectCallNode PIC ---------------------

  private static final int PIC_LIMIT = 2;

  public static final class Call1 extends ElmNode {
    @Child private ElmNode fnNode;
    @Child private ElmNode arg0Node;
    @Child private Dispatch1 dispatch = new UninitDispatch1(0);

    public Call1(ElmNode fnNode, ElmNode arg0Node) {
      this.fnNode = fnNode;
      this.arg0Node = arg0Node;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      Object fn = fnNode.executeGeneric(frame);
      Object a0 = arg0Node.executeGeneric(frame);
      return dispatch.execute(fn, a0);
    }
  }

  abstract static class Dispatch1 extends Node {
    abstract Object execute(Object fn, Object a0);
  }

  private static final class UninitDispatch1 extends Dispatch1 {
    private final int depth;

    UninitDispatch1(int depth) {
      this.depth = depth;
    }

    @Override
    Object execute(Object fn, Object a0) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (depth < PIC_LIMIT && fn instanceof Closure c && c.arity() == 1) {
        CachedDispatch1 cached =
            new CachedDispatch1(
                c.target(),
                Truffle.getRuntime().createDirectCallNode(c.target()),
                new UninitDispatch1(depth + 1));
        replace(cached);
        return cached.callNode.call(c.captured(), a0);
      }
      GenericDispatch1 generic = new GenericDispatch1();
      replace(generic);
      return generic.execute(fn, a0);
    }
  }

  private static final class CachedDispatch1 extends Dispatch1 {
    private final RootCallTarget cachedTarget;
    @Child DirectCallNode callNode;
    @Child private Dispatch1 next;

    CachedDispatch1(RootCallTarget cachedTarget, DirectCallNode callNode, Dispatch1 next) {
      this.cachedTarget = cachedTarget;
      this.callNode = callNode;
      this.next = next;
    }

    @Override
    Object execute(Object fn, Object a0) {
      if (fn instanceof Closure c && c.target() == cachedTarget) {
        return callNode.call(c.captured(), a0);
      }
      return next.execute(fn, a0);
    }
  }

  private static final class GenericDispatch1 extends Dispatch1 {
    @Override
    Object execute(Object fn, Object a0) {
      return apply1Boundary(fn, a0);
    }

    @CompilerDirectives.TruffleBoundary
    private static Object apply1Boundary(Object fn, Object a0) {
      return Apply.apply(fn, a0);
    }
  }

  public static final class Call2 extends ElmNode {
    @Child private ElmNode fnNode;
    @Child private ElmNode arg0Node;
    @Child private ElmNode arg1Node;
    @Child private Dispatch2 dispatch = new UninitDispatch2(0);

    public Call2(ElmNode fnNode, ElmNode arg0Node, ElmNode arg1Node) {
      this.fnNode = fnNode;
      this.arg0Node = arg0Node;
      this.arg1Node = arg1Node;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      Object fn = fnNode.executeGeneric(frame);
      Object a0 = arg0Node.executeGeneric(frame);
      Object a1 = arg1Node.executeGeneric(frame);
      return dispatch.execute(fn, a0, a1);
    }
  }

  abstract static class Dispatch2 extends Node {
    abstract Object execute(Object fn, Object a0, Object a1);
  }

  private static final class UninitDispatch2 extends Dispatch2 {
    private final int depth;

    UninitDispatch2(int depth) {
      this.depth = depth;
    }

    @Override
    Object execute(Object fn, Object a0, Object a1) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (depth < PIC_LIMIT && fn instanceof Closure c && c.arity() == 2) {
        CachedDispatch2 cached =
            new CachedDispatch2(
                c.target(),
                Truffle.getRuntime().createDirectCallNode(c.target()),
                new UninitDispatch2(depth + 1));
        replace(cached);
        return cached.callNode.call(c.captured(), a0, a1);
      }
      GenericDispatch2 generic = new GenericDispatch2();
      replace(generic);
      return generic.execute(fn, a0, a1);
    }
  }

  private static final class CachedDispatch2 extends Dispatch2 {
    private final RootCallTarget cachedTarget;
    @Child DirectCallNode callNode;
    @Child private Dispatch2 next;

    CachedDispatch2(RootCallTarget cachedTarget, DirectCallNode callNode, Dispatch2 next) {
      this.cachedTarget = cachedTarget;
      this.callNode = callNode;
      this.next = next;
    }

    @Override
    Object execute(Object fn, Object a0, Object a1) {
      if (fn instanceof Closure c && c.target() == cachedTarget) {
        return callNode.call(c.captured(), a0, a1);
      }
      return next.execute(fn, a0, a1);
    }
  }

  private static final class GenericDispatch2 extends Dispatch2 {
    @Override
    Object execute(Object fn, Object a0, Object a1) {
      return apply2Boundary(fn, a0, a1);
    }

    @CompilerDirectives.TruffleBoundary
    private static Object apply2Boundary(Object fn, Object a0, Object a1) {
      return Apply.apply2(fn, a0, a1);
    }
  }

  public static final class Call3 extends ElmNode {
    @Child private ElmNode fnNode;
    @Child private ElmNode arg0Node;
    @Child private ElmNode arg1Node;
    @Child private ElmNode arg2Node;
    @Child private Dispatch3 dispatch = new UninitDispatch3(0);

    public Call3(ElmNode fnNode, ElmNode arg0Node, ElmNode arg1Node, ElmNode arg2Node) {
      this.fnNode = fnNode;
      this.arg0Node = arg0Node;
      this.arg1Node = arg1Node;
      this.arg2Node = arg2Node;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      Object fn = fnNode.executeGeneric(frame);
      Object a0 = arg0Node.executeGeneric(frame);
      Object a1 = arg1Node.executeGeneric(frame);
      Object a2 = arg2Node.executeGeneric(frame);
      return dispatch.execute(fn, a0, a1, a2);
    }
  }

  abstract static class Dispatch3 extends Node {
    abstract Object execute(Object fn, Object a0, Object a1, Object a2);
  }

  private static final class UninitDispatch3 extends Dispatch3 {
    private final int depth;

    UninitDispatch3(int depth) {
      this.depth = depth;
    }

    @Override
    Object execute(Object fn, Object a0, Object a1, Object a2) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (depth < PIC_LIMIT && fn instanceof Closure c && c.arity() == 3) {
        CachedDispatch3 cached =
            new CachedDispatch3(
                c.target(),
                Truffle.getRuntime().createDirectCallNode(c.target()),
                new UninitDispatch3(depth + 1));
        replace(cached);
        return cached.callNode.call(c.captured(), a0, a1, a2);
      }
      GenericDispatch3 generic = new GenericDispatch3();
      replace(generic);
      return generic.execute(fn, a0, a1, a2);
    }
  }

  private static final class CachedDispatch3 extends Dispatch3 {
    private final RootCallTarget cachedTarget;
    @Child DirectCallNode callNode;
    @Child private Dispatch3 next;

    CachedDispatch3(RootCallTarget cachedTarget, DirectCallNode callNode, Dispatch3 next) {
      this.cachedTarget = cachedTarget;
      this.callNode = callNode;
      this.next = next;
    }

    @Override
    Object execute(Object fn, Object a0, Object a1, Object a2) {
      if (fn instanceof Closure c && c.target() == cachedTarget) {
        return callNode.call(c.captured(), a0, a1, a2);
      }
      return next.execute(fn, a0, a1, a2);
    }
  }

  private static final class GenericDispatch3 extends Dispatch3 {
    @Override
    Object execute(Object fn, Object a0, Object a1, Object a2) {
      return apply3Boundary(fn, a0, a1, a2);
    }

    @CompilerDirectives.TruffleBoundary
    private static Object apply3Boundary(Object fn, Object a0, Object a1, Object a2) {
      return Apply.apply3(fn, a0, a1, a2);
    }
  }

  public static final class CallN extends ElmNode {
    @Child private ElmNode fnNode;
    @Children private final ElmNode[] argNodes;
    @CompilationFinal private RootCallTarget cachedTarget;
    @Child private DirectCallNode callNode;
    @CompilationFinal private boolean megamorphic;

    public CallN(ElmNode fnNode, ElmNode[] argNodes) {
      this.fnNode = fnNode;
      this.argNodes = argNodes;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      Object fn = fnNode.executeGeneric(frame);
      int n = argNodes.length;
      if (!megamorphic && fn instanceof Closure c && c.target() == cachedTarget) {
        Object[] full = new Object[n + 1];
        full[0] = c.captured();
        for (int i = 0; i < n; i++) {
          full[i + 1] = argNodes[i].executeGeneric(frame);
        }
        return callNode.call(full);
      }
      Object[] evaluated = new Object[n];
      for (int i = 0; i < n; i++) {
        evaluated[i] = argNodes[i].executeGeneric(frame);
      }
      if (!megamorphic) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        if (cachedTarget == null && fn instanceof Closure c && c.arity() == n) {
          cachedTarget = c.target();
          callNode = insert(Truffle.getRuntime().createDirectCallNode(c.target()));
          Object[] full = new Object[n + 1];
          full[0] = c.captured();
          System.arraycopy(evaluated, 0, full, 1, n);
          return callNode.call(full);
        }
        megamorphic = true;
      }
      return applyAllBoundary(fn, evaluated);
    }

    @CompilerDirectives.TruffleBoundary
    private static Object applyAllBoundary(Object fn, Object[] args) {
      return Apply.applyAll(fn, args);
    }
  }

  // --- specialized typed arithmetic & comparisons ------------------------

  private static final byte ST_UNINIT = 0;
  private static final byte ST_LONG = 1;
  private static final byte ST_DOUBLE = 2;
  private static final byte ST_BOOL = 3;
  private static final byte ST_GENERIC = 4;

  public static final class Add extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    @CompilationFinal private byte state = ST_UNINIT;

    public Add(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_LONG) {
        long l;
        try {
          l = left.executeLong(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(
              specialize(e.getResult(), right.executeGeneric(frame)));
        }
        long r;
        try {
          r = right.executeLong(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(specialize(l, e.getResult()));
        }
        return l + r;
      }
      return super.executeLong(frame);
    }

    @Override
    public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_DOUBLE) {
        double l;
        try {
          l = left.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(
              specialize(e.getResult(), right.executeGeneric(frame)));
        }
        double r;
        try {
          r = right.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(specialize(l, e.getResult()));
        }
        return l + r;
      }
      return super.executeDouble(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      if (state == ST_LONG) {
        try {
          return executeLong(frame);
        } catch (UnexpectedResultException e) {
          return e.getResult();
        }
      }
      if (state == ST_DOUBLE) {
        try {
          return executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return e.getResult();
        }
      }
      Object l = left.executeGeneric(frame);
      Object r = right.executeGeneric(frame);
      if (state == ST_UNINIT) {
        return specialize(l, r);
      }
      return Operators.binary("+", l, r);
    }

    private Object specialize(Object l, Object r) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (state == ST_UNINIT) {
        if (l instanceof Long a && r instanceof Long b) {
          state = ST_LONG;
          return a.longValue() + b.longValue();
        }
        if (l instanceof Double a && r instanceof Double b) {
          state = ST_DOUBLE;
          return a.doubleValue() + b.doubleValue();
        }
      }
      state = ST_GENERIC;
      return Operators.binary("+", l, r);
    }
  }

  public static final class Sub extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    @CompilationFinal private byte state = ST_UNINIT;

    public Sub(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_LONG) {
        long l;
        try {
          l = left.executeLong(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(
              specialize(e.getResult(), right.executeGeneric(frame)));
        }
        long r;
        try {
          r = right.executeLong(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(specialize(l, e.getResult()));
        }
        return l - r;
      }
      return super.executeLong(frame);
    }

    @Override
    public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_DOUBLE) {
        double l;
        try {
          l = left.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(
              specialize(e.getResult(), right.executeGeneric(frame)));
        }
        double r;
        try {
          r = right.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(specialize(l, e.getResult()));
        }
        return l - r;
      }
      return super.executeDouble(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      if (state == ST_LONG) {
        try {
          return executeLong(frame);
        } catch (UnexpectedResultException e) {
          return e.getResult();
        }
      }
      if (state == ST_DOUBLE) {
        try {
          return executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return e.getResult();
        }
      }
      Object l = left.executeGeneric(frame);
      Object r = right.executeGeneric(frame);
      if (state == ST_UNINIT) {
        return specialize(l, r);
      }
      return Operators.binary("-", l, r);
    }

    private Object specialize(Object l, Object r) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (state == ST_UNINIT) {
        if (l instanceof Long a && r instanceof Long b) {
          state = ST_LONG;
          return a.longValue() - b.longValue();
        }
        if (l instanceof Double a && r instanceof Double b) {
          state = ST_DOUBLE;
          return a.doubleValue() - b.doubleValue();
        }
      }
      state = ST_GENERIC;
      return Operators.binary("-", l, r);
    }
  }

  public static final class Mul extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    @CompilationFinal private byte state = ST_UNINIT;

    public Mul(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_LONG) {
        long l;
        try {
          l = left.executeLong(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(
              specialize(e.getResult(), right.executeGeneric(frame)));
        }
        long r;
        try {
          r = right.executeLong(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(specialize(l, e.getResult()));
        }
        return l * r;
      }
      return super.executeLong(frame);
    }

    @Override
    public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_DOUBLE) {
        double l;
        try {
          l = left.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(
              specialize(e.getResult(), right.executeGeneric(frame)));
        }
        double r;
        try {
          r = right.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          throw new UnexpectedResultException(specialize(l, e.getResult()));
        }
        return l * r;
      }
      return super.executeDouble(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      if (state == ST_LONG) {
        try {
          return executeLong(frame);
        } catch (UnexpectedResultException e) {
          return e.getResult();
        }
      }
      if (state == ST_DOUBLE) {
        try {
          return executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return e.getResult();
        }
      }
      Object l = left.executeGeneric(frame);
      Object r = right.executeGeneric(frame);
      if (state == ST_UNINIT) {
        return specialize(l, r);
      }
      return Operators.binary("*", l, r);
    }

    private Object specialize(Object l, Object r) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (state == ST_UNINIT) {
        if (l instanceof Long a && r instanceof Long b) {
          state = ST_LONG;
          return a.longValue() * b.longValue();
        }
        if (l instanceof Double a && r instanceof Double b) {
          state = ST_DOUBLE;
          return a.doubleValue() * b.doubleValue();
        }
      }
      state = ST_GENERIC;
      return Operators.binary("*", l, r);
    }
  }

  public static final class IntDiv extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;

    public IntDiv(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      return left.executeLong(frame) / right.executeLong(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      try {
        return left.executeLong(frame) / right.executeLong(frame);
      } catch (UnexpectedResultException e) {
        return Operators.binary("//", left.executeGeneric(frame), right.executeGeneric(frame));
      }
    }
  }

  public static final class Cmp extends ElmNode {
    public static final int LT = 0;
    public static final int LE = 1;
    public static final int GT = 2;
    public static final int GE = 3;

    private final int kind;
    @Child private ElmNode left;
    @Child private ElmNode right;
    @CompilationFinal private byte state = ST_UNINIT;

    public Cmp(int kind, ElmNode left, ElmNode right) {
      this.kind = kind;
      this.left = left;
      this.right = right;
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) {
      if (state == ST_LONG) {
        long l;
        try {
          l = left.executeLong(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult(), right.executeGeneric(frame));
        }
        long r;
        try {
          r = right.executeLong(frame);
        } catch (UnexpectedResultException e) {
          return specialize(l, e.getResult());
        }
        return switch (kind) {
          case LT -> l < r;
          case LE -> l <= r;
          case GT -> l > r;
          default -> l >= r;
        };
      }
      if (state == ST_DOUBLE) {
        double l;
        try {
          l = left.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult(), right.executeGeneric(frame));
        }
        double r;
        try {
          r = right.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return specialize(l, e.getResult());
        }
        return switch (kind) {
          case LT -> l < r;
          case LE -> l <= r;
          case GT -> l > r;
          default -> l >= r;
        };
      }
      Object l = left.executeGeneric(frame);
      Object r = right.executeGeneric(frame);
      if (state == ST_UNINIT) {
        return specialize(l, r);
      }
      return compareGeneric(l, r);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return executeBoolean(frame);
    }

    private boolean specialize(Object l, Object r) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (state == ST_UNINIT) {
        if (l instanceof Long a && r instanceof Long b) {
          state = ST_LONG;
          long av = a.longValue(), bv = b.longValue();
          return switch (kind) {
            case LT -> av < bv;
            case LE -> av <= bv;
            case GT -> av > bv;
            default -> av >= bv;
          };
        }
        if (l instanceof Double a && r instanceof Double b) {
          state = ST_DOUBLE;
          double av = a.doubleValue(), bv = b.doubleValue();
          return switch (kind) {
            case LT -> av < bv;
            case LE -> av <= bv;
            case GT -> av > bv;
            default -> av >= bv;
          };
        }
      }
      state = ST_GENERIC;
      return compareGeneric(l, r);
    }

    @CompilerDirectives.TruffleBoundary
    private boolean compareGeneric(Object l, Object r) {
      int c = Operators.compareValues(l, r);
      return switch (kind) {
        case LT -> c < 0;
        case LE -> c <= 0;
        case GT -> c > 0;
        default -> c >= 0;
      };
    }
  }

  public static final class Eq extends ElmNode {
    private final boolean negate;
    @Child private ElmNode left;
    @Child private ElmNode right;
    @CompilationFinal private byte state = ST_UNINIT;

    public Eq(boolean negate, ElmNode left, ElmNode right) {
      this.negate = negate;
      this.left = left;
      this.right = right;
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) {
      if (state == ST_LONG) {
        long l;
        try {
          l = left.executeLong(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult(), right.executeGeneric(frame));
        }
        long r;
        try {
          r = right.executeLong(frame);
        } catch (UnexpectedResultException e) {
          return specialize(l, e.getResult());
        }
        return negate ? l != r : l == r;
      }
      if (state == ST_DOUBLE) {
        double l;
        try {
          l = left.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult(), right.executeGeneric(frame));
        }
        double r;
        try {
          r = right.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return specialize(l, e.getResult());
        }
        return negate ? l != r : l == r;
      }
      if (state == ST_BOOL) {
        boolean l;
        try {
          l = left.executeBoolean(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult(), right.executeGeneric(frame));
        }
        boolean r;
        try {
          r = right.executeBoolean(frame);
        } catch (UnexpectedResultException e) {
          return specialize(l, e.getResult());
        }
        return negate ? l != r : l == r;
      }
      Object l = left.executeGeneric(frame);
      Object r = right.executeGeneric(frame);
      if (state == ST_UNINIT) {
        return specialize(l, r);
      }
      return eqGeneric(l, r);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return executeBoolean(frame);
    }

    private boolean specialize(Object l, Object r) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (state == ST_UNINIT) {
        if (l instanceof Long a && r instanceof Long b) {
          state = ST_LONG;
          return negate ? a.longValue() != b.longValue() : a.longValue() == b.longValue();
        }
        if (l instanceof Double a && r instanceof Double b) {
          state = ST_DOUBLE;
          return negate ? a.doubleValue() != b.doubleValue() : a.doubleValue() == b.doubleValue();
        }
        if (l instanceof Boolean a && r instanceof Boolean b) {
          state = ST_BOOL;
          return negate ? a.booleanValue() != b.booleanValue() : a.booleanValue() == b.booleanValue();
        }
      }
      state = ST_GENERIC;
      return eqGeneric(l, r);
    }

    @CompilerDirectives.TruffleBoundary
    private boolean eqGeneric(Object l, Object r) {
      boolean eq = Operators.equals(l, r);
      return negate ? !eq : eq;
    }
  }

  /** Fallback binary operator node for {@code /}, {@code ^}, {@code ++}, {@code <<}, {@code >>}. */
  public static final class BinOp extends ElmNode {
    private final String op;
    @Child private ElmNode left;
    @Child private ElmNode right;

    public BinOp(String op, ElmNode left, ElmNode right) {
      this.op = op;
      this.left = left;
      this.right = right;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return Operators.binary(op, left.executeGeneric(frame), right.executeGeneric(frame));
    }
  }

  public static final class Negate extends ElmNode {
    @Child private ElmNode operand;
    @CompilationFinal private byte state = ST_UNINIT;

    public Negate(ElmNode operand) {
      this.operand = operand;
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_LONG) {
        return -operand.executeLong(frame);
      }
      return super.executeLong(frame);
    }

    @Override
    public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
      if (state == ST_DOUBLE) {
        return -operand.executeDouble(frame);
      }
      return super.executeDouble(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      if (state == ST_LONG) {
        try {
          return -operand.executeLong(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult());
        }
      }
      if (state == ST_DOUBLE) {
        try {
          return -operand.executeDouble(frame);
        } catch (UnexpectedResultException e) {
          return specialize(e.getResult());
        }
      }
      Object v = operand.executeGeneric(frame);
      if (state == ST_UNINIT) {
        return specialize(v);
      }
      return Operators.negate(v);
    }

    private Object specialize(Object v) {
      CompilerDirectives.transferToInterpreterAndInvalidate();
      if (state == ST_UNINIT) {
        if (v instanceof Long l) {
          state = ST_LONG;
          return -l.longValue();
        }
        if (v instanceof Double d) {
          state = ST_DOUBLE;
          return -d.doubleValue();
        }
      }
      state = ST_GENERIC;
      return Operators.negate(v);
    }
  }

  public static final class And extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    private final CountingConditionProfile profile = CountingConditionProfile.create();

    public And(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) throws UnexpectedResultException {
      return profile.profile(left.executeBoolean(frame)) && right.executeBoolean(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      try {
        return executeBoolean(frame);
      } catch (UnexpectedResultException e) {
        return e.getResult();
      }
    }
  }

  public static final class Or extends ElmNode {
    @Child private ElmNode left;
    @Child private ElmNode right;
    private final CountingConditionProfile profile = CountingConditionProfile.create();

    public Or(ElmNode left, ElmNode right) {
      this.left = left;
      this.right = right;
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) throws UnexpectedResultException {
      return profile.profile(left.executeBoolean(frame)) || right.executeBoolean(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      try {
        return executeBoolean(frame);
      } catch (UnexpectedResultException e) {
        return e.getResult();
      }
    }
  }

  // --- control flow, closures, let, tail loops, case ---------------------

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

    private boolean evalCond(VirtualFrame frame) {
      try {
        return profile.profile(cond.executeBoolean(frame));
      } catch (UnexpectedResultException e) {
        return profile.profile((Boolean) e.getResult());
      }
    }

    @Override
    public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
      return evalCond(frame) ? thenBranch.executeLong(frame) : elseBranch.executeLong(frame);
    }

    @Override
    public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
      return evalCond(frame) ? thenBranch.executeDouble(frame) : elseBranch.executeDouble(frame);
    }

    @Override
    public boolean executeBoolean(VirtualFrame frame) throws UnexpectedResultException {
      return evalCond(frame)
          ? thenBranch.executeBoolean(frame)
          : elseBranch.executeBoolean(frame);
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      return evalCond(frame) ? thenBranch.executeGeneric(frame) : elseBranch.executeGeneric(frame);
    }
  }

  /** Allocates a {@link Closure} capturing ONLY the function's free variables in a flat array. */
  public static final class Lambda extends ElmNode {
    private final String name;
    private final RootCallTarget target;
    private final int arity;
    /** Each entry: {@code >= 0} reads local frame slot {@code s}; {@code < 0} reads outer captured index {@code ~s}. */
    @CompilationFinal(dimensions = 1) private final int[] captureSources;

    public Lambda(String name, RootCallTarget target, int arity, int[] captureSources) {
      this.name = name;
      this.target = target;
      this.arity = arity;
      this.captureSources = captureSources;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      int n = captureSources.length;
      Object[] captured = new Object[n];
      Object[] outer = null;
      for (int i = 0; i < n; i++) {
        int src = captureSources[i];
        if (src >= 0) {
          captured[i] = frame.getValue(src);
        } else {
          if (outer == null) {
            outer = (Object[]) frame.getArguments()[0];
          }
          captured[i] = outer[~src];
        }
      }
      return new Closure(name, target, captured, arity);
    }
  }

  public static final class Let extends ElmNode {
    @CompilationFinal(dimensions = 1) private final int[] cellSlots;
    @Children private final FramePattern[] targets;
    @Children private final ElmNode[] rhs;
    @Child private ElmNode body;

    public Let(int[] cellSlots, FramePattern[] targets, ElmNode[] rhs, ElmNode body) {
      this.cellSlots = cellSlots;
      this.targets = targets;
      this.rhs = rhs;
      this.body = body;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      for (int i = 0; i < cellSlots.length; i++) {
        frame.setObject(cellSlots[i], new Cell());
      }
      for (int i = 0; i < targets.length; i++) {
        Object value = rhs[i].executeGeneric(frame);
        if (!targets[i].match(frame, value)) {
          throw letMatchError();
        }
      }
      return body.executeGeneric(frame);
    }

    @CompilerDirectives.TruffleBoundary
    private static ElmRuntimeError letMatchError() {
      return new ElmRuntimeError("Let binding pattern did not match");
    }
  }

  /**
   * Truffle {@link LoopNode}-backed self-tail-call loop: enables OSR compilation and keeps loop
   * parameters in unboxed {@link VirtualFrame} slots with zero allocations per iteration.
   */
  public static final class TailLoop extends ElmNode {
    static final Object CONTINUE = new Object();

    @Child private LoopNode loopNode;
    private final int resultSlot;

    public TailLoop(ElmNode body, int resultSlot) {
      this.loopNode = Truffle.getRuntime().createLoopNode(new TailRepeating(body, resultSlot));
      this.resultSlot = resultSlot;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      loopNode.execute(frame);
      return frame.getValue(resultSlot);
    }

    private static final class TailRepeating extends Node implements RepeatingNode {
      @Child private ElmNode body;
      private final int resultSlot;

      TailRepeating(ElmNode body, int resultSlot) {
        this.body = body;
        this.resultSlot = resultSlot;
      }

      @Override
      public boolean executeRepeating(VirtualFrame frame) {
        Object result = body.executeGeneric(frame);
        if (result == CONTINUE) {
          return true;
        }
        writeSlot(frame, resultSlot, result);
        return false;
      }
    }
  }

  /** Zero-allocation 1-arg self-tail-call into a simple parameter slot. */
  public static final class SelfTailCall1 extends ElmNode {
    @Child private ElmNode arg0;
    private final int slot0;

    public SelfTailCall1(ElmNode arg0, int slot0) {
      this.arg0 = arg0;
      this.slot0 = slot0;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      if (slot0 >= 0 && frame.getFrameDescriptor().getSlotKind(slot0) == FrameSlotKind.Long) {
        try {
          frame.setLong(slot0, arg0.executeLong(frame));
          return TailLoop.CONTINUE;
        } catch (UnexpectedResultException e) {
          writeSlot(frame, slot0, e.getResult());
          return TailLoop.CONTINUE;
        }
      }
      Object v0 = arg0.executeGeneric(frame);
      if (slot0 >= 0) {
        writeSlot(frame, slot0, v0);
      }
      return TailLoop.CONTINUE;
    }
  }

  /** Zero-allocation 2-arg self-tail-call into simple parameter slots (unboxed {@code long} fast path). */
  public static final class SelfTailCall2 extends ElmNode {
    @Child private ElmNode arg0;
    @Child private ElmNode arg1;
    private final int slot0;
    private final int slot1;

    public SelfTailCall2(ElmNode arg0, ElmNode arg1, int slot0, int slot1) {
      this.arg0 = arg0;
      this.arg1 = arg1;
      this.slot0 = slot0;
      this.slot1 = slot1;
    }

    @Override
    public Object executeGeneric(VirtualFrame frame) {
      FrameDescriptor fd = frame.getFrameDescriptor();
      if (slot0 >= 0
          && slot1 >= 0
          && fd.getSlotKind(slot0) == FrameSlotKind.Long
          && fd.getSlotKind(slot1) == FrameSlotKind.Long) {
        long v0;
        try {
          v0 = arg0.executeLong(frame);
        } catch (UnexpectedResultException e) {
          Object o1 = arg1.executeGeneric(frame);
          writeSlot(frame, slot0, e.getResult());
          writeSlot(frame, slot1, o1);
          return TailLoop.CONTINUE;
        }
        long v1;
        try {
          v1 = arg1.executeLong(frame);
        } catch (UnexpectedResultException e) {
          writeSlot(frame, slot0, v0);
          writeSlot(frame, slot1, e.getResult());
          return TailLoop.CONTINUE;
        }
        frame.setLong(slot0, v0);
        frame.setLong(slot1, v1);
        return TailLoop.CONTINUE;
      }
      Object o0 = arg0.executeGeneric(frame);
      Object o1 = arg1.executeGeneric(frame);
      if (slot0 >= 0) writeSlot(frame, slot0, o0);
      if (slot1 >= 0) writeSlot(frame, slot1, o1);
      return TailLoop.CONTINUE;
    }
  }

  /** General N-arg self-tail-call (supports arbitrary arity and compound parameter patterns). */
  public static final class SelfTailCallN extends ElmNode {
    @Children private final ElmNode[] args;
    @CompilationFinal(dimensions = 1) private final int[] simpleSlots;
    @Children private final FramePattern[] complexPatterns;

    public SelfTailCallN(ElmNode[] args, int[] simpleSlots, FramePattern[] complexPatterns) {
      this.args = args;
      this.simpleSlots = simpleSlots;
      this.complexPatterns = complexPatterns;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      Object[] values = new Object[args.length];
      for (int i = 0; i < args.length; i++) {
        values[i] = args[i].executeGeneric(frame);
      }
      if (simpleSlots != null) {
        for (int i = 0; i < simpleSlots.length; i++) {
          int slot = simpleSlots[i];
          if (slot >= 0) {
            writeSlot(frame, slot, values[i]);
          }
        }
      } else {
        for (int i = 0; i < complexPatterns.length; i++) {
          complexPatterns[i].match(frame, values[i]);
        }
      }
      return TailLoop.CONTINUE;
    }
  }

  public static final class Case extends ElmNode {
    @Child private ElmNode scrutinee;
    @Children private final FramePattern[] patterns;
    @Children private final ElmNode[] bodies;
    private final Position pos;

    public Case(ElmNode scrutinee, FramePattern[] patterns, ElmNode[] bodies, Position pos) {
      this.scrutinee = scrutinee;
      this.patterns = patterns;
      this.bodies = bodies;
      this.pos = pos;
    }

    @Override
    @ExplodeLoop
    public Object executeGeneric(VirtualFrame frame) {
      Object value = scrutinee.executeGeneric(frame);
      for (int i = 0; i < patterns.length; i++) {
        if (patterns[i].match(frame, value)) {
          return bodies[i].executeGeneric(frame);
        }
      }
      throw nonExhaustive(value, pos);
    }

    @CompilerDirectives.TruffleBoundary
    private static ElmRuntimeError nonExhaustive(Object value, Position pos) {
      return new ElmRuntimeError("Non-exhaustive pattern match on: " + value, pos);
    }
  }
}
