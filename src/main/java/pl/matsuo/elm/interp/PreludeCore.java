package pl.matsuo.elm.interp;

import static pl.matsuo.elm.interp.Prelude.BUILTINS;
import static pl.matsuo.elm.interp.Prelude.NOTHING;
import static pl.matsuo.elm.interp.Prelude.UNQUALIFIED;
import static pl.matsuo.elm.interp.Prelude.basics;
import static pl.matsuo.elm.interp.Prelude.d;
import static pl.matsuo.elm.interp.Prelude.fn;
import static pl.matsuo.elm.interp.Prelude.javaList;
import static pl.matsuo.elm.interp.Prelude.just;
import static pl.matsuo.elm.interp.Prelude.ordering;
import static pl.matsuo.elm.interp.Prelude.split;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.runtime.ElmChar;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmTuple;

/**
 * The high-traffic core of the interpreter prelude: the Basics, List, String, Char and Bitwise
 * builtins. The most frequently changed group, kept in its own file. These register into
 * {@link Prelude}'s shared maps via its package-private helpers ({@code fn}/{@code basics}/
 * {@code javaList}/{@code ordering}/{@code split}/{@code d}); {@link Prelude}'s static initializer
 * calls {@link #registerBasics()}/{@link #registerList()}/{@link #registerString()}/
 * {@link #registerChar()}/{@link #registerBitwise()}.
 */
final class PreludeCore {

  private PreludeCore() {}

  // --- Basics ------------------------------------------------------------

  static void registerBasics() {
    basics("identity", 1, a -> a[0]);
    basics("always", 2, a -> a[0]);
    basics("not", 1, a -> !(Boolean) a[0]);
    basics("xor", 2, a -> (Boolean) a[0] ^ (Boolean) a[1]);
    basics("negate", 1, a -> Operators.negate(a[0]));
    basics("abs", 1, a -> a[0] instanceof Long l ? (Object) Math.abs(l) : Math.abs((Double) a[0]));
    basics("sqrt", 1, a -> Math.sqrt(Operators.toDouble(a[0])));
    basics("toFloat", 1, a -> (double) Operators.asLong(a[0]));
    basics("round", 1, a -> Math.round(Operators.toDouble(a[0])));
    basics("floor", 1, a -> (long) Math.floor(Operators.toDouble(a[0])));
    basics("ceiling", 1, a -> (long) Math.ceil(Operators.toDouble(a[0])));
    basics("truncate", 1, a -> (long) (double) Operators.toDouble(a[0]));
    basics("modBy", 2, a -> Math.floorMod(Operators.asLong(a[1]), Operators.asLong(a[0])));
    basics("remainderBy", 2, a -> Operators.asLong(a[1]) % Operators.asLong(a[0]));
    basics("min", 2, a -> Operators.compareValues(a[0], a[1]) <= 0 ? a[0] : a[1]);
    basics("max", 2, a -> Operators.compareValues(a[0], a[1]) >= 0 ? a[0] : a[1]);
    basics("compare", 2, a -> ordering(Operators.compareValues(a[0], a[1])));
    basics(
        "clamp",
        3,
        a -> {
          if (Operators.compareValues(a[2], a[0]) < 0) {
            return a[0];
          }
          return Operators.compareValues(a[2], a[1]) > 0 ? a[1] : a[2];
        });
    basics("isNaN", 1, a -> Double.isNaN(Operators.toDouble(a[0])));
    basics("isInfinite", 1, a -> Double.isInfinite(Operators.toDouble(a[0])));
    basics("sin", 1, a -> Math.sin(Operators.toDouble(a[0])));
    basics("cos", 1, a -> Math.cos(Operators.toDouble(a[0])));
    basics("tan", 1, a -> Math.tan(Operators.toDouble(a[0])));
    basics("asin", 1, a -> Math.asin(Operators.toDouble(a[0])));
    basics("acos", 1, a -> Math.acos(Operators.toDouble(a[0])));
    basics("atan", 1, a -> Math.atan(Operators.toDouble(a[0])));
    basics("atan2", 2, a -> Math.atan2(Operators.toDouble(a[0]), Operators.toDouble(a[1])));
    basics("logBase", 2, a -> Math.log(Operators.toDouble(a[1])) / Math.log(Operators.toDouble(a[0])));
    basics("degrees", 1, a -> Operators.toDouble(a[0]) * Math.PI / 180.0);
    basics("radians", 1, a -> Operators.toDouble(a[0]));
    basics("turns", 1, a -> Operators.toDouble(a[0]) * 2 * Math.PI);
    basics("never", 1, a -> {
      throw new ElmRuntimeError("Basics.never was called");
    });
    BUILTINS.put("Basics.pi", Math.PI);
    UNQUALIFIED.put("pi", "Basics.pi");
    BUILTINS.put("Basics.e", Math.E);
    UNQUALIFIED.put("e", "Basics.e");
  }

