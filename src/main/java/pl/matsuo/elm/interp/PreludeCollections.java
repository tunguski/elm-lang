package pl.matsuo.elm.interp;

import static pl.matsuo.elm.interp.Prelude.NOTHING;
import static pl.matsuo.elm.interp.Prelude.fn;
import static pl.matsuo.elm.interp.Prelude.isJust;
import static pl.matsuo.elm.interp.Prelude.just;
import static pl.matsuo.elm.interp.Prelude.justValue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.runtime.ElmArray;
import pl.matsuo.elm.runtime.ElmDict;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmSet;
import pl.matsuo.elm.runtime.ElmTuple;

/**
 * The {@code Array}, {@code Dict} and {@code Set} builtins of the interpreter prelude. These three
 * modules form a cohesive, self-contained group (their helpers {@code arr}/{@code clampIndex}/
 * {@code CMP}/{@code asDict}/{@code asSet} are local) and only touch {@link Prelude}'s shared
 * registration helpers, so they live in their own file. {@link Prelude}'s static initializer calls
 * {@link #registerArray()}, {@link #registerDict()} and {@link #registerSet()}.
 */
final class PreludeCollections {

  private PreludeCollections() {}

  // --- Array -------------------------------------------------------------

  private static Object[] arr(Object o) {
    return ((ElmArray) o).items();
  }

  private static int clampIndex(long i, int len) {
    long v = i < 0 ? len + i : i;
    return (int) Math.max(0, Math.min(v, len));
  }

  static void registerArray() {
    Prelude.BUILTINS.put("Array.empty", ElmArray.EMPTY);
    fn("Array.isEmpty", 1, a -> ((ElmArray) a[0]).length() == 0);
    fn("Array.length", 1, a -> (long) ((ElmArray) a[0]).length());
    fn("Array.repeat", 2, a -> {
      int n = (int) Math.max(0, Operators.asLong(a[0]));
      Object[] out = new Object[n];
      java.util.Arrays.fill(out, a[1]);
      return new ElmArray(out);
    });
    fn("Array.initialize", 2, a -> {
      int n = (int) Math.max(0, Operators.asLong(a[0]));
      Object[] out = new Object[n];
      for (int i = 0; i < n; i++) {
        out[i] = Apply.apply(a[1], (long) i);
      }
      return new ElmArray(out);
    });
    fn("Array.fromList", 1, a -> new ElmArray(((ElmList) a[0]).toJava().toArray()));
    fn("Array.toList", 1, a -> ElmList.fromJava(java.util.Arrays.asList(arr(a[0]))));
    fn("Array.get", 2, a -> {
      int i = (int) Operators.asLong(a[0]);
      ElmArray ea = (ElmArray) a[1];
      return (i >= 0 && i < ea.length()) ? just(ea.get(i)) : NOTHING;
    });
    fn("Array.set", 3, a -> ((ElmArray) a[2]).set((int) Operators.asLong(a[0]), a[1]));
    fn("Array.push", 2, a -> ((ElmArray) a[1]).push(a[0]));
    fn("Array.append", 2, a -> {
      Object[] x = arr(a[0]);
      Object[] y = arr(a[1]);
      Object[] out = java.util.Arrays.copyOf(x, x.length + y.length);
      System.arraycopy(y, 0, out, x.length, y.length);
      return new ElmArray(out);
    });
    fn("Array.slice", 3, a -> {
      Object[] items = arr(a[2]);
      int from = clampIndex(Operators.asLong(a[0]), items.length);
      int to = clampIndex(Operators.asLong(a[1]), items.length);
      return from < to
          ? new ElmArray(java.util.Arrays.copyOfRange(items, from, to))
          : ElmArray.EMPTY;
    });
    fn("Array.map", 2, a -> {
      Object[] items = arr(a[1]);
      Object[] out = new Object[items.length];
      for (int i = 0; i < items.length; i++) {
        out[i] = Apply.apply(a[0], items[i]);
      }
      return new ElmArray(out);
    });
    fn("Array.indexedMap", 2, a -> {
      Object[] items = arr(a[1]);
      Object[] out = new Object[items.length];
      for (int i = 0; i < items.length; i++) {
        out[i] = Apply.applyAll(a[0], (long) i, items[i]);
      }
      return new ElmArray(out);
    });
    fn("Array.foldl", 3, a -> {
      Object acc = a[1];
      for (Object x : arr(a[2])) {
        acc = Apply.applyAll(a[0], x, acc);
      }
      return acc;
    });
    fn("Array.foldr", 3, a -> {
      Object[] items = arr(a[2]);
      Object acc = a[1];
      for (int i = items.length - 1; i >= 0; i--) {
        acc = Apply.applyAll(a[0], items[i], acc);
      }
      return acc;
    });
    fn("Array.filter", 2, a -> {
      java.util.List<Object> out = new java.util.ArrayList<>();
      for (Object x : arr(a[1])) {
        if (Boolean.TRUE.equals(Apply.apply(a[0], x))) {
          out.add(x);
        }
      }
      return new ElmArray(out.toArray());
    });
    fn("Array.toIndexedList", 1, a -> {
      Object[] items = arr(a[0]);
      ElmList out = ElmList.NIL;
      for (int i = items.length - 1; i >= 0; i--) {
        out = ElmList.cons(ElmTuple.pair((long) i, items[i]), out);
      }
      return out;
    });
  }

