package pl.matsuo.elm.interp;

import com.oracle.truffle.api.RootCallTarget;
import pl.matsuo.elm.runtime.ElmCallable;

/**
 * A user-defined function value: the compiled body (as a Truffle {@link RootCallTarget}), a flat
 * {@code Object[]} holding ONLY the free variables captured at the definition site (preventing
 * closure space leaks), and its arity.
 */
public final class Closure implements ElmCallable {

  public static final Object[] EMPTY_CAPTURED = new Object[0];

  private final String name;
  private final RootCallTarget target;
  private final Object[] captured;
  private final int arity;

  public Closure(String name, RootCallTarget target, Object[] captured, int arity) {
    this.name = name;
    this.target = target;
    this.captured = captured;
    this.arity = arity;
  }

  public RootCallTarget target() {
    return target;
  }

  public Object[] captured() {
    return captured;
  }

  @Override
  public int arity() {
    return arity;
  }

  @Override
  public Object invoke(Object[] args) {
    Object[] full = new Object[args.length + 1];
    full[0] = captured;
    System.arraycopy(args, 0, full, 1, args.length);
    return target.call(full);
  }

  @Override
  public Object invoke1(Object a) {
    return target.call(captured, a);
  }

  @Override
  public Object invoke2(Object a, Object b) {
    return target.call(captured, a, b);
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public String toString() {
    return "<function " + name + "/" + arity + ">";
  }
}
