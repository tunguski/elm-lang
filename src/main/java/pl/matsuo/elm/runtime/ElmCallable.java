package pl.matsuo.elm.runtime;

/** A callable Elm value: a {@link Closure} or a {@link Builtin}. */
public interface ElmCallable {

  /** The number of arguments this callable consumes before producing a result. */
  int arity();

  /** Invokes with exactly {@link #arity()} arguments. */
  Object invoke(Object[] args);

  /** Fast path for 1-argument invocation (override to avoid allocating {@code new Object[]{a}}). */
  default Object invoke1(Object a) {
    return invoke(new Object[] {a});
  }

  /** Fast path for 2-argument invocation (override to avoid allocating {@code Object[2]}). */
  default Object invoke2(Object a, Object b) {
    return invoke(new Object[] {a, b});
  }

  /** A human-readable name for diagnostics. */
  String name();
}
