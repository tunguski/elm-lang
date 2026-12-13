package pl.matsuo.elm.interp;

import java.util.Arrays;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.runtime.ElmCallable;
import pl.matsuo.elm.runtime.PartialApp;

/**
 * Implements Elm's curried function application one argument at a time, collecting arguments into a
 * {@link PartialApp} until a callable's arity is reached, then invoking it.
 */
public final class Apply {

  private Apply() {}

  public static Object apply(Object fn, Object arg) {
    if (fn instanceof PartialApp pa) {
      Object[] prev = pa.collected();
      int n = prev.length;
      Object[] next = Arrays.copyOf(prev, n + 1);
      next[n] = arg;
      if (n + 1 == pa.base().arity()) {
        return pa.base().invoke(next);
      }
      return new PartialApp(pa.base(), next);
    }
    if (fn instanceof ElmCallable c) {
      if (c.arity() <= 1) {
        return c.invoke1(arg);
      }
      return new PartialApp(c, new Object[] {arg});
    }
    throw new ElmRuntimeError("Tried to call a non-function value: " + fn);
  }

  /** Fast path for applying a callable to 2 arguments (avoids intermediate {@link PartialApp}). */
  public static Object apply2(Object fn, Object a, Object b) {
    if (fn instanceof ElmCallable c) {
      int arity = c.arity();
      if (arity == 2) {
        return c.invoke2(a, b);
      }
      if (arity > 2) {
        return new PartialApp(c, new Object[] {a, b});
      }
      return apply(c.invoke1(a), b);
    }
    if (fn instanceof PartialApp pa) {
      Object[] prev = pa.collected();
      int total = prev.length + 2;
      int arity = pa.base().arity();
      if (total <= arity) {
        Object[] next = Arrays.copyOf(prev, total);
        next[prev.length] = a;
        next[prev.length + 1] = b;
        return total == arity ? pa.base().invoke(next) : new PartialApp(pa.base(), next);
      }
    }
    return apply(apply(fn, a), b);
  }

  /** Fast path for applying a callable to 3 arguments (avoids intermediate {@link PartialApp}s). */
  public static Object apply3(Object fn, Object a, Object b, Object cArg) {
    if (fn instanceof ElmCallable c) {
      int arity = c.arity();
      if (arity == 3) {
        return c.invoke(new Object[] {a, b, cArg});
      }
      if (arity == 2) {
        return apply(c.invoke2(a, b), cArg);
      }
      if (arity > 3) {
        return new PartialApp(c, new Object[] {a, b, cArg});
      }
    }
    return apply(apply2(fn, a, b), cArg);
  }

  /** Applies {@code fn} to several arguments left-to-right, fast-pathing saturated calls. */
  public static Object applyAll(Object fn, Object... args) {
    int n = args.length;
    if (n == 0) {
      return fn;
    }
    if (n == 1) {
      return apply(fn, args[0]);
    }
    if (n == 2) {
      return apply2(fn, args[0], args[1]);
    }
    if (fn instanceof ElmCallable c) {
      int arity = c.arity();
      if (arity == n) {
        return c.invoke(args);
      }
      if (arity > n) {
        return new PartialApp(c, args.clone());
      }
    } else if (fn instanceof PartialApp pa) {
      Object[] prev = pa.collected();
      int total = prev.length + n;
      int arity = pa.base().arity();
      if (total <= arity) {
        Object[] next = Arrays.copyOf(prev, total);
        System.arraycopy(args, 0, next, prev.length, n);
        return total == arity ? pa.base().invoke(next) : new PartialApp(pa.base(), next);
      }
    }
    Object result = fn;
    for (Object a : args) {
      result = apply(result, a);
    }
    return result;
  }
}
