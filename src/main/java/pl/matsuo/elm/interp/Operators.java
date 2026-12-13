package pl.matsuo.elm.interp;

import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.runtime.Builtin;
import pl.matsuo.elm.runtime.ElmChar;
import pl.matsuo.elm.runtime.ElmList;

/** Implements Elm's built-in binary/unary operators and structural comparison/equality. */
public final class Operators {

  private Operators() {}

  /** Evaluates a binary operator eagerly. {@code &&}/{@code ||} short-circuiting is done in the
   * BinOp node; here they evaluate both operands (used only when an operator is taken as a value). */
  public static Object binary(String op, Object l, Object r) {
    return switch (op) {
      case "+" -> arith(op, l, r);
      case "-" -> arith(op, l, r);
      case "*" -> arith(op, l, r);
      case "^" -> arith(op, l, r);
      case "/" -> toDouble(l) / toDouble(r);
      case "//" -> asLong(l) / asLong(r);
      case "==" -> equals(l, r);
      case "/=" -> !equals(l, r);
      case "<" -> compareValues(l, r) < 0;
      case ">" -> compareValues(l, r) > 0;
      case "<=" -> compareValues(l, r) <= 0;
      case ">=" -> compareValues(l, r) >= 0;
      case "&&" -> (Boolean) l && (Boolean) r;
      case "||" -> (Boolean) l || (Boolean) r;
      case "++" -> append(l, r);
      case "::" -> ElmList.cons(l, (ElmList) r);
      case "|>" -> Apply.apply(r, l);
      case "<|" -> Apply.apply(l, r);
      case "<<" -> compose(l, r);
      case ">>" -> compose(r, l);
      default -> throw new ElmRuntimeError("Unknown operator " + op);
    };
  }

  /** Whether {@code op} is a built-in operator (else it's a user/package-defined infix function). */
  public static boolean isBuiltin(String op) {
    return switch (op) {
      case "+", "-", "*", "^", "/", "//", "==", "/=", "<", ">", "<=", ">=", "&&", "||", "++", "::",
              "|>", "<|", "<<", ">>" ->
          true;
      default -> false;
    };
  }

  private static final java.util.Map<String, Builtin> OP_FUNCTIONS = initOpFunctions();

  private static java.util.Map<String, Builtin> initOpFunctions() {
    java.util.Map<String, Builtin> map = new java.util.HashMap<>();
    String[] ops = {
      "+", "-", "*", "^", "/", "//", "==", "/=", "<", ">", "<=", ">=",
      "&&", "||", "++", "::", "|>", "<|", "<<", ">>"
    };
    for (String op : ops) {
      map.put(op, new Builtin("(" + op + ")", 2, args -> binary(op, args[0], args[1])));
    }
    return java.util.Map.copyOf(map);
  }

  /** Returns a cached callable value for an operator used as a function, e.g. {@code (+)}. */
  public static Builtin asFunction(String op) {
    Builtin cached = OP_FUNCTIONS.get(op);
    if (cached != null) {
      return cached;
    }
    return new Builtin("(" + op + ")", 2, args -> binary(op, args[0], args[1]));
  }

  private static Object compose(Object f, Object g) {
    // (f << g) x = f (g x)
    return new Builtin("<<", 1, args -> Apply.apply(f, Apply.apply(g, args[0])));
  }

  private static Object arith(String op, Object l, Object r) {
    if (l instanceof Long a && r instanceof Long b) {
      return switch (op) {
        case "+" -> a + b;
        case "-" -> a - b;
        case "*" -> a * b;
        case "^" -> (long) Math.pow(a, b);
        default -> throw new ElmRuntimeError("bad arith " + op);
      };
    }
    double a = toDouble(l);
    double b = toDouble(r);
    return switch (op) {
      case "+" -> a + b;
      case "-" -> a - b;
      case "*" -> a * b;
      case "^" -> Math.pow(a, b);
      default -> throw new ElmRuntimeError("bad arith " + op);
    };
  }

  public static Object negate(Object v) {
    if (v instanceof Long l) {
      return -l;
    }
    if (v instanceof Double d) {
      return -d;
    }
    throw new ElmRuntimeError("Cannot negate " + v);
  }

  private static Object append(Object l, Object r) {
    if (l instanceof String a && r instanceof String b) {
      return a + b;
    }
    if (l instanceof ElmList a && r instanceof ElmList b) {
      return concat(a, b);
    }
    throw new ElmRuntimeError("(++) expects two Strings or two Lists");
  }

  private static ElmList concat(ElmList a, ElmList b) {
    if (a instanceof ElmList.Nil) {
      return b;
    }
    if (b instanceof ElmList.Nil) {
      return a;
    }
    // Iterative: reverse `a` onto a temporary stack/list, then cons onto `b` (no Java recursion).
    ElmList rev = ElmList.NIL;
    ElmList cur = a;
    while (cur instanceof ElmList.Cons c) {
      rev = ElmList.cons(c.head(), rev);
      cur = c.tail();
    }
    ElmList out = b;
    while (rev instanceof ElmList.Cons c) {
      out = ElmList.cons(c.head(), out);
      rev = c.tail();
    }
    return out;
  }

  // --- comparison & equality --------------------------------------------