  // --- Dict / Set --------------------------------------------------------

  private static final Comparator<Object> CMP = Operators::compareValues;

  private static ElmDict asDict(Object o) {
    return (ElmDict) o;
  }

  static void registerDict() {
    Prelude.BUILTINS.put("Dict.empty", ElmDict.empty(CMP));
    fn("Dict.singleton", 2, a -> ElmDict.empty(CMP).insert(a[0], a[1]));
    fn("Dict.insert", 3, a -> asDict(a[2]).insert(a[0], a[1]));
    fn("Dict.remove", 2, a -> asDict(a[1]).remove(a[0]));
    fn("Dict.member", 2, a -> asDict(a[1]).member(a[0]));
    fn("Dict.size", 1, a -> (long) asDict(a[0]).size());
    fn("Dict.isEmpty", 1, a -> asDict(a[0]).size() == 0);
    fn("Dict.get", 2, a -> {
      Object v = asDict(a[1]).getOrNull(a[0]);
      return v == null ? NOTHING : just(v);
    });
    fn("Dict.update", 3, a -> {
      ElmDict dict = asDict(a[2]);
      Object current = dict.getOrNull(a[0]);
      Object maybe = current == null ? NOTHING : just(current);
      Object result = Apply.apply(a[1], maybe);
      if (isJust(result)) {
        return dict.insert(a[0], justValue(result));
      }
      return dict.remove(a[0]);
    });
    fn("Dict.keys", 1, a -> {
      ElmList[] out = {ElmList.NIL};
      asDict(a[0]).forEachReverse((k, v) -> out[0] = ElmList.cons(k, out[0]));
      return out[0];
    });
    fn("Dict.values", 1, a -> {
      ElmList[] out = {ElmList.NIL};
      asDict(a[0]).forEachReverse((k, v) -> out[0] = ElmList.cons(v, out[0]));
      return out[0];
    });
    fn("Dict.toList", 1, a -> {
      ElmList[] out = {ElmList.NIL};
      asDict(a[0]).forEachReverse((k, v) -> out[0] = ElmList.cons(ElmTuple.pair(k, v), out[0]));
      return out[0];
    });
    fn("Dict.fromList", 1, a -> {
      java.util.TreeMap<Object, Object> m = new java.util.TreeMap<>(CMP);
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        ElmTuple t = (ElmTuple) c.head();
        m.put(t.get(0), t.get(1));
      }
      return ElmDict.fromOwned(m, CMP);
    });
    fn("Dict.map", 2, a -> {
      Object f = a[0];
      return asDict(a[1]).mapValues((k, v) -> Apply.apply2(f, k, v));
    });
    fn("Dict.filter", 2, a -> {
      Object pred = a[0];
      return asDict(a[1]).filterEntries((k, v) -> (Boolean) Apply.apply2(pred, k, v));
    });
    fn("Dict.foldl", 3, a -> {
      Object f = a[0];
      Object[] acc = {a[1]};
      asDict(a[2]).forEach((k, v) -> acc[0] = Apply.apply3(f, k, v, acc[0]));
      return acc[0];
    });
    fn("Dict.foldr", 3, a -> {
      Object f = a[0];
      Object[] acc = {a[1]};
      asDict(a[2]).forEachReverse((k, v) -> acc[0] = Apply.apply3(f, k, v, acc[0]));
      return acc[0];
    });
    fn("Dict.union", 2, a -> asDict(a[0]).unionWith(asDict(a[1])));
    fn("Dict.intersect", 2, a -> asDict(a[0]).intersectWith(asDict(a[1])));
    fn("Dict.diff", 2, a -> asDict(a[0]).diffWith(asDict(a[1])));
    fn("Dict.partition", 2, a -> {
      Object pred = a[0];
      ElmDict[] parts = asDict(a[1]).partitionEntries((k, v) -> (Boolean) Apply.apply2(pred, k, v));
      return ElmTuple.pair(parts[0], parts[1]);
    });
    // Dict.merge leftStep bothStep rightStep leftDict rightDict initial -> result.
    fn("Dict.merge", 6, a -> {
      ElmDict ld = asDict(a[3]);
      ElmDict rd = asDict(a[4]);
      int n = ld.size(), m = rd.size();
      Object[] lk = new Object[n], lv = new Object[n];
      Object[] rk = new Object[m], rv = new Object[m];
      ld.toSortedArrays(lk, lv);
      rd.toSortedArrays(rk, rv);
      Object acc = a[5];
      int i = 0, j = 0;
      while (i < n && j < m) {
        int c = CMP.compare(lk[i], rk[j]);
        if (c < 0) {
          acc = Apply.apply3(a[0], lk[i], lv[i], acc);
          i++;
        } else if (c > 0) {
          acc = Apply.apply3(a[2], rk[j], rv[j], acc);
          j++;
        } else {
          acc = Apply.applyAll(a[1], lk[i], lv[i], rv[j], acc);
          i++;
          j++;
        }
      }
      for (; i < n; i++) acc = Apply.apply3(a[0], lk[i], lv[i], acc);
      for (; j < m; j++) acc = Apply.apply3(a[2], rk[j], rv[j], acc);
      return acc;
    });
  }

  private static ElmSet asSet(Object o) {
    return (ElmSet) o;
  }

  static void registerSet() {
    Prelude.BUILTINS.put("Set.empty", ElmSet.empty(CMP));
    fn("Set.singleton", 1, a -> ElmSet.empty(CMP).insert(a[0]));
    fn("Set.insert", 2, a -> asSet(a[1]).insert(a[0]));
    fn("Set.remove", 2, a -> asSet(a[1]).remove(a[0]));
    fn("Set.member", 2, a -> asSet(a[1]).member(a[0]));
    fn("Set.size", 1, a -> (long) asSet(a[0]).size());
    fn("Set.isEmpty", 1, a -> asSet(a[0]).size() == 0);
    fn("Set.toList", 1, a -> {
      ElmList[] out = {ElmList.NIL};
      asSet(a[0]).forEachReverse(x -> out[0] = ElmList.cons(x, out[0]));
      return out[0];
    });
    fn("Set.fromList", 1, a -> {
      java.util.TreeSet<Object> s = new java.util.TreeSet<>(CMP);
      for (ElmList cur = (ElmList) a[0]; cur instanceof ElmList.Cons c; cur = c.tail()) {
        s.add(c.head());
      }
      return ElmSet.fromOwned(s, CMP);
    });
    fn("Set.union", 2, a -> asSet(a[0]).unionWith(asSet(a[1])));
    fn("Set.intersect", 2, a -> asSet(a[0]).intersectWith(asSet(a[1])));
    fn("Set.diff", 2, a -> asSet(a[0]).diffWith(asSet(a[1])));
    fn("Set.map", 2, a -> {
      Object f = a[0];
      java.util.TreeSet<Object> s = new java.util.TreeSet<>(CMP);
      asSet(a[1]).forEach(x -> s.add(Apply.apply(f, x)));
      return ElmSet.fromOwned(s, CMP);
    });
    fn("Set.filter", 2, a -> {
      Object pred = a[0];
      return asSet(a[1]).filterElements(x -> (Boolean) Apply.apply(pred, x));
    });
    fn("Set.partition", 2, a -> {
      Object pred = a[0];
      ElmSet[] parts = asSet(a[1]).partitionElements(x -> (Boolean) Apply.apply(pred, x));
      return ElmTuple.pair(parts[0], parts[1]);
    });
    fn("Set.foldl", 3, a -> {
      Object f = a[0];
      Object[] acc = {a[1]};
      asSet(a[2]).forEach(x -> acc[0] = Apply.apply2(f, x, acc[0]));
      return acc[0];
    });
    fn("Set.foldr", 3, a -> {
      Object f = a[0];
      Object[] acc = {a[1]};
      asSet(a[2]).forEachReverse(x -> acc[0] = Apply.apply2(f, x, acc[0]));
      return acc[0];
    });
  }
}
