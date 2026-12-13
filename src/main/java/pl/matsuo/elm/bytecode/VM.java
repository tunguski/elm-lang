package pl.matsuo.elm.bytecode;

import static pl.matsuo.elm.bytecode.CompiledChunk.*;

import java.util.Arrays;
import pl.matsuo.elm.ast.Pattern;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.interp.Apply;
import pl.matsuo.elm.interp.Operators;
import pl.matsuo.elm.interp.PatternMatcher;
import pl.matsuo.elm.interp.RuntimeEnv;
import pl.matsuo.elm.interp.Scope;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmRecord;
import pl.matsuo.elm.runtime.ElmTuple;

/**
 * The bytecode virtual machine: a flat-array, shared-stack interpreter for {@link Chunk}s. Uses a
 * thread-local reusable operand/local stack so recursive calls and tail-recursive loops allocate
 * zero frames or scopes on the hot path.
 */
public final class VM {

  private static final int INITIAL_STACK = 16384;

  static final class VmStack {
    Object[] slots = new Object[INITIAL_STACK];
    int top = 0;

    Object[] ensure(int needed) {
      if (needed > slots.length) {
        int newLen = slots.length;
        while (newLen < needed) {
          newLen <<= 1;
        }
        slots = Arrays.copyOf(slots, newLen);
      }
      return slots;
    }
  }

  private static final ThreadLocal<VmStack> STACK = ThreadLocal.withInitial(VmStack::new);

  private VM() {}

  static VmStack currentStack() {
    return STACK.get();
  }

  /** Entry point for 0-param chunks (thunks, top-level expressions) and external callers. */
  public static Object run(Chunk chunk, Scope initialScope, RuntimeEnv env) {
    CompiledChunk cc = chunk.compiled();
    VmStack vm = STACK.get();
    int baseSp = vm.top;
    Object[] stack = vm.ensure(baseSp + cc.frameSize);
    if (cc.fastFrame) {
      Scope cap = (initialScope == null || initialScope.isEmpty()) ? null : initialScope;
      return runFast(cc, cap, env, vm, stack, baseSp);
    }
    return runScoped(cc, initialScope, env, vm, stack, baseSp);
  }