  // --- List --------------------------------------------------------------

  private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");

  private static ElmList reverseList(ElmList xs) {
    ElmList out = ElmList.NIL;
    for (ElmList cur = xs; cur instanceof ElmList.Cons c; cur = c.tail()) {
      out = ElmList.cons(c.head(), out);
    }
    return out;
  }

  static void registerList() {
    fn("List.map", 2, a -> {
      Object f = a[0];
      ElmList rev = ElmList.NIL;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        rev = ElmList.cons(Apply.apply(f, c.head()), rev);
      }
      return reverseList(rev);
    });
    fn("List.indexedMap", 2, a -> {
      Object f = a[0];
      ElmList rev = ElmList.NIL;
      long i = 0;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        rev = ElmList.cons(Apply.apply2(f, i++, c.head()), rev);
      }
      return reverseList(rev);
    });
    fn("List.filter", 2, a -> {
      Object pred = a[0];
      ElmList rev = ElmList.NIL;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if ((Boolean) Apply.apply(pred, c.head())) {
          rev = ElmList.cons(c.head(), rev);
        }
      }
      return reverseList(rev);
    });
    fn("List.filterMap", 2, a -> {
      Object f = a[0];
      ElmList rev = ElmList.NIL;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        Object r = Apply.apply(f, c.head());
        if (r instanceof ElmData d && d.ctor().equals("Just")) {
          rev = ElmList.cons(d.arg(0), rev);
        }
      }
      return reverseList(rev);
    });
    fn("List.partition", 2, a -> {
      Object pred = a[0];
      ElmList yes = ElmList.NIL;
      ElmList no = ElmList.NIL;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if ((Boolean) Apply.apply(pred, c.head())) {
          yes = ElmList.cons(c.head(), yes);
        } else {
          no = ElmList.cons(c.head(), no);
        }
      }
      return new ElmTuple(new Object[] {reverseList(yes), reverseList(no)});
    });
    fn("List.unzip", 1, a -> {
      ElmList firsts = ElmList.NIL;
      ElmList seconds = ElmList.NIL;
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        ElmTuple t = (ElmTuple) c.head();
        firsts = ElmList.cons(t.get(0), firsts);
        seconds = ElmList.cons(t.get(1), seconds);
      }
      return new ElmTuple(new Object[] {reverseList(firsts), reverseList(seconds)});
    });
    fn("List.unzip3", 1, a -> {
      ElmList as = ElmList.NIL;
      ElmList bs = ElmList.NIL;
      ElmList cs = ElmList.NIL;
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        ElmTuple t = (ElmTuple) c.head();
        as = ElmList.cons(t.get(0), as);
        bs = ElmList.cons(t.get(1), bs);
        cs = ElmList.cons(t.get(2), cs);
      }
      return new ElmTuple(new Object[] {reverseList(as), reverseList(bs), reverseList(cs)});
    });
    fn("List.intersperse", 2, a -> {
      Object sep = a[0];
      ElmList rev = ElmList.NIL;
      boolean first = true;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if (!first) {
          rev = ElmList.cons(sep, rev);
        }
        rev = ElmList.cons(c.head(), rev);
        first = false;
      }
      return reverseList(rev);
    });
    fn("List.foldl", 3, a -> {
      Object f = a[0];
      Object acc = a[1];
      for (ElmList cur = (ElmList) a[2]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        acc = Apply.apply2(f, c.head(), acc);
      }
      return acc;
    });
    fn("List.foldr", 3, a -> {
      Object f = a[0];
      List<Object> in = javaList(a[2]);
      Object acc = a[1];
      for (int i = in.size() - 1; i >= 0; i--) {
        acc = Apply.apply2(f, in.get(i), acc);
      }
      return acc;
    });
    fn("List.length", 1, a -> {
      long count = 0;
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        count++;
      }
      return count;
    });
    fn("List.reverse", 1, a -> reverseList((ElmList) a[0]));
    fn("List.member", 2, a -> {
      Object target = a[0];
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if (Operators.equals(target, c.head())) {
          return true;
        }
      }
      return false;
    });
    fn("List.all", 2, a -> {
      Object pred = a[0];
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if (!(Boolean) Apply.apply(pred, c.head())) {
          return false;
        }
      }
      return true;
    });
    fn("List.any", 2, a -> {
      Object pred = a[0];
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if ((Boolean) Apply.apply(pred, c.head())) {
          return true;
        }
      }
      return false;
    });
    fn("List.sum", 1, a -> reduceSum((ElmList) a[0]));
    fn("List.product", 1, a -> reduceProduct((ElmList) a[0]));
    fn("List.maximum", 1, a -> reduceMaybe((ElmList) a[0], true));
    fn("List.minimum", 1, a -> reduceMaybe((ElmList) a[0], false));
    fn("List.append", 2, a -> Operators.binary("++", a[0], a[1]));
    fn("List.concat", 1, a -> {
      ElmList rev = ElmList.NIL;
      for (ElmList outer = (ElmList) a[0]; outer instanceof ElmList.Cons oc; outer = oc.tail()) {
        for (ElmList inner = (ElmList) oc.head(); inner instanceof ElmList.Cons ic; inner = ic.tail()) {
          rev = ElmList.cons(ic.head(), rev);
        }
      }
      return reverseList(rev);
    });
    fn("List.concatMap", 2, a -> {
      Object f = a[0];
      ElmList rev = ElmList.NIL;
      for (ElmList outer = (ElmList) a[1]; outer instanceof ElmList.Cons oc; outer = oc.tail()) {
        for (ElmList inner = (ElmList) Apply.apply(f, oc.head());
            inner instanceof ElmList.Cons ic;
            inner = ic.tail()) {
          rev = ElmList.cons(ic.head(), rev);
        }
      }
      return reverseList(rev);
    });
    fn("List.range", 2, a -> {
      long lo = Operators.asLong(a[0]);
      long hi = Operators.asLong(a[1]);
      ElmList out = ElmList.NIL;
      for (long i = hi; i >= lo; i--) {
        out = ElmList.cons(i, out);
      }
      return out;
    });
    fn("List.head", 1, a -> a[0] instanceof ElmList.Cons c ? just(c.head()) : NOTHING);
    fn("List.tail", 1, a -> a[0] instanceof ElmList.Cons c ? just(c.tail()) : NOTHING);
    fn("List.isEmpty", 1, a -> ((ElmList) a[0]).isEmpty());
    fn("List.take", 2, a -> {
      long n = Operators.asLong(a[0]);
      if (n <= 0) {
        return ElmList.NIL;
      }
      ElmList rev = ElmList.NIL;
      ElmList cur = (ElmList) a[1];
      for (long i = 0; i < n && cur instanceof ElmList.Cons c; i++, cur = c.tail()) {
        rev = ElmList.cons(c.head(), rev);
      }
      return reverseList(rev);
    });
    fn("List.drop", 2, a -> {
      long n = Operators.asLong(a[0]);
      ElmList cur = (ElmList) a[1];
      for (long i = 0; i < n && cur instanceof ElmList.Cons c; i++) {
        cur = c.tail();
      }
      return cur;
    });
    fn("List.singleton", 1, a -> ElmList.cons(a[0], ElmList.NIL));
    fn("List.repeat", 2, a -> {
      long n = Operators.asLong(a[0]);
      Object val = a[1];
      ElmList out = ElmList.NIL;
      for (long i = 0; i < n; i++) {
        out = ElmList.cons(val, out);
      }
      return out;
    });
    fn("List.map2", 3, a -> {
      Object f = a[0];
      ElmList xs = (ElmList) a[1];
      ElmList ys = (ElmList) a[2];
      ElmList rev = ElmList.NIL;
      while (xs instanceof ElmList.Cons cx && ys instanceof ElmList.Cons cy) {
        rev = ElmList.cons(Apply.apply2(f, cx.head(), cy.head()), rev);
        xs = cx.tail();
        ys = cy.tail();
      }
      return reverseList(rev);
    });
    fn("List.map3", 4, a -> {
      Object f = a[0];
      ElmList xs = (ElmList) a[1];
      ElmList ys = (ElmList) a[2];
      ElmList zs = (ElmList) a[3];
      ElmList rev = ElmList.NIL;
      while (xs instanceof ElmList.Cons cx
          && ys instanceof ElmList.Cons cy
          && zs instanceof ElmList.Cons cz) {
        rev = ElmList.cons(Apply.apply3(f, cx.head(), cy.head(), cz.head()), rev);
        xs = cx.tail();
        ys = cy.tail();
        zs = cz.tail();
      }
      return reverseList(rev);
    });
    fn("List.map4", 5, a -> {
      Object f = a[0];
      ElmList w = (ElmList) a[1];
      ElmList x = (ElmList) a[2];
      ElmList y = (ElmList) a[3];
      ElmList z = (ElmList) a[4];
      ElmList rev = ElmList.NIL;
      while (w instanceof ElmList.Cons cw
          && x instanceof ElmList.Cons cx
          && y instanceof ElmList.Cons cy
          && z instanceof ElmList.Cons cz) {
        rev = ElmList.cons(Apply.applyAll(f, cw.head(), cx.head(), cy.head(), cz.head()), rev);
        w = cw.tail();
        x = cx.tail();
        y = cy.tail();
        z = cz.tail();
      }
      return reverseList(rev);
    });
    fn("List.map5", 6, a -> {
      Object f = a[0];
      ElmList v = (ElmList) a[1];
      ElmList w = (ElmList) a[2];
      ElmList x = (ElmList) a[3];
      ElmList y = (ElmList) a[4];
      ElmList z = (ElmList) a[5];
      ElmList rev = ElmList.NIL;
      while (v instanceof ElmList.Cons cv
          && w instanceof ElmList.Cons cw
          && x instanceof ElmList.Cons cx
          && y instanceof ElmList.Cons cy
          && z instanceof ElmList.Cons cz) {
        rev = ElmList.cons(
            Apply.applyAll(f, cv.head(), cw.head(), cx.head(), cy.head(), cz.head()), rev);
        v = cv.tail();
        w = cw.tail();
        x = cx.tail();
        y = cy.tail();
        z = cz.tail();
      }
      return reverseList(rev);
    });
    fn("List.sort", 1, a -> {
      List<Object> in = javaList(a[0]);
      in.sort(Operators::compareValues);
      return ElmList.fromJava(in);
    });
    fn("List.sortBy", 2, a -> {
      // Schwartzian transform: evaluate the key function O(N) times instead of O(N log N).
      Object keyFn = a[0];
      List<Object> items = javaList(a[1]);
      int n = items.size();
      if (n <= 1) {
        return a[1];
      }
      record Keyed(Object key, Object value) {}
      Keyed[] keyed = new Keyed[n];
      for (int i = 0; i < n; i++) {
        Object v = items.get(i);
        keyed[i] = new Keyed(Apply.apply(keyFn, v), v);
      }
      java.util.Arrays.sort(keyed, (x, y) -> Operators.compareValues(x.key, y.key));
      ElmList out = ElmList.NIL;
      for (int i = n - 1; i >= 0; i--) {
        out = ElmList.cons(keyed[i].value, out);
      }
      return out;
    });
    fn("List.sortWith", 2, a -> {
      Object cmp = a[0];
      List<Object> in = javaList(a[1]);
      in.sort((x, y) -> orderingToInt(Apply.apply2(cmp, x, y)));
      return ElmList.fromJava(in);
    });
  }

  private static Object reduceSum(ElmList xs) {
    long lacc = 0L;
    ElmList cur = xs;
    while (cur instanceof ElmList.Cons c) {
      Object h = c.head();
      if (h instanceof Long l) {
        lacc += l;
        cur = c.tail();
      } else {
        double dacc = lacc + Operators.toDouble(h);
        cur = c.tail();
        while (cur instanceof ElmList.Cons c2) {
          dacc += Operators.toDouble(c2.head());
          cur = c2.tail();
        }
        return dacc;
      }
    }
    return lacc;
  }

  private static Object reduceProduct(ElmList xs) {
    long lacc = 1L;
    ElmList cur = xs;
    while (cur instanceof ElmList.Cons c) {
      Object h = c.head();
      if (h instanceof Long l) {
        lacc *= l;
        cur = c.tail();
      } else {
        double dacc = lacc * Operators.toDouble(h);
        cur = c.tail();
        while (cur instanceof ElmList.Cons c2) {
          dacc *= Operators.toDouble(c2.head());
          cur = c2.tail();
        }
        return dacc;
      }
    }
    return lacc;
  }

  private static Object reduceMaybe(ElmList xs, boolean max) {
    if (!(xs instanceof ElmList.Cons first)) {
      return NOTHING;
    }
    Object best = first.head();
    for (ElmList cur = first.tail(); cur instanceof ElmList.Cons c; cur = c.tail()) {
      Object x = c.head();
      int cmp = Operators.compareValues(x, best);
      if (max ? cmp > 0 : cmp < 0) {
        best = x;
      }
    }
    return just(best);
  }

  private static int orderingToInt(Object ordering) {
    return switch (((ElmData) ordering).ctor()) {
      case "LT" -> -1;
      case "GT" -> 1;
      default -> 0;
    };
  }

  // --- String ------------------------------------------------------------

  static void registerString() {
    fn("String.isEmpty", 1, a -> ((String) a[0]).isEmpty());
    fn("String.length", 1, a -> (long) ((String) a[0]).length());
    fn("String.reverse", 1, a -> new StringBuilder((String) a[0]).reverse().toString());
    fn("String.append", 2, a -> (String) a[0] + a[1]);
    fn("String.concat", 1, a -> {
      StringBuilder sb = new StringBuilder();
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        sb.append((String) c.head());
      }
      return sb.toString();
    });
    fn("String.join", 2, a -> {
      String sep = (String) a[0];
      StringBuilder sb = new StringBuilder();
      boolean first = true;
      for (ElmList cur = (ElmList) a[1]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        if (!first) {
          sb.append(sep);
        }
        sb.append((String) c.head());
        first = false;
      }
      return sb.toString();
    });
    fn("String.split", 2, a -> {
      String sep = (String) a[0];
      String str = (String) a[1];
      List<Object> out = new ArrayList<>();
      if (sep.isEmpty()) {
        for (int i = 0; i < str.length(); i++) {
          out.add(String.valueOf(str.charAt(i)));
        }
      } else {
        int idx = 0;
        int next;
        while ((next = str.indexOf(sep, idx)) >= 0) {
          out.add(str.substring(idx, next));
          idx = next + sep.length();
        }
        out.add(str.substring(idx));
      }
      return ElmList.fromJava(out);
    });
    fn("String.words", 1, a -> {
      String s = ((String) a[0]).trim();
      if (s.isEmpty()) {
        return ElmList.NIL;
      }
      String[] parts = WHITESPACE.split(s);
      ElmList out = ElmList.NIL;
      for (int i = parts.length - 1; i >= 0; i--) {
        out = ElmList.cons(parts[i], out);
      }
      return out;
    });
    fn("String.lines", 1, a -> {
      List<Object> out = new ArrayList<>();
      for (String l : ((String) a[0]).split("\n", -1)) {
        out.add(l);
      }
      return ElmList.fromJava(out);
    });
    fn("String.toUpper", 1, a -> ((String) a[0]).toUpperCase());
    fn("String.toLower", 1, a -> ((String) a[0]).toLowerCase());
    fn("String.trim", 1, a -> ((String) a[0]).trim());
    fn("String.trimLeft", 1, a -> ((String) a[0]).stripLeading());
    fn("String.trimRight", 1, a -> ((String) a[0]).stripTrailing());
    fn("String.fromInt", 1, a -> Long.toString(Operators.asLong(a[0])));
    fn("String.fromFloat", 1, a -> Show.fromFloat(Operators.toDouble(a[0])));
    fn("String.fromChar", 1, a -> new String(Character.toChars(((ElmChar) a[0]).codePoint())));
    fn("String.toInt", 1, a -> {
      try {
        return just(Long.parseLong(((String) a[0]).trim()));
      } catch (NumberFormatException ex) {
        return NOTHING;
      }
    });
    fn("String.toFloat", 1, a -> {
      try {
        return just(Double.parseDouble(((String) a[0]).trim()));
      } catch (NumberFormatException ex) {
        return NOTHING;
      }
    });
    fn("String.cons", 2, a -> new String(Character.toChars(((ElmChar) a[0]).codePoint())) + a[1]);
    fn("String.uncons", 1, a -> {
      String s = (String) a[0];
      if (s.isEmpty()) {
        return NOTHING;
      }
      int cp = s.codePointAt(0);
      return just(new ElmTuple(new Object[] {ElmChar.of(cp), s.substring(Character.charCount(cp))}));
    });
    fn("String.left", 2, a -> {
      String s = (String) a[1];
      int n = (int) Math.max(0, Math.min(Operators.asLong(a[0]), s.length()));
      return s.substring(0, n);
    });
    fn("String.right", 2, a -> {
      String s = (String) a[1];
      int n = (int) Math.max(0, Math.min(Operators.asLong(a[0]), s.length()));
      return s.substring(s.length() - n);
    });
    fn("String.dropLeft", 2, a -> {
      String s = (String) a[1];
      int n = (int) Math.max(0, Math.min(Operators.asLong(a[0]), s.length()));
      return s.substring(n);
    });
    fn("String.dropRight", 2, a -> {
      String s = (String) a[1];
      int n = (int) Math.max(0, Math.min(Operators.asLong(a[0]), s.length()));
      return s.substring(0, s.length() - n);
    });
    fn("String.slice", 3, a -> {
      String s = (String) a[2];
      int len = s.length();
      int start = normalizeIndex((int) Operators.asLong(a[0]), len);
      int end = normalizeIndex((int) Operators.asLong(a[1]), len);
      return start < end ? s.substring(start, end) : "";
    });
    fn("String.contains", 2, a -> ((String) a[1]).contains((String) a[0]));
    fn("String.startsWith", 2, a -> ((String) a[1]).startsWith((String) a[0]));
    fn("String.endsWith", 2, a -> ((String) a[1]).endsWith((String) a[0]));
    fn("String.repeat", 2, a -> ((String) a[1]).repeat((int) Math.max(0, Operators.asLong(a[0]))));
    fn("String.replace", 3, a -> ((String) a[2]).replace((String) a[0], (String) a[1]));
    fn("String.padLeft", 3, a -> padString((String) a[2], (int) Operators.asLong(a[0]), ((ElmChar) a[1]).codePoint(), true, false));
    fn("String.padRight", 3, a -> padString((String) a[2], (int) Operators.asLong(a[0]), ((ElmChar) a[1]).codePoint(), false, true));
    fn("String.pad", 3, a -> padString((String) a[2], (int) Operators.asLong(a[0]), ((ElmChar) a[1]).codePoint(), true, true));
    Function<Object[], Object> indexesFn = a -> {
      String sub = (String) a[0];
      String s = (String) a[1];
      List<Object> out = new ArrayList<>();
      if (!sub.isEmpty()) {
        for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + 1)) {
          out.add((long) i);
        }
      }
      return ElmList.fromJava(out);
    };
    fn("String.indexes", 2, indexesFn);
    fn("String.indices", 2, indexesFn);
    fn("String.toList", 1, a -> {
      String s = (String) a[0];
      ElmList out = ElmList.NIL;
      for (int i = s.length(); i > 0; ) {
        int cp = s.codePointBefore(i);
        out = ElmList.cons(ElmChar.of(cp), out);
        i -= Character.charCount(cp);
      }
      return out;
    });
    fn("String.fromList", 1, a -> {
      StringBuilder sb = new StringBuilder();
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        sb.appendCodePoint(((ElmChar) c.head()).codePoint());
      }
      return sb.toString();
    });
    fn("String.map", 2, a -> {
      Object f = a[0];
      String s = (String) a[1];
      StringBuilder sb = new StringBuilder(s.length());
      for (int i = 0, len = s.length(); i < len; ) {
        int cp = s.codePointAt(i);
        sb.appendCodePoint(((ElmChar) Apply.apply(f, ElmChar.of(cp))).codePoint());
        i += Character.charCount(cp);
      }
      return sb.toString();
    });
    fn("String.filter", 2, a -> {
      Object pred = a[0];
      String s = (String) a[1];
      StringBuilder sb = new StringBuilder(s.length());
      for (int i = 0, len = s.length(); i < len; ) {
        int cp = s.codePointAt(i);
        if ((Boolean) Apply.apply(pred, ElmChar.of(cp))) {
          sb.appendCodePoint(cp);
        }
        i += Character.charCount(cp);
      }
      return sb.toString();
    });
    fn("String.foldl", 3, a -> {
      Object f = a[0];
      Object acc = a[1];
      String s = (String) a[2];
      for (int i = 0, len = s.length(); i < len; ) {
        int cp = s.codePointAt(i);
        acc = Apply.apply2(f, ElmChar.of(cp), acc);
        i += Character.charCount(cp);
      }
      return acc;
    });
    fn("String.foldr", 3, a -> {
      Object f = a[0];
      Object acc = a[1];
      String s = (String) a[2];
      for (int i = s.length(); i > 0; ) {
        int cp = s.codePointBefore(i);
        acc = Apply.apply2(f, ElmChar.of(cp), acc);
        i -= Character.charCount(cp);
      }
      return acc;
    });
    fn("String.any", 2, a -> {
      Object pred = a[0];
      String s = (String) a[1];
      for (int i = 0, len = s.length(); i < len; ) {
        int cp = s.codePointAt(i);
        if ((Boolean) Apply.apply(pred, ElmChar.of(cp))) {
          return true;
        }
        i += Character.charCount(cp);
      }
      return false;
    });
    fn("String.all", 2, a -> {
      Object pred = a[0];
      String s = (String) a[1];
      for (int i = 0, len = s.length(); i < len; ) {
        int cp = s.codePointAt(i);
        if (!(Boolean) Apply.apply(pred, ElmChar.of(cp))) {
          return false;
        }
        i += Character.charCount(cp);
      }
      return true;
    });
  }

  private static int normalizeIndex(int i, int len) {
    int v = i < 0 ? len + i : i;
    return Math.max(0, Math.min(v, len));
  }

  /** Pads {@code s} with code-point {@code cp} to total (code-point) length {@code n}. For centering
   * ({@code left && right}) the larger half goes on the left, matching elm/core's {@code String.pad}. */
  private static String padString(String s, int n, int cp, boolean left, boolean right) {
    int len = s.codePointCount(0, s.length());
    int total = n - len;
    if (total <= 0) {
      return s;
    }
    int leftPad;
    int rightPad;
    if (left && right) {
      leftPad = (total + 1) / 2;
      rightPad = total / 2;
    } else if (left) {
      leftPad = total;
      rightPad = 0;
    } else {
      leftPad = 0;
      rightPad = total;
    }
    String fill = new String(Character.toChars(cp));
    return fill.repeat(leftPad) + s + fill.repeat(rightPad);
  }

  // --- Char --------------------------------------------------------------

  static void registerChar() {
    fn("Char.toCode", 1, a -> (long) ((ElmChar) a[0]).codePoint());
    fn("Char.fromCode", 1, a -> new ElmChar((int) Operators.asLong(a[0])));
    fn("Char.toUpper", 1, a -> new ElmChar(Character.toUpperCase(((ElmChar) a[0]).codePoint())));
    fn("Char.toLower", 1, a -> new ElmChar(Character.toLowerCase(((ElmChar) a[0]).codePoint())));
    // toLocale* are locale-aware in the browser; the interpreter approximates with the default locale.
    fn("Char.toLocaleUpper", 1, a -> new ElmChar(Character.toUpperCase(((ElmChar) a[0]).codePoint())));
    fn("Char.toLocaleLower", 1, a -> new ElmChar(Character.toLowerCase(((ElmChar) a[0]).codePoint())));
    fn("Char.isDigit", 1, a -> {
      int c = ((ElmChar) a[0]).codePoint();
      return c >= '0' && c <= '9';
    });
    fn("Char.isUpper", 1, a -> Character.isUpperCase(((ElmChar) a[0]).codePoint()));
    fn("Char.isLower", 1, a -> Character.isLowerCase(((ElmChar) a[0]).codePoint()));
    fn("Char.isAlpha", 1, a -> Character.isLetter(((ElmChar) a[0]).codePoint()));
    fn("Char.isAlphaNum", 1, a -> Character.isLetterOrDigit(((ElmChar) a[0]).codePoint()));
    fn("Char.isHexDigit", 1, a -> {
      int c = ((ElmChar) a[0]).codePoint();
      return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    });
    fn("Char.isOctDigit", 1, a -> {
      int c = ((ElmChar) a[0]).codePoint();
      return c >= '0' && c <= '7';
    });
    // isSpace/isPunctuation/isControl: codepoint-based so the interpreter and JS backend agree.
    fn("Char.isSpace", 1, a -> {
      int c = ((ElmChar) a[0]).codePoint();
      return c == ' ' || (c >= '\t' && c <= '\r'); // space, tab, LF, VT, FF, CR
    });
    fn("Char.isPunctuation", 1, a -> {
      int c = ((ElmChar) a[0]).codePoint();
      return (c >= 33 && c <= 47) || (c >= 58 && c <= 64) || (c >= 91 && c <= 96) || (c >= 123 && c <= 126);
    });
    fn("Char.isControl", 1, a -> {
      int c = ((ElmChar) a[0]).codePoint();
      return c < 32 || c == 127;
    });
  }

  // --- Bitwise (32-bit, matching elm/core and JavaScript's bitwise operators) ----------------------

  static void registerBitwise() {
    fn("Bitwise.and", 2, a -> (long) ((int) Operators.asLong(a[0]) & (int) Operators.asLong(a[1])));
    fn("Bitwise.or", 2, a -> (long) ((int) Operators.asLong(a[0]) | (int) Operators.asLong(a[1])));
    fn("Bitwise.xor", 2, a -> (long) ((int) Operators.asLong(a[0]) ^ (int) Operators.asLong(a[1])));
    fn("Bitwise.complement", 1, a -> (long) (~(int) Operators.asLong(a[0])));
    // shift*By n value: n is the first argument (elm/core's argument order).
    fn("Bitwise.shiftLeftBy", 2, a -> (long) ((int) Operators.asLong(a[1]) << (int) Operators.asLong(a[0])));
    fn("Bitwise.shiftRightBy", 2, a -> (long) ((int) Operators.asLong(a[1]) >> (int) Operators.asLong(a[0])));
    fn("Bitwise.shiftRightZfBy",
        2,
        a -> ((long) ((int) Operators.asLong(a[1]) >>> (int) Operators.asLong(a[0]))) & 0xFFFFFFFFL);
  }
}
