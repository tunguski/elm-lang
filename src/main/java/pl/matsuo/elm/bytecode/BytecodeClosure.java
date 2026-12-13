package pl.matsuo.elm.bytecode;

import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.interp.PatternMatcher;
import pl.matsuo.elm.interp.RuntimeEnv;
import pl.matsuo.elm.interp.Scope;
import pl.matsuo.elm.runtime.ElmCallable;

/**
 * A function value for the bytecode VM: a {@link Chunk} plus the lexical scope captured at the
 * point of definition. Fast-frame closures write arguments directly into flat operand-stack local
 * slots without allocating a {@link Scope}.
 */
public final class BytecodeClosure implements ElmCallable {

  private final Chunk chunk;
  private final CompiledChunk compiled;
  private final int arity;
  private final Scope captured;
  private final RuntimeEnv env;

  public BytecodeClosure(Chunk chunk, Scope captured, RuntimeEnv env) {
    this.chunk = chunk;
    this.compiled = chunk.compiled();
    this.arity = compiled.arity;
    this.captured = captured;
    this.env = env;
  }

  private Scope activeCaptured() {
    return (captured == null || captured.isEmpty()) ? null : captured;
  }

  @Override
  public int arity() {
    return arity;
  }

  @Override
  public Object invoke(Object[] args) {
    return invokeFast(args, VM.currentStack());
  }

  @Override
  public Object invoke1(Object a) {
    return invoke1Fast(a, VM.currentStack());
  }

  @Override
  public Object invoke2(Object a, Object b) {
    return invoke2Fast(a, b, VM.currentStack());
  }

  Object invoke1Fast(Object a, VM.VmStack vm) {
    CompiledChunk cc = this.compiled;
    int baseSp = vm.top;
    Object[] stack = vm.ensure(baseSp + cc.frameSize);
    if (cc.fastFrame) {
      if (cc.allSimpleParams) {
        int s0 = cc.paramSlots[0];
        if (s0 >= 0) {
          stack[baseSp + s0] = a;
        }
      } else if (!cc.paramPatterns[0].match(a, stack, baseSp)) {
        throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
      }
      return VM.runFast(cc, activeCaptured(), env, vm, stack, baseSp);
    }
    Scope local = captured.child();
    pl.matsuo.elm.ast.Pattern p0 = cc.params.get(0);
    if (p0 instanceof pl.matsuo.elm.ast.Pattern.Var v) {
      local.bind(v.name(), a);
    } else if (!PatternMatcher.match(p0, a, local)) {
      throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
    }
    return VM.runScoped(cc, local, env, vm, stack, baseSp);
  }

  Object invoke2Fast(Object a, Object b, VM.VmStack vm) {
    CompiledChunk cc = this.compiled;
    int baseSp = vm.top;
    Object[] stack = vm.ensure(baseSp + cc.frameSize);
    if (cc.fastFrame) {
      if (cc.allSimpleParams) {
        int s0 = cc.paramSlots[0];
        if (s0 >= 0) {
          stack[baseSp + s0] = a;
        }
        int s1 = cc.paramSlots[1];
        if (s1 >= 0) {
          stack[baseSp + s1] = b;
        }
      } else {
        if (!cc.paramPatterns[0].match(a, stack, baseSp)
            || !cc.paramPatterns[1].match(b, stack, baseSp)) {
          throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
        }
      }
      return VM.runFast(cc, activeCaptured(), env, vm, stack, baseSp);
    }
    Scope local = captured.child();
    pl.matsuo.elm.ast.Pattern p0 = cc.params.get(0);
    if (p0 instanceof pl.matsuo.elm.ast.Pattern.Var v) {
      local.bind(v.name(), a);
    } else if (!PatternMatcher.match(p0, a, local)) {
      throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
    }
    pl.matsuo.elm.ast.Pattern p1 = cc.params.get(1);
    if (p1 instanceof pl.matsuo.elm.ast.Pattern.Var v) {
      local.bind(v.name(), b);
    } else if (!PatternMatcher.match(p1, b, local)) {
      throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
    }
    return VM.runScoped(cc, local, env, vm, stack, baseSp);
  }

  Object invoke3Fast(Object a, Object b, Object c, VM.VmStack vm) {
    CompiledChunk cc = this.compiled;
    int baseSp = vm.top;
    Object[] stack = vm.ensure(baseSp + cc.frameSize);
    if (cc.fastFrame) {
      if (cc.allSimpleParams) {
        int s0 = cc.paramSlots[0];
        if (s0 >= 0) stack[baseSp + s0] = a;
        int s1 = cc.paramSlots[1];
        if (s1 >= 0) stack[baseSp + s1] = b;
        int s2 = cc.paramSlots[2];
        if (s2 >= 0) stack[baseSp + s2] = c;
      } else {
        if (!cc.paramPatterns[0].match(a, stack, baseSp)
            || !cc.paramPatterns[1].match(b, stack, baseSp)
            || !cc.paramPatterns[2].match(c, stack, baseSp)) {
          throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
        }
      }
      return VM.runFast(cc, activeCaptured(), env, vm, stack, baseSp);
    }
    return invokeFast(new Object[] {a, b, c}, vm);
  }

  Object invokeFast(Object[] args, VM.VmStack vm) {
    CompiledChunk cc = this.compiled;
    int baseSp = vm.top;
    Object[] stack = vm.ensure(baseSp + cc.frameSize);
    if (cc.fastFrame) {
      if (cc.allSimpleParams) {
        int[] ps = cc.paramSlots;
        for (int i = 0; i < args.length; i++) {
          int s = ps[i];
          if (s >= 0) {
            stack[baseSp + s] = args[i];
          }
        }
      } else {
        SlotPattern[] pats = cc.paramPatterns;
        for (int i = 0; i < args.length; i++) {
          if (!pats[i].match(args[i], stack, baseSp)) {
            throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
          }
        }
      }
      return VM.runFast(cc, activeCaptured(), env, vm, stack, baseSp);
    }
    Scope local = captured.child();
    for (int i = 0; i < args.length; i++) {
      if (!PatternMatcher.match(cc.params.get(i), args[i], local)) {
        throw new ElmRuntimeError("Argument pattern did not match in " + cc.name);
      }
    }
    return VM.runScoped(cc, local, env, vm, stack, baseSp);
  }

  @Override
  public String name() {
    return chunk.name();
  }

  @Override
  public String toString() {
    return "<bytecode " + chunk.name() + "/" + arity + ">";
  }
}