  /** Fast-frame execution loop: local variables live in {@code stack[baseSp .. baseSp+localCount-1]}. */
  static Object runFast(
      CompiledChunk cc,
      Scope captured,
      RuntimeEnv env,
      VmStack vm,
      Object[] stack,
      int baseSp) {
    final byte[] ops = cc.ops;
    final int[] args = cc.args;
    final Object[] operands = cc.operands;
    final Object[] envCache = cc.envCache;
    final ElmRecord.Shape[] shapeCache = cc.shapeCache;
    final int[] slotCache = cc.slotCache;

    RuntimeEnv cachedEnv = cc.cachedEnv;
    if (cachedEnv == null) {
      cc.cachedEnv = cachedEnv = env;
    }
    final boolean useEnvCache = (env == cachedEnv);

    int sp = baseSp + cc.localCount;
    Object scrut = null;
    int ip = 0;

    try {
      while (true) {
        int idx = ip++;
        switch (ops[idx]) {
          case OP_PUSH_CONST -> stack[sp++] = operands[idx];
          case OP_LOAD_LOCAL -> stack[sp++] = stack[baseSp + args[idx]];
          case OP_STORE_LOCAL -> stack[baseSp + args[idx]] = stack[--sp];
          case OP_LOAD_GLOBAL -> {
            Object v = captured != null ? captured.lookup((String) operands[idx]) : null;
            if (v == null) {
              if (useEnvCache && (v = envCache[idx]) != null) {
                stack[sp++] = v;
                break;
              }
              vm.top = sp;
              v = env.resolveGlobal((String) operands[idx]);
              if (useEnvCache) {
                envCache[idx] = v;
              }
            }
            stack[sp++] = v;
          }
          case OP_PUSH_QUAL -> {
            Object v = useEnvCache ? envCache[idx] : null;
            if (v == null) {
              String[] q = (String[]) operands[idx];
              vm.top = sp;
              v = env.resolveQualified(q[0], q[1]);
              if (useEnvCache) {
                envCache[idx] = v;
              }
            }
            stack[sp++] = v;
          }
          case OP_PUSH_CTOR -> {
            Object v = useEnvCache ? envCache[idx] : null;
            if (v == null) {
              String[] ct = (String[]) operands[idx];
              v = env.constructorValue(ct[0].isEmpty() ? null : ct[0], ct[1]);
              if (useEnvCache) {
                envCache[idx] = v;
              }
            }
            stack[sp++] = v;
          }
          case OP_MAKE_LIST -> sp = execMakeList(stack, sp, args[idx]);
          case OP_MAKE_TUPLE -> sp = execMakeTuple(stack, sp, args[idx]);
          case OP_MAKE_RECORD -> sp = execMakeRecord(stack, sp, (ElmRecord.Layout) operands[idx]);
          case OP_RECORD_UPDATE_1 -> {
            Object val = stack[--sp];
            ElmRecord base = (ElmRecord) stack[--sp];
            ElmRecord.Shape s = base.shape();
            if (s == shapeCache[idx]) {
              stack[sp++] = base.withAt(slotCache[idx], val);
            } else {
              stack[sp++] = updateRecord1Slow(cc, idx, s, base, (String) operands[idx], val);
            }
          }
          case OP_RECORD_UPDATE_N -> sp = execRecordUpdateN(cc, idx, stack, sp, (String[]) operands[idx]);
          case OP_ACCESS -> {
            ElmRecord rec = (ElmRecord) stack[--sp];
            ElmRecord.Shape s = rec.shape();
            if (s == shapeCache[idx]) {
              stack[sp++] = rec.getAt(slotCache[idx]);
            } else {
              stack[sp++] = accessSlow(cc, idx, s, rec, (String) operands[idx]);
            }
          }
          case OP_APPLY -> {
            Object arg = stack[--sp];
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == 1) {
              stack[sp++] = bc.invoke1Fast(arg, vm);
            } else {
              stack[sp++] = Apply.apply(fn, arg);
            }
          }
          case OP_CALL_2 -> {
            Object a1 = stack[--sp];
            Object a0 = stack[--sp];
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == 2) {
              stack[sp++] = bc.invoke2Fast(a0, a1, vm);
            } else {
              stack[sp++] = Apply.apply2(fn, a0, a1);
            }
          }
          case OP_CALL_3 -> {
            Object a2 = stack[--sp];
            Object a1 = stack[--sp];
            Object a0 = stack[--sp];
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == 3) {
              stack[sp++] = bc.invoke3Fast(a0, a1, a2, vm);
            } else {
              stack[sp++] = Apply.apply3(fn, a0, a1, a2);
            }
          }
          case OP_CALL_N -> {
            int n = args[idx];
            Object[] callArgs = new Object[n];
            for (int i = n - 1; i >= 0; i--) {
              callArgs[i] = stack[--sp];
            }
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == n) {
              stack[sp++] = bc.invokeFast(callArgs, vm);
            } else {
              stack[sp++] = Apply.applyAll(fn, callArgs);
            }
          }
          case OP_ADD -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            if (l instanceof Long a && r instanceof Long b) {
              stack[sp++] = a.longValue() + b.longValue();
            } else {
              stack[sp++] = Operators.toDouble(l) + Operators.toDouble(r);
            }
          }
          case OP_SUB -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            if (l instanceof Long a && r instanceof Long b) {
              stack[sp++] = a.longValue() - b.longValue();
            } else {
              stack[sp++] = Operators.toDouble(l) - Operators.toDouble(r);
            }
          }
          case OP_MUL -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            if (l instanceof Long a && r instanceof Long b) {
              stack[sp++] = a.longValue() * b.longValue();
            } else {
              stack[sp++] = Operators.toDouble(l) * Operators.toDouble(r);
            }
          }
          case OP_INT_DIV -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] = Operators.asLong(l) / Operators.asLong(r);
          }
          case OP_CONS -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] = ElmList.cons(l, (ElmList) r);
          }
          case OP_LT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() < b.longValue()
                    : Operators.compareValues(l, r) < 0;
          }
          case OP_LE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() <= b.longValue()
                    : Operators.compareValues(l, r) <= 0;
          }
          case OP_GT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() > b.longValue()
                    : Operators.compareValues(l, r) > 0;
          }
          case OP_GE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() >= b.longValue()
                    : Operators.compareValues(l, r) >= 0;
          }
          case OP_EQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() == b.longValue()
                    : Operators.equals(l, r);
          }
          case OP_NEQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() != b.longValue()
                    : !Operators.equals(l, r);
          }
          case OP_BINOP -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            vm.top = sp;
            stack[sp++] = Operators.binary((String) operands[idx], l, r);
          }
          case OP_NEGATE -> stack[sp - 1] = Operators.negate(stack[sp - 1]);
          case OP_JUMP -> ip = args[idx];
          case OP_JUMP_IF_FALSE -> {
            if (!(Boolean) stack[--sp]) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_LT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() < b.longValue()
                    : Operators.compareValues(l, r) < 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_LE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() <= b.longValue()
                    : Operators.compareValues(l, r) <= 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_GT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() > b.longValue()
                    : Operators.compareValues(l, r) > 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_GE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() >= b.longValue()
                    : Operators.compareValues(l, r) >= 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_EQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() == b.longValue()
                    : Operators.equals(l, r);
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_NEQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() != b.longValue()
                    : !Operators.equals(l, r);
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_MAKE_CLOSURE -> {
            if (captured == null && useEnvCache) {
              Object c = envCache[idx];
              if (c == null) {
                c = new BytecodeClosure((Chunk) operands[idx], Scope.root(), env);
                envCache[idx] = c;
              }
              stack[sp++] = c;
            } else {
              stack[sp++] =
                  new BytecodeClosure(
                      (Chunk) operands[idx], captured != null ? captured : Scope.root(), env);
            }
          }
          case OP_SET_SCRUT -> scrut = stack[--sp];
          case OP_MATCH_SLOT -> {
            if (!((SlotPattern) operands[idx]).match(scrut, stack, baseSp)) {
              ip = args[idx];
            }
          }
          case OP_BIND_SLOT -> {
            Object v = stack[--sp];
            ((SlotPattern) operands[idx]).match(v, stack, baseSp);
          }
          case OP_ERROR -> throw new ElmRuntimeError((String) operands[idx]);
          case OP_TAIL_CALL_FAST -> {
            int n = args[idx];
            int[] ps = cc.paramSlots;
            if (n == 2) {
              Object a1 = stack[sp - 1];
              Object a0 = stack[sp - 2];
              int s0 = ps[0];
              if (s0 >= 0) stack[baseSp + s0] = a0;
              int s1 = ps[1];
              if (s1 >= 0) stack[baseSp + s1] = a1;
            } else if (n == 1) {
              int s0 = ps[0];
              if (s0 >= 0) stack[baseSp + s0] = stack[sp - 1];
            } else {
              int src = sp - n;
              for (int i = 0; i < n; i++) {
                int slot = ps[i];
                if (slot >= 0) {
                  stack[baseSp + slot] = stack[src + i];
                }
              }
            }
            sp = baseSp + cc.localCount;
            ip = 0;
          }
          case OP_TAIL_CALL_PAT -> {
            int n = args[idx];
            int src = sp - n;
            SlotPattern[] pats = cc.paramPatterns;
            for (int i = 0; i < n; i++) {
              if (!pats[i].match(stack[src + i], stack, baseSp)) {
                throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
              }
            }
            sp = baseSp + cc.localCount;
            ip = 0;
          }
          case OP_RETURN -> {
            return stack[--sp];
          }
          default -> throw new IllegalStateException("Unexpected fast-frame op: " + ops[idx]);
        }
      }
    } finally {
      vm.top = baseSp;
    }
  }

  /** Scoped execution loop for chunks whose inner lambdas capture local bindings. */
  static Object runScoped(
      CompiledChunk cc,
      Scope initialScope,
      RuntimeEnv env,
      VmStack vm,
      Object[] stack,
      int baseSp) {
    final byte[] ops = cc.ops;
    final int[] args = cc.args;
    final Object[] operands = cc.operands;
    final Object[] envCache = cc.envCache;
    final ElmRecord.Shape[] shapeCache = cc.shapeCache;
    final int[] slotCache = cc.slotCache;

    RuntimeEnv cachedEnv = cc.cachedEnv;
    if (cachedEnv == null) {
      cc.cachedEnv = cachedEnv = env;
    }
    final boolean useEnvCache = (env == cachedEnv);

    int sp = baseSp;
    Scope[] scopeStack = new Scope[8];
    int scopeTop = 0;
    Scope scope = initialScope;
    Scope captured = initialScope.parent() != null ? initialScope.parent() : initialScope;
    Object scrut = null;
    int ip = 0;

    try {
      while (true) {
        int idx = ip++;
        switch (ops[idx]) {
          case OP_PUSH_CONST -> stack[sp++] = operands[idx];
          case OP_PUSH_VAR -> {
            String n = (String) operands[idx];
            Object v = scope.lookup(n);
            if (v == null) {
              if (useEnvCache && (v = envCache[idx]) != null) {
                stack[sp++] = v;
                break;
              }
              vm.top = sp;
              v = env.resolveGlobal(n);
              if (useEnvCache) {
                envCache[idx] = v;
              }
            }
            stack[sp++] = v;
          }
          case OP_PUSH_QUAL -> {
            Object v = useEnvCache ? envCache[idx] : null;
            if (v == null) {
              String[] q = (String[]) operands[idx];
              vm.top = sp;
              v = env.resolveQualified(q[0], q[1]);
              if (useEnvCache) {
                envCache[idx] = v;
              }
            }
            stack[sp++] = v;
          }
          case OP_PUSH_CTOR -> {
            Object v = useEnvCache ? envCache[idx] : null;
            if (v == null) {
              String[] ct = (String[]) operands[idx];
              v = env.constructorValue(ct[0].isEmpty() ? null : ct[0], ct[1]);
              if (useEnvCache) {
                envCache[idx] = v;
              }
            }
            stack[sp++] = v;
          }
          case OP_MAKE_LIST -> sp = execMakeList(stack, sp, args[idx]);
          case OP_MAKE_TUPLE -> sp = execMakeTuple(stack, sp, args[idx]);
          case OP_MAKE_RECORD -> sp = execMakeRecord(stack, sp, (ElmRecord.Layout) operands[idx]);
          case OP_RECORD_UPDATE_1 -> {
            Object val = stack[--sp];
            ElmRecord base = (ElmRecord) stack[--sp];
            ElmRecord.Shape s = base.shape();
            if (s == shapeCache[idx]) {
              stack[sp++] = base.withAt(slotCache[idx], val);
            } else {
              stack[sp++] = updateRecord1Slow(cc, idx, s, base, (String) operands[idx], val);
            }
          }
          case OP_RECORD_UPDATE_N -> sp = execRecordUpdateN(cc, idx, stack, sp, (String[]) operands[idx]);
          case OP_ACCESS -> {
            ElmRecord rec = (ElmRecord) stack[--sp];
            ElmRecord.Shape s = rec.shape();
            if (s == shapeCache[idx]) {
              stack[sp++] = rec.getAt(slotCache[idx]);
            } else {
              stack[sp++] = accessSlow(cc, idx, s, rec, (String) operands[idx]);
            }
          }
          case OP_APPLY -> {
            Object arg = stack[--sp];
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == 1) {
              stack[sp++] = bc.invoke1Fast(arg, vm);
            } else {
              stack[sp++] = Apply.apply(fn, arg);
            }
          }
          case OP_CALL_2 -> {
            Object a1 = stack[--sp];
            Object a0 = stack[--sp];
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == 2) {
              stack[sp++] = bc.invoke2Fast(a0, a1, vm);
            } else {
              stack[sp++] = Apply.apply2(fn, a0, a1);
            }
          }
          case OP_CALL_3 -> {
            Object a2 = stack[--sp];
            Object a1 = stack[--sp];
            Object a0 = stack[--sp];
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == 3) {
              stack[sp++] = bc.invoke3Fast(a0, a1, a2, vm);
            } else {
              stack[sp++] = Apply.apply3(fn, a0, a1, a2);
            }
          }
          case OP_CALL_N -> {
            int n = args[idx];
            Object[] callArgs = new Object[n];
            for (int i = n - 1; i >= 0; i--) {
              callArgs[i] = stack[--sp];
            }
            Object fn = stack[--sp];
            vm.top = sp;
            if (fn instanceof BytecodeClosure bc && bc.arity() == n) {
              stack[sp++] = bc.invokeFast(callArgs, vm);
            } else {
              stack[sp++] = Apply.applyAll(fn, callArgs);
            }
          }
          case OP_ADD -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            if (l instanceof Long a && r instanceof Long b) {
              stack[sp++] = a.longValue() + b.longValue();
            } else {
              stack[sp++] = Operators.toDouble(l) + Operators.toDouble(r);
            }
          }
          case OP_SUB -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            if (l instanceof Long a && r instanceof Long b) {
              stack[sp++] = a.longValue() - b.longValue();
            } else {
              stack[sp++] = Operators.toDouble(l) - Operators.toDouble(r);
            }
          }
          case OP_MUL -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            if (l instanceof Long a && r instanceof Long b) {
              stack[sp++] = a.longValue() * b.longValue();
            } else {
              stack[sp++] = Operators.toDouble(l) * Operators.toDouble(r);
            }
          }
          case OP_INT_DIV -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] = Operators.asLong(l) / Operators.asLong(r);
          }
          case OP_CONS -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] = ElmList.cons(l, (ElmList) r);
          }
          case OP_LT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() < b.longValue()
                    : Operators.compareValues(l, r) < 0;
          }
          case OP_LE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() <= b.longValue()
                    : Operators.compareValues(l, r) <= 0;
          }
          case OP_GT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() > b.longValue()
                    : Operators.compareValues(l, r) > 0;
          }
          case OP_GE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() >= b.longValue()
                    : Operators.compareValues(l, r) >= 0;
          }
          case OP_EQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() == b.longValue()
                    : Operators.equals(l, r);
          }
          case OP_NEQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            stack[sp++] =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() != b.longValue()
                    : !Operators.equals(l, r);
          }
          case OP_BINOP -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            vm.top = sp;
            stack[sp++] = Operators.binary((String) operands[idx], l, r);
          }
          case OP_NEGATE -> stack[sp - 1] = Operators.negate(stack[sp - 1]);
          case OP_JUMP -> ip = args[idx];
          case OP_JUMP_IF_FALSE -> {
            if (!(Boolean) stack[--sp]) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_LT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() < b.longValue()
                    : Operators.compareValues(l, r) < 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_LE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() <= b.longValue()
                    : Operators.compareValues(l, r) <= 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_GT -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() > b.longValue()
                    : Operators.compareValues(l, r) > 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_GE -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() >= b.longValue()
                    : Operators.compareValues(l, r) >= 0;
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_EQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() == b.longValue()
                    : Operators.equals(l, r);
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_JUMP_IF_NOT_NEQ -> {
            Object r = stack[--sp];
            Object l = stack[--sp];
            boolean ok =
                (l instanceof Long a && r instanceof Long b)
                    ? a.longValue() != b.longValue()
                    : !Operators.equals(l, r);
            if (!ok) {
              ip = args[idx];
            }
          }
          case OP_MAKE_CLOSURE -> stack[sp++] = new BytecodeClosure((Chunk) operands[idx], scope, env);
          case OP_PUSH_SCOPE -> {
            if (scopeTop == scopeStack.length) {
              scopeStack = Arrays.copyOf(scopeStack, scopeStack.length * 2);
            }
            scopeStack[scopeTop++] = scope;
            scope = scope.child();
          }
          case OP_POP_SCOPE -> scope = scopeStack[--scopeTop];
          case OP_SET_SCRUT -> scrut = stack[--sp];
          case OP_MATCH -> {
            if (!PatternMatcher.match((Pattern) operands[idx], scrut, scope)) {
              ip = args[idx];
            }
          }
          case OP_BIND_PAT -> {
            Object v = stack[--sp];
            PatternMatcher.match((Pattern) operands[idx], v, scope);
          }
          case OP_ERROR -> throw new ElmRuntimeError((String) operands[idx]);
          case OP_TAIL_CALL -> {
            int n = args[idx];
            int src = sp - n;
            scope = captured.child();
            for (int i = 0; i < n; i++) {
              PatternMatcher.match(cc.params.get(i), stack[src + i], scope);
            }
            sp = baseSp;
            scopeTop = 0;
            ip = 0;
          }
          case OP_RETURN -> {
            return stack[--sp];
          }
          default -> throw new IllegalStateException("Unexpected scoped op: " + ops[idx]);
        }
      }
    } finally {
      vm.top = baseSp;
    }
  }

  private static int execMakeList(Object[] stack, int sp, int n) {
    ElmList list = ElmList.NIL;
    for (int i = 0; i < n; i++) {
      list = ElmList.cons(stack[--sp], list);
    }
    stack[sp++] = list;
    return sp;
  }

  private static int execMakeTuple(Object[] stack, int sp, int n) {
    if (n == 2) {
      Object b = stack[--sp];
      Object a = stack[--sp];
      stack[sp++] = ElmTuple.pair(a, b);
    } else if (n == 3) {
      Object c = stack[--sp];
      Object b = stack[--sp];
      Object a = stack[--sp];
      stack[sp++] = ElmTuple.triple(a, b, c);
    } else {
      Object[] vs = new Object[n];
      for (int i = n - 1; i >= 0; i--) {
        vs[i] = stack[--sp];
      }
      stack[sp++] = new ElmTuple(vs);
    }
    return sp;
  }

  private static int execMakeRecord(Object[] stack, int sp, ElmRecord.Layout layout) {
    int[] slots = layout.slots();
    int n = slots.length;
    Object[] vals = new Object[n];
    for (int i = n - 1; i >= 0; i--) {
      vals[slots[i]] = stack[--sp];
    }
    stack[sp++] = ElmRecord.of(layout.shape(), vals);
    return sp;
  }

  private static int execRecordUpdateN(
      CompiledChunk cc, int idx, Object[] stack, int sp, String[] names) {
    int n = names.length;
    Object[] vals = new Object[n];
    for (int i = n - 1; i >= 0; i--) {
      vals[i] = stack[--sp];
    }
    ElmRecord base = (ElmRecord) stack[--sp];
    ElmRecord.Shape s = base.shape();
    if (s == cc.shapeCache[idx]) {
      stack[sp++] = base.withSlots(cc.multiSlotCache[idx], vals);
    } else {
      stack[sp++] = updateRecordMultiSlow(cc, idx, s, base, names, vals);
    }
    return sp;
  }

  private static Object updateRecord1Slow(
      CompiledChunk cc, int idx, ElmRecord.Shape s, ElmRecord base, String f, Object val) {
    int slot = s.slotOf(f);
    if (slot >= 0) {
      cc.shapeCache[idx] = s;
      cc.slotCache[idx] = slot;
      return base.withAt(slot, val);
    }
    return base.with(f, val);
  }

  private static Object accessSlow(
      CompiledChunk cc, int idx, ElmRecord.Shape s, ElmRecord rec, String f) {
    int slot = s.slotOf(f);
    if (slot >= 0) {
      cc.shapeCache[idx] = s;
      cc.slotCache[idx] = slot;
      return rec.getAt(slot);
    }
    return null;
  }

  private static ElmRecord updateRecordMultiSlow(
      CompiledChunk cc,
      int idx,
      ElmRecord.Shape s,
      ElmRecord base,
      String[] names,
      Object[] vals) {
    int n = names.length;
    int[] slots = new int[n];
    for (int i = 0; i < n; i++) {
      int sl = s.slotOf(names[i]);
      if (sl < 0) {
        return base.withAll(names, vals);
      }
      slots[i] = sl;
    }
    cc.shapeCache[idx] = s;
    cc.multiSlotCache[idx] = slots;
    return base.withSlots(slots, vals);
  }
}