  public static boolean equals(Object l, Object r) {
    if (l instanceof Long a && r instanceof Long b) {
      return a.longValue() == b.longValue();
    }
    if (l == r && !(l instanceof Double)) {
      // Identity fast path (safe for non-Double values; NaN == NaN must stay false).
      if (l instanceof String || l instanceof Boolean || l instanceof ElmChar
          || l instanceof pl.matsuo.elm.runtime.ElmUnit || l instanceof ElmList.Nil) {
        return true;
      }
    }
    if (isNumber(l) && isNumber(r)) {
      return toDouble(l) == toDouble(r);
    }
    // Structural equality must coerce numbers nested ANYWHERE: the same Float value can be a Long on
    // one side (an Int literal the checker resolved to Float but didn't coerce) and a Double on the
    // other (computed), and Long(0).equals(Double(0.0)) is false. Recurse element-wise rather than
    // fall to Java .equals — mirroring compareValues, which already coerces. Without this, e.g.
    // `( 0, 1 ) == ( 0.0, 1.0 )` and `Just 0 == Just 0.0` wrongly returned False.
    if (l instanceof pl.matsuo.elm.runtime.ElmTuple a
        && r instanceof pl.matsuo.elm.runtime.ElmTuple b) {
      if (a.size() != b.size()) {
        return false;
      }
      for (int i = 0; i < a.size(); i++) {
        if (!equals(a.get(i), b.get(i))) {
          return false;
        }
      }
      return true;
    }
    if (l instanceof ElmList la && r instanceof ElmList lb) {
      ElmList a = la;
      ElmList b = lb;
      while (a instanceof ElmList.Cons ca && b instanceof ElmList.Cons cb) {
        if (!equals(ca.head(), cb.head())) {
          return false;
        }
        a = ca.tail();
        b = cb.tail();
      }
      return a instanceof ElmList.Nil && b instanceof ElmList.Nil;
    }
    if (l instanceof pl.matsuo.elm.runtime.ElmData a
        && r instanceof pl.matsuo.elm.runtime.ElmData b) {
      if (!a.ctor().equals(b.ctor()) || a.args().length != b.args().length) {
        return false;
      }
      for (int i = 0; i < a.args().length; i++) {
        if (!equals(a.arg(i), b.arg(i))) {
          return false;
        }
      }
      return true;
    }
    if (l instanceof pl.matsuo.elm.runtime.ElmRecord a
        && r instanceof pl.matsuo.elm.runtime.ElmRecord b) {
      int n = a.size();
      if (n != b.size()) {
        return false;
      }
      if (a.shape() == b.shape()) {
        for (int i = 0; i < n; i++) {
          if (!equals(a.getAt(i), b.getAt(i))) {
            return false;
          }
        }
        return true;
      }
      pl.matsuo.elm.runtime.ElmRecord.Shape bs = b.shape();
      for (int i = 0; i < n; i++) {
        int slot = bs.slotOf(a.fieldNameAt(i));
        if (slot < 0 || !equals(a.getAt(i), b.getAt(slot))) {
          return false;
        }
      }
      return true;
    }
    if (l instanceof pl.matsuo.elm.runtime.ElmArray a
        && r instanceof pl.matsuo.elm.runtime.ElmArray b) {
      int n = a.length();
      if (n != b.length()) {
        return false;
      }
      for (int i = 0; i < n; i++) {
        if (!equals(a.get(i), b.get(i))) {
          return false;
        }
      }
      return true;
    }
    return l.equals(r);
  }

  public static int compareValues(Object l, Object r) {
    if (isNumber(l) && isNumber(r)) {
      if (l instanceof Long a && r instanceof Long b) {
        return Long.compare(a, b);
      }
      return Double.compare(toDouble(l), toDouble(r));
    }
    if (l instanceof ElmChar a && r instanceof ElmChar b) {
      return Integer.compare(a.codePoint(), b.codePoint());
    }
    if (l instanceof String a && r instanceof String b) {
      return a.compareTo(b);
    }
    if (l instanceof ElmList a && r instanceof ElmList b) {
      return compareLists(a, b);
    }
    if (l instanceof pl.matsuo.elm.runtime.ElmTuple a
        && r instanceof pl.matsuo.elm.runtime.ElmTuple b) {
      int n = Math.min(a.size(), b.size());
      for (int i = 0; i < n; i++) {
        int c = compareValues(a.get(i), b.get(i));
        if (c != 0) {
          return c;
        }
      }
      return Integer.compare(a.size(), b.size());
    }
    throw new ElmRuntimeError("Cannot compare values: " + l + " and " + r);
  }

  private static int compareLists(ElmList a, ElmList b) {
    while (a instanceof ElmList.Cons ca && b instanceof ElmList.Cons cb) {
      int c = compareValues(ca.head(), cb.head());
      if (c != 0) {
        return c;
      }
      a = ca.tail();
      b = cb.tail();
    }
    boolean aEmpty = a instanceof ElmList.Nil;
    boolean bEmpty = b instanceof ElmList.Nil;
    return Boolean.compare(!aEmpty, !bEmpty);
  }

  private static boolean isNumber(Object o) {
    return o instanceof Long || o instanceof Double;
  }

  public static double toDouble(Object o) {
    if (o instanceof Long l) {
      return l;
    }
    if (o instanceof Double d) {
      return d;
    }
    throw new ElmRuntimeError("Expected a number but got " + o);
  }

  public static long asLong(Object o) {
    if (o instanceof Long l) {
      return l;
    }
    throw new ElmRuntimeError("Expected an Int but got " + o);
  }
}
